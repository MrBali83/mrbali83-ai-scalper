package eu.mrbali83.aiscalper.core.backtest

import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.risk.AccountState
import eu.mrbali83.aiscalper.core.risk.EntryRequest
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.risk.RiskManager
import eu.mrbali83.aiscalper.core.risk.StopManager
import eu.mrbali83.aiscalper.core.strategy.Decision
import eu.mrbali83.aiscalper.core.strategy.SignalEngine
import eu.mrbali83.aiscalper.core.strategy.SignalInput
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import java.util.Locale

data class BacktestConfig(
    val instId: String,
    val strategy: StrategyConfig,
    val risk: RiskConfig,
    val spec: InstrumentSpec,
    /** Assumed bid/ask spread in % (candles are trade prices, so half is paid on each side). */
    val assumedSpreadPct: Double = 0.01,
)

data class BacktestResult(val metrics: Metrics, val trades: List<ClosedTrade>, val equityCurve: List<Pair<Long, Double>>)

/**
 * Bar-by-bar backtester with realistic execution:
 *  - signals use COMPLETED candles only and are filled at the NEXT bar's open (no look-ahead);
 *  - higher timeframes are aligned so only candles closed before the decision time are visible;
 *  - spread, slippage, taker/maker fees are charged on every fill;
 *  - if one bar touches both stop and target, the stop is assumed to fill first;
 *  - daily loss limit and consecutive-loss pause are enforced as in live trading.
 * Spot trading has no funding costs, so none are applied.
 */
object Backtester {

    private class PendingEntry(val qty: Double, val stopDist: Double, val tpDist: Double)

    fun run(
        entry: IndicatorSeries,
        confirm: IndicatorSeries,
        trend: IndicatorSeries?,
        cfg: BacktestConfig,
        from: Int = 0,
        to: Int = entry.size,
        startEquity: Double = cfg.risk.startingCapital,
    ): BacktestResult {
        val s = cfg.strategy
        val r = cfg.risk
        val spec = cfg.spec
        val engine = SignalEngine(s, r)
        val rm = RiskManager(r)
        val half = cfg.assumedSpreadPct / 2.0 / 100.0
        val slip = r.slippagePct / 100.0
        val fee = r.takerFeePct / 100.0
        var cash = startEquity
        var pos: Position? = null
        var pendingEntry: PendingEntry? = null
        var pendingExit: ExitReason? = null
        val trades = ArrayList<ClosedTrade>()
        val curve = ArrayList<Pair<Long, Double>>()
        var day = Long.MIN_VALUE
        var dayStart = startEquity
        var realizedDay = 0.0
        var consec = 0
        var pausedDay = Long.MIN_VALUE
        var seq = 0

        fun closePos(p: Position, px: Double, reason: ExitReason, time: Long) {
            val proceeds = p.qty * px
            val exitFee = proceeds * fee
            cash += proceeds - exitFee
            val gross = (px - p.entryPrice) * p.qty
            val fees = p.entryFeeQuote + exitFee
            val net = gross - fees
            val rm1 = if (p.riskPerUnit > 0) net / (p.riskPerUnit * p.qty) else 0.0
            trades += ClosedTrade(p.id, p.instId, TradingMode.PAPER, p.entryPrice, px, p.qty, p.entryTime, time, gross, fees, net, reason, p.strategy, rm1)
            realizedDay += net
            if (net < 0) {
                consec++
                if (consec >= r.maxConsecutiveLosses) { pausedDay = day; consec = 0 }
            } else consec = 0
        }

        val end = minOf(to, entry.size)
        val start = maxOf(from, StrategyConfig.MIN_ENTRY_BARS)
        for (i in start until end) {
            val c = entry.candles[i]
            val d = Math.floorDiv(c.openTime, 86_400_000L)
            if (d != day) {
                day = d
                dayStart = cash + (pos?.let { it.qty * c.open } ?: 0.0)
                realizedDay = 0.0
            }
            // 1) orders decided at the previous close execute at this bar's open
            val pe = pendingExit
            if (pe != null) {
                pos?.let { closePos(it, c.open * (1 - half - slip), pe, c.openTime) }
                pos = null
                pendingExit = null
            }
            val pn = pendingEntry
            if (pn != null && pos == null) {
                val px = c.open * (1 + half + slip)
                val cost = pn.qty * px
                if (cost <= cash) {
                    cash -= cost
                    val stop = spec.floorPrice(px - pn.stopDist)
                    val tp = spec.ceilPrice(px + pn.tpDist)
                    pos = Position(
                        id = "bt-${++seq}", instId = cfg.instId, mode = TradingMode.PAPER,
                        qty = pn.qty * (1 - fee), entryPrice = px, entryTime = c.openTime,
                        entryFeeQuote = pn.qty * fee * px, initialStop = stop, stop = stop, takeProfit = tp,
                        highestPrice = px, strategy = s.name,
                    )
                }
            }
            pendingEntry = null

            // 2) stop-loss / take-profit inside the bar (stop first when both are touched)
            pos?.let { p ->
                val exitPx: Double
                val reason: ExitReason
                when {
                    c.open <= p.stop -> { exitPx = c.open * (1 - half - slip); reason = StopManager.stopReason(p) }
                    c.open >= p.takeProfit -> { exitPx = c.open * (1 - half - slip); reason = ExitReason.TAKE_PROFIT }
                    c.low <= p.stop -> { exitPx = p.stop * (1 - half - slip); reason = StopManager.stopReason(p) }
                    c.high >= p.takeProfit -> { exitPx = p.takeProfit * (1 - half - slip); reason = ExitReason.TAKE_PROFIT }
                    else -> { exitPx = Double.NaN; reason = ExitReason.MANUAL }
                }
                if (!exitPx.isNaN()) {
                    closePos(p, exitPx, reason, c.openTime + s.entryTf.millis)
                    pos = null
                }
            }

            // 3) after the bar: break-even / trailing updates take effect from the next bar
            pos?.let { p ->
                val u = StopManager.update(p, c.high, entry.atr[i], r, spec.tickSize)
                pos = p.copy(stop = u.stop, highestPrice = u.highest, breakEvenApplied = u.breakEvenApplied, trailingActive = u.trailingActive)
            }

            // 4) evaluate the completed candle
            val closeTime = c.openTime + s.entryTf.millis
            val ci = confirm.indexClosedBy(closeTime, s.confirmTf.millis)
            val ti = trend?.indexClosedBy(closeTime, s.trendTf.millis) ?: -1
            if (ci >= StrategyConfig.MIN_CONFIRM_BARS - 1 && i + 1 < end) {
                val open = pos
                val ev = engine.evaluate(SignalInput(cfg.instId, entry, i, confirm, ci, trend, ti, null, cfg.assumedSpreadPct, open != null))
                if (open != null) {
                    if (ev.decision == Decision.EXIT_LONG) pendingExit = ExitReason.SIGNAL
                    else if (closeTime - open.entryTime > s.maxHoldMinutes * 60_000L) pendingExit = ExitReason.TIME_STOP
                } else if (ev.decision == Decision.ENTER_LONG) {
                    val dailyLossHit = realizedDay <= -r.maxDailyLossPct / 100.0 * dayStart
                    if (!dailyLossHit && pausedDay != day) {
                        val acct = AccountState(cash, cash, 0.0, 0, dayStart, realizedDay, 0.0, 0)
                        val px = c.close * (1 + half + slip)
                        val req = EntryRequest(
                            cfg.instId, px, entry.atr[i], spec, cfg.assumedSpreadPct,
                            s.atrStopMult, s.rewardRisk, s.riskMultiplier, false,
                        )
                        val dec = rm.evaluateEntry(req, acct)
                        if (dec.approved) pendingEntry = PendingEntry(dec.qty, px - dec.stop, dec.takeProfit - px)
                    }
                }
            }
            curve += closeTime to (cash + (pos?.let { it.qty * c.close } ?: 0.0))
        }
        pos?.let { p ->
            val last = entry.candles[end - 1]
            closePos(p, last.close * (1 - half - slip), ExitReason.MANUAL, last.openTime + s.entryTf.millis)
            if (curve.isNotEmpty()) curve[curve.lastIndex] = curve.last().first to cash
        }
        return BacktestResult(MetricsCalculator.compute(startEquity, trades, curve), trades, curve)
    }
}

data class ParamSet(val minScore: Int, val atrStopMult: Double, val rewardRisk: Double) {
    override fun toString(): String = String.format(Locale.US, "score≥%d, stop %.1f×ATR, target %.1fR", minScore, atrStopMult, rewardRisk)
}

data class ModeReport(
    val mode: StrategyMode,
    val entryTf: Timeframe,
    val params: ParamSet?,
    val train: Metrics?,
    val validation: Metrics?,
    val test: Metrics?,
    val approved: Boolean,
    val verdict: String,
)

data class WalkForwardReport(val instId: String, val reports: List<ModeReport>, val recommended: StrategyMode?, val summary: String)

/**
 * Train / validation / out-of-sample test split (60/20/20, chronological). A small parameter grid
 * is fitted on TRAIN only; the chosen parameters are then run once on VALIDATION and TEST.
 * A mode is only "approved" if it stays profitable out of sample with enough trades.
 * Optimisation target is a t-statistic (consistency), not raw historical profit.
 */
object WalkForward {

    fun runMode(
        mode: StrategyMode,
        entry: IndicatorSeries,
        confirm: IndicatorSeries,
        trend: IndicatorSeries?,
        baseRisk: RiskConfig,
        spec: InstrumentSpec,
        spreadPct: Double,
        onProgress: (Double) -> Unit = {},
    ): ModeReport {
        val base = StrategyConfig.preset(mode, baseRisk)
        val n = entry.size
        val start = StrategyConfig.MIN_ENTRY_BARS
        val usable = n - start
        if (usable < 300) {
            return ModeReport(mode, base.entryTf, null, null, null, null, false, "Not enough history (${maxOf(usable, 0)} usable bars, need 300+)")
        }
        val trainEnd = start + (usable * 0.6).toInt()
        val valEnd = start + (usable * 0.8).toInt()
        val scores = listOf(base.minEntryScore - 5, base.minEntryScore, base.minEntryScore + 5).map { it.coerceIn(55, 95) }.distinct()
        val stops = listOf(base.atrStopMult - 0.3, base.atrStopMult, base.atrStopMult + 0.4)
        val rrs = listOf(base.rewardRisk, base.rewardRisk + 0.5)
        val grid = ArrayList<ParamSet>()
        for (sc in scores) for (st in stops) for (rr in rrs) grid += ParamSet(sc, st, rr)

        fun cfgFor(p: ParamSet) = BacktestConfig(
            spec.instId,
            base.copy(minEntryScore = p.minScore, atrStopMult = p.atrStopMult, rewardRisk = p.rewardRisk),
            baseRisk, spec, spreadPct,
        )

        var best: ParamSet? = null
        var bestObj = Double.NEGATIVE_INFINITY
        var bestTrain: Metrics? = null
        for ((k, p) in grid.withIndex()) {
            val m = Backtester.run(entry, confirm, trend, cfgFor(p), start, trainEnd).metrics
            val obj = objective(m)
            if (obj > bestObj) { bestObj = obj; best = p; bestTrain = m }
            onProgress((k + 1).toDouble() / (grid.size + 2))
        }
        val chosen = best ?: return ModeReport(mode, base.entryTf, null, null, null, null, false, "No parameters evaluated")
        val valM = Backtester.run(entry, confirm, trend, cfgFor(chosen), trainEnd, valEnd).metrics
        onProgress((grid.size + 1).toDouble() / (grid.size + 2))
        val testM = Backtester.run(entry, confirm, trend, cfgFor(chosen), valEnd, n).metrics
        onProgress(1.0)

        val fails = ArrayList<String>()
        if (valM.netProfit <= 0) fails += "validation not profitable"
        if (testM.netProfit <= 0) fails += "out-of-sample not profitable"
        if (testM.profitFactor < 1.1) fails += "OOS profit factor ${f2(testM.profitFactor)} < 1.10"
        if (testM.trades < 10 || valM.trades + testM.trades < 30) fails += "too few trades (${valM.trades + testM.trades}) for significance"
        if (testM.maxDrawdownPct > 10.0) fails += "OOS drawdown ${f2(testM.maxDrawdownPct)}% > 10%"
        if (testM.tStat < 1.0) fails += "OOS t-stat ${f2(testM.tStat)} < 1.0"
        val approved = fails.isEmpty()
        val verdict = if (approved) "Passed out-of-sample validation" else "Not approved: " + fails.joinToString(", ")
        return ModeReport(mode, base.entryTf, chosen, bestTrain, valM, testM, approved, verdict)
    }

    fun summarize(instId: String, reports: List<ModeReport>): WalkForwardReport {
        val rec = reports.filter { it.approved }.maxByOrNull { it.test?.tStat ?: Double.NEGATIVE_INFINITY }
        val summary = if (rec != null) "${rec.mode.label} passed out-of-sample validation on $instId (${rec.params})."
        else "No mode passed out-of-sample validation on $instId. Keep using Paper or OKX Demo."
        return WalkForwardReport(instId, reports, rec?.mode, summary)
    }

    fun objective(m: Metrics): Double =
        if (m.trades < 8) -1e9 + m.trades else m.tStat + 0.1 * minOf(m.profitFactor, 3.0) - 0.05 * m.maxDrawdownPct

    private fun f2(x: Double) = String.format(Locale.US, "%.2f", x)
}
