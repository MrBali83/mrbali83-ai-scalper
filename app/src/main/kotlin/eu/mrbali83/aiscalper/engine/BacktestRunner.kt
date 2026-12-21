package eu.mrbali83.aiscalper.engine

import eu.mrbali83.aiscalper.core.backtest.ModeReport
import eu.mrbali83.aiscalper.core.backtest.WalkForward
import eu.mrbali83.aiscalper.core.backtest.WalkForwardReport
import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import eu.mrbali83.aiscalper.okx.OkxParsers
import eu.mrbali83.aiscalper.okx.OkxRest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Downloads OKX history and runs the train/validation/out-of-sample comparison of all modes. */
class BacktestRunner(private val rest: OkxRest) {

    suspend fun history(instId: String, tf: Timeframe, bars: Int, onPage: () -> Unit): List<Candle> {
        val out = LinkedHashMap<Long, Candle>()
        var after: String? = null
        var pages = 0
        while (out.size < bars && pages < 400) {
            pages++
            val p = mutableMapOf("instId" to instId, "bar" to tf.okxBar, "limit" to "100")
            after?.let { p["after"] = it }
            val rows = rest.publicGet("/api/v5/market/history-candles", p)
            val cs = OkxParsers.candles(rows).filter { it.closed }
            if (cs.isEmpty()) break
            cs.forEach { out[it.openTime] = it }
            after = cs.first().openTime.toString()
            onPage()
        }
        return out.values.sortedBy { it.openTime }.takeLast(bars)
    }

    suspend fun run(instId: String, days: Int, risk: RiskConfig, spec: InstrumentSpec, progress: (Float, String) -> Unit): WalkForwardReport {
        val modes = StrategyMode.entries
        val entryTfs = modes.associateWith { StrategyConfig.preset(it, risk).entryTf }
        val tfs = (entryTfs.values + Timeframe.M15 + Timeframe.H1).distinct()
        val need = tfs.associateWith { tf -> days * 1440 / tf.minutes + StrategyConfig.MIN_ENTRY_BARS + 20 }
        val totalPages = need.values.sumOf { (it + 99) / 100 }.coerceAtLeast(1)
        var pages = 0
        val data = HashMap<Timeframe, List<Candle>>()
        for (tf in tfs) {
            data[tf] = history(instId, tf, need.getValue(tf)) {
                pages++
                progress(0.6f * pages / totalPages, "Downloading ${tf.label} history ($pages/$totalPages)")
            }
        }
        val confirm = IndicatorSeries(data.getValue(Timeframe.M15))
        val trend = IndicatorSeries(data.getValue(Timeframe.H1))
        val reports = ArrayList<ModeReport>()
        for ((k, mode) in modes.withIndex()) {
            val entry = IndicatorSeries(data.getValue(entryTfs.getValue(mode)))
            reports += withContext(Dispatchers.Default) {
                WalkForward.runMode(mode, entry, confirm, trend, risk, spec, 0.01) { p ->
                    progress(0.6f + 0.4f * ((k + p).toFloat() / modes.size), "Testing ${mode.label} (${entry.size} bars)")
                }
            }
        }
        return WalkForward.summarize(instId, reports)
    }
}
