package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.risk.AccountState
import eu.mrbali83.aiscalper.core.risk.EntryRequest
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.risk.RiskManager
import eu.mrbali83.aiscalper.core.risk.StopManager
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RiskManagerTest {
    private val spec = InstrumentSpec("TEST-USDT", "TEST", "USDT", 0.000001, 0.001, 0.01)
    private val rm = RiskManager(RiskConfig())

    private fun acct(equity: Double = 1000.0, exposure: Double = 0.0, open: Int = 0, realized: Double = 0.0, unrealized: Double = 0.0, losses: Int = 0) =
        AccountState(equity, equity, exposure, open, 1000.0, realized, unrealized, losses)

    private fun req(atr: Double = 1.0, price: Double = 100.0, spread: Double = 0.01, age: Long = 0, connected: Boolean = true) =
        EntryRequest("TEST-USDT", price, atr, spec, spread, 1.5, 1.5, 1.0, false, age, connected)

    @Test
    fun positionSizingRespectsRiskAndCaps() {
        val d = rm.evaluateEntry(req(), acct())
        assertTrue(d.approved, d.reasons.toString())
        // risk 5 USDT / (1.5 stop + 0.25 costs) = 2.857 units = 285.7 USDT, capped by 15 % position limit = 150 USDT
        assertEquals(1.5, d.qty, 1e-9)
        assertEquals(98.5, d.stop, 1e-9)
        assertEquals(102.25, d.takeProfit, 1e-9)
        assertTrue(d.riskAmount <= 5.0 + 1e-9, "never risks more than 0.5 % of equity: ${d.riskAmount}")
    }

    @Test
    fun riskPerTradeDrivesSizeWhenCapsAreLoose() {
        val loose = RiskManager(RiskConfig(maxPositionExposurePct = 100.0, maxOrderSizeQuote = 10_000.0, maxTotalExposurePct = 100.0))
        val d = loose.evaluateEntry(req(), acct())
        assertTrue(d.approved)
        assertEquals(5.0 / 1.75, d.qty, 1e-5)
    }

    @Test
    fun stopIsCappedByMaxLossPercent() {
        val d = rm.evaluateEntry(req(atr = 10.0), acct())
        assertTrue(d.approved)
        assertEquals(98.0, d.stop, 1e-9) // 2 % cap instead of 15 (1.5 x ATR)
    }

    @Test
    fun rejectsWhenLimitsReached() {
        assertFalse(rm.evaluateEntry(req(), acct(open = 3)).approved, "max open positions")
        assertFalse(rm.evaluateEntry(req(), acct(realized = -15.0, unrealized = -6.0)).approved, "daily loss 2 %")
        assertFalse(rm.evaluateEntry(req(), acct(losses = 3)).approved, "3 consecutive losses")
        assertFalse(rm.evaluateEntry(req(age = 60_000), acct()).approved, "stale data")
        assertFalse(rm.evaluateEntry(req(connected = false), acct()).approved, "disconnected")
        assertFalse(rm.evaluateEntry(req(spread = 0.2), acct()).approved, "wide spread")
    }

    @Test
    fun totalExposureLimitShrinksOrRejects() {
        val small = rm.evaluateEntry(req(), acct(exposure = 290.0))
        assertTrue(small.approved)
        assertEquals(10.0, small.notional, 0.01)
        assertFalse(rm.evaluateEntry(req(), acct(exposure = 298.0)).approved)
    }

    @Test
    fun feeFilterRejectsTargetsSmallerThanCosts() {
        val d = rm.evaluateEntry(req(atr = 0.05), acct())
        assertFalse(d.approved)
        assertTrue(d.reasons.first().contains("fee filter"))
    }

    @Test
    fun noMartingaleSizeNeverGrowsAfterLosses() {
        val loose = RiskManager(RiskConfig(maxPositionExposurePct = 100.0, maxOrderSizeQuote = 10_000.0, maxTotalExposurePct = 100.0))
        val before = loose.evaluateEntry(req(), acct(equity = 1000.0, losses = 0))
        val after = loose.evaluateEntry(req(), acct(equity = 950.0, losses = 2))
        assertTrue(after.qty < before.qty, "size after losses ${after.qty} must not exceed ${before.qty}")
    }

    @Test
    fun breakEvenAndTrailingOnlyRaiseStops() {
        val cfg = RiskConfig()
        val p = Position("p", "TEST-USDT", TradingMode.PAPER, 1.0, 100.0, 0, 0.1, 98.0, 98.0, 103.0, 100.0, "t")
        val be = StopManager.update(p, 101.7, 1.0, cfg, 0.01) // +0.85R
        assertTrue(be.breakEvenApplied)
        assertEquals(100.2, be.stop, 1e-9) // entry + 2 x 0.1 % fees
        val p2 = p.copy(stop = be.stop, highestPrice = be.highest, breakEvenApplied = true)
        val tr = StopManager.update(p2, 102.5, 1.0, cfg, 0.01) // +1.25R
        assertTrue(tr.trailingActive)
        assertEquals(101.5, tr.stop, 1e-9)
        val p3 = p2.copy(stop = tr.stop, highestPrice = tr.highest, trailingActive = true)
        val lower = StopManager.update(p3, 101.0, 3.0, cfg, 0.01)
        assertEquals(101.5, lower.stop, 1e-9, "stop never moves down")
        assertEquals(ExitReason.TRAILING_STOP, StopManager.stopReason(p3))
    }

    @Test
    fun stopIsAssumedFirstWhenBarTouchesBoth() {
        val p = Position("p", "TEST-USDT", TradingMode.PAPER, 1.0, 100.0, 0, 0.0, 98.0, 98.0, 103.0, 100.0, "t")
        assertEquals(StopManager.Hit.STOP, StopManager.checkExit(p, 97.0, 104.0))
        assertEquals(StopManager.Hit.TAKE_PROFIT, StopManager.checkExit(p, 99.0, 104.0))
        assertEquals(StopManager.Hit.NONE, StopManager.checkExit(p, 99.0, 102.0))
    }

    @Test
    fun settingsAreSanitized() {
        val c = RiskConfig(riskPerTradePct = 50.0, maxOpenPositions = 0).sanitized()
        assertEquals(2.0, c.riskPerTradePct, 0.0)
        assertEquals(1, c.maxOpenPositions)
    }
}
