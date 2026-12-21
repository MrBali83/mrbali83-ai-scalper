package eu.mrbali83.aiscalper.engine

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import eu.mrbali83.aiscalper.core.backtest.MetricsCalculator
import eu.mrbali83.aiscalper.core.backtest.Performance
import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.core.engine.CoreAction
import eu.mrbali83.aiscalper.core.engine.EntryContext
import eu.mrbali83.aiscalper.core.engine.NotifyKind
import eu.mrbali83.aiscalper.core.engine.TradingCore
import eu.mrbali83.aiscalper.core.engine.Wallet
import eu.mrbali83.aiscalper.core.execution.Broker
import eu.mrbali83.aiscalper.core.execution.ClientOrderIdGenerator
import eu.mrbali83.aiscalper.core.execution.ExecState
import eu.mrbali83.aiscalper.core.execution.FeeModel
import eu.mrbali83.aiscalper.core.execution.FillOutcome
import eu.mrbali83.aiscalper.core.execution.OrderExecutor
import eu.mrbali83.aiscalper.core.execution.OrderRequest
import eu.mrbali83.aiscalper.core.execution.OrderType
import eu.mrbali83.aiscalper.core.execution.PaperBroker
import eu.mrbali83.aiscalper.core.execution.ProtectionState
import eu.mrbali83.aiscalper.core.execution.ProtectionStatus
import eu.mrbali83.aiscalper.core.execution.VerifiedFill
import eu.mrbali83.aiscalper.core.indicators.IndicatorSeries
import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.Precision
import eu.mrbali83.aiscalper.core.model.Side
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.Timeframe
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.core.risk.RiskManager
import eu.mrbali83.aiscalper.core.risk.StopManager
import eu.mrbali83.aiscalper.core.strategy.Decision
import eu.mrbali83.aiscalper.core.strategy.Evaluation
import eu.mrbali83.aiscalper.core.strategy.SignalEngine
import eu.mrbali83.aiscalper.core.strategy.SignalInput
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import eu.mrbali83.aiscalper.core.util.Csv
import eu.mrbali83.aiscalper.data.AppDb
import eu.mrbali83.aiscalper.data.AppSettings
import eu.mrbali83.aiscalper.data.CandleEntity
import eu.mrbali83.aiscalper.data.EventEntity
import eu.mrbali83.aiscalper.data.OrderEntity
import eu.mrbali83.aiscalper.data.PaperBalanceEntity
import eu.mrbali83.aiscalper.data.PositionEntity
import eu.mrbali83.aiscalper.data.SettingsStore
import eu.mrbali83.aiscalper.data.SignalEntity
import eu.mrbali83.aiscalper.data.SnapshotEntity
import eu.mrbali83.aiscalper.data.TradeEntity
import eu.mrbali83.aiscalper.notify.Notifier
import eu.mrbali83.aiscalper.okx.OkxBroker
import eu.mrbali83.aiscalper.okx.OkxParsers
import eu.mrbali83.aiscalper.okx.OkxRest
import eu.mrbali83.aiscalper.okx.WsState
import eu.mrbali83.aiscalper.security.ApiCredentials
import eu.mrbali83.aiscalper.security.CredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Process-wide trading runtime: wires market data, the platform-independent TradingCore, the
 * broker (paper / OKX demo / OKX live), persistence and notifications. All exchange-changing
 * work is serialised through one mutex so orders can never race each other.
 */
object BotRuntime : MarketData.Listener {
    lateinit var db: AppDb
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var creds: CredentialStore
        private set
    lateinit var notifier: Notifier
        private set
    private lateinit var app: Context

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
    private val market by lazy { MarketData(http, scope, this) }

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    @Volatile private var core: TradingCore = TradingCore(RiskManager(RiskConfig()))
    @Volatile private var broker: Broker? = null
    @Volatile private var paper: PaperBroker? = null
    @Volatile private var okx: OkxBroker? = null
    @Volatile private var executor: OrderExecutor? = null
    @Volatile private var activeMode = TradingMode.PAPER
    @Volatile private var exchangeVerified = false
    @Volatile private var apiOk = false
    @Volatile private var liveArmed = false
    @Volatile private var wallet = Wallet(0.0, 0.0)
    @Volatile private var busy = false
    @Volatile private var message: String? = null
    @Volatile private var dirty = true
    @Volatile private var initialized = false
    @Volatile private var disconnectNotified = false
    @Volatile private var demoKey: String? = null
    @Volatile private var liveKey: String? = null

    private val ids = ClientOrderIdGenerator()
    private val specs = ConcurrentHashMap<String, InstrumentSpec>()
    private val evals = ConcurrentHashMap<String, Evaluation>()
    private val charts = ConcurrentHashMap<String, Triple<List<Double>, List<Double>, List<Double>>>()
    private val atrByInst = ConcurrentHashMap<String, Double>()
    private val confirmedStops = ConcurrentHashMap<String, Pair<Double, Long>>()
    private val lastPositionSave = ConcurrentHashMap<String, Long>()
    private val unknownEntries = ConcurrentHashMap<String, CoreAction.OpenLong>()
    private val unknownExits = ConcurrentHashMap<String, CoreAction.CloseLong>()
    private val evaluating = ConcurrentHashMap.newKeySet<String>()
    private val lastErrorLog = ConcurrentHashMap<String, Long>()
    private val actions = Channel<List<CoreAction>>(Channel.UNLIMITED)
    private val execMutex = Mutex()
    private val modeMutex = Mutex()

    @Volatile private var modeTrades: List<ClosedTrade> = emptyList()
    @Volatile private var recentTrades: List<ClosedTrade> = emptyList()
    @Volatile private var recentEvents: List<EventEntity> = emptyList()
    @Volatile private var perfCache: PerfView = PerfView()
    @Volatile private var perfKey = ""
    @Volatile private var backtest = BacktestUi()
    private var backtestJob: Job? = null

    // ------------------------------------------------------------------ lifecycle

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        app = context.applicationContext
        db = AppDb.create(app)
        settings = SettingsStore(app)
        creds = CredentialStore(app)
        notifier = Notifier(app).also { it.ensureChannels() }
        initialized = true
        refreshKeyFlags()
        scope.launch { actionLoop() }
        scope.launch {
            db.trades().recent(200).collect { list ->
                recentTrades = list.map { it.toModel() }
                reloadModeTrades()
                dirty = true
            }
        }
        scope.launch { db.events().recent(300).collect { recentEvents = it; dirty = true } }
        scope.launch { uiLoop() }
        scope.launch { accountLoop() }
        scope.launch { protectionLoop() }
        scope.launch { housekeepingLoop() }
        scope.launch { configureMode(settings.current.mode, initial = true) }
    }

    private suspend fun configureMode(mode: TradingMode, initial: Boolean = false) = modeMutex.withLock {
        val s = settings.current
        market.stop()
        market.clearData()
        evals.clear(); charts.clear(); atrByInst.clear(); confirmedStops.clear()
        unknownEntries.clear(); unknownExits.clear()
        exchangeVerified = false
        apiOk = false
        if (initial || mode != TradingMode.LIVE) liveArmed = false

        val c = TradingCore(RiskManager(s.risk), zone = ZoneId.systemDefault())
        val saved = db.positions().forMode(mode.name).map { it.toModel() }
        val d = loadDaily(mode)
        c.restore(saved, d.consecutiveLosses, d.realizedToday, d.feesToday, d.tradesToday, d.dayStartEquity, d.day, d.reviewRequired)
        core = c
        activeMode = mode

        when (mode) {
            TradingMode.PAPER -> {
                val stored = db.paper().all()
                val bal = stored.associate { it.ccy to it.amount }.ifEmpty { mapOf("USDT" to s.risk.startingCapital) }
                val pb = PaperBroker(bal, FeeModel(s.risk.makerFeePct, s.risk.takerFeePct), s.risk.slippagePct, { inst -> market.books[inst] ?: tickerBook(inst) })
                paper = pb
                okx = null
                broker = pb
                exchangeVerified = true
                apiOk = true
                if (stored.isEmpty()) savePaper()
            }
            TradingMode.DEMO, TradingMode.LIVE -> {
                paper = null
                val cr = creds.load(mode)
                if (cr == null) {
                    okx = null
                    broker = null
                    log("BOT", "WARN", "No ${mode.label} API keys yet – add them in Settings")
                } else {
                    val ob = OkxBroker(OkxRest(http, s.region, mode == TradingMode.DEMO, cr), mode)
                    okx = ob
                    broker = ob
                }
            }
        }
        executor = broker?.let { OrderExecutor(it) }
        reloadModeTrades()
        val pairs = s.activePairs.ifEmpty { listOf(s.selectedMarket) }
        market.start(s.region, mode == TradingMode.DEMO, (pairs + core.positions().map { it.instId }).distinct())
        scope.launch {
            loadSpecs(pairs)
            if (okx != null) verifyExchange() else refreshAccount()
        }
        dirty = true
    }

    // ------------------------------------------------------------------ commands (UI)

    fun startBot() {
        scope.launch {
            val s = settings.current
            val err = when {
                s.mode == TradingMode.LIVE && !liveArmed -> "Confirm LIVE trading first (Control → Live)"
                broker == null -> "Add your ${s.mode.label} API keys in Settings first"
                s.activePairs.isEmpty() -> "Enable at least one trading pair in Settings"
                else -> null
            }
            if (err != null) { say(err); return@launch }
            if (okx != null) {
                say("Checking exchange connection…")
                if (!verifyExchange()) { say("Exchange check failed – see the Events log"); return@launch }
            } else {
                refreshAccount()
            }
            handleSimple(core.start(wallet.equity))
            saveDaily()
            rebuildUi()
            if (!TradingService.start(app)) log("BOT", "WARN", "Background service could not start – keep the app open")
            say(null)
        }
    }

    fun stopBot() = dispatch(core.stop())
    fun pauseBot() = dispatch(core.pause())
    fun resumeBot() = dispatch(core.resume())
    fun acknowledgeReview() = dispatch(core.acknowledgeReview())
    fun closeAllPositions() = dispatch(core.closeAll(ExitReason.MANUAL))

    fun closePosition(positionId: String) {
        core.closePosition(positionId, ExitReason.MANUAL)?.let { dispatch(listOf(it)) }
    }

    fun emergencyStop() {
        dispatch(core.emergencyStop())
        scope.launch { cancelOpenOrders() }
    }

    fun cancelAllOrders() {
        scope.launch { cancelOpenOrders() }
    }

    /** Switch trading mode. LIVE additionally requires armLive() after the double confirmation. */
    fun setMode(mode: TradingMode): String? {
        val st = core.state().status
        if (st == BotStatus.RUNNING || st == BotStatus.PAUSED) return "Stop the bot before switching mode"
        if (mode == TradingMode.LIVE && !liveArmed) return "Live mode needs the double confirmation"
        settings.update { it.copy(mode = mode) }
        if (mode != TradingMode.LIVE) liveArmed = false
        scope.launch { configureMode(mode) }
        return null
    }

    /** Called only after the user confirmed LIVE twice. Never persisted across restarts. */
    fun armLive(): String? {
        liveArmed = true
        val err = setMode(TradingMode.LIVE)
        if (err != null) liveArmed = false
        return err
    }

    fun setStrategy(mode: StrategyMode) {
        settings.update { it.copy(strategyMode = mode) }
        evals.clear()
        dirty = true
    }

    fun selectMarket(instId: String) {
        settings.update { it.copy(selectedMarket = instId) }
        dirty = true
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = settings.current
        settings.update(transform)
        val after = settings.current
        core.risk.cfg = after.risk
        val running = core.state().status.let { it == BotStatus.RUNNING || it == BotStatus.PAUSED }
        when {
            before.region != after.region && !running -> scope.launch { configureMode(activeMode) }
            before.region != after.region -> say("Region change applies after STOP and START")
            before.activePairs != after.activePairs -> scope.launch { restartMarket() }
        }
        dirty = true
    }

    fun saveCredentials(mode: TradingMode, key: String, secret: String, passphrase: String): String? {
        val c = ApiCredentials(key.trim(), secret.trim(), passphrase)
        if (!c.isComplete) return "API key, secret key and passphrase are all required"
        creds.save(mode, c)
        refreshKeyFlags()
        val running = core.state().status.let { it == BotStatus.RUNNING || it == BotStatus.PAUSED }
        if (mode == activeMode && !running) scope.launch { configureMode(mode) }
        log("SECURITY", "INFO", "${mode.label} API keys saved (encrypted with Android Keystore)")
        return null
    }

    fun clearCredentials(mode: TradingMode) {
        creds.clear(mode)
        refreshKeyFlags()
        log("SECURITY", "INFO", "${mode.label} API keys deleted")
        dirty = true
    }

    fun testConnection(mode: TradingMode) {
        scope.launch {
            val cr = creds.load(mode) ?: run { say("No ${mode.label} keys saved"); return@launch }
            say("Testing ${mode.label} connection…")
            val ob = OkxBroker(OkxRest(http, settings.current.region, mode == TradingMode.DEMO, cr), mode)
            val result = try {
                ob.rest.syncTime()
                val b = ob.balances()
                "${mode.label} ✓ connected · ${fmt(b["USDT"]?.available ?: 0.0)} USDT available"
            } catch (e: Exception) {
                "${mode.label} ✗ ${e.message}"
            }
            say(result)
            log("API", if (result.contains("✓")) "INFO" else "ERROR", result)
        }
    }

    fun resetPaper(): String? {
        val st = core.state().status
        if (st == BotStatus.RUNNING || st == BotStatus.PAUSED) return "Stop the bot first"
        scope.launch {
            val cap = settings.current.risk.startingCapital
            db.positions().clearMode(TradingMode.PAPER.name)
            db.paper().clear()
            db.paper().upsertAll(listOf(PaperBalanceEntity("USDT", cap)))
            settings.putState("daily.PAPER", "")
            if (activeMode == TradingMode.PAPER) configureMode(TradingMode.PAPER)
            log("BOT", "INFO", "Paper account reset to ${fmt(cap)} USDT")
        }
        return null
    }

    fun dismissMessage() = say(null)

    suspend fun exportCsv(): Uri? = withContext(Dispatchers.IO) {
        val trades = db.trades().all().map { it.toModel() }
        val dir = File(app.cacheDir, "exports").apply { mkdirs() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"))
        val f = File(dir, "MRBALI83_trades_$stamp.csv")
        val zone = ZoneId.systemDefault()
        val tf = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        fun t(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).format(tf)
        f.bufferedWriter().use { w ->
            w.write(Csv.row("Pair", "Mode", "Strategy", "Entry time", "Exit time", "Entry price", "Exit price", "Size", "Gross P&L", "Fees", "Net P&L", "R multiple", "Exit reason"))
            w.newLine()
            for (x in trades) {
                w.write(Csv.row(x.instId, x.mode.label, x.strategy, t(x.entryTime), t(x.exitTime), x.entryPrice, x.exitPrice, x.qty, r2(x.grossPnl), r2(x.fees), r2(x.netPnl), r2(x.rMultiple), x.exitReason.label))
                w.newLine()
            }
            w.newLine()
            for (m in TradingMode.entries) {
                val list = trades.filter { it.mode == m }
                if (list.isEmpty()) continue
                val k = MetricsCalculator.compute(settings.current.risk.startingCapital, list, emptyList(), zone)
                w.write(Csv.row("Summary ${m.label}", "trades ${k.trades}", "win rate ${r2(k.winRate)}%", "profit factor ${r2(k.profitFactor)}", "net ${r2(k.netProfit)}", "fees ${r2(k.totalFees)}", "max DD ${r2(k.maxDrawdownPct)}%"))
                w.newLine()
            }
        }
        FileProvider.getUriForFile(app, app.packageName + ".files", f)
    }

    fun runBacktest(instId: String, days: Int) {
        if (backtest.running) return
        backtestJob = scope.launch {
            backtest = BacktestUi(running = true, stage = "Downloading history…")
            dirty = true
            try {
                val s = settings.current
                val spec = specs[instId] ?: fetchSpec(instId) ?: InstrumentSpec.fallback(instId)
                val runner = BacktestRunner(OkxRest(http, s.region, false, null))
                val report = runner.run(instId, days, s.risk, spec) { p, stage ->
                    backtest = backtest.copy(progress = p, stage = stage)
                    dirty = true
                }
                backtest = BacktestUi(running = false, progress = 1f, stage = "Done", report = report)
                log("BACKTEST", "INFO", report.summary)
            } catch (e: CancellationException) {
                backtest = BacktestUi()
                throw e
            } catch (e: Exception) {
                backtest = BacktestUi(error = "Backtest failed: ${e.message}")
            }
            dirty = true
        }
    }

    fun cancelBacktest() {
        backtestJob?.cancel()
        backtest = BacktestUi()
        dirty = true
    }

    // ------------------------------------------------------------------ market events

    override fun onCandleClosed(instId: String, tf: Timeframe, candle: Candle) {
        val s = settings.current
        val strat = StrategyConfig.preset(s.strategyMode, s.risk)
        if (tf != strat.entryTf) return
        scope.launch {
            evaluate(instId, strat, s)
            db.candles().upsert(CandleEntity(instId, tf.okxBar, candle.openTime, candle.open, candle.high, candle.low, candle.close, candle.volume))
        }
    }

    override fun onTicker(t: TickerInfo) {
        dirty = true
        if (!evals.containsKey(t.instId) && evaluating.add(t.instId)) {
            scope.launch {
                try {
                    val s = settings.current
                    evaluate(t.instId, StrategyConfig.preset(s.strategyMode, s.risk), s)
                } finally {
                    evaluating.remove(t.instId)
                }
            }
        }
        val b = broker ?: return
        val managed = !b.supportsExchangeProtection
        val price = if (managed) t.bid.takeIf { it > 0 } ?: t.last else t.last
        val atr = atrByInst[t.instId] ?: Double.NaN
        dispatch(core.onPrice(t.instId, price, atr, specFor(t.instId).tickSize, managed))
    }

    override fun onBook(instId: String, book: OrderBookTop) {
        paper?.onBook(instId, book)
    }

    override fun onWsState(name: String, state: WsState) {
        dirty = true
        val running = core.state().status == BotStatus.RUNNING
        if (state == WsState.DISCONNECTED && running && !disconnectNotified) {
            disconnectNotified = true
            notifyUser(CoreAction.Notify(NotifyKind.API_DISCONNECTED, "Market data disconnected", "Reconnecting… no new trades until live data is back."))
        }
        if (market.publicState == WsState.CONNECTED && market.businessState == WsState.CONNECTED && disconnectNotified) {
            disconnectNotified = false
            log("API", "INFO", "Market data reconnected")
            if (okx != null) scope.launch { runCatching { reconcile() } }
        }
    }

    override fun onMarketError(msg: String) = log("API", "ERROR", msg)

    private fun evaluate(instId: String, strat: StrategyConfig, s: AppSettings) {
        val entry = market.series(instId, strat.entryTf).closedCandles()
        val confirm = market.series(instId, strat.confirmTf).closedCandles()
        val trend = market.series(instId, strat.trendTf).closedCandles()
        if (entry.size < 30 || confirm.size < 30) return
        val es = IndicatorSeries(entry)
        val cs = IndicatorSeries(confirm)
        val ts = IndicatorSeries(trend)
        val book = market.books[instId]
        val hasPos = core.positionFor(instId) != null
        val ev = SignalEngine(strat, s.risk).evaluate(SignalInput(instId, es, es.lastIndex, cs, cs.lastIndex, ts, ts.lastIndex, book, 0.01, hasPos))
        evals[instId] = ev
        ev.indicators?.atr?.let { if (!it.isNaN()) atrByInst[instId] = it }
        charts[instId] = Triple(es.close.takeLast(90), es.ema9.takeLast(90), es.ema21.takeLast(90))
        dirty = true
        if (ev.decision == Decision.ENTER_LONG || ev.decision == Decision.EXIT_LONG || ev.buy.total >= 60) {
            scope.launch {
                db.signals().insert(
                    SignalEntity(
                        ts = ev.time, instId = instId, timeframe = strat.entryTf.label, price = ev.price,
                        buyScore = ev.buy.total, sellScore = ev.sell.total, regime = ev.analysis?.regime?.label ?: "-",
                        decision = ev.decision.name, reasons = ev.reasons.joinToString("; "),
                    ),
                )
            }
        }
        val ask = book?.bestAsk ?: market.tickers[instId]?.ask?.takeIf { it > 0 } ?: ev.price
        val spread = book?.spreadPct ?: 1.0 // unknown spread is treated as too wide
        val ctx = EntryContext(specFor(instId), ask, spread, dataAge(instId), connectedForTrading(), strat)
        dispatch(core.onEvaluation(ev, wallet, ctx))
    }

    private fun dataAge(instId: String): Long = System.currentTimeMillis() - (market.lastUpdate[instId] ?: 0L)

    private fun connectedForTrading(): Boolean =
        exchangeVerified && apiOk && market.publicState == WsState.CONNECTED && market.businessState == WsState.CONNECTED

    private fun tickerBook(instId: String): OrderBookTop? =
        market.tickers[instId]?.takeIf { it.bid > 0 && it.ask > 0 }?.let { OrderBookTop(it.bid, it.ask, 0.0, 0.0, it.ts) }

    private fun specFor(instId: String): InstrumentSpec = specs[instId] ?: InstrumentSpec.fallback(instId)

    // ------------------------------------------------------------------ action execution

    private fun dispatch(list: List<CoreAction>) {
        if (list.isNotEmpty()) actions.trySend(list)
    }

    private suspend fun actionLoop() {
        for (batch in actions) {
            busy = true
            for (a in batch) {
                try {
                    execMutex.withLock { handle(a) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("BOT", "ERROR", "${a::class.simpleName} failed: ${e.message}")
                }
            }
            busy = false
            saveDaily()
            dirty = true
        }
    }

    private suspend fun handle(a: CoreAction) {
        when (a) {
            is CoreAction.Log -> log(a.category, a.level, a.message)
            is CoreAction.Notify -> notifyUser(a)
            is CoreAction.OpenLong -> executeOpen(a)
            is CoreAction.CloseLong -> executeClose(a)
            is CoreAction.MoveStop -> executeMoveStop(a)
        }
    }

    /** Logs/notifications returned by the core are handled inline; anything else is queued. */
    private fun handleSimple(list: List<CoreAction>) {
        for (a in list) when (a) {
            is CoreAction.Log -> log(a.category, a.level, a.message)
            is CoreAction.Notify -> notifyUser(a)
            else -> dispatch(listOf(a))
        }
    }

    private fun failFill(msg: String) = VerifiedFill(FillOutcome.REJECTED, null, 0.0, 0.0, 0.0, 0.0, msg)

    private suspend fun executeOpen(a: CoreAction.OpenLong) {
        val b = broker
        val ex = executor
        val spec = specFor(a.instId)
        if (b == null || ex == null) {
            handleSimple(core.onEntryResult(a, failFill("No exchange connection"), spec, activeMode).second)
            return
        }
        val fill = try {
            ex.execute(OrderRequest(a.instId, Side.BUY, OrderType.MARKET, a.qty, null, a.clientOrderId), spec.baseCcy)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VerifiedFill(FillOutcome.UNKNOWN, null, 0.0, 0.0, 0.0, 0.0, "Execution error: ${e.message}")
        }
        recordOrder(a.clientOrderId, a.instId, "BUY", "ENTRY", a.qty, fill)
        if (fill.outcome == FillOutcome.UNKNOWN) unknownEntries[a.instId] = a
        val (pos, acts) = core.onEntryResult(a, fill, spec, activeMode)
        handleSimple(acts)
        if (pos == null) return
        db.positions().upsert(PositionEntity.from(pos))
        if (b.supportsExchangeProtection) protect(pos, allowEmergencyClose = true) else savePaper()
    }

    /** Places the exchange OCO (stop-loss + take-profit). A position is never left unprotected. */
    private suspend fun protect(pos: Position, allowEmergencyClose: Boolean): Boolean {
        val b = broker ?: return false
        val spec = specFor(pos.instId)
        val qty = spec.floorQty(pos.qty)
        var ack = b.placeProtection(pos.instId, qty, pos.stop, pos.takeProfit, ids.next(pos.instId, 'p'))
        if (!ack.accepted) {
            delay(700)
            ack = b.placeProtection(pos.instId, qty, pos.stop, pos.takeProfit, ids.next(pos.instId, 'p'))
        }
        val pid = ack.protectionId
        if (ack.accepted && pid != null) {
            core.setProtection(pos.id, pid)
            confirmedStops[pos.id] = pos.stop to System.currentTimeMillis()
            core.positions().firstOrNull { it.id == pos.id }?.let { db.positions().upsert(PositionEntity.from(it)) }
            log("ORDER", "INFO", "${pos.instId} exchange stop-loss ${fmt(pos.stop)} / take-profit ${fmt(pos.takeProfit)} active")
            return true
        }
        if (allowEmergencyClose) {
            log("RISK", "ERROR", "Stop-loss could not be placed for ${pos.instId} (${ack.error}) – closing the position for safety")
            core.closePosition(pos.id, ExitReason.EMERGENCY)?.let { executeClose(it) }
        } else {
            notifyUser(CoreAction.Notify(NotifyKind.EMERGENCY, "${pos.instId} position unprotected", "Could not place a stop-loss (${ack.error}). Check OKX now."))
        }
        return false
    }

    private suspend fun executeClose(a: CoreAction.CloseLong) {
        try {
            executeCloseInner(a)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("ORDER", "ERROR", "Close ${a.instId} failed: ${e.message}")
            val pos = core.positions().firstOrNull { it.id == a.positionId } ?: return
            handleSimple(core.onExitResult(pos.id, failFill("Error: ${e.message}"), a.reason, specFor(a.instId), wallet).second)
            val b = broker
            val pid = pos.protectionId
            if (b != null && b.supportsExchangeProtection) {
                val active = pid != null && runCatching { b.getProtection(a.instId, pid) }.getOrNull()?.state == ProtectionState.ACTIVE
                if (!active) {
                    core.setProtection(pos.id, null)
                    runCatching { protect(pos.copy(protectionId = null), allowEmergencyClose = false) }
                }
            }
        }
    }

    private suspend fun executeCloseInner(a: CoreAction.CloseLong) {
        val b = broker
        val ex = executor
        val spec = specFor(a.instId)
        val pos = core.positions().firstOrNull { it.id == a.positionId } ?: return
        if (b == null || ex == null) {
            handleSimple(core.onExitResult(pos.id, failFill("No exchange connection"), a.reason, spec, wallet).second)
            return
        }
        var protectionRemoved = false
        val pid = pos.protectionId
        if (b.supportsExchangeProtection && pid != null) {
            if (b.cancelProtection(a.instId, pid)) {
                protectionRemoved = true
            } else {
                val ps = b.getProtection(a.instId, pid)
                when {
                    ps != null && ps.state in TRIGGERED -> {
                        onProtectionTriggered(pos, ps)
                        return
                    }
                    ps?.state == ProtectionState.ACTIVE -> {
                        handleSimple(core.onExitResult(pos.id, failFill("Could not cancel the exchange stop – close aborted, stop-loss stays active"), a.reason, spec, wallet).second)
                        return
                    }
                    else -> protectionRemoved = true
                }
            }
        }
        var qty = spec.floorQty(minOf(a.qty, pos.qty))
        if (okx != null) {
            val avail = try { b.balances()[spec.baseCcy]?.available } catch (e: Exception) { null }
            if (avail != null && avail < qty) qty = spec.floorQty(avail)
        }
        if (qty < spec.minSize) {
            handleSimple(core.dropPosition(pos.id, "nothing left to sell (below exchange minimum)"))
            db.positions().delete(pos.id)
            return
        }
        val fill = ex.execute(OrderRequest(a.instId, Side.SELL, OrderType.MARKET, qty, null, a.clientOrderId), spec.baseCcy)
        recordOrder(a.clientOrderId, a.instId, "SELL", a.reason.name, qty, fill)
        if (fill.outcome == FillOutcome.UNKNOWN) unknownExits[pos.id] = a
        val (trade, acts) = core.onExitResult(pos.id, fill, a.reason, spec, wallet)
        handleSimple(acts)
        trade?.let { db.trades().insert(TradeEntity.from(it)) }
        val still = core.positions().firstOrNull { it.id == pos.id }
        if (still == null) {
            db.positions().delete(pos.id)
            confirmedStops.remove(pos.id)
        } else {
            db.positions().upsert(PositionEntity.from(still))
            if (b.supportsExchangeProtection && protectionRemoved && fill.outcome != FillOutcome.UNKNOWN) {
                core.setProtection(still.id, null)
                protect(still.copy(protectionId = null), allowEmergencyClose = false)
            }
        }
        if (paper != null) savePaper()
    }

    private suspend fun onProtectionTriggered(pos: Position, ps: ProtectionStatus) {
        val b = broker ?: return
        val spec = specFor(pos.instId)
        val st = ps.triggeredOrderId?.let { runCatching { b.getOrder(pos.instId, it, null) }.getOrNull() }
        val price = st?.avgPrice?.takeIf { it > 0 } ?: market.tickers[pos.instId]?.last ?: pos.stop
        val qty = st?.filledQty?.takeIf { it > 0 } ?: pos.qty
        val fee = st?.let { if (it.feeCcy.equals(spec.baseCcy, true)) it.fee * it.avgPrice else it.fee }
            ?: (price * qty * settings.current.risk.takerFeePct / 100.0)
        val reason = when (ps.state) {
            ProtectionState.TRIGGERED_TP -> ExitReason.TAKE_PROFIT
            ProtectionState.TRIGGERED_SL -> StopManager.stopReason(pos)
            else -> if (price >= pos.takeProfit * 0.998) ExitReason.TAKE_PROFIT else StopManager.stopReason(pos)
        }
        val (trade, acts) = core.onClosedExternally(pos.id, qty, price, fee, reason, spec, wallet)
        handleSimple(acts)
        trade?.let { db.trades().insert(TradeEntity.from(it)) }
        val still = core.positions().firstOrNull { it.id == pos.id }
        if (still == null) {
            db.positions().delete(pos.id)
            confirmedStops.remove(pos.id)
        } else {
            db.positions().upsert(PositionEntity.from(still))
        }
    }

    private suspend fun executeMoveStop(a: CoreAction.MoveStop) {
        val pos = core.positions().firstOrNull { it.id == a.positionId } ?: return
        val now = System.currentTimeMillis()
        if (now - (lastPositionSave[pos.id] ?: 0L) > 5_000) {
            db.positions().upsert(PositionEntity.from(pos))
            lastPositionSave[pos.id] = now
        }
        syncExchangeStop(pos, a.reason)
    }

    /** Raises the exchange stop to the engine's stop, throttled (at most every 15 s). */
    private suspend fun syncExchangeStop(pos: Position, reason: String) {
        val b = broker ?: return
        val pid = pos.protectionId ?: return
        if (!b.supportsExchangeProtection) return
        val (confirmed, at) = confirmedStops[pos.id] ?: (pos.initialStop to 0L)
        if (pos.stop <= confirmed) return
        val now = System.currentTimeMillis()
        val improvePct = (pos.stop - confirmed) / confirmed * 100.0
        if (now - at < 15_000 || (improvePct < 0.05 && now - at < 60_000)) return
        if (b.amendProtectionStop(pos.instId, pid, pos.stop)) {
            confirmedStops[pos.id] = pos.stop to now
            log("ORDER", "INFO", "${pos.instId} exchange stop raised to ${fmt(pos.stop)} ($reason)")
        } else {
            confirmedStops[pos.id] = confirmed to now
            log("ORDER", "WARN", "${pos.instId} stop amend failed – previous stop ${fmt(confirmed)} stays active")
        }
    }

    private suspend fun cancelOpenOrders() = execMutex.withLock {
        val b = broker ?: return@withLock
        val pairs = (settings.current.pairs + core.positions().map { it.instId }).distinct()
        var n = 0
        try {
            for (o in b.openOrders(pairs)) {
                if (ClientOrderIdGenerator.isOurs(o.clientOrderId) && b.cancelOrder(o.instId, o.orderId)) n++
            }
            okx?.let { ob ->
                val protecting = core.positions().mapNotNull { it.protectionId }.toSet()
                for (al in ob.pendingAlgos()) {
                    if (ClientOrderIdGenerator.isOurs(al.clientId) && al.algoId !in protecting && ob.cancelProtection(al.instId, al.algoId)) n++
                }
            }
            log("ORDER", "INFO", "Cancelled $n open bot order(s); stop-loss protection of open positions kept")
        } catch (e: Exception) {
            log("API", "ERROR", "Cancel all orders failed: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ exchange verification

    private suspend fun verifyExchange(): Boolean {
        val b = okx ?: return false
        return try {
            b.rest.syncTime()
            val bals = b.balances()
            apiOk = true
            loadSpecs(settings.current.activePairs)
            syncFees(b)
            reconcile()
            exchangeVerified = true
            refreshAccount()
            log("API", "INFO", "${activeMode.label} connected · ${fmt(bals["USDT"]?.available ?: 0.0)} USDT available")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            apiOk = false
            exchangeVerified = false
            log("API", "ERROR", "${activeMode.label} verification failed: ${e.message}")
            false
        } finally {
            dirty = true
        }
    }

    /**
     * Reconciliation with OKX after start / reconnect: cancels stale bot orders, recovers orders
     * whose state was unknown, checks every position's exchange stop and balance.
     */
    private suspend fun reconcile() = execMutex.withLock {
        val b = okx ?: return@withLock
        val pairs = (settings.current.pairs + core.positions().map { it.instId }).distinct()
        try {
            for (o in b.openOrders(pairs)) {
                if (ClientOrderIdGenerator.isOurs(o.clientOrderId)) {
                    b.cancelOrder(o.instId, o.orderId)
                    log("RECONCILE", "WARN", "Cancelled stale order ${o.clientOrderId} on ${o.instId}")
                }
            }
        } catch (e: Exception) {
            log("RECONCILE", "ERROR", "Open-order check failed: ${e.message}")
        }
        for ((inst, a) in unknownEntries.toMap()) {
            unknownEntries.remove(inst)
            val st = runCatching { b.getOrder(inst, null, a.clientOrderId) }.getOrNull()
            if (st != null && st.filledQty > 0) {
                val spec = specFor(inst)
                val inBase = st.feeCcy.equals(spec.baseCcy, true)
                val fill = VerifiedFill(
                    FillOutcome.FILLED, st, st.filledQty, st.avgPrice,
                    if (inBase) st.fee * st.avgPrice else st.fee,
                    if (inBase) st.filledQty - st.fee else st.filledQty, "Recovered by reconciliation",
                )
                val (pos, acts) = core.onEntryResult(a, fill, spec, activeMode)
                handleSimple(acts)
                core.markReconciled(inst)
                if (pos != null) {
                    db.positions().upsert(PositionEntity.from(pos))
                    protect(pos, allowEmergencyClose = true)
                }
            }
            core.markReconciled(inst)
        }
        for ((pid, a) in unknownExits.toMap()) {
            unknownExits.remove(pid)
            val pos = core.positions().firstOrNull { it.id == pid } ?: continue
            val st = runCatching { b.getOrder(pos.instId, null, a.clientOrderId) }.getOrNull()
            if (st != null && st.filledQty > 0) {
                val spec = specFor(pos.instId)
                val fee = if (st.feeCcy.equals(spec.baseCcy, true)) st.fee * st.avgPrice else st.fee
                val (trade, acts) = core.onExitResult(pid, VerifiedFill(FillOutcome.FILLED, st, st.filledQty, st.avgPrice, fee, st.filledQty, "Recovered"), a.reason, spec, wallet)
                handleSimple(acts)
                trade?.let { db.trades().insert(TradeEntity.from(it)) }
                if (core.positions().none { it.id == pid }) db.positions().delete(pid)
            }
            core.markReconciled(pos.instId)
        }
        val bals = try { b.balances() } catch (e: Exception) { null }
        if (bals != null) {
            for (p in core.positions()) {
                val spec = specFor(p.instId)
                val held = bals[spec.baseCcy]?.total ?: 0.0
                val ps = p.protectionId?.let { b.getProtection(p.instId, it) }
                when {
                    ps?.state == ProtectionState.ACTIVE -> Unit
                    ps != null && ps.state in TRIGGERED -> onProtectionTriggered(p, ps)
                    held >= spec.minSize && held >= p.qty * 0.95 -> {
                        core.setProtection(p.id, null)
                        protect(p.copy(protectionId = null), allowEmergencyClose = true)
                    }
                    else -> {
                        handleSimple(core.dropPosition(p.id, "not found on exchange (balance ${Precision.plain(held)} ${spec.baseCcy})"))
                        db.positions().delete(p.id)
                    }
                }
                core.markReconciled(p.instId)
            }
        }
        for ((inst, st) in core.exec.snapshot()) if (st == ExecState.RECONCILE) core.markReconciled(inst)
    }

    private val TRIGGERED = setOf(ProtectionState.TRIGGERED, ProtectionState.TRIGGERED_TP, ProtectionState.TRIGGERED_SL)

    private suspend fun checkProtections() {
        if (okx == null || !exchangeVerified) return
        execMutex.withLock {
            val b = okx ?: return@withLock
            for (p in core.positions()) {
                if (core.exec.state(p.instId) != ExecState.OPEN) continue
                val pid = p.protectionId
                if (pid == null) {
                    protect(p, allowEmergencyClose = true)
                    continue
                }
                val ps = b.getProtection(p.instId, pid) ?: continue
                when (ps.state) {
                    ProtectionState.ACTIVE -> syncExchangeStop(p, "catch-up")
                    ProtectionState.TRIGGERED, ProtectionState.TRIGGERED_TP, ProtectionState.TRIGGERED_SL -> onProtectionTriggered(p, ps)
                    ProtectionState.CANCELED, ProtectionState.FAILED -> {
                        log("RISK", "WARN", "Exchange stop for ${p.instId} was ${ps.state.name.lowercase()} – re-placing")
                        core.setProtection(p.id, null)
                        protect(p.copy(protectionId = null), allowEmergencyClose = true)
                    }
                    ProtectionState.UNKNOWN -> Unit
                }
            }
        }
    }

    private suspend fun loadSpecs(pairs: List<String>) {
        for (p in pairs) {
            if (specs.containsKey(p)) continue
            fetchSpec(p)?.let { specs[p] = it }
        }
    }

    private suspend fun fetchSpec(instId: String): InstrumentSpec? = try {
        OkxRest(http, settings.current.region, false, null)
            .publicGet("/api/v5/public/instruments", mapOf("instType" to "SPOT", "instId" to instId))
            .optJSONObject(0)?.let { OkxParsers.instrument(it) }
    } catch (e: Exception) {
        log("API", "ERROR", "Instrument info for $instId failed: ${e.message}")
        null
    }

    /** Uses the account's real OKX fee tier for risk sizing and the fee filter. */
    private suspend fun syncFees(b: OkxBroker) {
        val pair = settings.current.activePairs.firstOrNull() ?: return
        val rates = runCatching { b.feeRates(pair) }.getOrNull() ?: return
        val (maker, taker) = rates
        val r = settings.current.risk
        if (kotlin.math.abs(r.takerFeePct - taker) > 1e-6 || kotlin.math.abs(r.makerFeePct - maker) > 1e-6) {
            settings.update { it.copy(risk = it.risk.copy(takerFeePct = taker, makerFeePct = maker)) }
            core.risk.cfg = settings.current.risk
            log("API", "INFO", "Fee tier synced from OKX: maker ${r3(maker)}%, taker ${r3(taker)}%")
        }
    }

    private suspend fun restartMarket() {
        val s = settings.current
        market.start(s.region, activeMode == TradingMode.DEMO, (s.activePairs + core.positions().map { it.instId }).distinct())
        loadSpecs(s.activePairs)
    }

    // ------------------------------------------------------------------ account & loops

    private suspend fun refreshAccount() {
        val b = broker
        if (b == null) {
            wallet = Wallet(0.0, 0.0)
            dirty = true
            return
        }
        try {
            val bals = b.balances()
            val usdt = bals["USDT"]
            val invested = core.positions().sumOf { it.qty * priceOf(it.instId, it.entryPrice) }
            val equity = if (paper != null) {
                (usdt?.total ?: 0.0) + bals.filterKeys { it != "USDT" }.entries.sumOf { (ccy, bal) -> bal.total * priceOf("$ccy-USDT", 0.0) }
            } else {
                (usdt?.total ?: 0.0) + invested
            }
            wallet = Wallet(equity, usdt?.available ?: 0.0)
            if (okx != null) apiOk = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (okx != null) {
                apiOk = false
                log("API", "ERROR", "Account refresh failed: ${e.message}")
            }
        }
        dirty = true
    }

    private fun priceOf(instId: String, def: Double): Double = market.tickers[instId]?.last ?: def

    private suspend fun uiLoop() {
        while (true) {
            delay(500)
            if (dirty) {
                dirty = false
                try { rebuildUi() } catch (_: Exception) { }
            }
        }
    }

    private suspend fun accountLoop() {
        while (true) {
            delay(if (okx != null) 15_000 else 3_000)
            refreshAccount()
        }
    }

    private suspend fun protectionLoop() {
        while (true) {
            delay(10_000)
            try {
                checkProtections()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("API", "ERROR", "Protection check failed: ${e.message}")
            }
        }
    }

    private suspend fun housekeepingLoop() {
        var n = 0
        while (true) {
            delay(60_000)
            n++
            core.tickDay(wallet.equity)
            saveDaily()
            if (n % 5 == 0) snapshot()
            if (n % 360 == 1) prune()
        }
    }

    private suspend fun snapshot() {
        val st = core.state()
        val positions = st.positions
        val invested = positions.sumOf { it.qty * priceOf(it.instId, it.entryPrice) }
        val unreal = positions.sumOf { it.unrealizedPnl(priceOf(it.instId, it.entryPrice)) }
        db.snapshots().insert(SnapshotEntity(0, System.currentTimeMillis(), activeMode.name, wallet.equity, wallet.availableQuote, invested, unreal, st.realizedToday, st.feesToday))
    }

    private suspend fun prune() {
        val now = System.currentTimeMillis()
        db.events().prune(now - 30L * 86_400_000L)
        db.signals().prune(now - 14L * 86_400_000L)
        db.candles().prune(now - 7L * 86_400_000L)
    }

    private suspend fun reloadModeTrades() {
        modeTrades = db.trades().forMode(activeMode.name).map { it.toModel() }
    }

    private fun perfView(s: AppSettings): PerfView {
        val key = "${activeMode.name}|${modeTrades.size}|${modeTrades.lastOrNull()?.id}|${System.currentTimeMillis() / 30_000}"
        if (key == perfKey) return perfCache
        val zone = ZoneId.systemDefault()
        val net = modeTrades.sumOf { it.netPnl }
        val start = if (paper != null) s.risk.startingCapital else (wallet.equity - net).coerceAtLeast(1.0)
        val m = MetricsCalculator.compute(start, modeTrades, emptyList(), zone)
        val pp = Performance.periods(modeTrades, System.currentTimeMillis(), zone)
        perfCache = PerfView(pp.today, pp.last7d, pp.last30d, m.winRate, m.profitFactor, m.avgWin, m.avgLoss, m.maxDrawdownPct, m.netProfit, m.sharpe, m.trades, m.totalFees)
        perfKey = key
        return perfCache
    }

    private fun rebuildUi() {
        val s = settings.current
        val st = core.state()
        val strat = StrategyConfig.preset(s.strategyMode, s.risk)
        val positions = st.positions.map { p ->
            val last = priceOf(p.instId, p.entryPrice)
            PositionView(p, last, p.unrealizedPnl(last), if (p.entryPrice > 0) (last - p.entryPrice) / p.entryPrice * 100.0 else 0.0)
        }
        val unreal = positions.sumOf { it.pnl }
        val invested = positions.sumOf { it.position.qty * it.last }
        val marketIds = (s.activePairs + positions.map { it.position.instId } + s.selectedMarket).distinct()
        val markets = marketIds.associateWith { inst ->
            val t = market.tickers[inst]
            val bk = market.books[inst]
            val ch = charts[inst]
            MarketView(
                instId = inst,
                last = t?.last ?: 0.0,
                change24h = t?.change24hPct ?: 0.0,
                volQuote24h = t?.volQuote24h ?: 0.0,
                bid = bk?.bestBid ?: t?.bid ?: 0.0,
                ask = bk?.bestAsk ?: t?.ask ?: 0.0,
                spreadPct = bk?.spreadPct?.takeIf { it < 100 } ?: 0.0,
                eval = evals[inst],
                closes = ch?.first.orEmpty(),
                ema9 = ch?.second.orEmpty(),
                ema21 = ch?.third.orEmpty(),
                updatedAt = market.lastUpdate[inst] ?: 0L,
            )
        }
        val lastTrade = modeTrades.lastOrNull()
        _ui.value = UiState(
            ready = true,
            mode = activeMode,
            liveArmed = liveArmed,
            strategy = s.strategyMode,
            strategyName = strat.name,
            status = st.status,
            halt = st.halt,
            reviewRequired = st.reviewRequired,
            account = AccountView(
                equity = wallet.equity,
                available = wallet.availableQuote,
                invested = invested,
                unrealized = unreal,
                realized = modeTrades.sumOf { it.netPnl },
                daily = st.realizedToday,
                fees = modeTrades.sumOf { it.fees },
            ),
            markets = markets,
            selected = s.selectedMarket,
            pairs = s.pairs,
            activePairs = s.activePairs,
            positions = positions,
            perf = perfView(s),
            trades = recentTrades,
            events = recentEvents,
            wsPublic = market.publicState,
            wsBusiness = market.businessState,
            exchangeOk = exchangeVerified && apiOk,
            hasDemoKeys = demoKey != null,
            hasLiveKeys = liveKey != null,
            demoKeyMasked = demoKey.orEmpty(),
            liveKeyMasked = liveKey.orEmpty(),
            lastTrade = lastTrade?.let { "${it.instId} ${signed(it.netPnl)} USDT · ${it.exitReason.label}" },
            message = message,
            signalStrength = evals[s.selectedMarket]?.buy?.total ?: 0,
            settings = s,
            backtest = backtest,
            busy = busy,
        )
    }

    // ------------------------------------------------------------------ persistence helpers

    private data class Daily(
        val consecutiveLosses: Int = 0,
        val realizedToday: Double = 0.0,
        val feesToday: Double = 0.0,
        val tradesToday: Int = 0,
        val dayStartEquity: Double = 0.0,
        val day: LocalDate? = null,
        val reviewRequired: Boolean = false,
    )

    private fun loadDaily(mode: TradingMode): Daily {
        val raw = settings.getState("daily.${mode.name}")
        if (raw.isNullOrBlank()) return Daily()
        return try {
            val j = JSONObject(raw)
            Daily(
                j.optInt("cl"), j.optDouble("rt", 0.0), j.optDouble("ft", 0.0), j.optInt("tt"), j.optDouble("dse", 0.0),
                j.optString("day").takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) }, j.optBoolean("rr"),
            )
        } catch (e: Exception) {
            Daily()
        }
    }

    private fun saveDaily() {
        if (!initialized) return
        val st = core.state()
        val j = JSONObject()
            .put("cl", st.consecutiveLosses)
            .put("rt", st.realizedToday)
            .put("ft", st.feesToday)
            .put("tt", st.tradesToday)
            .put("dse", st.dayStartEquity)
            .put("day", st.currentDay?.toString() ?: "")
            .put("rr", st.reviewRequired)
        settings.putState("daily.${activeMode.name}", j.toString())
    }

    private suspend fun savePaper() {
        val pb = paper ?: return
        val snap = pb.snapshotBalances().map { (k, v) -> PaperBalanceEntity(k, v) }
        db.paper().clear()
        db.paper().upsertAll(snap)
    }

    private fun recordOrder(clientOrderId: String, instId: String, side: String, purpose: String, qty: Double, fill: VerifiedFill) {
        scope.launch {
            db.orders().upsert(
                OrderEntity(
                    clientOrderId, fill.status?.orderId, instId, activeMode.name, side, purpose, qty,
                    fill.filledQty, fill.avgPrice, fill.feeQuote, fill.outcome.name, fill.message, System.currentTimeMillis(),
                ),
            )
        }
    }

    fun log(category: String, level: String, message: String) {
        if (!initialized) return
        val now = System.currentTimeMillis()
        if (level == "ERROR") {
            val k = category + message
            if (now - (lastErrorLog[k] ?: 0L) < 60_000) return
            lastErrorLog[k] = now
        }
        scope.launch { db.events().insert(EventEntity(ts = now, category = category, level = level, message = message)) }
    }

    private fun notifyUser(n: CoreAction.Notify) {
        val s = settings.current
        notifier.post(n.kind, n.title, n.message, s.notifySound, s.notifyVibrate)
        log("ALERT", if (n.kind == NotifyKind.EMERGENCY || n.kind == NotifyKind.DAILY_LOSS) "ERROR" else "INFO", "${n.title}: ${n.message}")
    }

    private fun refreshKeyFlags() {
        demoKey = creds.load(TradingMode.DEMO)?.maskedKey
        liveKey = creds.load(TradingMode.LIVE)?.maskedKey
        dirty = true
    }

    private fun say(msg: String?) {
        message = msg
        dirty = true
    }

    private fun fmt(x: Double): String = when {
        x >= 1000 -> String.format(Locale.US, "%,.2f", x)
        x >= 1 -> String.format(Locale.US, "%.4f", x).trimEnd('0').trimEnd('.')
        else -> String.format(Locale.US, "%.8f", x).trimEnd('0').trimEnd('.')
    }

    private fun r2(x: Double) = String.format(Locale.US, "%.2f", x)
    private fun r3(x: Double) = String.format(Locale.US, "%.3f", x)
    private fun signed(x: Double) = (if (x >= 0) "+" else "") + String.format(Locale.US, "%.2f", x)
}
