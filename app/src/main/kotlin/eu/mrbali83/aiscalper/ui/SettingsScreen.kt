package eu.mrbali83.aiscalper.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.mrbali83.aiscalper.BuildConfig
import eu.mrbali83.aiscalper.core.model.TradingMode
import eu.mrbali83.aiscalper.core.okx.OkxRegion
import eu.mrbali83.aiscalper.core.risk.RiskConfig
import eu.mrbali83.aiscalper.engine.UiState
import java.util.Locale

private data class RiskField(
    val key: String,
    val label: String,
    val get: (RiskConfig) -> Double,
    val set: (RiskConfig, Double) -> RiskConfig,
    val integer: Boolean = false,
)

private val RISK_FIELDS = listOf(
    RiskField("risk", "Risk per trade (% of equity)", { it.riskPerTradePct }, { r, v -> r.copy(riskPerTradePct = v) }),
    RiskField("maxPos", "Max open positions", { it.maxOpenPositions.toDouble() }, { r, v -> r.copy(maxOpenPositions = v.toInt()) }, true),
    RiskField("dailyLoss", "Max daily loss (%)", { it.maxDailyLossPct }, { r, v -> r.copy(maxDailyLossPct = v) }),
    RiskField("exposure", "Max total exposure (%)", { it.maxTotalExposurePct }, { r, v -> r.copy(maxTotalExposurePct = v) }),
    RiskField("consec", "Pause after consecutive losses", { it.maxConsecutiveLosses.toDouble() }, { r, v -> r.copy(maxConsecutiveLosses = v.toInt()) }, true),
    RiskField("rr", "Take-profit (R multiple)", { it.rewardRisk }, { r, v -> r.copy(rewardRisk = v) }),
    RiskField("maxStop", "Max stop-loss distance (%)", { it.maxStopLossPct }, { r, v -> r.copy(maxStopLossPct = v) }),
    RiskField("maxOrder", "Max order size (USDT)", { it.maxOrderSizeQuote }, { r, v -> r.copy(maxOrderSizeQuote = v) }),
    RiskField("maxPosPct", "Max position size (% of equity)", { it.maxPositionExposurePct }, { r, v -> r.copy(maxPositionExposurePct = v) }),
    RiskField("minScore", "Min entry score (0–100)", { it.minEntryScore.toDouble() }, { r, v -> r.copy(minEntryScore = v.toInt()) }, true),
    RiskField("spread", "Max spread (%)", { it.maxSpreadPct }, { r, v -> r.copy(maxSpreadPct = v) }),
    RiskField("depth", "Min order-book depth (USDT)", { it.minDepthQuote }, { r, v -> r.copy(minDepthQuote = v) }),
    RiskField("vol", "Volatility limit (ATR %)", { it.maxEntryAtrPct }, { r, v -> r.copy(maxEntryAtrPct = v) }),
    RiskField("anomaly", "Anomaly limit (bar move %)", { it.anomalyMovePct }, { r, v -> r.copy(anomalyMovePct = v) }),
    RiskField("feeRatio", "Min target ÷ round-trip costs", { it.minRewardToCostRatio }, { r, v -> r.copy(minRewardToCostRatio = v) }),
    RiskField("target", "Daily profit target (%)", { it.dailyProfitTargetPct }, { r, v -> r.copy(dailyProfitTargetPct = v) }),
    RiskField("beR", "Break-even after (R)", { it.breakEvenAtR }, { r, v -> r.copy(breakEvenAtR = v) }),
    RiskField("trailR", "Trailing starts at (R)", { it.trailingStartR }, { r, v -> r.copy(trailingStartR = v) }),
    RiskField("trailAtr", "Trailing distance (× ATR)", { it.trailingAtrMult }, { r, v -> r.copy(trailingAtrMult = v) }),
    RiskField("slip", "Assumed slippage (%)", { it.slippagePct }, { r, v -> r.copy(slippagePct = v) }),
    RiskField("taker", "Taker fee (%) – synced from OKX", { it.takerFeePct }, { r, v -> r.copy(takerFeePct = v) }),
    RiskField("maker", "Maker fee (%) – synced from OKX", { it.makerFeePct }, { r, v -> r.copy(makerFeePct = v) }),
)

private fun show(v: Double, integer: Boolean): String =
    if (integer) v.toInt().toString() else String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')

@Composable
fun SettingsScreen(s: UiState, vm: MainViewModel) {
    val st = s.settings
    var info by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GoldCard("OKX region") {
            OkxRegion.entries.forEach { r ->
                Row(Modifier.fillMaxWidth().clickable { vm.updateSettings { it.copy(region = r) } }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = st.region == r, onClick = { vm.updateSettings { it.copy(region = r) } }, colors = RadioButtonDefaults.colors(selectedColor = Palette.Gold))
                    Text(r.label, color = Palette.Text, fontSize = 14.sp)
                }
            }
            Text("Accounts registered in Austria / the EU use Europe (EEA). Your API keys only work on the region where the account is registered.", color = Palette.Muted, fontSize = 12.sp)
        }

        KeysCard(TradingMode.DEMO, s.hasDemoKeys, s.demoKeyMasked, vm)
        KeysCard(TradingMode.LIVE, s.hasLiveKeys, s.liveKeyMasked, vm)

        GoldCard("Trading pairs") {
            st.pairs.forEach { p ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(p.replace("-", "/"), color = Palette.Text, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = p in st.enabledPairs,
                        onCheckedChange = { on -> vm.updateSettings { it.copy(enabledPairs = if (on) it.enabledPairs + p else it.enabledPairs - p) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = Palette.Gold, checkedThumbColor = Palette.Black),
                    )
                }
            }
            var newPair by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newPair, onValueChange = { newPair = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '-' } },
                    label = { Text("Add pair e.g. ADA-USDT") }, singleLine = true, modifier = Modifier.weight(1f),
                )
                Row(Modifier.weight(0.5f)) {
                    ActionButton("ADD", Palette.Gold, enabled = newPair.matches(Regex("[A-Z0-9]{2,10}-USDT"))) {
                        val p = newPair
                        vm.updateSettings { it.copy(pairs = (it.pairs + p).distinct(), enabledPairs = it.enabledPairs + p) }
                        newPair = ""
                    }
                }
            }
            Text("Only highly liquid USDT spot pairs are recommended. Spot only – no leverage, no short selling.", color = Palette.Muted, fontSize = 12.sp)
        }

        RiskCard(st.risk, vm) { info = it }

        GoldCard("Paper account") {
            var cap by remember(st.risk.startingCapital) { mutableStateOf(show(st.risk.startingCapital, false)) }
            OutlinedTextField(
                value = cap, onValueChange = { cap = it }, label = { Text("Starting capital (USDT)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("SAVE CAPITAL", Palette.PanelHi) {
                    cap.toDoubleOrNull()?.let { v -> vm.updateSettings { it.copy(risk = it.risk.copy(startingCapital = v)) } }
                    info = "Capital saved – press RESET to apply it to the paper account"
                }
                ActionButton("RESET PAPER", Palette.Red) { info = vm.resetPaper() ?: "Paper account reset" }
            }
        }

        GoldCard("Notifications") {
            ToggleRow("Sound", st.notifySound) { on -> vm.updateSettings { it.copy(notifySound = on) } }
            ToggleRow("Vibration", st.notifyVibrate) { on -> vm.updateSettings { it.copy(notifyVibrate = on) } }
            Text("Alerts: bot started/stopped, BUY/SELL executed, stop-loss, take-profit, daily target, daily loss limit, API disconnected, emergency stop.", color = Palette.Muted, fontSize = 12.sp)
        }

        val context = LocalContext.current
        GoldCard("Background operation") {
            Text("While the bot runs, a foreground service keeps it alive with the app closed. For best reliability allow the app to run without battery restrictions.", color = Palette.Muted, fontSize = 12.sp)
            Row {
                ActionButton("BATTERY SETTINGS", Palette.PanelHi) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
            }
        }

        GoldCard("About") {
            LineRow("App", "MRBALI83 AI SCALPER")
            LineRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            LineRow("Package", BuildConfig.APPLICATION_ID)
            Text(
                "Spot trend-scalping bot for OKX. API keys are encrypted with the Android Keystore; never enable withdrawal permission on your keys. " +
                    "No profit is guaranteed. Not financial advice.",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }
        info?.let { Text(it, color = Palette.Amber, fontSize = 13.sp) }
        Spacer(Modifier.height(60.dp))
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.Text, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = Palette.Gold, checkedThumbColor = Palette.Black))
    }
}

@Composable
private fun KeysCard(mode: TradingMode, saved: Boolean, masked: String, vm: MainViewModel) {
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    val title = if (mode == TradingMode.DEMO) "OKX demo API keys" else "OKX live API keys"
    GoldCard(title, trailing = { Pill(if (saved) "SAVED" else "MISSING", if (saved) Palette.Green else Palette.Muted) }) {
        if (saved) Text("Stored key: $masked (encrypted)", color = Palette.Text, fontSize = 13.sp)
        Text(
            if (mode == TradingMode.DEMO) "Create in OKX → Trade → Demo trading → API. Permissions: Read + Trade only."
            else "Create in OKX → API. Permissions: Read + Trade only. NEVER enable Withdraw. Bind your IP if you can.",
            color = Palette.Muted, fontSize = 12.sp,
        )
        OutlinedTextField(value = key, onValueChange = { key = it.trim() }, label = { Text("API key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = secret, onValueChange = { secret = it.trim() }, label = { Text("Secret key") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(
            value = pass, onValueChange = { pass = it }, label = { Text("Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("SAVE", Palette.Gold, enabled = key.isNotBlank() && secret.isNotBlank() && pass.isNotBlank()) {
                result = vm.saveKeys(mode, key, secret, pass) ?: "Saved and encrypted"
                key = ""; secret = ""; pass = ""
            }
            ActionButton("TEST", Palette.PanelHi, enabled = saved) { vm.testKeys(mode); result = "Testing… see message below" }
            ActionButton("DELETE", Palette.PanelHi, enabled = saved) { vm.clearKeys(mode); result = "Keys deleted" }
        }
        result?.let { Text(it, color = Palette.Amber, fontSize = 12.sp) }
    }
}

@Composable
private fun RiskCard(risk: RiskConfig, vm: MainViewModel, onInfo: (String) -> Unit) {
    val values = remember(risk) { mutableStateMapOf<String, String>().apply { RISK_FIELDS.forEach { put(it.key, show(it.get(risk), it.integer)) } } }
    var trailing by remember(risk) { mutableStateOf(risk.trailingEnabled) }
    var breakEven by remember(risk) { mutableStateOf(risk.breakEvenEnabled) }
    var stopAtTarget by remember(risk) { mutableStateOf(risk.stopAtDailyTarget) }
    GoldCard("Risk management") {
        Text("Defaults follow the spec: 0.5% risk, 3 positions, 2% daily loss, 30% exposure, pause after 3 losses, 1.5R target. Values are clamped to safe ranges.", color = Palette.Muted, fontSize = 12.sp)
        RISK_FIELDS.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { f ->
                    OutlinedTextField(
                        value = values[f.key].orEmpty(),
                        onValueChange = { values[f.key] = it },
                        label = { Text(f.label, fontSize = 11.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = if (f.integer) KeyboardType.Number else KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        ToggleRow("Trailing stop", trailing) { trailing = it }
        ToggleRow("Break-even protection", breakEven) { breakEven = it }
        ToggleRow("Stop new trades at daily target", stopAtTarget) { stopAtTarget = it }
        Row {
            ActionButton("SAVE RISK SETTINGS", Palette.Gold) {
                var r = risk.copy(trailingEnabled = trailing, breakEvenEnabled = breakEven, stopAtDailyTarget = stopAtTarget)
                RISK_FIELDS.forEach { f -> values[f.key]?.replace(',', '.')?.toDoubleOrNull()?.let { v -> r = f.set(r, v) } }
                vm.updateSettings { it.copy(risk = r) }
                onInfo("Risk settings saved")
            }
        }
        Text("Martingale, averaging down and size increases after losses are not possible by design.", color = Palette.Muted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}
