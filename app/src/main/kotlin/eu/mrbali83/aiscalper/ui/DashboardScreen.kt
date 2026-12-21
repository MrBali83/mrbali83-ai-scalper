package eu.mrbali83.aiscalper.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.core.model.MarketRegime
import eu.mrbali83.aiscalper.core.strategy.Decision
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import eu.mrbali83.aiscalper.engine.PerfView
import eu.mrbali83.aiscalper.engine.UiState
import eu.mrbali83.aiscalper.okx.WsState

@Composable
fun DashboardScreen(s: UiState, vm: MainViewModel) {
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { AccountCard(s) }
        item { MarketCard(s, vm) }
        item { BotStatusCard(s) }
        item { AnalysisCard(s) }
        item { PerformanceCard(s.perf) }
        item { PositionsCard(s, vm) }
        item { Spacer(Modifier.height(60.dp)) }
    }
}

@Composable
private fun AccountCard(s: UiState) {
    val a = s.account
    GoldCard("Account overview", trailing = { Pill(s.mode.label, if (s.mode.name == "LIVE") Palette.Red else Palette.Gold) }) {
        Text("Total equity", color = Palette.Muted, fontSize = 12.sp)
        Text("${Fmt.money(a.equity)} USDT", color = Palette.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        StatGrid(
            listOf(
                Triple("Available", Fmt.money(a.available), Palette.Text),
                Triple("Invested", Fmt.money(a.invested), Palette.Text),
                Triple("Unrealized P&L", Fmt.signed(a.unrealized), Fmt.pnlColor(a.unrealized)),
                Triple("Realized P&L", Fmt.signed(a.realized), Fmt.pnlColor(a.realized)),
                Triple("Today (realized)", Fmt.signed(a.daily), Fmt.pnlColor(a.daily)),
                Triple("Total fees", Fmt.money(a.fees), Palette.Amber),
            ),
        )
    }
}

@Composable
private fun MarketCard(s: UiState, vm: MainViewModel) {
    val ids = s.markets.keys.toList()
    val m = s.markets[s.selected] ?: s.markets.values.firstOrNull()
    GoldCard("Live market") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ids.forEach { id -> Chip(id.replace("-", "/"), selected = id == m?.instId) { vm.selectMarket(id) } }
        }
        if (m == null) {
            EmptyNote("Waiting for market data…")
            return@GoldCard
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(Fmt.price(m.last), color = Palette.Text, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(Fmt.signedPct(m.change24h), color = Fmt.pnlColor(m.change24h), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 4.dp))
        }
        PriceChart(m.closes, m.ema9, m.ema21)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Legend("Price", if (m.change24h >= 0) Palette.Green else Palette.Red)
            Legend("EMA 9", Palette.Gold)
            Legend("EMA 21", Palette.Blue)
        }
        val ind = m.eval?.indicators
        val a = m.eval?.analysis
        StatGrid(
            listOf(
                Triple("24h volume", Fmt.compact(m.volQuote24h) + " USDT", Palette.Text),
                Triple("Spread", Fmt.num(m.spreadPct, 4) + "%", if (m.spreadPct > s.settings.risk.maxSpreadPct) Palette.Red else Palette.Text),
                Triple("Market trend", a?.regime?.label ?: "—", regimeColor(a?.regime)),
                Triple("RSI 14", ind?.rsi?.let { Fmt.num(it, 1) } ?: "—", Palette.Text),
                Triple("MACD / signal", ind?.let { "${Fmt.num(it.macd, 3)} / ${Fmt.num(it.macdSignal, 3)}" } ?: "—", if ((ind?.macdHist ?: 0.0) >= 0) Palette.Green else Palette.Red),
                Triple("ADX", ind?.adx?.let { Fmt.num(it, 1) } ?: "—", Palette.Text),
                Triple("EMA 9", ind?.let { Fmt.price(it.ema9) } ?: "—", Palette.Gold),
                Triple("EMA 21", ind?.let { Fmt.price(it.ema21) } ?: "—", Palette.Blue),
                Triple("EMA 50", ind?.let { Fmt.price(it.ema50) } ?: "—", Palette.Text),
                Triple("EMA 200", ind?.let { Fmt.price(it.ema200) } ?: "—", Palette.Text),
                Triple("VWAP", ind?.vwap?.let { Fmt.price(it) } ?: "—", Palette.Text),
                Triple("ATR", ind?.let { "${Fmt.price(it.atr)} (${Fmt.num(it.atrPct, 2)}%)" } ?: "—", Palette.Text),
            ),
        )
    }
}

@Composable
private fun Legend(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(color, 8.dp)
        Spacer(Modifier.width(4.dp))
        Text(text, color = Palette.Muted, fontSize = 11.sp)
    }
}

@Composable
private fun BotStatusCard(s: UiState) {
    val strat = StrategyConfig.preset(s.strategy, s.settings.risk)
    val statusColor = when (s.status) {
        BotStatus.RUNNING -> Palette.Green
        BotStatus.PAUSED -> Palette.Amber
        BotStatus.HALTED -> Palette.Red
        BotStatus.STOPPED -> Palette.Muted
    }
    GoldCard("Bot status", trailing = { Pill(statusLabel(s.status).uppercase(), statusColor, filled = true) }) {
        if (s.halt.label.isNotBlank()) Text(s.halt.label, color = Palette.Red, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        LineRow("Trading mode", if (s.mode.name == "PAPER") "Paper trading" else s.mode.label, if (s.mode.name == "LIVE") Palette.Red else Palette.Text)
        LineRow("Strategy", s.strategyName)
        LineRow("Active pairs", s.activePairs.joinToString(", ") { it.substringBefore('-') }.ifBlank { "—" })
        LineRow("Open positions", "${s.positions.size} / ${s.settings.risk.maxOpenPositions}")
        LineRow("Last trade", s.lastTrade ?: "—")
        LineRow("Public stream", wsLabel(s.wsPublic), wsColor(s.wsPublic))
        LineRow("Candle stream", wsLabel(s.wsBusiness), wsColor(s.wsBusiness))
        LineRow("Exchange", if (s.exchangeOk) "Verified" else "Not verified", if (s.exchangeOk) Palette.Green else Palette.Amber)
        ScoreBar(s.signalStrength, strat.minEntryScore)
    }
}

private fun wsLabel(w: WsState) = when (w) {
    WsState.CONNECTED -> "Connected"
    WsState.CONNECTING -> "Connecting…"
    WsState.DISCONNECTED -> "Disconnected"
}

private fun wsColor(w: WsState) = when (w) {
    WsState.CONNECTED -> Palette.Green
    WsState.CONNECTING -> Palette.Amber
    WsState.DISCONNECTED -> Palette.Red
}

fun regimeColor(r: MarketRegime?): Color = when (r) {
    MarketRegime.STRONG_BULL, MarketRegime.WEAK_BULL -> Palette.Green
    MarketRegime.STRONG_BEAR, MarketRegime.WEAK_BEAR -> Palette.Red
    MarketRegime.HIGH_VOLATILITY -> Palette.Amber
    else -> Palette.Text
}

@Composable
private fun AnalysisCard(s: UiState) {
    val m = s.markets[s.selected]
    val ev = m?.eval
    GoldCard("AI market analysis · ${s.selected.replace("-", "/")}") {
        if (ev == null) {
            EmptyNote("Analysis starts once enough candles are loaded.")
            return@GoldCard
        }
        val a = ev.analysis
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a?.regime?.label ?: "Analysing…", color = regimeColor(a?.regime), fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            val (txt, col) = when (ev.decision) {
                Decision.ENTER_LONG -> "BUY SIGNAL" to Palette.Green
                Decision.EXIT_LONG -> "EXIT SIGNAL" to Palette.Red
                Decision.BLOCKED -> "STAND ASIDE" to Palette.Amber
                Decision.HOLD -> "WAIT" to Palette.Muted
                Decision.NO_DATA -> "WARMING UP" to Palette.Muted
            }
            Pill(txt, col)
        }
        Row {
            StatCell("Buy score", "${ev.buy.total}", Modifier.weight(1f), Palette.Green)
            StatCell("Sell score", "${ev.sell.total}", Modifier.weight(1f), Palette.Red)
            StatCell("Conditions", "${ev.buy.conditionsMet}/8", Modifier.weight(1f))
        }
        ev.reasons.take(3).forEach { Text("• $it", color = Palette.Text, fontSize = 12.sp) }
        a?.notes?.take(6)?.forEach { Text("· $it", color = Palette.Muted, fontSize = 12.sp) }
        if (ev.buy.components.isNotEmpty()) {
            HorizontalDivider(color = Palette.Line)
            ev.buy.components.forEach { c ->
                Row {
                    Text(c.name, color = if (c.passed) Palette.Text else Palette.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(if (c.max > 0) "${c.points}/${c.max}" else "${c.points}", color = if (c.points < 0) Palette.Red else if (c.passed) Palette.Green else Palette.Muted, fontSize = 12.sp)
                }
            }
        }
        Text("Rule-based and explainable. It never places orders itself — every trade passes the risk engine.", color = Palette.Muted, fontSize = 11.sp)
    }
}

@Composable
private fun PerformanceCard(p: PerfView) {
    GoldCard("Performance") {
        StatGrid(
            listOf(
                Triple("Today", Fmt.signed(p.today), Fmt.pnlColor(p.today)),
                Triple("Last 7 days", Fmt.signed(p.week), Fmt.pnlColor(p.week)),
                Triple("Last 30 days", Fmt.signed(p.month), Fmt.pnlColor(p.month)),
                Triple("Net profit after fees", Fmt.signed(p.netProfit), Fmt.pnlColor(p.netProfit)),
                Triple("Win rate", Fmt.pct(p.winRate), Palette.Text),
                Triple("Profit factor", if (p.trades == 0) "—" else Fmt.num(p.profitFactor), Palette.Text),
                Triple("Avg win", Fmt.signed(p.avgWin), Palette.Green),
                Triple("Avg loss", Fmt.signed(p.avgLoss), Palette.Red),
                Triple("Max drawdown", Fmt.pct(p.maxDrawdownPct), Palette.Red),
                Triple("Sharpe ratio", Fmt.num(p.sharpe), Palette.Text),
                Triple("Trades", "${p.trades}", Palette.Text),
                Triple("Fees paid", Fmt.money(p.fees), Palette.Amber),
            ),
        )
    }
}

@Composable
private fun PositionsCard(s: UiState, vm: MainViewModel) {
    GoldCard("Open positions") {
        if (s.positions.isEmpty()) {
            EmptyNote("No open positions")
            return@GoldCard
        }
        s.positions.forEach { pv ->
            val p = pv.position
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.instId.replace("-", "/"), color = Palette.Text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text("${Fmt.signed(pv.pnl)} (${Fmt.signedPct(pv.pnlPct)})", color = Fmt.pnlColor(pv.pnl), fontWeight = FontWeight.Bold)
                }
                Text(
                    "Size ${Fmt.qty(p.qty)} · Entry ${Fmt.price(p.entryPrice)} · Now ${Fmt.price(pv.last)}",
                    color = Palette.Muted, fontSize = 12.sp,
                )
                Text(
                    "SL ${Fmt.price(p.stop)}${if (p.trailingActive) " (trailing)" else if (p.breakEvenApplied) " (break-even)" else ""} · TP ${Fmt.price(p.takeProfit)} · ${if (p.protectionId != null) "exchange-protected" else "engine-managed"}",
                    color = Palette.Muted, fontSize = 12.sp,
                )
                TextButton(onClick = { vm.closePosition(p.id) }) { Text("Close at market", color = Palette.Red, fontSize = 12.sp) }
                HorizontalDivider(color = Palette.Line)
            }
        }
    }
}
