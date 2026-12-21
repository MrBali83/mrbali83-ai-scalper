package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.strategy.Decision
import eu.mrbali83.aiscalper.core.strategy.Evaluation
import eu.mrbali83.aiscalper.core.strategy.SignalEngine
import eu.mrbali83.aiscalper.core.strategy.SignalInput
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SignalEngineTest {

    private class Market(drift: Double) {
        val path = TestData.path(16_000, drift)
        val m3 = IndicatorSeries(TestData.candles(path, Timeframe.M3))
        val m15 = IndicatorSeries(TestData.candles(path, Timeframe.M15))
        val h1 = IndicatorSeries(TestData.candles(path, Timeframe.H1))
    }

    private fun evaluateAll(mk: Market, book: OrderBookTop? = null): List<Evaluation> {
        val cfg = StrategyConfig.preset(StrategyMode.BALANCED, RiskConfig())
        val engine = SignalEngine(cfg, RiskConfig())
        val out = ArrayList<Evaluation>()
        for (i in 250 until mk.m3.size) {
            val t = mk.m3.candles[i].openTime + Timeframe.M3.millis
            val ci = mk.m15.indexClosedBy(t, Timeframe.M15.millis)
            val ti = mk.h1.indexClosedBy(t, Timeframe.H1.millis)
            out += engine.evaluate(SignalInput("BTC-USDT", mk.m3, i, mk.m15, ci, mk.h1, ti, book, 0.01, false))
        }
        return out
    }

    @Test
    fun uptrendProducesQualifiedBuySignals() {
        val evals = evaluateAll(Market(0.00006))
        val buys = evals.filter { it.decision == Decision.ENTER_LONG }
        assertTrue(buys.isNotEmpty(), "expected BUY signals in a steady uptrend")
        val cfg = StrategyConfig.preset(StrategyMode.BALANCED, RiskConfig())
        for (b in buys) {
            assertTrue(b.buy.total >= cfg.minEntryScore, "score ${b.buy.total}")
            assertTrue(b.buy.conditionsMet >= cfg.minConditions, "never on a single indicator")
            assertTrue(b.buy.components.first().passed, "requires fresh EMA9×EMA21 cross")
        }
    }

    @Test
    fun downtrendNeverBuys() {
        val evals = evaluateAll(Market(-0.00006))
        assertEquals(0, evals.count { it.decision == Decision.ENTER_LONG })
        assertTrue(evals.any { it.decision == Decision.BLOCKED }, "bearish regime should block entries")
    }

    @Test
    fun wideSpreadBlocksEntries() {
        val wide = OrderBookTop(100.0, 100.5, 1e6, 1e6, 0L) // 0.5 % spread
        val evals = evaluateAll(Market(0.00006), wide)
        assertEquals(0, evals.count { it.decision == Decision.ENTER_LONG })
        assertTrue(evals.any { e -> e.reasons.any { it.contains("Spread") } })
    }

    @Test
    fun insufficientHistoryReportsNoData() {
        val mk = Market(0.00006)
        val cfg = StrategyConfig.preset(StrategyMode.BALANCED, RiskConfig())
        val ev = SignalEngine(cfg, RiskConfig()).evaluate(SignalInput("BTC-USDT", mk.m3, 50, mk.m15, 10, mk.h1, 2, null, 0.01, false))
        assertEquals(Decision.NO_DATA, ev.decision)
    }

    @Test
    fun scoresStayWithinZeroToHundred() {
        for (e in evaluateAll(Market(0.00002))) {
            assertTrue(e.buy.total in 0..100 && e.sell.total in 0..100)
        }
    }
}
