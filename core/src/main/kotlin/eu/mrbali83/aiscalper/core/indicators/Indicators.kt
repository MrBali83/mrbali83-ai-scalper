package eu.mrbali83.aiscalper.core.indicators

import eu.mrbali83.aiscalper.core.model.Candle
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Causal technical indicators. Every output value at index i only uses inputs at indices <= i,
 * so they are safe for backtests (no look-ahead). Warm-up values are NaN.
 */
object Indicators {

    fun sma(v: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(v.size) { Double.NaN }
        if (period <= 0 || v.size < period) return out
        var sum = 0.0
        for (i in v.indices) {
            sum += v[i]
            if (i >= period) sum -= v[i - period]
            if (i >= period - 1) out[i] = sum / period
        }
        return out
    }

    /** EMA seeded with the SMA of the first `period` valid values (NaN prefix tolerated). */
    fun ema(v: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(v.size) { Double.NaN }
        if (period <= 0) return out
        var start = -1
        var count = 0
        for (i in v.indices) {
            if (v[i].isNaN()) count = 0 else {
                count++
                if (count == period) { start = i; break }
            }
        }
        if (start < 0) return out
        var seed = 0.0
        for (j in start - period + 1..start) seed += v[j]
        var prev = seed / period
        out[start] = prev
        val k = 2.0 / (period + 1)
        for (i in start + 1 until v.size) {
            val x = v[i]
            if (!x.isNaN()) prev += k * (x - prev)
            out[i] = prev
        }
        return out
    }

    /** Wilder RSI. */
    fun rsi(close: DoubleArray, period: Int = 14): DoubleArray {
        val n = close.size
        val out = DoubleArray(n) { Double.NaN }
        if (n <= period) return out
        var gain = 0.0
        var loss = 0.0
        for (i in 1..period) {
            val d = close[i] - close[i - 1]
            if (d > 0) gain += d else loss -= d
        }
        var avgG = gain / period
        var avgL = loss / period
        out[period] = rsiFrom(avgG, avgL)
        for (i in period + 1 until n) {
            val d = close[i] - close[i - 1]
            val g = if (d > 0) d else 0.0
            val l = if (d < 0) -d else 0.0
            avgG = (avgG * (period - 1) + g) / period
            avgL = (avgL * (period - 1) + l) / period
            out[i] = rsiFrom(avgG, avgL)
        }
        return out
    }

    private fun rsiFrom(g: Double, l: Double): Double = when {
        l == 0.0 && g == 0.0 -> 50.0
        l == 0.0 -> 100.0
        else -> 100.0 - 100.0 / (1.0 + g / l)
    }

    class Macd(val macd: DoubleArray, val signal: DoubleArray, val hist: DoubleArray)

    fun macd(close: DoubleArray, fast: Int = 12, slow: Int = 26, signal: Int = 9): Macd {
        val ef = ema(close, fast)
        val es = ema(close, slow)
        val line = DoubleArray(close.size) { if (ef[it].isNaN() || es[it].isNaN()) Double.NaN else ef[it] - es[it] }
        val sig = ema(line, signal)
        val hist = DoubleArray(close.size) { if (line[it].isNaN() || sig[it].isNaN()) Double.NaN else line[it] - sig[it] }
        return Macd(line, sig, hist)
    }

    class Bands(val middle: DoubleArray, val upper: DoubleArray, val lower: DoubleArray)

    /** Bollinger Bands with population standard deviation. */
    fun bollinger(close: DoubleArray, period: Int = 20, mult: Double = 2.0): Bands {
        val mid = sma(close, period)
        val up = DoubleArray(close.size) { Double.NaN }
        val lo = DoubleArray(close.size) { Double.NaN }
        for (i in period - 1 until close.size) {
            var s = 0.0
            for (j in i - period + 1..i) {
                val d = close[j] - mid[i]
                s += d * d
            }
            val sd = sqrt(s / period)
            up[i] = mid[i] + mult * sd
            lo[i] = mid[i] - mult * sd
        }
        return Bands(mid, up, lo)
    }

    fun trueRange(h: DoubleArray, l: DoubleArray, c: DoubleArray): DoubleArray = DoubleArray(c.size) { i ->
        if (i == 0) h[0] - l[0] else maxOf(h[i] - l[i], abs(h[i] - c[i - 1]), abs(l[i] - c[i - 1]))
    }

    /** Wilder ATR. First value = mean of the first `period` true ranges. */
    fun atr(h: DoubleArray, l: DoubleArray, c: DoubleArray, period: Int = 14): DoubleArray {
        val n = c.size
        val out = DoubleArray(n) { Double.NaN }
        if (n < period) return out
        val tr = trueRange(h, l, c)
        var s = 0.0
        for (i in 0 until period) s += tr[i]
        var prev = s / period
        out[period - 1] = prev
        for (i in period until n) {
            prev = (prev * (period - 1) + tr[i]) / period
            out[i] = prev
        }
        return out
    }

    /** Session VWAP that resets at 00:00 UTC each day (crypto trades 24/7). */
    fun sessionVwap(candles: List<Candle>): DoubleArray {
        val out = DoubleArray(candles.size) { Double.NaN }
        var day = Long.MIN_VALUE
        var pv = 0.0
        var vol = 0.0
        for ((i, c) in candles.withIndex()) {
            val d = Math.floorDiv(c.openTime, 86_400_000L)
            if (d != day) { day = d; pv = 0.0; vol = 0.0 }
            val tp = (c.high + c.low + c.close) / 3.0
            pv += tp * c.volume
            vol += c.volume
            out[i] = if (vol > 0) pv / vol else c.close
        }
        return out
    }

    class Adx(val adx: DoubleArray, val plusDi: DoubleArray, val minusDi: DoubleArray)

    /** Wilder ADX / +DI / -DI. */
    fun adx(h: DoubleArray, l: DoubleArray, c: DoubleArray, period: Int = 14): Adx {
        val n = c.size
        val adx = DoubleArray(n) { Double.NaN }
        val pdi = DoubleArray(n) { Double.NaN }
        val mdi = DoubleArray(n) { Double.NaN }
        if (n < period * 2 + 1) return Adx(adx, pdi, mdi)
        val tr = DoubleArray(n)
        val pdm = DoubleArray(n)
        val mdm = DoubleArray(n)
        for (i in 1 until n) {
            val up = h[i] - h[i - 1]
            val down = l[i - 1] - l[i]
            pdm[i] = if (up > down && up > 0) up else 0.0
            mdm[i] = if (down > up && down > 0) down else 0.0
            tr[i] = maxOf(h[i] - l[i], abs(h[i] - c[i - 1]), abs(l[i] - c[i - 1]))
        }
        var str = 0.0
        var spdm = 0.0
        var smdm = 0.0
        for (i in 1..period) { str += tr[i]; spdm += pdm[i]; smdm += mdm[i] }
        val dx = DoubleArray(n) { Double.NaN }
        for (i in period until n) {
            if (i > period) {
                str = str - str / period + tr[i]
                spdm = spdm - spdm / period + pdm[i]
                smdm = smdm - smdm / period + mdm[i]
            }
            val p = if (str > 0) 100.0 * spdm / str else 0.0
            val m = if (str > 0) 100.0 * smdm / str else 0.0
            pdi[i] = p
            mdi[i] = m
            val s = p + m
            dx[i] = if (s > 0) 100.0 * abs(p - m) / s else 0.0
        }
        var s = 0.0
        for (i in period until 2 * period) s += dx[i]
        var prev = s / period
        adx[2 * period - 1] = prev
        for (i in 2 * period until n) {
            prev = (prev * (period - 1) + dx[i]) / period
            adx[i] = prev
        }
        return Adx(adx, pdi, mdi)
    }

    /** Current volume divided by the average of the previous `period` volumes. */
    fun volumeRatio(vol: DoubleArray, period: Int = 20): DoubleArray = DoubleArray(vol.size) { i ->
        if (i < period) Double.NaN else {
            var s = 0.0
            for (j in i - period until i) s += vol[j]
            val avg = s / period
            if (avg > 0) vol[i] / avg else Double.NaN
        }
    }

    fun crossedAbove(a: DoubleArray, b: DoubleArray, i: Int): Boolean =
        i > 0 && valid(a[i], b[i], a[i - 1], b[i - 1]) && a[i - 1] <= b[i - 1] && a[i] > b[i]

    fun crossedBelow(a: DoubleArray, b: DoubleArray, i: Int): Boolean =
        i > 0 && valid(a[i], b[i], a[i - 1], b[i - 1]) && a[i - 1] >= b[i - 1] && a[i] < b[i]

    /** Bars since the most recent cross of a above b (0 = crossed on bar i), or null if none in lookback. */
    fun barsSinceCrossAbove(a: DoubleArray, b: DoubleArray, i: Int, lookback: Int): Int? {
        for (k in 0..lookback) {
            val j = i - k
            if (j <= 0) return null
            if (crossedAbove(a, b, j)) return k
        }
        return null
    }

    fun barsSinceCrossBelow(a: DoubleArray, b: DoubleArray, i: Int, lookback: Int): Int? {
        for (k in 0..lookback) {
            val j = i - k
            if (j <= 0) return null
            if (crossedBelow(a, b, j)) return k
        }
        return null
    }

    fun valid(vararg xs: Double): Boolean = xs.none { it.isNaN() }
}
