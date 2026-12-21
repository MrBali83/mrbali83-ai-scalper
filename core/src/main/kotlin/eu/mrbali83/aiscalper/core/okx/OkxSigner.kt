package eu.mrbali83.aiscalper.core.okx

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * OKX v5 request signing.
 * REST: OK-ACCESS-SIGN = Base64(HMAC_SHA256(secret, timestamp + METHOD + requestPath + body)),
 * timestamp in ISO-8601 UTC with milliseconds. WebSocket login signs "<epochSeconds>GET/users/self/verify".
 */
object OkxSigner {
    private val ISO: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun timestamp(epochMs: Long): String = ISO.format(Instant.ofEpochMilli(epochMs))

    fun prehash(timestamp: String, method: String, requestPath: String, body: String): String =
        timestamp + method.uppercase() + requestPath + body

    fun hmacSha256Base64(secret: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return Base64.getEncoder().encodeToString(mac.doFinal(message.toByteArray(Charsets.UTF_8)))
    }

    fun sign(secret: String, timestamp: String, method: String, requestPath: String, body: String): String =
        hmacSha256Base64(secret, prehash(timestamp, method, requestPath, body))

    fun wsLoginSign(secret: String, epochSeconds: Long): String =
        hmacSha256Base64(secret, "${epochSeconds}GET/users/self/verify")
}

/** OKX endpoints. Demo trading uses the same REST host with header x-simulated-trading: 1. */
enum class OkxRegion(val label: String, val rest: String, val wsHost: String, val wsDemoHost: String) {
    GLOBAL("Global (okx.com)", "https://www.okx.com", "wss://ws.okx.com:8443", "wss://wspap.okx.com:8443"),
    EEA("Europe / EEA (my.okx.com)", "https://eea.okx.com", "wss://wseea.okx.com:8443", "wss://wseeapap.okx.com:8443"),
    US("United States (app.okx.com)", "https://us.okx.com", "wss://wsus.okx.com:8443", "wss://wsuspap.okx.com:8443");

    fun wsPublic(demo: Boolean) = (if (demo) wsDemoHost else wsHost) + "/ws/v5/public"
    fun wsBusiness(demo: Boolean) = (if (demo) wsDemoHost else wsHost) + "/ws/v5/business"
    fun wsPrivate(demo: Boolean) = (if (demo) wsDemoHost else wsHost) + "/ws/v5/private"
}
