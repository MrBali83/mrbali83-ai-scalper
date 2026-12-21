package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.indicators.Indicators
import eu.mrbali83.aiscalper.core.indicators.SupportResistance
import eu.mrbali83.aiscalper.core.model.Candle
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IndicatorsTest {

    private fun near(expected: Double, actual: Double, tol: Double, what: String) =
        assertTrue(abs(expected - actual) <= tol, "$what expected $expected but was $actual")

    @Test
    fun smaComputesRollingMean() {
        val s = Indicators.sma(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0), 3)
        assertTrue(s[0].isNaN() && s[1].isNaN())
        assertEquals(2.0, s[2], 1e-12)
        assertEquals(3.0, s[3], 1e-12)
        assertEquals(4.0, s[4], 1e-12)
    }

    @Test
    fun emaIsSeededWithSmaThenRecursive() {
        val e = Indicators.ema(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), 3)
        assertTrue(e[1].isNaN())
        assertEquals(2.0, e[2], 1e-12)
        assertEquals(3.0, e[3], 1e-12) // 2 + 0.5*(4-2)
        assertEquals(4.0, e[4], 1e-12)
        assertEquals(5.0, e[5], 1e-12)
    }

    @Test
    fun rsiExtremesAndBalance() {
        val up = DoubleArray(40) { it.toDouble() }
        val down = DoubleArray(40) { 100.0 - it }
        val alt = DoubleArray(41) { if (it % 2 == 0) 100.0 else 101.0 }
        assertEquals(100.0, Indicators.rsi(up)[39], 1e-9)
        assertEquals(0.0, Indicators.rsi(down)[39], 1e-9)
        val r = Indicators.rsi(alt)[40]
        assertTrue(r in 45.0..55.0, "alternating series RSI near 50, was $r")
    }

    @Test
    fun atrOfConstantRangeEqualsRange() {
        val c = TestData.flatCandles(50, range = 2.0)
        val atr = Indicators.atr(c.map { it.high }.toDoubleArray(), c.map { it.low }.toDoubleArray(), c.map { it.close }.toDoubleArray())
        assertEquals(2.0, atr[49], 1e-12)
    }

    @Test
    fun macdAndBandsOnConstantSeries() {
        val x = DoubleArray(100) { 50.0 }
        val m = Indicators.macd(x)
        assertEquals(0.0, m.macd[99], 1e-12)
        assertEquals(0.0, m.hist[99], 1e-12)
        val b = Indicators.bollinger(x)
        assertEquals(50.0, b.upper[99], 1e-12)
        assertEquals(50.0, b.lower[99], 1e-12)
    }

    @Test
    fun vwapResetsAtUtcMidnight() {
        val day = 86_400_000L
        val candles = listOf(
            Candle(TestData.T0 + day - 120_000, 10.0, 10.0, 10.0, 10.0, 1.0),
            Candle(TestData.T0 + day - 60_000, 20.0, 20.0, 20.0, 20.0, 1.0),
            Candle(TestData.T0 + day, 30.0, 30.0, 30.0, 30.0, 1.0),
        )
        val v = Indicators.sessionVwap(candles)
        assertEquals(15.0, v[1], 1e-12)
        assertEquals(30.0, v[2], 1e-12) // new session
    }

    @Test
    fun crossDetection() {
        val a = doubleArrayOf(1.0, 1.0, 3.0, 3.0, 3.0)
        val b = doubleArrayOf(2.0, 2.0, 2.0, 2.0, 2.0)
        assertTrue(Indicators.crossedAbove(a, b, 2))
        assertEquals(2, Indicators.barsSinceCrossAbove(a, b, 4, 3))
        assertNull(Indicators.barsSinceCrossAbove(a, b, 4, 1))
        assertNotNull(Indicators.barsSinceCrossAbove(a, b, 2, 0))
    }

    @Test
    fun volumeRatioUsesPreviousBars() {
        val v = DoubleArray(25) { if (it == 24) 300.0 else 100.0 }
        assertEquals(3.0, Indicators.volumeRatio(v, 20)[24], 1e-12)
    }

    /** Cross-check against the independent pandas/ta Python library (values computed offline). */
    @Test
    fun matchesReferenceLibraryValues() {
        val n = 400
        val c = DoubleArray(n) { 100 + 10 * sin(it / 7.0) + 3 * cos(it / 3.3) + it * 0.05 }
        val h = DoubleArray(n) { c[it] + 1 + 0.5 * abs(sin(it.toDouble())) }
        val l = DoubleArray(n) { c[it] - 1 - 0.5 * abs(cos(it.toDouble())) }
        val e9 = Indicators.ema(c, 9)
        val e21 = Indicators.ema(c, 21)
        val e200 = Indicators.ema(c, 200)
        val rsi = Indicators.rsi(c, 14)
        val atr = Indicators.atr(h, l, c, 14)
        val adx = Indicators.adx(h, l, c, 14)
        // i=320 and i=399 reference values from ta 0.11 / pandas
        near(123.1173987498, e9[320], 1e-6, "ema9@320")
        near(119.5297714198, e21[320], 1e-6, "ema21@320")
        near(111.2760895042, e200[320], 1e-6, "ema200@320")
        near(68.8679701810, rsi[320], 1e-6, "rsi@320")
        near(2.8127389143, atr[320], 1e-6, "atr@320")
        near(120.6548001899, e9[399], 1e-6, "ema9@399")
        near(114.5025560552, e200[399], 1e-6, "ema200@399")
        near(73.6252157476, rsi[399], 1e-6, "rsi@399")
        near(2.8174985018, atr[399], 1e-6, "atr@399")
        near(28.9100354347, adx.plusDi[399], 1e-3, "+di@399")
        near(10.8657744272, adx.minusDi[399], 1e-3, "-di@399")
        near(39.6385431618, adx.adx[399], 1e-3, "adx@399")
    }

    @Test
    fun supportResistanceFindsPivots() {
        val n = 120
        val h = DoubleArray(n) { 100 + 5 * sin(it / 6.0) + 1 }
        val l = DoubleArray(n) { 100 + 5 * sin(it / 6.0) - 1 }
        val levels = SupportResistance.levels(h, l, n - 1, 3, 0.5, 300)
        assertTrue(levels.isNotEmpty())
        val (sup, res) = SupportResistance.nearest(levels, 100.0)
        assertNotNull(sup)
        assertNotNull(res)
        assertTrue(sup!! < 100.0 && res!! > 100.0)
    }
}
