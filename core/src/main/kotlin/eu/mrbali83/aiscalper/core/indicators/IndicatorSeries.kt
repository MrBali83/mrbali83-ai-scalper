package eu.mrbali83.aiscalper.core.indicators

import eu.mrbali83.aiscalper.core.model.Candle

/**
 * All indicators for one candle list, computed once (causal) and then read by index.
 * Used by both the live engine (last index) and the backtester (every index).
 */
class IndicatorSeries(val candles: List<Candle>) {
    val size: Int = candles.size
    val open = DoubleArray(size) { candles[it].open }
    val high = DoubleArray(size) { candles[it].high }
    val low = DoubleArray(size) { candles[it].low }
    val close = DoubleArray(size) { candles[it].close }
    val volume = DoubleArray(size) { candles[it].volume }

    val ema9 by lazy { Indicators.ema(close, 9) }
    val ema21 by lazy { Indicators.ema(close, 21) }
    val ema50 by lazy { Indicators.ema(close, 50) }
    val ema200 by lazy { Indicators.ema(close, 200) }
    val rsi by lazy { Indicators.rsi(close, 14) }
    val macd by lazy { Indicators.macd(close) }
    val bands by lazy { Indicators.bollinger(close, 20, 2.0) }
    val atr by lazy { Indicators.atr(high, low, close, 14) }
    val vwap by lazy { Indicators.sessionVwap(candles) }
    val adx by lazy { Indicators.adx(high, low, close, 14) }
    val volumeRatio by lazy { Indicators.volumeRatio(volume, 20) }
    val atrPct by lazy { DoubleArray(size) { if (atr[it].isNaN() || close[it] <= 0) Double.NaN else atr[it] / close[it] * 100.0 } }

    val lastIndex: Int get() = size - 1

    /** Index of the last candle whose close time is <= t (candles are sorted by openTime). */
    fun indexClosedBy(t: Long, tfMillis: Long): Int {
        var lo = 0
        var hi = size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (candles[mid].openTime + tfMillis <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }
}
