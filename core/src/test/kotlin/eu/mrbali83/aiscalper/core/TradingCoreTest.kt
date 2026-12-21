package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.core.engine.CoreAction
import eu.mrbali83.aiscalper.core.engine.EntryContext
import eu.mrbali83.aiscalper.core.engine.HaltReason
import eu.mrbali83.aiscalper.core.engine.NotifyKind
import eu.mrbali83.aiscalper.core.engine.TradingCore
import eu.mrbali83.aiscalper.core.engine.Wallet
import eu.mrbali83.aiscalper.core.execution.FillOutcome
import eu.mrbali83.aiscalper.core.execution.VerifiedFill
import eu.mrbali83.aiscalper.core.execution.ExecState
import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.risk.RiskManager
import eu.mrbali83.aiscalper.core.strategy.Decision
import eu.mrbali83.aiscalper.core.strategy.Evaluation
import eu.mrbali83.aiscalper.core.strategy.IndicatorSnapshot
import eu.mrbali83.aiscalper.core.strategy.SignalScore
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TradingCoreTest {
    private var now = TestData.T0 + 10 * 3_600_000L
    private val spec = InstrumentSpec("SOL-USDT", "SOL", "USDT", 0.000001, 0.001, 0.01)
    private val strategy = StrategyConfig.preset(StrategyMode.BALANCED, RiskConfig())
    private val wallet = Wallet(1000.0, 1000.0)
    private fun core() = TradingCore(RiskManager(RiskConfig()), clock = { now })

    private fun snap(atr: Double) = IndicatorSnapshot(100.0, 0.0, 0.0, 0.0, 0.0, 55.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, atr, atr, 0.0, 25.0, 0.0, 0.0, 1.2, 0.1)
    private fun eval(decision: Decision, inst: String = "SOL-USDT", price: Double = 100.0) =
        Evaluation(inst, now, price, decision, emptyList(), SignalScore(82, 7, emptyList()), SignalScore.EMPTY, null, snap(1.0))
    private fun ctx(inst: String = "SOL-USDT") = EntryContext(spec.copy(instId = inst), 100.0, 0.01, 0, true, strategy)
    private fun fill(qty: Double, px: Double, feeQuote: Double = 0.1) = VerifiedFill(FillOutcome.FILLED, null, qty, px, feeQuote, qty, "ok")

    private fun openPosition(core: TradingCore, inst: String = "SOL-USDT"): CoreAction.OpenLong {
        val acts = core.onEvaluation(eval(Decision.ENTER_LONG, inst), wallet, ctx(inst))
        val open = acts.filterIsInstance<CoreAction.OpenLong>().single()
        val (pos, _) = core.onEntryResult(open, fill(open.qty, 100.0), spec.copy(instId = inst), TradingMode.PAPER)
        assertNotNull(pos)
        return open
    }

    @Test
    fun fullTradeLifecycleWithStopLoss() {
        val core = core()
        core.start(1000.0)
        openPosition(core)
        val p = core.positions().single()
        assertEquals(98.5, p.stop, 1e-9)
        val acts = core.onPrice("SOL-USDT", 98.4, 1.0, 0.01, managedExits = true)
        val close = acts.filterIsInstance<CoreAction.CloseLong>().single()
        assertEquals(ExitReason.STOP_LOSS, close.reason)
        val (trade, out) = core.onExitResult(close.positionId, fill(close.qty, 98.4, 0.15), close.reason, spec, wallet)
        assertNotNull(trade)
        assertTrue(trade.netPnl < trade.grossPnl, "fees reduce P&L")
        assertEquals(trade.grossPnl - 0.25, trade.netPnl, 1e-9)
        assertTrue(out.any { it is CoreAction.Notify && it.kind == NotifyKind.STOP_LOSS })
        assertEquals(1, core.state().consecutiveLosses)
        assertEquals(ExecState.IDLE, core.exec.state("SOL-USDT"))
    }

    @Test
    fun duplicateSignalsDoNotCreateDuplicateOrders() {
        val core = core()
        core.start(1000.0)
        val first = core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx())
        val second = core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx())
        assertEquals(1, first.filterIsInstance<CoreAction.OpenLong>().size)
        assertEquals(0, second.filterIsInstance<CoreAction.OpenLong>().size)
    }

    @Test
    fun signalsIgnoredUnlessRunning() {
        val core = core()
        assertEquals(0, core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx()).filterIsInstance<CoreAction.OpenLong>().size)
        core.start(1000.0)
        core.pause()
        assertEquals(0, core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx()).filterIsInstance<CoreAction.OpenLong>().size)
    }

    @Test
    fun threeLossesPauseAndRequireReview() {
        val core = core()
        core.start(1000.0)
        repeat(3) { k ->
            val inst = listOf("SOL-USDT", "ETH-USDT", "XRP-USDT")[k]
            openPosition(core, inst)
            val pos = core.positionFor(inst)!!
            val close = core.closePosition(pos.id, ExitReason.MANUAL)!!
            core.onExitResult(close.positionId, fill(close.qty, 99.0), close.reason, spec, wallet)
        }
        val st = core.state()
        assertTrue(st.reviewRequired)
        assertEquals(BotStatus.PAUSED, st.status)
        assertEquals(HaltReason.CONSECUTIVE_LOSSES, st.halt)
        core.resume()
        assertEquals(BotStatus.PAUSED, core.state().status, "cannot resume before review")
        core.acknowledgeReview()
        core.resume()
        assertEquals(BotStatus.RUNNING, core.state().status)
        assertEquals(0, core.state().consecutiveLosses)
    }

    @Test
    fun dailyLossBreakerBlocksEntriesUntilNextDay() {
        val core = TradingCore(RiskManager(RiskConfig(maxPositionExposurePct = 30.0, maxOrderSizeQuote = 1000.0)), clock = { now })
        core.start(1000.0)
        val open = openPosition(core)
        val pos = core.positions().single()
        val close = core.closePosition(pos.id)!!
        // a crash: lose more than 2 % of equity on the position
        core.onExitResult(close.positionId, fill(close.qty, 30.0), close.reason, spec, Wallet(970.0, 970.0))
        assertEquals(HaltReason.DAILY_LOSS, core.state().halt)
        assertEquals(0, core.onEvaluation(eval(Decision.ENTER_LONG, "ETH-USDT"), Wallet(970.0, 970.0), ctx("ETH-USDT")).filterIsInstance<CoreAction.OpenLong>().size)
        now += 24 * 3_600_000L
        core.tickDay(970.0)
        assertEquals(HaltReason.NONE, core.state().halt)
        assertTrue(open.qty > 0)
    }

    @Test
    fun emergencyStopClosesEverythingAndHalts() {
        val core = core()
        core.start(1000.0)
        openPosition(core, "SOL-USDT")
        openPosition(core, "ETH-USDT")
        val acts = core.emergencyStop()
        assertEquals(2, acts.filterIsInstance<CoreAction.CloseLong>().size)
        assertTrue(acts.filterIsInstance<CoreAction.CloseLong>().all { it.reason == ExitReason.EMERGENCY })
        assertEquals(BotStatus.HALTED, core.state().status)
        assertEquals(0, core.onEvaluation(eval(Decision.ENTER_LONG, "XRP-USDT"), wallet, ctx("XRP-USDT")).filterIsInstance<CoreAction.OpenLong>().size)
        core.start(1000.0)
        assertEquals(BotStatus.RUNNING, core.state().status)
    }

    @Test
    fun exitSignalClosesOpenPosition() {
        val core = core()
        core.start(1000.0)
        openPosition(core)
        val acts = core.onEvaluation(eval(Decision.EXIT_LONG), wallet, ctx())
        assertEquals(ExitReason.SIGNAL, acts.filterIsInstance<CoreAction.CloseLong>().single().reason)
    }

    @Test
    fun failedEntryReturnsToIdle() {
        val core = core()
        core.start(1000.0)
        val open = core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx()).filterIsInstance<CoreAction.OpenLong>().single()
        val (pos, _) = core.onEntryResult(open, VerifiedFill(FillOutcome.NOT_FILLED, null, 0.0, 0.0, 0.0, 0.0, "cancelled"), spec, TradingMode.PAPER)
        assertNull(pos)
        assertEquals(ExecState.IDLE, core.exec.state("SOL-USDT"))
        assertEquals(1, core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx()).filterIsInstance<CoreAction.OpenLong>().size)
    }

    @Test
    fun unknownFillBlocksInstrumentUntilReconciled() {
        val core = core()
        core.start(1000.0)
        val open = core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx()).filterIsInstance<CoreAction.OpenLong>().single()
        core.onEntryResult(open, VerifiedFill(FillOutcome.UNKNOWN, null, 0.0, 0.0, 0.0, 0.0, "?"), spec, TradingMode.DEMO)
        assertEquals(ExecState.RECONCILE, core.exec.state("SOL-USDT"))
        assertEquals(0, core.onEvaluation(eval(Decision.ENTER_LONG), wallet, ctx()).filterIsInstance<CoreAction.OpenLong>().size)
        core.markReconciled("SOL-USDT")
        assertEquals(ExecState.IDLE, core.exec.state("SOL-USDT"))
    }

    @Test
    fun restartRestoresPositionsButNeverAutoStarts() {
        val core = core()
        core.start(1000.0)
        openPosition(core)
        val saved = core.positions()
        val fresh = core()
        fresh.restore(saved, 1, -3.0, 0.5, 2, 1000.0, null, false)
        assertEquals(BotStatus.STOPPED, fresh.state().status)
        assertEquals(1, fresh.positions().size)
        assertEquals(ExecState.OPEN, fresh.exec.state("SOL-USDT"))
    }

    @Test
    fun takeProfitAndTrailing() {
        val core = core()
        core.start(1000.0)
        openPosition(core)
        val moves = core.onPrice("SOL-USDT", 101.8, 1.0, 0.01, managedExits = true)
        assertTrue(moves.any { it is CoreAction.MoveStop }, "break-even raises the stop")
        val acts = core.onPrice("SOL-USDT", 102.3, 1.0, 0.01, managedExits = true)
        assertEquals(ExitReason.TAKE_PROFIT, acts.filterIsInstance<CoreAction.CloseLong>().single().reason)
    }
}
