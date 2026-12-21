package eu.mrbali83.aiscalper.okx

import eu.mrbali83.aiscalper.core.okx.OkxRegion
import eu.mrbali83.aiscalper.core.okx.OkxSigner
import eu.mrbali83.aiscalper.security.ApiCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

class OkxApiException(val code: String, message: String, val httpStatus: Int = 200) : Exception(message)

/**
 * Minimal OKX v5 REST client: HMAC signing, demo-trading header, server-time sync,
 * request pacing, rate-limit back-off and response validation. Secrets are never logged.
 */
class OkxRest(
    private val http: OkHttpClient,
    val region: OkxRegion,
    val demo: Boolean,
    private val creds: ApiCredentials?,
) {
    @Volatile
    private var timeOffsetMs = 0L
    private val pace = Mutex()
    private var lastCallAt = 0L

    val hasCredentials: Boolean get() = creds?.isComplete == true

    suspend fun syncTime() {
        val ts = publicGet("/api/v5/public/time").optJSONObject(0)?.optString("ts")?.toLongOrNull()
        if (ts != null) timeOffsetMs = ts - System.currentTimeMillis()
    }

    suspend fun publicGet(path: String, params: Map<String, String> = emptyMap()): JSONArray =
        request("GET", path, params, null, signed = false, ioRetries = 2)

    suspend fun privateGet(path: String, params: Map<String, String> = emptyMap()): JSONArray =
        request("GET", path, params, null, signed = true, ioRetries = 2)

    /** POSTs are never retried on network errors (the order may have reached OKX). */
    suspend fun privatePost(path: String, body: String): JSONArray =
        request("POST", path, emptyMap(), body, signed = true, ioRetries = 0)

    private suspend fun request(method: String, path: String, params: Map<String, String>, body: String?, signed: Boolean, ioRetries: Int): JSONArray {
        var attempt = 0
        var timeSynced = false
        while (true) {
            try {
                return execute(method, path, params, body, signed)
            } catch (e: OkxApiException) {
                val rateLimited = e.httpStatus == 429 || e.code == "50011" || e.code == "50061"
                if (rateLimited && attempt < 3) {
                    delay(600L shl attempt)
                    attempt++
                    continue
                }
                if (e.code == "50102" && !timeSynced) { // timestamp expired -> resync clock once
                    timeSynced = true
                    runCatching { syncTime() }
                    continue
                }
                throw e
            } catch (e: IOException) {
                if (attempt < ioRetries) {
                    delay(500L shl attempt)
                    attempt++
                    continue
                }
                throw e
            }
        }
    }

    private suspend fun execute(method: String, path: String, params: Map<String, String>, body: String?, signed: Boolean): JSONArray {
        val query = if (params.isEmpty()) "" else "?" + params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        val requestPath = path + query
        val b = Request.Builder().url(region.rest + requestPath)
        if (signed) {
            val c = creds?.takeIf { it.isComplete } ?: throw OkxApiException("NO_KEYS", "API credentials missing")
            val ts = OkxSigner.timestamp(System.currentTimeMillis() + timeOffsetMs)
            b.header("OK-ACCESS-KEY", c.apiKey)
                .header("OK-ACCESS-SIGN", OkxSigner.sign(c.secret, ts, method, requestPath, body ?: ""))
                .header("OK-ACCESS-TIMESTAMP", ts)
                .header("OK-ACCESS-PASSPHRASE", c.passphrase)
        }
        if (demo) b.header("x-simulated-trading", "1")
        b.header("Accept", "application/json")
        if (method == "POST") b.post((body ?: "{}").toRequestBody(JSON)) else b.get()
        pace.withLock {
            val wait = lastCallAt + MIN_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastCallAt = System.currentTimeMillis()
        }
        return withContext(Dispatchers.IO) {
            http.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.code == 429) throw OkxApiException("429", "Rate limited by OKX", 429)
                val json = try {
                    JSONObject(text)
                } catch (e: Exception) {
                    throw OkxApiException("HTTP${r.code}", "Unexpected response from OKX (HTTP ${r.code})", r.code)
                }
                val code = json.optString("code", "")
                if (code != "0") {
                    val first = json.optJSONArray("data")?.optJSONObject(0)
                    val sCode = first?.optString("sCode").orEmpty()
                    val sMsg = first?.optString("sMsg").orEmpty()
                    val msg = listOf(json.optString("msg"), sMsg).filter { it.isNotBlank() }.joinToString(" – ").ifBlank { "OKX error $code" }
                    throw OkxApiException(if (sCode.isNotBlank() && sCode != "0") sCode else code, msg, r.code)
                }
                json.optJSONArray("data") ?: JSONArray()
            }
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val MIN_INTERVAL_MS = 110L
    }
}
