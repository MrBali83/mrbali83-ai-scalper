package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.Precision
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.okx.OkxRegion
import eu.mrbali83.aiscalper.core.okx.OkxSigner
import eu.mrbali83.aiscalper.core.util.CandleSeries
import eu.mrbali83.aiscalper.core.util.Csv
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UtilTest {

    @Test
    fun hmacMatchesRfc4231Vector() {
        // RFC 4231 test case 2 (hex 5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843)
        assertEquals("W9zBRr9gdU5qBCQmCJV1x1oAPwidJzmDnexYuWTsOEM=", OkxSigner.hmacSha256Base64("Jefe", "what do ya want for nothing?"))
    }

    @Test
    fun okxPrehashAndTimestampFormat() {
        assertEquals("2020-12-08T09:08:57.715Z", OkxSigner.timestamp(1_607_418_537_715L))
        assertEquals(
            "2020-12-08T09:08:57.715ZGET/api/v5/account/balance?ccy=BTC",
            OkxSigner.prehash("2020-12-08T09:08:57.715Z", "get", "/api/v5/account/balance?ccy=BTC", ""),
        )
        assertEquals("Gj2hQIVKFcXbiwCak8SmVOu5mxPCizWDdmUAhbx8Z+s=", OkxSigner.wsLoginSign("secret", 1_538_054_050L))
    }

    @Test
    fun regionEndpoints() {
        assertEquals("wss://wseeapap.okx.com:8443/ws/v5/business", OkxRegion.EEA.wsBusiness(demo = true))
        assertEquals("wss://ws.okx.com:8443/ws/v5/public", OkxRegion.GLOBAL.wsPublic(demo = false))
    }

    @Test
    fun precisionRounding() {
        assertEquals(0.12345, Precision.floorToStep(0.123456789, 0.00001), 0.0)
        assertEquals(101.25, Precision.ceilToStep(101.2401, 0.01), 0.0)
        assertEquals("0.00000001", Precision.plain(0.00000001))
        assertEquals("1500", Precision.plain(1500.0))
    }

    @Test
    fun candleSeriesOnlyExposesClosedCandles() {
        val s = CandleSeries(Timeframe.M1)
        val m = 60_000L
        s.seed(listOf(Candle(0, 1.0, 1.0, 1.0, 1.0, 1.0), Candle(m, 2.0, 2.0, 2.0, 2.0, 1.0)))
        assertNull(s.update(Candle(2 * m, 3.0, 3.0, 3.0, 3.0, 1.0, closed = false)))
        assertEquals(2, s.size())
        val closed = s.update(Candle(2 * m, 3.0, 3.5, 3.0, 3.2, 2.0, closed = true))
        assertEquals(3.2, closed!!.close, 0.0)
        assertNull(s.update(Candle(2 * m, 3.0, 3.5, 3.0, 3.2, 2.0, closed = true)), "duplicate confirm ignored")
        // missed confirmation: forming 3m, then 4m starts -> 3m promoted to closed
        s.update(Candle(3 * m, 4.0, 4.0, 4.0, 4.0, 1.0, closed = false))
        val promoted = s.update(Candle(4 * m, 5.0, 5.0, 5.0, 5.0, 1.0, closed = false))
        assertEquals(3 * m, promoted!!.openTime)
        assertNull(s.update(Candle(m, 9.0, 9.0, 9.0, 9.0, 1.0, closed = true)), "stale candle ignored")
        assertEquals(4, s.size())
    }

    @Test
    fun csvEscaping() {
        assertEquals("a,\"b,c\",\"say \"\"hi\"\"\"", Csv.row("a", "b,c", "say \"hi\""))
    }
}
