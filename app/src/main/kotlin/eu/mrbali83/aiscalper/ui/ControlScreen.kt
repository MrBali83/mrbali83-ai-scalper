package eu.mrbali83.aiscalper.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.core.model.StrategyMode
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.strategy.StrategyConfig
import eu.mrbali83.aiscalper.engine.UiState

private enum class Pending { CLOSE_ALL, CANCEL_ALL, EMERGENCY }

@Composable
fun ControlScreen(s: UiState, vm: MainViewModel) {
    var pending by remember { mutableStateOf<Pending?>(null) }
    var liveStep by remember { mutableIntStateOf(0) }
    var liveText by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    val running = s.status == BotStatus.RUNNING || s.status == BotStatus.PAUSED

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (s.reviewRequired) {
            GoldCard("Review required") {
                Text(
                    "Trading paused after ${s.settings.risk.maxConsecutiveLosses} losing trades in a row. Check the trade log and market conditions before continuing.",
                    color = Palette.Text, fontSize = 13.sp,
                )
                Row { ActionButton("ACKNOWLEDGE & RESET", Palette.Gold) { vm.acknowledgeReview() } }
            }
        }
        if (s.mode == TradingMode.LIVE && !s.liveArmed) {
            GoldCard("Live mode locked") {
                Text("For safety, LIVE trading is never re-activated automatically after a restart. Confirm again to trade with real funds.", color = Palette.Text, fontSize = 13.sp)
                Row { ActionButton("RE-CONFIRM LIVE", Palette.Red) { liveStep = 1 } }
            }
        }

        GoldCard("Trading mode") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SegmentButton("PAPER", s.mode == TradingMode.PAPER, Modifier.weight(1f)) { note = vm.setMode(TradingMode.PAPER) }
                SegmentButton("OKX DEMO", s.mode == TradingMode.DEMO, Modifier.weight(1f)) { note = vm.setMode(TradingMode.DEMO) }
                SegmentButton("LIVE", s.mode == TradingMode.LIVE, Modifier.weight(1f), accent = Palette.Red) {
                    note = if (running) "Stop the bot before switching mode" else { liveStep = 1; null }
                }
            }
            Text(
                when (s.mode) {
                    TradingMode.PAPER -> "Paper: simulated ${Fmt.money(s.settings.risk.startingCapital)} USDT account on live OKX prices. No keys needed."
                    TradingMode.DEMO -> "OKX Demo: real orders on OKX's demo-trading environment with demo API keys. " + if (s.hasDemoKeys) "Keys saved." else "Add demo keys in Settings."
                    TradingMode.LIVE -> "LIVE: real orders with real money. " + if (s.hasLiveKeys) "Keys saved." else "Add live keys in Settings."
                },
                color = Palette.Muted, fontSize = 12.sp,
            )
            note?.let { Text(it, color = Palette.Amber, fontSize = 12.sp) }
        }

        GoldCard("Strategy") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StrategyMode.entries.forEach { m ->
                    SegmentButton(m.label.uppercase(), s.strategy == m, Modifier.weight(1f)) { vm.setStrategy(m) }
                }
            }
            val cfg = StrategyConfig.preset(s.strategy, s.settings.risk)
            Text(
                "${cfg.name}: entry score ≥ ${cfg.minEntryScore}, stop ${cfg.atrStopMult}×ATR, target ${Fmt.num(cfg.rewardRisk, 1)}R, " +
                    "risk ${Fmt.num(s.settings.risk.riskPerTradePct * cfg.riskMultiplier, 2)}% per trade, trend filter 15m + 1h.",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }

        GoldCard("Bot controls") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("START BOT", Palette.Green, enabled = !running) { vm.start() }
                ActionButton("STOP BOT", Palette.PanelHi, enabled = running) { vm.stop() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("PAUSE TRADING", Palette.Amber, enabled = s.status == BotStatus.RUNNING) { vm.pause() }
                ActionButton("RESUME TRADING", Palette.Gold, enabled = s.status == BotStatus.PAUSED && !s.reviewRequired) { vm.resume() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("CLOSE ALL POSITIONS", Palette.PanelHi, enabled = s.positions.isNotEmpty()) { pending = Pending.CLOSE_ALL }
                ActionButton("CANCEL ALL ORDERS", Palette.PanelHi) { pending = Pending.CANCEL_ALL }
            }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = { pending = Pending.EMERGENCY },
                modifier = Modifier.fillMaxWidth().height(60.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Red, contentColor = Palette.Text),
            ) { Text("EMERGENCY STOP", fontWeight = FontWeight.Black, fontSize = 17.sp) }
            Text(
                "PAUSE keeps managing open positions. STOP opens no new trades; stops stay active. EMERGENCY STOP halts the bot, cancels bot orders and closes all bot positions at market.",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }
    }

    when (pending) {
        Pending.CLOSE_ALL -> ConfirmDialog(
            "Close all positions?", "All ${s.positions.size} bot position(s) will be sold at market price.", "CLOSE ALL",
            danger = true, onConfirm = { vm.closeAll(); pending = null }, onDismiss = { pending = null },
        )
        Pending.CANCEL_ALL -> ConfirmDialog(
            "Cancel all orders?", "Cancels open orders created by this bot. Stop-loss protection of open positions is kept.", "CANCEL ORDERS",
            onConfirm = { vm.cancelAll(); pending = null }, onDismiss = { pending = null },
        )
        Pending.EMERGENCY -> ConfirmDialog(
            "EMERGENCY STOP", "Halts all automated trading, cancels bot orders and closes every bot position at market price.", "STOP EVERYTHING",
            danger = true, onConfirm = { vm.emergency(); pending = null }, onDismiss = { pending = null },
        )
        null -> Unit
    }

    if (liveStep == 1) {
        ConfirmDialog(
            title = "Enable LIVE trading?",
            text = "The bot will place real orders on your OKX account with real money. Losses are possible and profits are not guaranteed. Make sure you tested in Paper and OKX Demo first.",
            confirmLabel = "CONTINUE",
            danger = true,
            onConfirm = { liveStep = 2; liveText = "" },
            onDismiss = { liveStep = 0 },
        )
    }
    if (liveStep == 2) {
        AlertDialog(
            onDismissRequest = { liveStep = 0 },
            containerColor = Palette.Panel,
            title = { Text("Second confirmation", color = Palette.Red, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Type LIVE to switch from simulation to real-money trading.", color = Palette.Text)
                    OutlinedTextField(value = liveText, onValueChange = { liveText = it.uppercase().take(4) }, singleLine = true, label = { Text("Type LIVE") })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        note = vm.armLive()
                        liveStep = 0
                    },
                    enabled = liveText == "LIVE",
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Red, contentColor = Palette.Text),
                ) { Text("ENABLE LIVE", fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { liveStep = 0 }) { Text("Cancel", color = Palette.Muted) } },
        )
    }
}
