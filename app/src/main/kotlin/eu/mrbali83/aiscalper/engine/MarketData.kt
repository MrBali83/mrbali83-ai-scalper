package eu.mrbali83.aiscalper.engine

import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.okx.OkxRegion
import eu.mrbali83.aiscalper.core.util.CandleSeries
import eu.mrbali83.aiscalper.okx.OkxParsers
import eu.mrbali83.aiscalper.okx.OkxRest
import eu.mrbali83.aiscalper.okx.OkxWs
import eu.mrbali83.aiscalper.okx.WsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class TickerInfo(
    val instId: String,
    val last: Double,
    val open24h: Double,
    val volQuote24h: Double,
    val bid: Double,
    val ask: Double,
    val ts: Long,
) {
    val change24hPct: Double get() = if (open24h > 0) (last - open24h) / open24h * 100.0 else 0.0
}

/**
 * Real-time market data: REST history warm-up, then tickers + 5-level books on the public
 * WebSocket and candles (1m/3m/5m/15m/1h) on the business WebSocket. After any reconnect the
 * candle history is re-downloaded so gaps never reach the strategy.
 */
class MarketData(private val http: OkHttpClient, private val scope: CoroutineScope, private val listener: Listener) {

    interface Listener {
        fun onCandleClosed(instId: String, tf: Timeframe, candle: Candle)
        fun onTicker(t: TickerInfo)
        fun onBook(instId: String, book: OrderBookTop)
        fun onWsState(name: String, state: WsState)
        fun onMarketError(msg: String)
    }

    private val series = ConcurrentHashMap<String, CandleSeries>()
    val tickers = ConcurrentHashMap<String, TickerInfo>()
    val books = ConcurrentHashMap<String, OrderBookTop>()
    val lastUpdate = ConcurrentHashMap<String, Long>()

    @Volatile var publicState: WsState = WsState.DISCONNECTED
        private set
    @Volatile var businessState: WsState = WsState.DISCONNECTED
        private set
    @Volatile var pairs: List<String> = emptyList()
        private set

    private var pub: OkxWs? = null
    private var biz: OkxWs? = null
    private var rest: OkxRest? = null
    private var job: Job? = null
    private var bizWasConnected = false

    fun series(instId: String, tf: Timeframe): CandleSeries = series.getOrPut("$instId|${tf.name}") { CandleSeries(tf) }

    fun start(region: OkxRegion, demo: Boolean, pairs: List<String>) {
        stop()
        this.pairs = pairs
        val r = OkxRest(http, region, demo, null)
        rest = r
        job = scope.launch {
            warmup(r, pairs)
            pub = OkxWs(http, region.wsPublic(demo), "public", scope, ::handle) { st ->
                publicState = st
                listener.onWsState("public", st)
            }.also { ws ->
                ws.subscribe(pairs.flatMap { listOf(arg("tickers", it), arg("books5", it)) })
                ws.start()
            }
            biz = OkxWs(http, region.wsBusiness(demo), "business", scope, ::handle) { st ->
                businessState = st
                listener.onWsState("business", st)
                if (st == WsState.CONNECTED) {
                    if (bizWasConnected) scope.launch { warmup(r, this@MarketData.pairs) } // gap fill after reconnect
                    bizWasConnected = true
                }
            }.also { ws ->
                ws.subscribe(pairs.flatMap { p -> Timeframe.entries.map { tf -> arg("candle" + tf.okxBar, p) } })
                ws.start()
            }
        }
    }

    fun stop() {
        job?.cancel()
        pub?.stop()
        biz?.stop()
        pub = null
        biz = null
        bizWasConnected = false
        publicState = WsState.DISCONNECTED
        businessState = WsState.DISCONNECTED
    }

    fun clearData() {
        series.clear()
        tickers.clear()
        books.clear()
        lastUpdate.clear()
    }

    private suspend fun warmup(r: OkxRest, pairs: List<String>) {
        for (p in pairs) for (tf in Timeframe.entries) {
            try {
                val rows = r.publicGet("/api/v5/market/candles", mapOf("instId" to p, "bar" to tf.okxBar, "limit" to "300"))
                series(p, tf).seed(OkxParsers.candles(rows))
            } catch (e: Exception) {
                listener.onMarketError("History $p ${tf.label}: ${e.message}")
            }
        }
    }

    private fun arg(channel: String, instId: String) = JSONObject().put("channel", channel).put("instId", instId)

    private fun handle(j: JSONObject) {
        if (j.has("event")) {
            if (j.optString("event") == "error") listener.onMarketError("WebSocket: ${j.optString("msg")} (${j.optString("code")})")
            return
        }
        val arg = j.optJSONObject("arg") ?: return
        val ch = arg.optString("channel")
        val inst = arg.optString("instId")
        val data = j.optJSONArray("data") ?: return
        val now = System.currentTimeMillis()
        when {
            ch == "tickers" -> {
                val d = data.optJSONObject(0) ?: return
                val last = OkxParsers.num(d.optString("last"))
                if (last <= 0) return
                val t = TickerInfo(
                    inst, last, OkxParsers.num(d.optString("open24h")), OkxParsers.num(d.optString("volCcy24h")),
                    OkxParsers.num(d.optString("bidPx")), OkxParsers.num(d.optString("askPx")),
                    d.optString("ts").toLongOrNull() ?: now,
                )
                tickers[inst] = t
                lastUpdate[inst] = now
                listener.onTicker(t)
            }
            ch == "books5" -> {
                val b = data.optJSONObject(0)?.let { OkxParsers.book(it, now) } ?: return
                books[inst] = b
                lastUpdate[inst] = now
                listener.onBook(inst, b)
            }
            ch.startsWith("candle") -> {
                val tf = Timeframe.fromOkxBar(ch.removePrefix("candle")) ?: return
                for (k in 0 until data.length()) {
                    val row = data.optJSONArray(k) ?: continue
                    val c = OkxParsers.candleRow(row) ?: continue
                    series(inst, tf).update(c)?.let { closed -> listener.onCandleClosed(inst, tf, closed) }
                }
            }
        }
    }
}
