package eu.mrbali83.aiscalper.engine

import eu.mrbali83.aiscalper.core.backtest.WalkForwardReport
import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.core.engine.HaltReason
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.strategy.Evaluation
import eu.mrbali83.aiscalper.data.AppSettings
import eu.mrbali83.aiscalper.data.EventEntity
import eu.mrbali83.aiscalper.okx.WsState

data class AccountView(
    val equity: Double = 0.0,
    val available: Double = 0.0,
    val invested: Double = 0.0,
    val unrealized: Double = 0.0,
    val realized: Double = 0.0,
    val daily: Double = 0.0,
    val fees: Double = 0.0,
)

data class MarketView(
    val instId: String,
    val last: Double = 0.0,
    val change24h: Double = 0.0,
    val volQuote24h: Double = 0.0,
    val bid: Double = 0.0,
    val ask: Double = 0.0,
    val spreadPct: Double = 0.0,
    val eval: Evaluation? = null,
    val closes: List<Double> = emptyList(),
    val ema9: List<Double> = emptyList(),
    val ema21: List<Double> = emptyList(),
    val updatedAt: Long = 0,
)

data class PositionView(val position: Position, val last: Double, val pnl: Double, val pnlPct: Double)

data class PerfView(
    val today: Double = 0.0,
    val week: Double = 0.0,
    val month: Double = 0.0,
    val winRate: Double = 0.0,
    val profitFactor: Double = 0.0,
    val avgWin: Double = 0.0,
    val avgLoss: Double = 0.0,
    val maxDrawdownPct: Double = 0.0,
    val netProfit: Double = 0.0,
    val sharpe: Double = Double.NaN,
    val trades: Int = 0,
    val fees: Double = 0.0,
)

data class BacktestUi(
    val running: Boolean = false,
    val progress: Float = 0f,
    val stage: String = "",
    val report: WalkForwardReport? = null,
    val error: String? = null,
)

data class UiState(
    val ready: Boolean = false,
    val mode: TradingMode = TradingMode.PAPER,
    val liveArmed: Boolean = false,
    val strategy: StrategyMode = StrategyMode.BALANCED,
    val strategyName: String = "",
    val status: BotStatus = BotStatus.STOPPED,
    val halt: HaltReason = HaltReason.NONE,
    val reviewRequired: Boolean = false,
    val account: AccountView = AccountView(),
    val markets: Map<String, MarketView> = emptyMap(),
    val selected: String = "BTC-USDT",
    val pairs: List<String> = emptyList(),
    val activePairs: List<String> = emptyList(),
    val positions: List<PositionView> = emptyList(),
    val perf: PerfView = PerfView(),
    val trades: List<ClosedTrade> = emptyList(),
    val events: List<EventEntity> = emptyList(),
    val wsPublic: WsState = WsState.DISCONNECTED,
    val wsBusiness: WsState = WsState.DISCONNECTED,
    val exchangeOk: Boolean = false,
    val hasDemoKeys: Boolean = false,
    val hasLiveKeys: Boolean = false,
    val demoKeyMasked: String = "",
    val liveKeyMasked: String = "",
    val lastTrade: String? = null,
    val message: String? = null,
    val signalStrength: Int = 0,
    val settings: AppSettings = AppSettings(),
    val backtest: BacktestUi = BacktestUi(),
    val busy: Boolean = false,
)
