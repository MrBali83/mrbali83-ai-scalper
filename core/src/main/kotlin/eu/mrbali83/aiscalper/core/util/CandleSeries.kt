package eu.mrbali83.aiscalper.core.util

import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.Timeframe

/**
 * Rolling candle store for one instrument/timeframe fed by REST history + WebSocket updates.
 * Only candles confirmed as closed are exposed to the strategy (no repainting); the forming
 * candle is kept separately for display.
 */
class CandleSeries(val tf: Timeframe, private val maxSize: Int = 600) {
    private val closed = ArrayDeque<Candle>()
    var forming: Candle? = null
        private set

    @Synchronized
    fun seed(history: List<Candle>) {
        closed.clear()
        history.filter { it.closed }.sortedBy { it.openTime }.distinctBy { it.openTime }.forEach { closed.addLast(it) }
        trim()
    }

    /**
     * Applies a candle update. Returns the candle that just closed, or null.
     * OKX marks completed candles with confirm=1; if a confirmation is missed, a forming candle
     * is promoted to closed as soon as the next period's candle starts.
     */
    @Synchronized
    fun update(c: Candle): Candle? {
        val lastClosed = closed.lastOrNull()
        if (lastClosed != null && c.openTime < lastClosed.openTime) return null
        if (c.closed) {
            if (lastClosed != null && lastClosed.openTime == c.openTime) {
                closed[closed.lastIndex] = c
                return null
            }
            closed.addLast(c)
            trim()
            if (forming?.openTime == c.openTime) forming = null
            return c
        }
        if (lastClosed != null && lastClosed.openTime == c.openTime) return null
        val f = forming
        forming = c
        if (f != null && c.openTime > f.openTime && (lastClosed == null || lastClosed.openTime < f.openTime)) {
            val done = f.copy(closed = true)
            closed.addLast(done)
            trim()
            return done
        }
        return null
    }

    @Synchronized
    fun closedCandles(): List<Candle> = closed.toList()

    @Synchronized
    fun size(): Int = closed.size

    @Synchronized
    fun lastClosed(): Candle? = closed.lastOrNull()

    private fun trim() {
        while (closed.size > maxSize) closed.removeFirst()
    }
}

object Csv {
    fun escape(v: Any?): String {
        val s = v?.toString() ?: ""
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun row(vararg cols: Any?): String = cols.joinToString(",") { escape(it) }
}
