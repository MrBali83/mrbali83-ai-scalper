package eu.mrbali83.aiscalper.core.model

import java.math.BigDecimal
import java.math.RoundingMode

/** Candle timeframes supported by the strategy. okxBar = OKX "bar" / channel suffix. */
enum class Timeframe(val okxBar: String, val minutes: Int, val label: String) {
    M1("1m", 1, "1m"),
    M3("3m", 3, "3m"),
    M5("5m", 5, "5m"),
    M15("15m", 15, "15m"),
    H1("1H", 60, "1h");

    val millis: Long get() = minutes * 60_000L

    companion object {
        fun fromOkxBar(bar: String): Timeframe? = entries.firstOrNull { it.okxBar == bar }
    }
}

/** OHLCV candle. openTime in epoch ms (UTC). volume = base currency volume. */
data class Candle(
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closed: Boolean = true,
) {
    fun closeTime(tf: Timeframe): Long = openTime + tf.millis
}

enum class Side { BUY, SELL }

enum class TradingMode(val label: String) {
    PAPER("Paper"),
    DEMO("OKX Demo"),
    LIVE("Live"),
}

enum class StrategyMode(val label: String) {
    CONSERVATIVE("Conservative"),
    BALANCED("Balanced"),
    AGGRESSIVE("Aggressive"),
}

enum class MarketRegime(val label: String) {
    STRONG_BULL("Strong bullish trend"),
    WEAK_BULL("Weak bullish trend"),
    SIDEWAYS("Sideways market"),
    WEAK_BEAR("Weak bearish trend"),
    STRONG_BEAR("Strong bearish trend"),
    HIGH_VOLATILITY("High volatility / dangerous"),
}

/** Top of book plus depth (sum of price*size over the first levels) on each side. */
data class OrderBookTop(
    val bestBid: Double,
    val bestAsk: Double,
    val bidDepthQuote: Double,
    val askDepthQuote: Double,
    val ts: Long,
) {
    val mid: Double get() = (bestBid + bestAsk) / 2.0
    val spreadPct: Double
        get() = if (bestBid > 0 && bestAsk >= bestBid) (bestAsk - bestBid) / mid * 100.0 else Double.MAX_VALUE
}

/** Exchange precision rules for an instrument (OKX lotSz/minSz/tickSz). */
data class InstrumentSpec(
    val instId: String,
    val baseCcy: String,
    val quoteCcy: String,
    val lotSize: Double,
    val minSize: Double,
    val tickSize: Double,
) {
    fun floorQty(qty: Double): Double = Precision.floorToStep(qty, lotSize)
    fun floorPrice(px: Double): Double = Precision.floorToStep(px, tickSize)
    fun ceilPrice(px: Double): Double = Precision.ceilToStep(px, tickSize)

    companion object {
        /** Fallback specs used until the real ones are loaded from OKX /public/instruments. */
        fun fallback(instId: String): InstrumentSpec {
            val base = instId.substringBefore('-')
            val quote = instId.substringAfter('-', "USDT")
            return when (base) {
                "BTC" -> InstrumentSpec(instId, base, quote, 0.00000001, 0.00001, 0.1)
                "ETH" -> InstrumentSpec(instId, base, quote, 0.000001, 0.0001, 0.01)
                "SOL" -> InstrumentSpec(instId, base, quote, 0.000001, 0.001, 0.01)
                "XRP" -> InstrumentSpec(instId, base, quote, 0.000001, 0.1, 0.0001)
                "DOGE" -> InstrumentSpec(instId, base, quote, 0.000001, 1.0, 0.00001)
                else -> InstrumentSpec(instId, base, quote, 0.000001, 0.0001, 0.0001)
            }
        }
    }
}

object Precision {
    fun floorToStep(value: Double, step: Double): Double {
        if (step <= 0.0 || value.isNaN() || value <= 0.0) return if (value.isNaN()) 0.0 else maxOf(value, 0.0)
        val s = BigDecimal.valueOf(step)
        return BigDecimal.valueOf(value).divide(s, 0, RoundingMode.FLOOR).multiply(s).toDouble()
    }

    fun ceilToStep(value: Double, step: Double): Double {
        if (step <= 0.0 || value.isNaN() || value <= 0.0) return if (value.isNaN()) 0.0 else maxOf(value, 0.0)
        val s = BigDecimal.valueOf(step)
        return BigDecimal.valueOf(value).divide(s, 0, RoundingMode.CEILING).multiply(s).toDouble()
    }

    /** Plain decimal string for API payloads (no scientific notation). */
    fun plain(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
}

enum class ExitReason(val label: String) {
    STOP_LOSS("Stop-loss"),
    TAKE_PROFIT("Take-profit"),
    TRAILING_STOP("Trailing stop"),
    BREAK_EVEN("Break-even stop"),
    SIGNAL("Exit signal"),
    TIME_STOP("Time stop"),
    MANUAL("Manual close"),
    EMERGENCY("Emergency stop"),
    RECONCILED("Closed on exchange"),
}

/** An open long position (spot, no leverage). qty = net base quantity actually held. */
data class Position(
    val id: String,
    val instId: String,
    val mode: TradingMode,
    val qty: Double,
    val entryPrice: Double,
    val entryTime: Long,
    val entryFeeQuote: Double,
    val initialStop: Double,
    val stop: Double,
    val takeProfit: Double,
    val highestPrice: Double,
    val strategy: String,
    val entryOrderId: String? = null,
    val protectionId: String? = null,
    val breakEvenApplied: Boolean = false,
    val trailingActive: Boolean = false,
) {
    val riskPerUnit: Double get() = entryPrice - initialStop
    fun notional(price: Double): Double = qty * price
    fun unrealizedPnl(price: Double): Double = (price - entryPrice) * qty
}

data class ClosedTrade(
    val id: String,
    val instId: String,
    val mode: TradingMode,
    val entryPrice: Double,
    val exitPrice: Double,
    val qty: Double,
    val entryTime: Long,
    val exitTime: Long,
    val grossPnl: Double,
    val fees: Double,
    val netPnl: Double,
    val exitReason: ExitReason,
    val strategy: String,
    val rMultiple: Double,
)
