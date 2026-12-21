package eu.mrbali83.aiscalper.core.risk

/** All user-configurable risk limits. Defaults follow the project spec. */
data class RiskConfig(
    val startingCapital: Double = 1000.0,
    val riskPerTradePct: Double = 0.5,
    val maxOpenPositions: Int = 3,
    val maxDailyLossPct: Double = 2.0,
    val maxTotalExposurePct: Double = 30.0,
    val maxConsecutiveLosses: Int = 3,
    /** Hard cap on stop distance as % of entry ("configurable maximum loss"). */
    val maxStopLossPct: Double = 2.0,
    /** Take-profit in R multiples (default 1.5R). */
    val rewardRisk: Double = 1.5,
    val trailingEnabled: Boolean = true,
    val trailingStartR: Double = 1.0,
    val trailingAtrMult: Double = 1.0,
    val breakEvenEnabled: Boolean = true,
    val breakEvenAtR: Double = 0.8,
    /** Maximum notional per order in quote currency (USDT). */
    val maxOrderSizeQuote: Double = 300.0,
    /** Maximum notional per position as % of equity. */
    val maxPositionExposurePct: Double = 15.0,
    val maxSpreadPct: Double = 0.05,
    /** Minimum order book depth (quote currency, top 5 levels) on each side. */
    val minDepthQuote: Double = 5_000.0,
    /** Volatility protection on the entry timeframe: skip if ATR% is above this. */
    val maxEntryAtrPct: Double = 1.5,
    /** Market anomaly protection: skip if the last entry-timeframe bar moved more than this %. */
    val anomalyMovePct: Double = 3.0,
    /** API disconnection protection: skip entries if market data is older than this. */
    val staleDataMs: Long = 15_000,
    /** Fee awareness: take-profit distance must be >= this multiple of round-trip costs. */
    val minRewardToCostRatio: Double = 2.0,
    val dailyProfitTargetPct: Double = 3.0,
    val stopAtDailyTarget: Boolean = false,
    /** Default minimum entry score (0-100). */
    val minEntryScore: Int = 75,
    val takerFeePct: Double = 0.10,
    val makerFeePct: Double = 0.08,
    val slippagePct: Double = 0.02,
    /** Minimum order value accepted (quote currency). */
    val minNotionalQuote: Double = 5.0,
) {
    /** Validates and clamps values coming from the settings screen. */
    fun sanitized(): RiskConfig = copy(
        startingCapital = startingCapital.coerceIn(10.0, 10_000_000.0),
        riskPerTradePct = riskPerTradePct.coerceIn(0.05, 2.0),
        maxOpenPositions = maxOpenPositions.coerceIn(1, 10),
        maxDailyLossPct = maxDailyLossPct.coerceIn(0.5, 10.0),
        maxTotalExposurePct = maxTotalExposurePct.coerceIn(1.0, 100.0),
        maxConsecutiveLosses = maxConsecutiveLosses.coerceIn(1, 10),
        maxStopLossPct = maxStopLossPct.coerceIn(0.1, 10.0),
        rewardRisk = rewardRisk.coerceIn(0.5, 5.0),
        trailingStartR = trailingStartR.coerceIn(0.3, 5.0),
        trailingAtrMult = trailingAtrMult.coerceIn(0.3, 5.0),
        breakEvenAtR = breakEvenAtR.coerceIn(0.3, 5.0),
        maxOrderSizeQuote = maxOrderSizeQuote.coerceIn(5.0, 1_000_000.0),
        maxPositionExposurePct = maxPositionExposurePct.coerceIn(1.0, 100.0),
        maxSpreadPct = maxSpreadPct.coerceIn(0.005, 1.0),
        minDepthQuote = minDepthQuote.coerceIn(0.0, 10_000_000.0),
        maxEntryAtrPct = maxEntryAtrPct.coerceIn(0.05, 10.0),
        anomalyMovePct = anomalyMovePct.coerceIn(0.2, 20.0),
        minRewardToCostRatio = minRewardToCostRatio.coerceIn(0.0, 10.0),
        dailyProfitTargetPct = dailyProfitTargetPct.coerceIn(0.1, 100.0),
        minEntryScore = minEntryScore.coerceIn(50, 100),
        takerFeePct = takerFeePct.coerceIn(0.0, 1.0),
        makerFeePct = makerFeePct.coerceIn(-0.1, 1.0),
        slippagePct = slippagePct.coerceIn(0.0, 1.0),
    )

    /** Round-trip trading cost in % of price (entry + exit fees, slippage both sides, spread). */
    fun roundTripCostPct(spreadPct: Double, makerEntry: Boolean = false): Double =
        (if (makerEntry) makerFeePct else takerFeePct) + takerFeePct + 2 * slippagePct + spreadPct
}
