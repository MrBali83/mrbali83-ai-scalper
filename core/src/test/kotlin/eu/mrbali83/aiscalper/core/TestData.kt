package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.Timeframe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** Deterministic synthetic markets for tests (no randomness, reproducible everywhere). */
object TestData {
    const val T0 = 1_704_067_200_000L // 2024-01-01T00:00:00Z

    /** Minute closes: exponential drift plus two sine waves (pullbacks and EMA crosses). */
    fun path(minutes: Int, driftPerMin: Double, wiggle: Double = 0.004, start: Double = 100.0): DoubleArray =
        DoubleArray(minutes) { m ->
            start * exp(driftPerMin * m) * (1 + wiggle * sin(2 * PI * m / 90.0) + 0.35 * wiggle * sin(2 * PI * m / 37.0))
        }

    /** Aggregates the minute path into candles of the given timeframe. Volume rises with movement. */
    fun candles(p: DoubleArray, tf: Timeframe, t0: Long = T0): List<Candle> {
        val k = tf.minutes
        val out = ArrayList<Candle>()
        var i = 0
        while ((i + 1) * k <= p.size) {
            val from = i * k
            val to = from + k - 1
            val open = if (from == 0) p[0] else p[from - 1]
            var hi = open
            var lo = open
            var vol = 0.0
            for (m in from..to) {
                hi = maxOf(hi, p[m])
                lo = minOf(lo, p[m])
                val prev = if (m == 0) p[0] else p[m - 1]
                vol += 100.0 + 400_000.0 * abs(p[m] - prev) / prev
            }
            out += Candle(t0 + from * 60_000L, open, hi * 1.0002, lo * 0.9998, p[to], vol)
            i++
        }
        return out
    }

    fun flatCandles(n: Int, price: Double = 100.0, range: Double = 2.0, tf: Timeframe = Timeframe.M1): List<Candle> =
        List(n) { Candle(T0 + it * tf.millis, price, price + range / 2, price - range / 2, price, 100.0) }
}
