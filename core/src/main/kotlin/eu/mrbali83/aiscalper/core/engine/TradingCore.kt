package eu.mrbali83.aiscalper.core.engine

import eu.mrbali83.aiscalper.core.execution.ClientOrderIdGenerator
import eu.mrbali83.aiscalper.core.execution.ExecEvent
import eu.mrbali83.aiscalper.core.execution.ExecState
import eu.mrbali83.aiscalper.core.execution.ExecutionStateMachine
import eu.mrbali83.aiscalper.core.execution.FillOutcome
import eu.mrbali83.aiscalper.core.execution.VerifiedFill
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.Precision
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.risk.AccountState
import eu.mrbali83.aiscalper.core.risk.EntryRequest
import eu.mrbali83.aiscalper.core.risk.RiskManager
import eu.mrbali83.aiscalper.core.risk.StopManager
import eu.mrbali83.aiscalper.core.strategy.Decision
import eu.mrbali83.aiscalper.core.strategy.Evaluation
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

enum class BotStatus { STOPPED, RUNNING, PAUSED, HALTED }

enum class HaltReason(val label: String) {
    NONE(""),
    DAILY_LOSS("Daily loss limit reached – no new trades until tomorrow"),
    CONSECUTIVE_LOSSES("Consecutive losses – review required"),
    EMERGENCY("Emergency stop – press START to re-arm"),
    DAILY_TARGET("Daily profit target reached – no new trades until tomorrow"),
}

enum class NotifyKind {
    BOT_STARTED, BOT_STOPPED, BUY, SELL, STOP_LOSS, TAKE_PROFIT,
    DAILY_TARGET, DAILY_LOSS, API_DISCONNECTED, EMERGENCY, REVIEW_REQUIRED, INFO,
}

sealed class CoreAction {
    data class OpenLong(
        val instId: String,
        val qty: Double,
        val expectedPrice: Double,
        val stop: Double,
        val takeProfit: Double,
        val clientOrderId: String,
        val strategy: String,
        val score: Int,
    ) : CoreAction()

    data class CloseLong(
        val positionId: String,
        val instId: String,
        val qty: Double,
        val reason: ExitReason,
        val clientOrderId: String,
    ) : CoreAction()

    data class MoveStop(val positionId: String, val instId: String, val newStop: Double, val reason: String) : CoreAction()
    data class Notify(val kind: NotifyKind, val title: String, val message: String) : CoreAction()
    data class Log(val category: String, val level: String, val message: String) : CoreAction()
}

/** Inputs the runtime supplies with every evaluation. */
data class EntryContext(
    val spec: InstrumentSpec,
    /** Expected entry price (best ask). */
    val entryPrice: Double,
    val spreadPct: Double,
    val dataAgeMs: Long,
    val connected: Boolean,
    val strategy: StrategyConfig,
)

data class Wallet(val equity: Double, val availableQuote: Double)

data class CoreState(
    val status: BotStatus,
    val halt: HaltReason,
    val positions: List<Position>,
    val pendingEntries: List<String>,
    val consecutiveLosses: Int,
    val realizedToday: Double,
    val feesToday: Double,
    val dayStartEquity: Double,
    val tradesToday: Int,
    val reviewRequired: Boolean,
    val currentDay: LocalDate?,
)

/**
 * Platform-independent trading brain: positions, daily risk state, bot status and the decisions
 * that turn evaluations and prices into actions. It performs no I/O — the Android runtime
 * executes the returned actions through a Broker and reports verified fills back.
 */
class TradingCore(
    val risk: RiskManager,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneOffset.UTC,
    private val ids: ClientOrderIdGenerator = ClientOrderIdGenerator(clock),
) {
    private val lock = Any()
    val exec = ExecutionStateMachine()
    private val positions = LinkedHashMap<String, Position>()
    private val pending = LinkedHashMap<String, CoreAction.OpenLong>()
    private val exiting = HashSet<String>()
    private val lastPrice = HashMap<String, Double>()

    private var status = BotStatus.STOPPED
    private var halt = HaltReason.NONE
    private var consecutiveLosses = 0
    private var realizedToday = 0.0
    private var feesToday = 0.0
    private var tradesToday = 0
    private var dayStartEquity = 0.0
    private var currentDay: LocalDate? = null
    private var reviewRequired = false
    private var dailyTargetNotified = false

    fun state(): CoreState = synchronized(lock) {
        CoreState(
            status, halt, positions.values.toList(), pending.keys.toList(), consecutiveLosses,
            realizedToday, feesToday, dayStartEquity, tradesToday, reviewRequired, currentDay,
        )
    }

    fun positions(): List<Position> = synchronized(lock) { positions.values.toList() }

    fun positionFor(instId: String): Position? = synchronized(lock) { positions.values.firstOrNull { it.instId == instId } }

    /** Restore persisted state after an app restart. The bot always comes back STOPPED. */
    fun restore(saved: List<Position>, consecutiveLosses: Int, realizedToday: Double, feesToday: Double, tradesToday: Int, dayStartEquity: Double, day: LocalDate?, reviewRequired: Boolean) = synchronized(lock) {
        positions.clear()
        saved.forEach {
            positions[it.id] = it
            exec.force(it.instId, ExecState.OPEN)
        }
        this.consecutiveLosses = consecutiveLosses
        this.realizedToday = realizedToday
        this.feesToday = feesToday
        this.tradesToday = tradesToday
        this.dayStartEquity = dayStartEquity
        this.currentDay = day
        this.reviewRequired = reviewRequired || consecutiveLosses >= risk.cfg.maxConsecutiveLosses
        if (this.reviewRequired) halt = HaltReason.CONSECUTIVE_LOSSES
        status = BotStatus.STOPPED
    }

    // ---------------------------------------------------------------- controls

    fun start(equity: Double): List<CoreAction> = synchronized(lock) {
        rollover(equity)
        if (halt == HaltReason.EMERGENCY) halt = HaltReason.NONE
        if (reviewRequired) {
            status = BotStatus.PAUSED
            return listOf(CoreAction.Notify(NotifyKind.REVIEW_REQUIRED, "Review required", "Acknowledge the loss review before trading resumes."))
        }
        status = BotStatus.RUNNING
        listOf(CoreAction.Notify(NotifyKind.BOT_STARTED, "Bot started", "Scanning for setups."))
    }

    fun stop(): List<CoreAction> = synchronized(lock) {
        status = BotStatus.STOPPED
        pending.clear()
        listOf(CoreAction.Notify(NotifyKind.BOT_STOPPED, "Bot stopped", "No new trades will be opened. Open positions keep their stop-loss."))
    }

    fun pause(): List<CoreAction> = synchronized(lock) {
        if (status == BotStatus.RUNNING) status = BotStatus.PAUSED
        listOf(CoreAction.Log("BOT", "INFO", "Trading paused – exits still managed"))
    }

    fun resume(): List<CoreAction> = synchronized(lock) {
        when {
            reviewRequired -> listOf(CoreAction.Log("BOT", "WARN", "Cannot resume: review required"))
            status == BotStatus.PAUSED -> { status = BotStatus.RUNNING; listOf(CoreAction.Log("BOT", "INFO", "Trading resumed")) }
            else -> listOf(CoreAction.Log("BOT", "INFO", "Resume ignored (bot is ${status.name.lowercase()})"))
        }
    }

    fun acknowledgeReview(): List<CoreAction> = synchronized(lock) {
        reviewRequired = false
        consecutiveLosses = 0
        if (halt == HaltReason.CONSECUTIVE_LOSSES) halt = HaltReason.NONE
        listOf(CoreAction.Log("RISK", "INFO", "Loss review acknowledged; streak counter reset"))
    }

    fun emergencyStop(): List<CoreAction> = synchronized(lock) {
        status = BotStatus.HALTED
        halt = HaltReason.EMERGENCY
        pending.clear()
        val acts = ArrayList<CoreAction>()
        acts += closeAllLocked(ExitReason.EMERGENCY)
        acts += CoreAction.Notify(NotifyKind.EMERGENCY, "EMERGENCY STOP", "Trading halted; closing ${acts.size} position(s).")
        acts
    }

    fun closeAll(reason: ExitReason = ExitReason.MANUAL): List<CoreAction> = synchronized(lock) { closeAllLocked(reason) }

    fun closePosition(positionId: String, reason: ExitReason = ExitReason.MANUAL): CoreAction.CloseLong? = synchronized(lock) {
        positions[positionId]?.let { requestExitLocked(it, reason) }
    }

    private fun closeAllLocked(reason: ExitReason): List<CoreAction> =
        positions.values.toList().mapNotNull { requestExitLocked(it, reason) }

    private fun requestExitLocked(pos: Position, reason: ExitReason): CoreAction.CloseLong? {
        if (pos.id in exiting) return null
        if (!exec.transition(pos.instId, ExecEvent.REQUEST_EXIT)) return null
        exiting += pos.id
        return CoreAction.CloseLong(pos.id, pos.instId, pos.qty, reason, ids.next(pos.instId, 'x'))
    }

    // ---------------------------------------------------------------- market events

    /** Completed-candle evaluation for one instrument. */
    fun onEvaluation(ev: Evaluation, wallet: Wallet, ctx: EntryContext): List<CoreAction> = synchronized(lock) {
        rollover(wallet.equity)
        if (ev.price > 0) lastPrice[ev.instId] = ev.price
        val acts = ArrayList<CoreAction>()
        checkHaltsLocked(wallet, acts)
        val pos = positions.values.firstOrNull { it.instId == ev.instId }
        if (pos != null) {
            if (status == BotStatus.RUNNING || status == BotStatus.PAUSED) {
                val held = clock() - pos.entryTime
                when {
                    ev.decision == Decision.EXIT_LONG -> requestExitLocked(pos, ExitReason.SIGNAL)?.let { acts += it }
                    held > ctx.strategy.maxHoldMinutes * 60_000L -> requestExitLocked(pos, ExitReason.TIME_STOP)?.let { acts += it }
                }
            }
            return acts
        }
        if (ev.decision != Decision.ENTER_LONG) return acts
        if (status != BotStatus.RUNNING) {
            acts += CoreAction.Log("SIGNAL", "INFO", "BUY setup on ${ev.instId} (score ${ev.buy.total}) ignored – bot ${status.name.lowercase()}")
            return acts
        }
        if (halt != HaltReason.NONE) {
            acts += CoreAction.Log("RISK", "WARN", "BUY setup on ${ev.instId} blocked: ${halt.label}")
            return acts
        }
        if (pending.containsKey(ev.instId) || exec.state(ev.instId) != ExecState.IDLE) {
            acts += CoreAction.Log("ORDER", "WARN", "Duplicate order prevented on ${ev.instId} (state ${exec.state(ev.instId)})")
            return acts
        }
        val atr = ev.indicators?.atr ?: Double.NaN
        val req = EntryRequest(
            instId = ev.instId, price = ctx.entryPrice, atr = atr, spec = ctx.spec, spreadPct = ctx.spreadPct,
            atrStopMult = ctx.strategy.atrStopMult, rewardRisk = ctx.strategy.rewardRisk,
            riskMultiplier = ctx.strategy.riskMultiplier, hasPositionForInst = false,
            dataAgeMs = ctx.dataAgeMs, connected = ctx.connected,
        )
        val d = risk.evaluateEntry(req, accountLocked(wallet))
        if (!d.approved) {
            acts += CoreAction.Log("RISK", "WARN", "Entry on ${ev.instId} rejected: ${d.reasons.joinToString("; ")}")
            return acts
        }
        if (!exec.transition(ev.instId, ExecEvent.REQUEST_ENTRY)) {
            acts += CoreAction.Log("ORDER", "WARN", "Duplicate order prevented on ${ev.instId}")
            return acts
        }
        val open = CoreAction.OpenLong(ev.instId, d.qty, ctx.entryPrice, d.stop, d.takeProfit, ids.next(ev.instId, 'e'), ctx.strategy.name, ev.buy.total)
        pending[ev.instId] = open
        acts += open
        acts += CoreAction.Log("SIGNAL", "INFO", "BUY ${ev.instId} score ${ev.buy.total}: ${d.reasons.firstOrNull().orEmpty()}")
        acts
    }

    /**
     * Price tick: updates break-even / trailing stops. When managedExits is true (paper mode) it
     * also enforces stop-loss and take-profit; with exchange protection OKX does that.
     */
    fun onPrice(instId: String, price: Double, atr: Double, tickSize: Double, managedExits: Boolean): List<CoreAction> = synchronized(lock) {
        if (price <= 0) return emptyList()
        lastPrice[instId] = price
        val pos = positions.values.firstOrNull { it.instId == instId } ?: return emptyList()
        if (pos.id in exiting) return emptyList()
        val acts = ArrayList<CoreAction>()
        val upd = StopManager.update(pos, price, atr, risk.cfg, tickSize)
        var p = pos.copy(highestPrice = upd.highest, breakEvenApplied = upd.breakEvenApplied, trailingActive = upd.trailingActive)
        if (upd.changed) {
            p = p.copy(stop = upd.stop)
            acts += CoreAction.MoveStop(p.id, instId, upd.stop, upd.reason ?: "Stop raised")
        }
        positions[p.id] = p
        if (managedExits) {
            when (StopManager.checkExit(p, price, price)) {
                StopManager.Hit.STOP -> requestExitLocked(p, StopManager.stopReason(p))?.let { acts += it }
                StopManager.Hit.TAKE_PROFIT -> requestExitLocked(p, ExitReason.TAKE_PROFIT)?.let { acts += it }
                StopManager.Hit.NONE -> Unit
            }
        }
        acts
    }

    // ---------------------------------------------------------------- execution feedback

    fun onEntryResult(open: CoreAction.OpenLong, fill: VerifiedFill, spec: InstrumentSpec, mode: TradingMode): Pair<Position?, List<CoreAction>> = synchronized(lock) {
        pending.remove(open.instId)
        val acts = ArrayList<CoreAction>()
        if (!fill.hasFill) {
            exec.transition(open.instId, if (fill.outcome == FillOutcome.UNKNOWN) ExecEvent.UNKNOWN_STATE else ExecEvent.ENTRY_FAILED)
            acts += CoreAction.Log("ORDER", "ERROR", "BUY ${open.instId} not executed: ${fill.message}")
            return Pair(null, acts)
        }
        exec.transition(open.instId, ExecEvent.ENTRY_FILLED)
        val entry = fill.avgPrice
        val stopDist = open.expectedPrice - open.stop
        val tpDist = open.takeProfit - open.expectedPrice
        val stop = spec.floorPrice(entry - stopDist)
        val tp = spec.ceilPrice(entry + tpDist)
        val pos = Position(
            id = "pos-" + open.clientOrderId,
            instId = open.instId,
            mode = mode,
            qty = fill.netBaseQty,
            entryPrice = entry,
            entryTime = clock(),
            entryFeeQuote = fill.feeQuote,
            initialStop = stop,
            stop = stop,
            takeProfit = tp,
            highestPrice = entry,
            strategy = open.strategy,
            entryOrderId = fill.status?.orderId,
        )
        positions[pos.id] = pos
        lastPrice[pos.instId] = entry
        acts += CoreAction.Notify(NotifyKind.BUY, "BUY executed", "${pos.instId} ${Precision.plain(fill.filledQty)} @ ${fmt(entry)} · SL ${fmt(stop)} · TP ${fmt(tp)}")
        acts += CoreAction.Log("TRADE", "INFO", "BUY filled ${pos.instId} qty ${Precision.plain(fill.filledQty)} avg ${fmt(entry)} fee ${fmt(fill.feeQuote)}")
        if (fill.outcome == FillOutcome.PARTIAL) acts += CoreAction.Log("ORDER", "WARN", "Partial fill on ${pos.instId}: ${Precision.plain(fill.filledQty)} of ${Precision.plain(open.qty)}")
        Pair(pos, acts)
    }

    fun setProtection(positionId: String, protectionId: String?) = synchronized(lock) {
        positions[positionId]?.let { positions[positionId] = it.copy(protectionId = protectionId) }
    }

    fun onExitResult(positionId: String, fill: VerifiedFill, reason: ExitReason, spec: InstrumentSpec, wallet: Wallet): Pair<ClosedTrade?, List<CoreAction>> = synchronized(lock) {
        val pos = positions[positionId] ?: return Pair(null, emptyList())
        exiting.remove(positionId)
        if (!fill.hasFill) {
            exec.transition(pos.instId, if (fill.outcome == FillOutcome.UNKNOWN) ExecEvent.UNKNOWN_STATE else ExecEvent.EXIT_FAILED)
            return Pair(null, listOf(CoreAction.Log("ORDER", "ERROR", "SELL ${pos.instId} not executed: ${fill.message}")))
        }
        closeLocked(pos, fill.filledQty, fill.avgPrice, fill.feeQuote, reason, spec, wallet, external = false)
    }

    /** The exchange closed the position (OCO stop/target triggered) — record it from the fill. */
    fun onClosedExternally(positionId: String, qty: Double, price: Double, feeQuote: Double, reason: ExitReason, spec: InstrumentSpec, wallet: Wallet): Pair<ClosedTrade?, List<CoreAction>> = synchronized(lock) {
        val pos = positions[positionId] ?: return Pair(null, emptyList())
        exiting.remove(positionId)
        closeLocked(pos, qty, price, feeQuote, reason, spec, wallet, external = true)
    }

    /** Drop a position that reconciliation proved no longer exists, without inventing a trade. */
    fun dropPosition(positionId: String, note: String): List<CoreAction> = synchronized(lock) {
        val pos = positions.remove(positionId) ?: return emptyList()
        exiting.remove(positionId)
        exec.force(pos.instId, ExecState.IDLE)
        listOf(CoreAction.Log("RECONCILE", "WARN", "Removed ${pos.instId} position: $note"))
    }

    fun markReconciled(instId: String) = synchronized(lock) {
        exec.force(instId, if (positions.values.any { it.instId == instId }) ExecState.OPEN else ExecState.IDLE)
    }

    private fun closeLocked(pos: Position, qty: Double, price: Double, exitFee: Double, reason: ExitReason, spec: InstrumentSpec, wallet: Wallet, external: Boolean): Pair<ClosedTrade?, List<CoreAction>> {
        val acts = ArrayList<CoreAction>()
        val sold = minOf(qty, pos.qty).coerceAtLeast(0.0)
        val share = if (pos.qty > 0) sold / pos.qty else 1.0
        val entryFeePart = pos.entryFeeQuote * share
        val gross = (price - pos.entryPrice) * sold
        val fees = entryFeePart + exitFee
        val net = gross - fees
        val r = if (pos.riskPerUnit > 0 && sold > 0) net / (pos.riskPerUnit * sold) else 0.0
        val trade = ClosedTrade(
            id = pos.id + "-" + clock(), instId = pos.instId, mode = pos.mode,
            entryPrice = pos.entryPrice, exitPrice = price, qty = sold,
            entryTime = pos.entryTime, exitTime = clock(),
            grossPnl = gross, fees = fees, netPnl = net, exitReason = reason, strategy = pos.strategy, rMultiple = r,
        )
        val remaining = pos.qty - sold
        if (remaining >= spec.minSize && remaining * price >= 1.0) {
            positions[pos.id] = pos.copy(qty = remaining, entryFeeQuote = pos.entryFeeQuote - entryFeePart)
            exec.transition(pos.instId, if (external) ExecEvent.RECONCILED_OPEN else ExecEvent.EXIT_PARTIAL)
            acts += CoreAction.Log("ORDER", "WARN", "Partial exit on ${pos.instId}: ${Precision.plain(remaining)} remaining")
        } else {
            positions.remove(pos.id)
            if (!exec.transition(pos.instId, if (external) ExecEvent.RECONCILED_FLAT else ExecEvent.EXIT_FILLED)) {
                exec.force(pos.instId, ExecState.IDLE)
            }
        }
        realizedToday += net
        feesToday += fees
        tradesToday++
        consecutiveLosses = if (net < 0) consecutiveLosses + 1 else 0
        val (kind, title) = when (reason) {
            ExitReason.STOP_LOSS, ExitReason.TRAILING_STOP, ExitReason.BREAK_EVEN -> NotifyKind.STOP_LOSS to "${reason.label} triggered"
            ExitReason.TAKE_PROFIT -> NotifyKind.TAKE_PROFIT to "Take-profit triggered"
            else -> NotifyKind.SELL to "SELL executed"
        }
        acts += CoreAction.Notify(kind, title, "${pos.instId} @ ${fmt(price)} · P&L ${signed(net)} USDT (${String.format(Locale.US, "%.2f", r)}R)")
        acts += CoreAction.Log("TRADE", "INFO", "SELL ${pos.instId} ${reason.label}: qty ${Precision.plain(sold)} @ ${fmt(price)} net ${signed(net)} fees ${fmt(fees)}")
        checkHaltsLocked(wallet, acts)
        return Pair(trade, acts)
    }

    // ---------------------------------------------------------------- risk state

    private fun accountLocked(wallet: Wallet): AccountState {
        var exposure = 0.0
        var unrealized = 0.0
        for (p in positions.values) {
            val px = lastPrice[p.instId] ?: p.entryPrice
            exposure += p.qty * px
            unrealized += (px - p.entryPrice) * p.qty
        }
        for (o in pending.values) exposure += o.qty * o.expectedPrice
        return AccountState(
            equity = wallet.equity,
            availableQuote = wallet.availableQuote,
            exposureQuote = exposure,
            openPositions = positions.size + pending.size,
            dayStartEquity = if (dayStartEquity > 0) dayStartEquity else wallet.equity,
            realizedPnlToday = realizedToday,
            unrealizedPnl = unrealized,
            consecutiveLosses = consecutiveLosses,
        )
    }

    fun account(wallet: Wallet): AccountState = synchronized(lock) { accountLocked(wallet) }

    private fun checkHaltsLocked(wallet: Wallet, acts: MutableList<CoreAction>) {
        val a = accountLocked(wallet)
        if ((halt == HaltReason.NONE || halt == HaltReason.DAILY_TARGET) && risk.dailyLossBreached(a)) {
            halt = HaltReason.DAILY_LOSS
            pending.clear()
            acts += CoreAction.Notify(NotifyKind.DAILY_LOSS, "Daily loss limit reached", "Loss ${signed(a.realizedPnlToday + a.unrealizedPnl)} USDT. No new trades today.")
            acts += CoreAction.Log("RISK", "ERROR", "Daily loss circuit breaker tripped")
        }
        if (!reviewRequired && risk.consecutiveLossesBreached(a)) {
            reviewRequired = true
            if (status == BotStatus.RUNNING) status = BotStatus.PAUSED
            if (halt == HaltReason.NONE) halt = HaltReason.CONSECUTIVE_LOSSES
            acts += CoreAction.Notify(NotifyKind.REVIEW_REQUIRED, "Trading paused", "${a.consecutiveLosses} losing trades in a row. Review and acknowledge to continue.")
            acts += CoreAction.Log("RISK", "ERROR", "${a.consecutiveLosses} consecutive losses – automated trading paused")
        }
        if (!dailyTargetNotified && risk.dailyTargetReached(a)) {
            dailyTargetNotified = true
            acts += CoreAction.Notify(NotifyKind.DAILY_TARGET, "Daily profit target reached", "Realized ${signed(a.realizedPnlToday)} USDT today.")
            if (risk.cfg.stopAtDailyTarget && halt == HaltReason.NONE) halt = HaltReason.DAILY_TARGET
        }
    }

    private fun rollover(equity: Double) {
        val today = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
        if (currentDay != today) {
            currentDay = today
            dayStartEquity = equity
            realizedToday = 0.0
            feesToday = 0.0
            tradesToday = 0
            dailyTargetNotified = false
            if (halt == HaltReason.DAILY_LOSS || halt == HaltReason.DAILY_TARGET) halt = HaltReason.NONE
        }
        if (dayStartEquity <= 0.0 && equity > 0.0) dayStartEquity = equity
    }

    fun tickDay(equity: Double) = synchronized(lock) { rollover(equity) }

    private fun fmt(x: Double) = if (x >= 100) String.format(Locale.US, "%.2f", x) else String.format(Locale.US, "%.6f", x).trimEnd('0').trimEnd('.')
    private fun signed(x: Double) = (if (x >= 0) "+" else "") + String.format(Locale.US, "%.2f", x)
}
