package eu.mrbali83.aiscalper.core.risk

import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.Precision
import java.util.Locale

data class AccountState(
    val equity: Double,
    val availableQuote: Double,
    val exposureQuote: Double,
    val openPositions: Int,
    val dayStartEquity: Double,
    val realizedPnlToday: Double,
    val unrealizedPnl: Double,
    val consecutiveLosses: Int,
)

data class EntryRequest(
    val instId: String,
    /** Expected entry price (best ask live, next open in backtests). */
    val price: Double,
    /** ATR of the entry timeframe. */
    val atr: Double,
    val spec: InstrumentSpec,
    val spreadPct: Double,
    val atrStopMult: Double,
    val rewardRisk: Double,
    val riskMultiplier: Double,
    val hasPositionForInst: Boolean,
    val dataAgeMs: Long = 0,
    val connected: Boolean = true,
    val makerEntry: Boolean = false,
)

data class RiskDecision(
    val approved: Boolean,
    val qty: Double = 0.0,
    val stop: Double = 0.0,
    val takeProfit: Double = 0.0,
    val notional: Double = 0.0,
    val riskAmount: Double = 0.0,
    val reasons: List<String> = emptyList(),
)

/**
 * Deterministic risk engine. Every order must pass here; nothing (including the analysis module)
 * can bypass it. Position size depends only on current equity and risk %, never on past losses
 * (no martingale, no averaging down, no "revenge" sizing).
 */
class RiskManager(cfg: RiskConfig) {
    @Volatile
    var cfg: RiskConfig = cfg.sanitized()
        set(value) { field = value.sanitized() }

    fun dailyLossBreached(a: AccountState): Boolean =
        a.dayStartEquity > 0 && (a.realizedPnlToday + a.unrealizedPnl) <= -cfg.maxDailyLossPct / 100.0 * a.dayStartEquity

    fun dailyTargetReached(a: AccountState): Boolean =
        a.dayStartEquity > 0 && a.realizedPnlToday >= cfg.dailyProfitTargetPct / 100.0 * a.dayStartEquity

    fun consecutiveLossesBreached(a: AccountState): Boolean = a.consecutiveLosses >= cfg.maxConsecutiveLosses

    fun evaluateEntry(req: EntryRequest, a: AccountState): RiskDecision {
        val c = cfg
        val reasons = ArrayList<String>()
        if (!req.connected) reasons += "Exchange connection not verified"
        if (req.dataAgeMs > c.staleDataMs) reasons += "Market data stale (${req.dataAgeMs / 1000}s old)"
        if (req.hasPositionForInst) reasons += "Position already open on ${req.instId}"
        if (a.openPositions >= c.maxOpenPositions) reasons += "Max open positions (${c.maxOpenPositions}) reached"
        if (dailyLossBreached(a)) reasons += "Daily loss limit (${f2(c.maxDailyLossPct)}%) reached"
        if (consecutiveLossesBreached(a)) reasons += "${a.consecutiveLosses} consecutive losses – review required"
        if (req.spreadPct > c.maxSpreadPct) reasons += "Spread ${f3(req.spreadPct)}% > max ${f3(c.maxSpreadPct)}%"
        if (req.price <= 0.0 || req.atr.isNaN() || req.atr <= 0.0) reasons += "Invalid price or ATR"
        if (a.equity <= 0.0) reasons += "No equity available"
        if (reasons.isNotEmpty()) return RiskDecision(false, reasons = reasons)

        val riskPct = c.riskPerTradePct * req.riskMultiplier.coerceIn(0.0, 1.0)
        val riskAmount = a.equity * riskPct / 100.0
        val stopDist = minOf(req.atr * req.atrStopMult, req.price * c.maxStopLossPct / 100.0)
        val costPerUnit = req.price * c.roundTripCostPct(req.spreadPct, req.makerEntry) / 100.0
        val tpDist = stopDist * req.rewardRisk
        if (tpDist < c.minRewardToCostRatio * costPerUnit) {
            return reject("Target ${f3(tpDist / req.price * 100)}% too small vs ${f3(costPerUnit / req.price * 100)}% round-trip costs (fee filter)")
        }
        val perUnitRisk = stopDist + costPerUnit
        var qty = riskAmount / perUnitRisk
        val exposureRoom = a.equity * c.maxTotalExposurePct / 100.0 - a.exposureQuote
        val maxNotional = minOf(
            c.maxOrderSizeQuote,
            a.equity * c.maxPositionExposurePct / 100.0,
            exposureRoom,
            a.availableQuote * 0.98,
        )
        if (maxNotional <= 0.0) return reject("No exposure budget left (max ${f2(c.maxTotalExposurePct)}% of equity)")
        if (qty * req.price > maxNotional) qty = maxNotional / req.price
        qty = req.spec.floorQty(qty)
        val notional = qty * req.price
        if (qty < req.spec.minSize) return reject("Size ${Precision.plain(qty)} below exchange minimum ${Precision.plain(req.spec.minSize)}")
        if (notional < c.minNotionalQuote) return reject("Order value ${f2(notional)} below minimum ${f2(c.minNotionalQuote)}")
        val stop = req.spec.floorPrice(req.price - stopDist)
        val tp = req.spec.ceilPrice(req.price + tpDist)
        if (stop <= 0.0 || stop >= req.price || tp <= req.price) return reject("Invalid stop/target levels")
        val actualRisk = qty * (req.price - stop + costPerUnit)
        return RiskDecision(
            approved = true, qty = qty, stop = stop, takeProfit = tp, notional = notional, riskAmount = actualRisk,
            reasons = listOf("Risk ${f2(actualRisk)} (${f2(riskPct)}% target), stop −${f2(stopDist / req.price * 100)}%, target ${f2(req.rewardRisk)}R"),
        )
    }

    private fun reject(msg: String) = RiskDecision(false, reasons = listOf(msg))

    companion object {
        fun f2(x: Double) = String.format(Locale.US, "%.2f", x)
        fun f3(x: Double) = String.format(Locale.US, "%.3f", x)
    }
}

/** Break-even, trailing stop and exit checks for an open long. Stops only ever move up. */
object StopManager {
    data class Update(
        val stop: Double,
        val highest: Double,
        val breakEvenApplied: Boolean,
        val trailingActive: Boolean,
        val changed: Boolean,
        val reason: String?,
    )

    fun update(pos: Position, high: Double, atr: Double, cfg: RiskConfig, tickSize: Double): Update {
        val highest = maxOf(pos.highestPrice, high)
        val r = pos.riskPerUnit
        var stop = pos.stop
        var be = pos.breakEvenApplied
        var trail = pos.trailingActive
        var reason: String? = null
        if (r > 0) {
            if (cfg.breakEvenEnabled && !be && highest >= pos.entryPrice + cfg.breakEvenAtR * r) {
                val beStop = pos.entryPrice * (1 + 2 * cfg.takerFeePct / 100.0)
                if (beStop > stop) { stop = beStop; reason = "Break-even protection" }
                be = true
            }
            if (cfg.trailingEnabled && highest >= pos.entryPrice + cfg.trailingStartR * r && !atr.isNaN() && atr > 0) {
                val t = highest - cfg.trailingAtrMult * atr
                if (t > stop) { stop = t; reason = "Trailing stop" }
                trail = true
            }
        }
        stop = maxOf(Precision.floorToStep(stop, tickSize), pos.stop)
        return Update(stop, highest, be, trail, stop > pos.stop, reason)
    }

    enum class Hit { NONE, STOP, TAKE_PROFIT }

    /** Stop is checked first: if a bar touches both levels we assume the worse outcome. */
    fun checkExit(pos: Position, low: Double, high: Double): Hit = when {
        low <= pos.stop -> Hit.STOP
        high >= pos.takeProfit -> Hit.TAKE_PROFIT
        else -> Hit.NONE
    }

    fun stopReason(pos: Position): ExitReason = when {
        pos.trailingActive && pos.stop > pos.entryPrice -> ExitReason.TRAILING_STOP
        pos.breakEvenApplied && pos.stop >= pos.entryPrice -> ExitReason.BREAK_EVEN
        else -> ExitReason.STOP_LOSS
    }
}
