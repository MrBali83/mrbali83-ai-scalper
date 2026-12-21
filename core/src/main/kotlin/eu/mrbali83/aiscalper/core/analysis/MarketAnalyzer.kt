package eu.mrbali83.aiscalper.core.analysis

import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.indicators.SupportResistance
import eu.mrbali83.aiscalper.core.model.MarketRegime
import kotlin.math.abs

data class MarketAnalysis(
    val regime: MarketRegime,
    val trendScore: Double,
    val adx: Double,
    val atrPct: Double,
    val atrPctMedian: Double,
    val volumeRatio: Double,
    val rsi: Double,
    val breakout: Boolean,
    val falseBreakout: Boolean,
    val pullback: Boolean,
    val unusualVolume: Boolean,
    val reversalRisk: Boolean,
    val structure: String,
    val support: Double?,
    val resistance: Double?,
    val htfBullish: Boolean,
    val htfBearish: Boolean,
    val notes: List<String>,
)

/**
 * "AI market analysis" module. Deliberately deterministic and explainable: it classifies the market
 * from measurable features (trend alignment, slope, ADX, volatility, volume, structure). It never
 * places orders; it only feeds the signal engine, and every trade still passes the risk engine.
 */
object MarketAnalyzer {

    const val HIGH_VOL_MULT = 2.2
    const val ANOMALY_RANGE_ATR = 4.0
    const val ANOMALY_BAR_MOVE_PCT = 3.0

    /** ctx = context timeframe (e.g. 15m) at index ci; htf = trend timeframe (1h) at index ti (may be -1). */
    fun analyze(ctx: IndicatorSeries, ci: Int, htf: IndicatorSeries?, ti: Int): MarketAnalysis? {
        if (ci < 60 || ci >= ctx.size) return null
        val close = ctx.close[ci]
        val atr = ctx.atr[ci]
        val adx = ctx.adx.adx[ci]
        if (atr.isNaN() || adx.isNaN()) return null

        val ctxTrend = trendScore(ctx, ci)
        val htfOk = htf != null && ti >= 55 && ti < htf.size
        val htfTrend = if (htfOk) trendScore(htf!!, ti) else Double.NaN
        val trend = if (htfOk && !htfTrend.isNaN()) 0.6 * ctxTrend + 0.4 * htfTrend else ctxTrend

        var htfBull = false
        var htfBear = false
        if (htfOk) {
            val h = htf!!
            val c = h.close[ti]
            val e21 = h.ema21[ti]
            val e50 = h.ema50[ti]
            val e200 = h.ema200[ti]
            if (!e200.isNaN()) {
                htfBull = c > e50 && e50 > e200
                htfBear = c < e50 && e50 < e200
            } else if (!e50.isNaN() && !e21.isNaN()) {
                htfBull = c > e50 && e21 > e50
                htfBear = c < e50 && e21 < e50
            }
        }

        val atrPct = ctx.atrPct[ci]
        val median = medianOf(ctx.atrPct, ci - 99, ci)
        val rangeAtr = (ctx.high[ci] - ctx.low[ci]) / atr
        val barMove = if (ctx.close[ci - 1] > 0) abs(close - ctx.close[ci - 1]) / ctx.close[ci - 1] * 100.0 else 0.0
        val highVol = (!median.isNaN() && atrPct > HIGH_VOL_MULT * median) || rangeAtr > ANOMALY_RANGE_ATR || barMove > ANOMALY_BAR_MOVE_PCT

        val vr = ctx.volumeRatio[ci].let { if (it.isNaN()) 1.0 else it }
        val prior20High = rangeMax(ctx.high, ci - 20, ci - 1)
        val breakout = close > prior20High && vr >= 1.5
        var falseBreakout = false
        for (j in ci - 5 until ci) {
            if (j < 21) continue
            val lvl = rangeMax(ctx.high, j - 20, j - 1)
            // breakout bar CLOSED above the prior range high, and price is now back below it
            if (ctx.close[j] > lvl && close < lvl && close < e21Of(ctx, ci)) { falseBreakout = true; break }
        }
        val e21 = ctx.ema21[ci]
        val e50 = ctx.ema50[ci]
        val pullback = trend > 20 && ctx.low[ci] <= e21 * 1.001 && close > e50
        val unusualVolume = vr >= 3.0
        val hist = ctx.macd.hist
        val histFalling = !hist[ci].isNaN() && !hist[ci - 2].isNaN() && hist[ci] < hist[ci - 1] && hist[ci - 1] < hist[ci - 2]
        val histRising = !hist[ci].isNaN() && !hist[ci - 2].isNaN() && hist[ci] > hist[ci - 1] && hist[ci - 1] > hist[ci - 2]
        val reversalRisk = (trend > 0 && hist[ci] < 0 && histFalling && close < e21) ||
            (trend < 0 && hist[ci] > 0 && histRising && close > e21)

        val highs = SupportResistance.pivotHighs(ctx.high, ci, 3, 150)
        val lows = SupportResistance.pivotLows(ctx.low, ci, 3, 150)
        val structure = if (highs.size >= 2 && lows.size >= 2) {
            val h1 = highs[highs.size - 2].second
            val h2 = highs.last().second
            val l1 = lows[lows.size - 2].second
            val l2 = lows.last().second
            when {
                h2 > h1 && l2 > l1 -> "Higher highs / higher lows"
                h2 < h1 && l2 < l1 -> "Lower highs / lower lows"
                else -> "Mixed / range"
            }
        } else "Not enough pivots"
        val levels = SupportResistance.levels(ctx.high, ctx.low, ci, 3, 0.15, 300)
        val (support, resistance) = SupportResistance.nearest(levels, close)

        val regime = when {
            highVol -> MarketRegime.HIGH_VOLATILITY
            trend >= 55 && adx >= 25 -> MarketRegime.STRONG_BULL
            trend >= 20 -> MarketRegime.WEAK_BULL
            trend <= -55 && adx >= 25 -> MarketRegime.STRONG_BEAR
            trend <= -20 -> MarketRegime.WEAK_BEAR
            else -> MarketRegime.SIDEWAYS
        }
        val rsi = ctx.rsi[ci]

        val notes = ArrayList<String>()
        notes += "Trend score ${trend.toInt()} (${if (trend >= 0) "bullish" else "bearish"} bias)"
        notes += "ADX ${adx.toInt()}: " + when {
            adx >= 25 -> "trending"
            adx >= 18 -> "developing trend"
            else -> "weak / ranging"
        }
        if (htfOk) notes += "1h trend: " + when {
            htfBull -> "bullish"
            htfBear -> "bearish"
            else -> "neutral"
        }
        notes += "Volatility ATR ${fmt(atrPct)}% (median ${fmt(median)}%)"
        if (highVol) notes += "Dangerous volatility / anomaly detected"
        if (breakout) notes += "Breakout above 20-bar high on volume"
        if (falseBreakout) notes += "False breakout: price fell back below broken level"
        if (pullback) notes += "Pullback to EMA21 inside uptrend"
        if (unusualVolume) notes += "Unusual volume ${fmt(vr)}x average"
        if (reversalRisk) notes += "Momentum fading: possible trend reversal"
        notes += "Structure: $structure"

        return MarketAnalysis(
            regime = regime,
            trendScore = trend,
            adx = adx,
            atrPct = atrPct,
            atrPctMedian = median,
            volumeRatio = vr,
            rsi = rsi,
            breakout = breakout,
            falseBreakout = falseBreakout,
            pullback = pullback,
            unusualVolume = unusualVolume,
            reversalRisk = reversalRisk,
            structure = structure,
            support = support,
            resistance = resistance,
            htfBullish = htfBull,
            htfBearish = htfBear,
            notes = notes,
        )
    }

    /** -100 (strong bear) .. +100 (strong bull). */
    fun trendScore(s: IndicatorSeries, i: Int): Double {
        val c = s.close[i]
        val e9 = s.ema9[i]
        val e21 = s.ema21[i]
        val e50 = s.ema50[i]
        val e200 = s.ema200[i]
        var sum = 0.0
        var cnt = 0
        fun vote(a: Double, b: Double) {
            if (a.isNaN() || b.isNaN()) return
            sum += if (a > b) 1.0 else -1.0
            cnt++
        }
        vote(e9, e21)
        vote(e21, e50)
        vote(e50, e200)
        if (!e200.isNaN()) vote(c, e200) else vote(c, e50)
        val align = if (cnt > 0) sum / cnt * 100.0 else 0.0

        var slopeScore = 0.0
        if (i >= 10 && !e50.isNaN() && !s.ema50[i - 10].isNaN()) {
            val slopePct = (e50 - s.ema50[i - 10]) / s.ema50[i - 10] * 100.0
            val atrPct = s.atrPct[i]
            if (!atrPct.isNaN() && atrPct > 0) slopeScore = clamp(slopePct / atrPct / 2.0 * 100.0)
        }
        val p = s.adx.plusDi[i]
        val m = s.adx.minusDi[i]
        val diScore = if (!p.isNaN() && !m.isNaN() && p + m > 0) (p - m) / (p + m) * 100.0 else 0.0
        return clamp(0.55 * align + 0.30 * slopeScore + 0.15 * diScore)
    }

    private fun clamp(x: Double): Double = x.coerceIn(-100.0, 100.0)

    private fun e21Of(s: IndicatorSeries, i: Int): Double = s.ema21[i].let { if (it.isNaN()) Double.MAX_VALUE else it }

    private fun rangeMax(a: DoubleArray, from: Int, to: Int): Double {
        var m = Double.NEGATIVE_INFINITY
        for (k in maxOf(0, from)..to) if (k < a.size && a[k] > m) m = a[k]
        return m
    }

    private fun medianOf(a: DoubleArray, from: Int, to: Int): Double {
        val vals = ArrayList<Double>()
        for (k in maxOf(0, from)..to) if (k < a.size && !a[k].isNaN()) vals.add(a[k])
        if (vals.isEmpty()) return Double.NaN
        vals.sort()
        val n = vals.size
        return if (n % 2 == 1) vals[n / 2] else (vals[n / 2 - 1] + vals[n / 2]) / 2.0
    }

    private fun fmt(x: Double): String = if (x.isNaN()) "n/a" else String.format(java.util.Locale.US, "%.2f", x)
}
