package eu.mrbali83.aiscalper.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.mrbali83.aiscalper.core.backtest.Metrics
import eu.mrbali83.aiscalper.core.backtest.ModeReport
import eu.mrbali83.aiscalper.engine.UiState

@Composable
fun BacktestScreen(s: UiState, vm: MainViewModel) {
    val bt = s.backtest
    val pairs = (listOf("BTC-USDT", "ETH-USDT", "SOL-USDT") + s.activePairs).distinct()
    var pair by remember { mutableStateOf("BTC-USDT") }
    var days by remember { mutableIntStateOf(7) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GoldCard("Backtest & validation") {
            Text(
                "Downloads real OKX candles and tests Conservative, Balanced and Aggressive with fees, spread and slippage. " +
                    "Parameters are fitted on the first 60%, checked on the next 20% (validation) and judged on the last 20% (out-of-sample).",
                color = Palette.Muted, fontSize = 12.sp,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pairs.forEach { p -> Chip(p.replace("-", "/"), p == pair) { if (!bt.running) pair = p } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(3, 7, 14).forEach { d -> Chip("$d days", d == days) { if (!bt.running) days = d } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (bt.running) ActionButton("CANCEL", Palette.PanelHi) { vm.cancelBacktest() }
                else ActionButton("RUN BACKTEST", Palette.Gold) { vm.runBacktest(pair, days) }
            }
            if (bt.running) {
                LinearProgressIndicator(
                    progress = { bt.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = Palette.Gold,
                    trackColor = Palette.PanelHi,
                )
                Text(bt.stage, color = Palette.Muted, fontSize = 12.sp)
            }
            bt.error?.let { Text(it, color = Palette.Red, fontSize = 13.sp) }
        }
        bt.report?.let { r ->
            GoldCard("Result · ${r.instId.replace("-", "/")}") {
                Text(r.summary, color = if (r.recommended != null) Palette.Green else Palette.Amber, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Historical and simulated results do not guarantee future profits.", color = Palette.Muted, fontSize = 11.sp)
            }
            r.reports.forEach { ModeCard(it) }
        }
        Spacer(Modifier.height(60.dp))
    }
}

@Composable
private fun ModeCard(m: ModeReport) {
    GoldCard("${m.mode.label} · ${m.entryTf.label}", trailing = { Pill(if (m.approved) "APPROVED" else "NOT APPROVED", if (m.approved) Palette.Green else Palette.Red) }) {
        m.params?.let { Text("Best on training data: $it", color = Palette.Muted, fontSize = 12.sp) }
        Text(m.verdict, color = if (m.approved) Palette.Green else Palette.Amber, fontSize = 12.sp)
        if (m.test == null) return@GoldCard
        Row(Modifier.fillMaxWidth()) {
            Text("", modifier = Modifier.weight(1.4f))
            Header("Train")
            Header("Valid.")
            Header("Test")
        }
        MetricRow("Total return", m) { Fmt.signedPct(it.totalReturnPct) }
        MetricRow("Net profit", m) { Fmt.signed(it.netProfit) }
        MetricRow("Trades", m) { "${it.trades}" }
        MetricRow("Win rate", m) { Fmt.pct(it.winRate) }
        MetricRow("Profit factor", m) { if (it.trades == 0) "—" else Fmt.num(it.profitFactor) }
        MetricRow("Max drawdown", m) { Fmt.pct(it.maxDrawdownPct) }
        MetricRow("Sharpe", m) { Fmt.num(it.sharpe) }
        MetricRow("Avg duration", m) { Fmt.num(it.avgDurationMin, 0) + "m" }
        MetricRow("Losing streak", m) { "${it.longestLosingStreak}" }
        MetricRow("Fees", m) { Fmt.money(it.totalFees) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Header(text: String) {
    Text(text, color = Palette.Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
}

@Composable
private fun MetricRow(label: String, m: ModeReport, f: (Metrics) -> String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(label, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.weight(1.4f))
        listOf(m.train, m.validation, m.test).forEach { mt ->
            Spacer(Modifier.width(2.dp))
            Text(mt?.let(f) ?: "—", color = Palette.Text, fontSize = 12.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
    }
}
