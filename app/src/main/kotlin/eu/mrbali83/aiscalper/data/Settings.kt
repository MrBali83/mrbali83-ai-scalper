package eu.mrbali83.aiscalper.data

import android.content.Context
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.okx.OkxRegion
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val mode: TradingMode = TradingMode.PAPER,
    val strategyMode: StrategyMode = StrategyMode.BALANCED,
    val region: OkxRegion = OkxRegion.EEA,
    val pairs: List<String> = DEFAULT_PAIRS,
    val enabledPairs: Set<String> = setOf("BTC-USDT", "ETH-USDT", "SOL-USDT"),
    val risk: RiskConfig = RiskConfig(),
    val notifySound: Boolean = true,
    val notifyVibrate: Boolean = true,
    val selectedMarket: String = "BTC-USDT",
) {
    val activePairs: List<String> get() = pairs.filter { it in enabledPairs }

    companion object {
        val DEFAULT_PAIRS = listOf("BTC-USDT", "ETH-USDT", "SOL-USDT", "XRP-USDT", "DOGE-USDT")
    }
}

/** Plain (non-secret) settings in SharedPreferences. API secrets live in CredentialStore. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = state.asStateFlow()
    val current: AppSettings get() = state.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(state.value).let { it.copy(risk = it.risk.sanitized()) }
        save(next)
        state.value = next
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        val r = RiskConfig()
        val pairs = prefs.getString("pairs", null)?.split(',')?.filter { it.isNotBlank() } ?: d.pairs
        val enabled = prefs.getString("enabledPairs", null)?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: d.enabledPairs
        return AppSettings(
            mode = enumOr(prefs.getString("mode", null), d.mode),
            strategyMode = enumOr(prefs.getString("strategyMode", null), d.strategyMode),
            region = enumOr(prefs.getString("region", null), d.region),
            pairs = pairs,
            enabledPairs = enabled,
            notifySound = prefs.getBoolean("notifySound", d.notifySound),
            notifyVibrate = prefs.getBoolean("notifyVibrate", d.notifyVibrate),
            selectedMarket = prefs.getString("selectedMarket", d.selectedMarket) ?: d.selectedMarket,
            risk = RiskConfig(
                startingCapital = dbl("startingCapital", r.startingCapital),
                riskPerTradePct = dbl("riskPerTradePct", r.riskPerTradePct),
                maxOpenPositions = prefs.getInt("maxOpenPositions", r.maxOpenPositions),
                maxDailyLossPct = dbl("maxDailyLossPct", r.maxDailyLossPct),
                maxTotalExposurePct = dbl("maxTotalExposurePct", r.maxTotalExposurePct),
                maxConsecutiveLosses = prefs.getInt("maxConsecutiveLosses", r.maxConsecutiveLosses),
                maxStopLossPct = dbl("maxStopLossPct", r.maxStopLossPct),
                rewardRisk = dbl("rewardRisk", r.rewardRisk),
                trailingEnabled = prefs.getBoolean("trailingEnabled", r.trailingEnabled),
                trailingStartR = dbl("trailingStartR", r.trailingStartR),
                trailingAtrMult = dbl("trailingAtrMult", r.trailingAtrMult),
                breakEvenEnabled = prefs.getBoolean("breakEvenEnabled", r.breakEvenEnabled),
                breakEvenAtR = dbl("breakEvenAtR", r.breakEvenAtR),
                maxOrderSizeQuote = dbl("maxOrderSizeQuote", r.maxOrderSizeQuote),
                maxPositionExposurePct = dbl("maxPositionExposurePct", r.maxPositionExposurePct),
                maxSpreadPct = dbl("maxSpreadPct", r.maxSpreadPct),
                minDepthQuote = dbl("minDepthQuote", r.minDepthQuote),
                maxEntryAtrPct = dbl("maxEntryAtrPct", r.maxEntryAtrPct),
                anomalyMovePct = dbl("anomalyMovePct", r.anomalyMovePct),
                minRewardToCostRatio = dbl("minRewardToCostRatio", r.minRewardToCostRatio),
                dailyProfitTargetPct = dbl("dailyProfitTargetPct", r.dailyProfitTargetPct),
                stopAtDailyTarget = prefs.getBoolean("stopAtDailyTarget", r.stopAtDailyTarget),
                minEntryScore = prefs.getInt("minEntryScore", r.minEntryScore),
                takerFeePct = dbl("takerFeePct", r.takerFeePct),
                makerFeePct = dbl("makerFeePct", r.makerFeePct),
                slippagePct = dbl("slippagePct", r.slippagePct),
            ).sanitized(),
        )
    }

    private fun save(s: AppSettings) {
        val r = s.risk
        prefs.edit()
            .putString("mode", s.mode.name)
            .putString("strategyMode", s.strategyMode.name)
            .putString("region", s.region.name)
            .putString("pairs", s.pairs.joinToString(","))
            .putString("enabledPairs", s.enabledPairs.joinToString(","))
            .putBoolean("notifySound", s.notifySound)
            .putBoolean("notifyVibrate", s.notifyVibrate)
            .putString("selectedMarket", s.selectedMarket)
            .putString("startingCapital", r.startingCapital.toString())
            .putString("riskPerTradePct", r.riskPerTradePct.toString())
            .putInt("maxOpenPositions", r.maxOpenPositions)
            .putString("maxDailyLossPct", r.maxDailyLossPct.toString())
            .putString("maxTotalExposurePct", r.maxTotalExposurePct.toString())
            .putInt("maxConsecutiveLosses", r.maxConsecutiveLosses)
            .putString("maxStopLossPct", r.maxStopLossPct.toString())
            .putString("rewardRisk", r.rewardRisk.toString())
            .putBoolean("trailingEnabled", r.trailingEnabled)
            .putString("trailingStartR", r.trailingStartR.toString())
            .putString("trailingAtrMult", r.trailingAtrMult.toString())
            .putBoolean("breakEvenEnabled", r.breakEvenEnabled)
            .putString("breakEvenAtR", r.breakEvenAtR.toString())
            .putString("maxOrderSizeQuote", r.maxOrderSizeQuote.toString())
            .putString("maxPositionExposurePct", r.maxPositionExposurePct.toString())
            .putString("maxSpreadPct", r.maxSpreadPct.toString())
            .putString("minDepthQuote", r.minDepthQuote.toString())
            .putString("maxEntryAtrPct", r.maxEntryAtrPct.toString())
            .putString("anomalyMovePct", r.anomalyMovePct.toString())
            .putString("minRewardToCostRatio", r.minRewardToCostRatio.toString())
            .putString("dailyProfitTargetPct", r.dailyProfitTargetPct.toString())
            .putBoolean("stopAtDailyTarget", r.stopAtDailyTarget)
            .putInt("minEntryScore", r.minEntryScore)
            .putString("takerFeePct", r.takerFeePct.toString())
            .putString("makerFeePct", r.makerFeePct.toString())
            .putString("slippagePct", r.slippagePct.toString())
            .apply()
    }

    private fun dbl(key: String, def: Double): Double = prefs.getString(key, null)?.toDoubleOrNull() ?: def

    private inline fun <reified E : Enum<E>> enumOr(name: String?, def: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: def

    // ---- small persisted runtime state (daily risk counters, paper account) ----
    fun putState(key: String, value: String) = prefs.edit().putString("state.$key", value).apply()
    fun getState(key: String): String? = prefs.getString("state.$key", null)
}
