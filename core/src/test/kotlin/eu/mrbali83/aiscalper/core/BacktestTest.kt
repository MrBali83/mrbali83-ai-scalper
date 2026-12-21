package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.backtest.BacktestConfig
import eu.mrbali83.aiscalper.core.backtest.Backtester
import eu.mrbali83.aiscalper.core.backtest.MetricsCalculator
import eu.mrbali83.aiscalper.core.backtest.WalkForward
import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BacktestTest {
    private val spec = InstrumentSpec("BTC-USDT", "BTC", "USDT", 0.00000001, 0.00001, 0.01)
    // realistic 3m volatility (~0.2 % ATR) so targets clear the round-trip fee filter
    private val path = TestData.path(16_000, 0.00006, wiggle = 0.012)
    private val m3 = IndicatorSeries(TestData.candles(path, Timeframe.M3))
    private val m15 = IndicatorSeries(TestData.candles(path, Timeframe.M15))
    private val h1 = IndicatorSeries(TestData.candles(path, Timeframe.H1))
    private val risk = RiskConfig()
    private val cfg = BacktestConfig("BTC-USDT", StrategyConfig.preset(StrategyMode.BALANCED, risk), risk, spec, 0.01)

    @Test
    fun tradesEnterAtNextBarOpenNeverAtSignalClose() {
        val res = Backtester.run(m3, m15, h1, cfg)
        assertTrue(res.trades.isNotEmpty(), "synthetic uptrend should trade")
        val opens = m3.candles.associateBy { it.openTime }
        val slipFactor = 1 + 0.01 / 2 / 100 + risk.slippagePct / 100
        for (t in res.trades) {
            val bar = opens[t.entryTime]
            assertTrue(bar != null, "entry must happen at a bar open")
            assertEquals(bar!!.open * slipFactor, t.entryPrice, 1e-9)
        }
    }

    @Test
    fun feesAndSpreadAreCharged() {
        val withCosts = Backtester.run(m3, m15, h1, cfg)
        val free = Backtester.run(m3, m15, h1, cfg.copy(risk = risk.copy(takerFeePct = 0.0, makerFeePct = 0.0, slippagePct = 0.0), assumedSpreadPct = 0.0))
        assertTrue(withCosts.metrics.totalFees > 0)
        assertTrue(withCosts.trades.all { it.fees > 0 })
        assertTrue(free.trades.all { it.fees == 0.0 })
        val sum = withCosts.trades.sumOf { it.netPnl }
        assertEquals(withCosts.metrics.endEquity - withCosts.metrics.startEquity, sum, 1e-6, "cash accounting matches trade P&L")
    }

    @Test
    fun outOfSampleSegmentOnlyUsesItsOwnBars() {
        val from = 3000
        val res = Backtester.run(m3, m15, h1, cfg, from = from)
        val start = m3.candles[from].openTime
        assertTrue(res.trades.all { it.entryTime > start })
    }

    @Test
    fun walkForwardProducesValidatedReport() {
        val rep = WalkForward.runMode(StrategyMode.BALANCED, m3, m15, h1, risk, spec, 0.01)
        assertTrue(rep.train != null && rep.validation != null && rep.test != null)
        assertTrue(rep.verdict.isNotBlank())
        val summary = WalkForward.summarize("BTC-USDT", listOf(rep))
        assertTrue(summary.summary.contains("BTC-USDT"))
        if (rep.approved) assertTrue(rep.test!!.netProfit > 0 && rep.test!!.profitFactor >= 1.1)
    }

    @Test
    fun metricsAreComputedCorrectly() {
        fun t(net: Double, start: Long, end: Long) = ClosedTrade("x$start", "BTC-USDT", TradingMode.PAPER, 1.0, 1.0, 1.0, start, end, net + 1, 1.0, net, ExitReason.MANUAL, "s", 0.0)
        val h = 3_600_000L
        val trades = listOf(t(10.0, 0, h), t(-5.0, h, 2 * h), t(-5.0, 2 * h, 3 * h), t(20.0, 3 * h, 4 * h))
        val m = MetricsCalculator.compute(1000.0, trades)
        assertEquals(4, m.trades)
        assertEquals(50.0, m.winRate, 1e-9)
        assertEquals(3.0, m.profitFactor, 1e-9)
        assertEquals(20.0, m.netProfit, 1e-9)
        assertEquals(2, m.longestLosingStreak)
        assertEquals(10.0 / 1010.0 * 100, m.maxDrawdownPct, 1e-9)
        assertEquals(60.0, m.avgDurationMin, 1e-9)
        assertEquals(4.0, m.totalFees, 1e-9)
        assertEquals(15.0, m.avgWin, 1e-9)
        assertEquals(-5.0, m.avgLoss, 1e-9)
    }
}
