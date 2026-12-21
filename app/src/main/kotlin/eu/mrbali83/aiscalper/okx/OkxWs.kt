package eu.mrbali83.aiscalper.okx

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

enum class WsState { DISCONNECTED, CONNECTING, CONNECTED }

/**
 * OKX WebSocket connection with automatic re-subscription, heartbeat ("ping"/"pong" every
 * 25 s of silence, as OKX drops idle connections after 30 s) and exponential reconnect back-off.
 */
class OkxWs(
    private val http: OkHttpClient,
    private val url: String,
    val name: String,
    private val scope: CoroutineScope,
    private val onJson: (JSONObject) -> Unit,
    private val onState: (WsState) -> Unit,
) {
    private val lock = Any()
    private val subs = LinkedHashMap<String, JSONObject>()

    @Volatile private var socket: WebSocket? = null
    @Volatile var state: WsState = WsState.DISCONNECTED
        private set
    @Volatile private var lastMessageAt = 0L
    @Volatile private var stopped = true
    private var backoffMs = 1_000L
    private var watchdog: Job? = null
    private var reconnectJob: Job? = null

    fun start() {
        stopped = false
        open()
        watchdog?.cancel()
        watchdog = scope.launch {
            while (isActive) {
                delay(5_000)
                val s = socket ?: continue
                if (state != WsState.CONNECTED) continue
                val idle = System.currentTimeMillis() - lastMessageAt
                if (idle > 25_000) s.send("ping")
                if (idle > 40_000) s.cancel() // dead connection -> onFailure -> reconnect
            }
        }
    }

    fun stop() {
        stopped = true
        watchdog?.cancel()
        reconnectJob?.cancel()
        socket?.close(1000, "closing")
        socket = null
        setState(WsState.DISCONNECTED)
    }

    fun subscribe(args: List<JSONObject>) {
        synchronized(lock) { args.forEach { subs[key(it)] = it } }
        if (state == WsState.CONNECTED) sendSubscribe(args)
    }

    private fun key(arg: JSONObject) = arg.optString("channel") + "|" + arg.optString("instId")

    private fun sendSubscribe(args: List<JSONObject>) {
        val s = socket ?: return
        args.chunked(20).forEach { chunk ->
            s.send(JSONObject().put("op", "subscribe").put("args", JSONArray(chunk)).toString())
        }
    }

    private fun open() {
        setState(WsState.CONNECTING)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== socket) return
                backoffMs = 1_000L
                lastMessageAt = System.currentTimeMillis()
                setState(WsState.CONNECTED)
                sendSubscribe(synchronized(lock) { subs.values.toList() })
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== socket) return
                lastMessageAt = System.currentTimeMillis()
                if (text == "pong") return
                try {
                    onJson(JSONObject(text))
                } catch (_: Exception) {
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === socket) dropped()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === socket) dropped()
            }
        }
        socket = http.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    private fun dropped() {
        socket = null
        setState(WsState.DISCONNECTED)
        if (stopped) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            if (!stopped && socket == null) open()
        }
    }

    private fun setState(s: WsState) {
        if (state != s) {
            state = s
            onState(s)
        }
    }
}
