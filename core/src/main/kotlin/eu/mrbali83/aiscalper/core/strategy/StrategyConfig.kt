package eu.mrbali83.aiscalper.core.strategy

import eu.mrbali83.aiscalper.core.model.MarketRegime
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.risk.RiskConfig

/** Parameters of the multi-indicator trend-scalping strategy for one trading mode. */
data class StrategyConfig(
    val mode: StrategyMode,
    val entryTf: Timeframe,
    val confirmTf: Timeframe = Timeframe.M15,
    val trendTf: Timeframe = Timeframe.H1,
    val minEntryScore: Int,
    /** At least this many of the 8 core conditions must be true ("never a single indicator"). */
    val minConditions: Int,
    /** Bearish (SELL) score that closes an open long. */
    val exitScore: Int,
    val atrStopMult: Double,
    val rewardRisk: Double,
    /** Multiplier on the user's risk-per-trade (never > 1.0). */
    val riskMultiplier: Double,
    val allowedRegimes: Set<MarketRegime>,
    val rsiMin: Double,
    val rsiMax: Double,
    val rsiOverbought: Double,
    val adxMin: Double,
    val volumeRatioMin: Double,
    val crossLookback: Int,
    val maxHoldMinutes: Int,
) {
    val name: String get() = "Trend Scalper ${mode.label} (${entryTf.label})"

    companion object {
        /** Minimum closed candles needed on each timeframe before signals are produced. */
        const val MIN_ENTRY_BARS = 210
        const val MIN_CONFIRM_BARS = 80
        const val MIN_TREND_BARS = 60

        fun preset(mode: StrategyMode, risk: RiskConfig = RiskConfig()): StrategyConfig {
            val base = risk.minEntryScore
            return when (mode) {
                StrategyMode.CONSERVATIVE -> StrategyConfig(
                    mode = mode, entryTf = Timeframe.M5,
                    minEntryScore = maxOf(base, 80).coerceAtMost(100), minConditions = 6, exitScore = 60,
                    atrStopMult = 1.8, rewardRisk = maxOf(risk.rewardRisk, 1.8), riskMultiplier = 0.6,
                    allowedRegimes = setOf(MarketRegime.STRONG_BULL, MarketRegime.WEAK_BULL),
                    rsiMin = 52.0, rsiMax = 68.0, rsiOverbought = 72.0, adxMin = 22.0, volumeRatioMin = 1.2,
                    crossLookback = 3, maxHoldMinutes = 360,
                )
                StrategyMode.BALANCED -> StrategyConfig(
                    mode = mode, entryTf = Timeframe.M3,
                    minEntryScore = base, minConditions = 5, exitScore = 65,
                    atrStopMult = 1.5, rewardRisk = risk.rewardRisk, riskMultiplier = 1.0,
                    allowedRegimes = setOf(MarketRegime.STRONG_BULL, MarketRegime.WEAK_BULL),
                    rsiMin = 50.0, rsiMax = 70.0, rsiOverbought = 75.0, adxMin = 20.0, volumeRatioMin = 1.1,
                    crossLookback = 3, maxHoldMinutes = 240,
                )
                StrategyMode.AGGRESSIVE -> StrategyConfig(
                    mode = mode, entryTf = Timeframe.M1,
                    minEntryScore = maxOf(base - 5, 65), minConditions = 5, exitScore = 70,
                    atrStopMult = 1.2, rewardRisk = risk.rewardRisk, riskMultiplier = 1.0,
                    allowedRegimes = setOf(MarketRegime.STRONG_BULL, MarketRegime.WEAK_BULL, MarketRegime.SIDEWAYS),
                    rsiMin = 48.0, rsiMax = 72.0, rsiOverbought = 78.0, adxMin = 18.0, volumeRatioMin = 1.0,
                    crossLookback = 4, maxHoldMinutes = 120,
                )
            }
        }
    }
}
