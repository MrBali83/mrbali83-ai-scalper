package eu.mrbali83.aiscalper.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.data.AppSettings
import eu.mrbali83.aiscalper.engine.BotRuntime
import eu.mrbali83.aiscalper.engine.UiState
import kotlinx.coroutines.flow.StateFlow

/** Thin MVVM layer over the process-wide BotRuntime (which also serves the foreground service). */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    init {
        BotRuntime.init(app)
    }

    val state: StateFlow<UiState> = BotRuntime.ui

    fun start() = BotRuntime.startBot()
    fun stop() = BotRuntime.stopBot()
    fun pause() = BotRuntime.pauseBot()
    fun resume() = BotRuntime.resumeBot()
    fun closeAll() = BotRuntime.closeAllPositions()
    fun closePosition(id: String) = BotRuntime.closePosition(id)
    fun cancelAll() = BotRuntime.cancelAllOrders()
    fun emergency() = BotRuntime.emergencyStop()
    fun acknowledgeReview() = BotRuntime.acknowledgeReview()
    fun setMode(mode: TradingMode): String? = BotRuntime.setMode(mode)
    fun armLive(): String? = BotRuntime.armLive()
    fun setStrategy(mode: StrategyMode) = BotRuntime.setStrategy(mode)
    fun selectMarket(instId: String) = BotRuntime.selectMarket(instId)
    fun updateSettings(transform: (AppSettings) -> AppSettings) = BotRuntime.updateSettings(transform)
    fun saveKeys(mode: TradingMode, key: String, secret: String, pass: String): String? = BotRuntime.saveCredentials(mode, key, secret, pass)
    fun clearKeys(mode: TradingMode) = BotRuntime.clearCredentials(mode)
    fun testKeys(mode: TradingMode) = BotRuntime.testConnection(mode)
    fun resetPaper(): String? = BotRuntime.resetPaper()
    fun runBacktest(instId: String, days: Int) = BotRuntime.runBacktest(instId, days)
    fun cancelBacktest() = BotRuntime.cancelBacktest()
    fun dismissMessage() = BotRuntime.dismissMessage()
    suspend fun exportCsv(): Uri? = BotRuntime.exportCsv()

    fun disclaimerAccepted(): Boolean = BotRuntime.settings.getState("disclaimer") == "1"
    fun acceptDisclaimer() = BotRuntime.settings.putState("disclaimer", "1")
}
