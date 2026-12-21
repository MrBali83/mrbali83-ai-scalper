package eu.mrbali83.aiscalper.core.strategy

import eu.mrbali83.aiscalper.core.analysis.MarketAnalysis
import eu.mrbali83.aiscalper.core.analysis.MarketAnalyzer
import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.indicators.Indicators
import eu.mrbali83.aiscalper.core.model.MarketRegime
import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import java.util.Locale
import kotlin.math.abs

data class ScoreComponent(val name: String, val points: Int, val max: Int, val passed: Boolean, val detail: String)

data class SignalScore(val total: Int, val conditionsMet: Int, val components: List<ScoreComponent>) {
    companion object {
        val EMPTY = SignalScore(0, 0, emptyList())
    }
}

enum class Decision { ENTER_LONG, EXIT_LONG, HOLD, BLOCKED, NO_DATA }

data class IndicatorSnapshot(
    val price: Double,
    val ema9: Double,
    val ema21: Double,
    val ema50: Double,
    val ema200: Double,
    val rsi: Double,
    val macd: Double,
    val macdSignal: Double,
    val macdHist: Double,
    val bbUpper: Double,
    val bbMiddle: Double,
    val bbLower: Double,
    val atr: Double,
    val atrPct: Double,
    val vwap: Double,
    val adx: Double,
    val plusDi: Double,
    val minusDi: Double,
    val volumeRatio: Double,
    val lastBarMovePct: Double,
)

data class Evaluation(
    val instId: String,
    /** Close time of the evaluated (completed) entry candle. */
    val time: Long,
    val price: Double,
    val decision: Decision,
    val reasons: List<String>,
    val buy: SignalScore,
    val sell: SignalScore,
    val analysis: MarketAnalysis?,
    val indicators: IndicatorSnapshot?,
)

/**
 * Inputs for one evaluation. Every series must contain completed candles only, so indicators
 * never repaint. Indices point at the last completed candle known at decision time.
 */
data class SignalInput(
    val instId: String,
    val entry: IndicatorSeries,
    val ei: Int,
    val confirm: IndicatorSeries,
    val ci: Int,
    val trend: IndicatorSeries?,
    val ti: Int,
    /** Live order book; null in backtests, where assumedSpreadPct is used instead. */
    val book: OrderBookTop?,
    val assumedSpreadPct: Double = 0.01,
    val hasOpenPosition: Boolean,
)

/** Multi-indicator, multi-timeframe trend-scalping signal with configurable 0-100 scoring. */
class SignalEngine(val cfg: StrategyConfig, val risk: RiskConfig) {

    // Market analysis depends only on the context/trend candles, so cache it while they are unchanged
    // (big speed-up for backtests on 1m/3m data where the 15m context changes every few bars).
    private var cacheConfirm: IndicatorSeries? = null
    private var cacheTrend: IndicatorSeries? = null
    private var cacheCi = -1
    private var cacheTi = -1
    private var cacheAnalysis: MarketAnalysis? = null

    private fun analysisFor(inp: SignalInput): MarketAnalysis? {
        if (cacheConfirm === inp.confirm && cacheTrend === inp.trend && cacheCi == inp.ci && cacheTi == inp.ti) return cacheAnalysis
        val a = MarketAnalyzer.analyze(inp.confirm, inp.ci, inp.trend, inp.ti)
        cacheConfirm = inp.confirm
        cacheTrend = inp.trend
        cacheCi = inp.ci
        cacheTi = inp.ti
        cacheAnalysis = a
        return a
    }

    fun evaluate(inp: SignalInput): Evaluation {
        val e = inp.entry
        val i = inp.ei
        val time = if (i in 0 until e.size) e.candles[i].openTime + cfg.entryTf.millis else 0L
        if (i >= e.size || i < StrategyConfig.MIN_ENTRY_BARS - 1 || inp.ci < StrategyConfig.MIN_CONFIRM_BARS - 1) {
            return noData(inp, time, "Warming up: need ${StrategyConfig.MIN_ENTRY_BARS} × ${cfg.entryTf.label} and ${StrategyConfig.MIN_CONFIRM_BARS} × ${cfg.confirmTf.label} closed candles")
        }
        val snap = snapshot(e, i)
        if (!Indicators.valid(snap.ema200, snap.rsi, snap.macdSignal, snap.adx, snap.atr, snap.vwap)) {
            return noData(inp, time, "Indicators still warming up")
        }
        val analysis = analysisFor(inp)
        val book = inp.book
        val spreadPct = book?.spreadPct ?: inp.assumedSpreadPct
        val liquidityOk = book == null ||
            (book.spreadPct <= risk.maxSpreadPct && minOf(book.bidDepthQuote, book.askDepthQuote) >= risk.minDepthQuote)

        val buy = buyScore(e, i, inp, analysis, liquidityOk, spreadPct)
        val sell = sellScore(e, i, inp, analysis)
        val reasons = ArrayList<String>()

        val decision: Decision
        if (inp.hasOpenPosition) {
            if (sell.total >= cfg.exitScore && sell.conditionsMet >= 4) {
                decision = Decision.EXIT_LONG
                reasons += "Bearish score ${sell.total} ≥ exit threshold ${cfg.exitScore}"
            } else {
                decision = Decision.HOLD
                reasons += "Holding position (bearish score ${sell.total}/${cfg.exitScore})"
            }
        } else {
            val crossOk = buy.components.firstOrNull()?.passed == true
            val vetoes = ArrayList<String>()
            if (analysis == null) {
                vetoes += "Market analysis unavailable"
            } else {
                if (analysis.regime == MarketRegime.HIGH_VOLATILITY) vetoes += "Dangerous volatility – standing aside"
                else if (analysis.regime !in cfg.allowedRegimes) vetoes += "Regime '${analysis.regime.label}' not suitable for ${cfg.mode.label}"
            }
            if (!liquidityOk) vetoes += "Spread ${f2(spreadPct)}% / depth below minimum"
            if (snap.rsi >= cfg.rsiOverbought) vetoes += "RSI ${f1(snap.rsi)} overbought"
            if (snap.atrPct > risk.maxEntryAtrPct) vetoes += "Volatility ${f2(snap.atrPct)}% above ${f2(risk.maxEntryAtrPct)}% limit"
            if (snap.lastBarMovePct > risk.anomalyMovePct) vetoes += "Market anomaly: last bar moved ${f2(snap.lastBarMovePct)}%"
            if (sell.total >= cfg.minEntryScore) vetoes += "Bearish pressure (sell score ${sell.total})"

            decision = when {
                vetoes.isNotEmpty() -> { reasons += vetoes; Decision.BLOCKED }
                buy.total >= cfg.minEntryScore && buy.conditionsMet >= cfg.minConditions && crossOk -> {
                    reasons += "Buy score ${buy.total} ≥ ${cfg.minEntryScore} with ${buy.conditionsMet}/8 conditions"
                    Decision.ENTER_LONG
                }
                else -> {
                    if (!crossOk) reasons += "Waiting for fresh EMA9 × EMA21 bullish cross"
                    if (buy.total < cfg.minEntryScore) reasons += "Buy score ${buy.total} < ${cfg.minEntryScore}"
                    if (buy.conditionsMet < cfg.minConditions) reasons += "${buy.conditionsMet}/8 conditions (need ${cfg.minConditions})"
                    Decision.HOLD
                }
            }
        }
        return Evaluation(inp.instId, time, snap.price, decision, reasons, buy, sell, analysis, snap)
    }

    private fun noData(inp: SignalInput, time: Long, msg: String): Evaluation {
        val price = if (inp.ei in 0 until inp.entry.size) inp.entry.close[inp.ei] else 0.0
        return Evaluation(inp.instId, time, price, Decision.NO_DATA, listOf(msg), SignalScore.EMPTY, SignalScore.EMPTY, null, null)
    }

    fun snapshot(e: IndicatorSeries, i: Int): IndicatorSnapshot {
        val prev = if (i > 0) e.close[i - 1] else e.close[i]
        return IndicatorSnapshot(
            price = e.close[i], ema9 = e.ema9[i], ema21 = e.ema21[i], ema50 = e.ema50[i], ema200 = e.ema200[i],
            rsi = e.rsi[i], macd = e.macd.macd[i], macdSignal = e.macd.signal[i], macdHist = e.macd.hist[i],
            bbUpper = e.bands.upper[i], bbMiddle = e.bands.middle[i], bbLower = e.bands.lower[i],
            atr = e.atr[i], atrPct = e.atrPct[i], vwap = e.vwap[i],
            adx = e.adx.adx[i], plusDi = e.adx.plusDi[i], minusDi = e.adx.minusDi[i],
            volumeRatio = e.volumeRatio[i],
            lastBarMovePct = if (prev > 0) abs(e.close[i] - prev) / prev * 100.0 else 0.0,
        )
    }

    private fun buyScore(e: IndicatorSeries, i: Int, inp: SignalInput, a: MarketAnalysis?, liquidityOk: Boolean, spreadPct: Double): SignalScore {
        val comps = ArrayList<ScoreComponent>(9)
        val c = e.close[i]

        val since = Indicators.barsSinceCrossAbove(e.ema9, e.ema21, i, cfg.crossLookback)
        val above = e.ema9[i] > e.ema21[i]
        comps += when {
            since != null && above -> ScoreComponent("EMA9 × EMA21", 15, 15, true, "Bullish cross $since bar(s) ago")
            above -> ScoreComponent("EMA9 × EMA21", 6, 15, false, "EMA9 above EMA21, no fresh cross")
            else -> ScoreComponent("EMA9 × EMA21", 0, 15, false, "EMA9 below EMA21")
        }

        val vw = e.vwap[i]
        comps += if (c > vw) ScoreComponent("Price > VWAP", 10, 10, true, "Price above VWAP ${f2(vw)}")
        else ScoreComponent("Price > VWAP", 0, 10, false, "Price below VWAP ${f2(vw)}")

        val r = e.rsi[i]
        val rp = e.rsi[i - 1]
        comps += when {
            r >= cfg.rsiMin && r <= cfg.rsiMax -> ScoreComponent("RSI momentum", 12, 12, true, "RSI ${f1(r)} in ${cfg.rsiMin.toInt()}–${cfg.rsiMax.toInt()}")
            r >= cfg.rsiMin - 5 && r < cfg.rsiMin && r > rp -> ScoreComponent("RSI momentum", 6, 12, false, "RSI ${f1(r)} rising")
            r > cfg.rsiMax -> ScoreComponent("RSI momentum", 0, 12, false, "RSI ${f1(r)} too hot")
            else -> ScoreComponent("RSI momentum", 0, 12, false, "RSI ${f1(r)} weak")
        }

        val m = e.macd.macd[i]
        val s = e.macd.signal[i]
        val h = e.macd.hist[i]
        val hp = e.macd.hist[i - 1]
        comps += when {
            m > s && h > hp -> ScoreComponent("MACD bullish", 12, 12, true, "MACD above signal, histogram rising")
            m > s -> ScoreComponent("MACD bullish", 7, 12, true, "MACD above signal")
            else -> ScoreComponent("MACD bullish", 0, 12, false, "MACD below signal")
        }

        val adx = e.adx.adx[i]
        val pdi = e.adx.plusDi[i]
        val mdi = e.adx.minusDi[i]
        comps += when {
            adx >= cfg.adxMin && pdi > mdi -> ScoreComponent("ADX trend strength", 12, 12, true, "ADX ${f1(adx)}, +DI > −DI")
            adx >= cfg.adxMin - 5 && pdi > mdi -> ScoreComponent("ADX trend strength", 6, 12, false, "ADX ${f1(adx)} building")
            else -> ScoreComponent("ADX trend strength", 0, 12, false, "ADX ${f1(adx)} weak or bearish DI")
        }

        val vr = e.volumeRatio[i]
        val green = e.close[i] > e.open[i]
        comps += when {
            vr >= cfg.volumeRatioMin && green -> ScoreComponent("Volume support", 10, 10, true, "Volume ${f2(vr)}× avg on green bar")
            vr >= 0.8 * cfg.volumeRatioMin -> ScoreComponent("Volume support", 5, 10, false, "Volume ${f2(vr)}× avg")
            else -> ScoreComponent("Volume support", 0, 10, false, "Volume ${f2(vr)}× avg (thin)")
        }

        val cf = inp.confirm
        val ci = inp.ci
        val confBull = cf.ema21[ci] > cf.ema50[ci] && cf.close[ci] > cf.ema50[ci]
        val htfBull = a?.htfBullish == true
        var pts = 0
        if (htfBull) pts += 9
        if (confBull) pts += 6
        comps += ScoreComponent(
            "Higher timeframe trend", pts, 15, htfBull || (inp.trend == null && confBull),
            "1h ${if (htfBull) "bullish" else "not bullish"}, ${cfg.confirmTf.label} ${if (confBull) "bullish" else "not bullish"}",
        )

        comps += if (liquidityOk) ScoreComponent("Spread & liquidity", 7, 7, true, "Spread ${f3(spreadPct)}%")
        else ScoreComponent("Spread & liquidity", 0, 7, false, "Spread ${f3(spreadPct)}% / depth too low")

        val regPts = when (a?.regime) {
            MarketRegime.STRONG_BULL -> 7
            MarketRegime.WEAK_BULL -> 4
            MarketRegime.SIDEWAYS -> 1
            else -> 0
        }
        comps += ScoreComponent("Market regime", regPts, 7, regPts >= 4, a?.regime?.label ?: "unknown")
        if (a?.falseBreakout == true) comps += ScoreComponent("False-breakout penalty", -10, 0, false, "Price fell back below a broken level")
        if (a?.reversalRisk == true) comps += ScoreComponent("Reversal-risk penalty", -5, 0, false, "Momentum fading")

        val total = comps.sumOf { it.points }.coerceIn(0, 100)
        val met = comps.take(8).count { it.passed }
        return SignalScore(total, met, comps)
    }

    private fun sellScore(e: IndicatorSeries, i: Int, inp: SignalInput, a: MarketAnalysis?): SignalScore {
        val comps = ArrayList<ScoreComponent>(9)
        val c = e.close[i]

        val since = Indicators.barsSinceCrossBelow(e.ema9, e.ema21, i, cfg.crossLookback)
        val below = e.ema9[i] < e.ema21[i]
        comps += when {
            since != null && below -> ScoreComponent("EMA9 × EMA21", 15, 15, true, "Bearish cross $since bar(s) ago")
            below -> ScoreComponent("EMA9 × EMA21", 6, 15, false, "EMA9 below EMA21")
            else -> ScoreComponent("EMA9 × EMA21", 0, 15, false, "EMA9 above EMA21")
        }

        val vw = e.vwap[i]
        comps += if (c < vw) ScoreComponent("Price < VWAP", 10, 10, true, "Price below VWAP")
        else ScoreComponent("Price < VWAP", 0, 10, false, "Price above VWAP")

        val r = e.rsi[i]
        val rp = e.rsi[i - 1]
        comps += when {
            r < 50 && r < rp -> ScoreComponent("RSI weakening", 12, 12, true, "RSI ${f1(r)} falling")
            r < 50 -> ScoreComponent("RSI weakening", 6, 12, true, "RSI ${f1(r)} below 50")
            else -> ScoreComponent("RSI weakening", 0, 12, false, "RSI ${f1(r)}")
        }

        val m = e.macd.macd[i]
        val s = e.macd.signal[i]
        val h = e.macd.hist[i]
        val hp = e.macd.hist[i - 1]
        comps += when {
            m < s && h < hp -> ScoreComponent("MACD bearish", 12, 12, true, "MACD below signal, histogram falling")
            m < s -> ScoreComponent("MACD bearish", 7, 12, true, "MACD below signal")
            else -> ScoreComponent("MACD bearish", 0, 12, false, "MACD above signal")
        }

        val vr = e.volumeRatio[i]
        val red = e.close[i] < e.open[i]
        comps += when {
            vr >= cfg.volumeRatioMin && red -> ScoreComponent("Selling volume", 10, 10, true, "Volume ${f2(vr)}× avg on red bar")
            vr >= 0.8 * cfg.volumeRatioMin && red -> ScoreComponent("Selling volume", 5, 10, false, "Volume ${f2(vr)}× avg")
            else -> ScoreComponent("Selling volume", 0, 10, false, "No selling pressure")
        }

        val cf = inp.confirm
        val ci = inp.ci
        val confBear = cf.ema21[ci] < cf.ema50[ci] && cf.close[ci] < cf.ema50[ci]
        val htfBear = a?.htfBearish == true
        var pts = 0
        if (htfBear) pts += 9
        if (confBear) pts += 6
        comps += ScoreComponent("Higher timeframe trend", pts, 15, htfBear || (inp.trend == null && confBear), "1h ${if (htfBear) "bearish" else "not bearish"}")

        val adx = e.adx.adx[i]
        val pdi = e.adx.plusDi[i]
        val mdi = e.adx.minusDi[i]
        comps += when {
            adx >= cfg.adxMin && mdi > pdi -> ScoreComponent("ADX trend strength", 12, 12, true, "ADX ${f1(adx)}, −DI > +DI")
            adx >= cfg.adxMin - 5 && mdi > pdi -> ScoreComponent("ADX trend strength", 6, 12, false, "ADX ${f1(adx)} building")
            else -> ScoreComponent("ADX trend strength", 0, 12, false, "No bearish trend strength")
        }

        val mid = e.bands.middle[i]
        comps += if (c < mid) ScoreComponent("Below Bollinger mid", 7, 7, true, "Close below 20-SMA")
        else ScoreComponent("Below Bollinger mid", 0, 7, false, "Close above 20-SMA")

        val regPts = when (a?.regime) {
            MarketRegime.STRONG_BEAR -> 7
            MarketRegime.WEAK_BEAR -> 4
            MarketRegime.HIGH_VOLATILITY -> 3
            else -> 0
        }
        comps += ScoreComponent("Market regime", regPts, 7, regPts >= 4, a?.regime?.label ?: "unknown")

        val total = comps.sumOf { it.points }.coerceIn(0, 100)
        val met = comps.take(8).count { it.passed }
        return SignalScore(total, met, comps)
    }

    private fun f1(x: Double) = if (x.isNaN()) "n/a" else String.format(Locale.US, "%.1f", x)
    private fun f2(x: Double) = if (x.isNaN()) "n/a" else String.format(Locale.US, "%.2f", x)
    private fun f3(x: Double) = if (x.isNaN()) "n/a" else String.format(Locale.US, "%.3f", x)
}
