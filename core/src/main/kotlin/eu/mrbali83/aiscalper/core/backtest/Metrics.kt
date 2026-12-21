package eu.mrbali83.aiscalper.core.backtest

import eu.mrbali83.aiscalper.core.model.ClosedTrade
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.sqrt

data class Metrics(
    val startEquity: Double,
    val endEquity: Double,
    val totalReturnPct: Double,
    val netProfit: Double,
    val trades: Int,
    val wins: Int,
    val losses: Int,
    val winRate: Double,
    /** Gross profit / gross loss (net of fees). Capped at 99 when there are no losses. */
    val profitFactor: Double,
    val avgWin: Double,
    val avgLoss: Double,
    val expectancy: Double,
    val maxDrawdownPct: Double,
    /** Annualised Sharpe from daily returns; NaN with fewer than 3 days of data. */
    val sharpe: Double,
    val avgDurationMin: Double,
    val longestLosingStreak: Int,
    val totalFees: Double,
    /** t-statistic of the mean trade P&L (rough significance check). */
    val tStat: Double,
)

object MetricsCalculator {

    /**
     * @param equityCurve optional mark-to-market curve (time, equity). If empty, the curve is
     * rebuilt from closed trades.
     */
    fun compute(startEquity: Double, trades: List<ClosedTrade>, equityCurve: List<Pair<Long, Double>> = emptyList(), zone: ZoneId = ZoneOffset.UTC): Metrics {
        val sorted = trades.sortedBy { it.exitTime }
        val pnl = sorted.map { it.netPnl }
        val net = pnl.sum()
        val winsList = pnl.filter { it > 0 }
        val lossList = pnl.filter { it < 0 }
        val grossWin = winsList.sum()
        val grossLoss = abs(lossList.sum())
        val pf = when {
            grossLoss > 0 -> grossWin / grossLoss
            grossWin > 0 -> 99.0
            else -> 0.0
        }
        var streak = 0
        var longest = 0
        for (p in pnl) {
            if (p < 0) { streak++; if (streak > longest) longest = streak } else streak = 0
        }
        val curve = if (equityCurve.isNotEmpty()) equityCurve else {
            var eq = startEquity
            val pts = ArrayList<Pair<Long, Double>>()
            if (sorted.isNotEmpty()) pts += sorted.first().entryTime to startEquity
            for (t in sorted) { eq += t.netPnl; pts += t.exitTime to eq }
            pts
        }
        var peak = startEquity
        var maxDd = 0.0
        for ((_, eq) in curve) {
            if (eq > peak) peak = eq
            if (peak > 0) {
                val dd = (peak - eq) / peak * 100.0
                if (dd > maxDd) maxDd = dd
            }
        }
        val endEquity = if (equityCurve.isNotEmpty()) equityCurve.last().second else startEquity + net
        val mean = if (pnl.isNotEmpty()) net / pnl.size else 0.0
        val sd = if (pnl.size >= 2) sqrt(pnl.sumOf { (it - mean) * (it - mean) } / (pnl.size - 1)) else 0.0
        val tStat = if (sd > 0) mean / (sd / sqrt(pnl.size.toDouble())) else 0.0
        return Metrics(
            startEquity = startEquity,
            endEquity = endEquity,
            totalReturnPct = if (startEquity > 0) (endEquity - startEquity) / startEquity * 100.0 else 0.0,
            netProfit = net,
            trades = pnl.size,
            wins = winsList.size,
            losses = lossList.size,
            winRate = if (pnl.isNotEmpty()) winsList.size * 100.0 / pnl.size else 0.0,
            profitFactor = pf,
            avgWin = if (winsList.isNotEmpty()) grossWin / winsList.size else 0.0,
            avgLoss = if (lossList.isNotEmpty()) -grossLoss / lossList.size else 0.0,
            expectancy = mean,
            maxDrawdownPct = maxDd,
            sharpe = dailySharpe(curve, startEquity, zone),
            avgDurationMin = if (sorted.isNotEmpty()) sorted.map { (it.exitTime - it.entryTime) / 60_000.0 }.average() else 0.0,
            longestLosingStreak = longest,
            totalFees = sorted.sumOf { it.fees },
            tStat = tStat,
        )
    }

    fun dailySharpe(curve: List<Pair<Long, Double>>, startEquity: Double, zone: ZoneId = ZoneOffset.UTC): Double {
        if (curve.isEmpty()) return Double.NaN
        val lastByDay = java.util.TreeMap<Long, Double>()
        for ((t, eq) in curve) lastByDay[Instant.ofEpochMilli(t).atZone(zone).toLocalDate().toEpochDay()] = eq
        if (lastByDay.size < 3) return Double.NaN
        val rets = ArrayList<Double>()
        var prev = startEquity
        for (eq in lastByDay.values) {
            if (prev > 0) rets += (eq - prev) / prev
            prev = eq
        }
        val m = rets.average()
        val sd = sqrt(rets.sumOf { (it - m) * (it - m) } / (rets.size - 1).coerceAtLeast(1))
        return if (sd > 0) m / sd * sqrt(365.0) else Double.NaN
    }
}

data class PeriodPnl(val today: Double, val last7d: Double, val last30d: Double)

object Performance {
    fun periods(trades: List<ClosedTrade>, now: Long, zone: ZoneId): PeriodPnl {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        var d = 0.0
        var w = 0.0
        var m = 0.0
        for (t in trades) {
            val day = Instant.ofEpochMilli(t.exitTime).atZone(zone).toLocalDate()
            val age = today.toEpochDay() - day.toEpochDay()
            if (age == 0L) d += t.netPnl
            if (age in 0..6) w += t.netPnl
            if (age in 0..29) m += t.netPnl
        }
        return PeriodPnl(d, w, m)
    }
}
