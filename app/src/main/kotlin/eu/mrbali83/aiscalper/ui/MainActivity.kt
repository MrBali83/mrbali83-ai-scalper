package eu.mrbali83.aiscalper.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.okx.WsState

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { ScalperTheme { AppRoot() } }
    }
}

private data class Tab(val label: String, val icon: ImageVector)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: MainViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var disclaimer by remember { mutableStateOf(!vm.disclaimerAccepted()) }
    val tabs = listOf(
        Tab("Dashboard", Icons.Filled.Home),
        Tab("Control", Icons.Filled.PlayArrow),
        Tab("Trades", Icons.AutoMirrored.Filled.List),
        Tab("Backtest", Icons.Filled.DateRange),
        Tab("Settings", Icons.Filled.Settings),
    )
    Scaffold(
        containerColor = Palette.Black,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("MRBALI83 AI SCALPER", color = Palette.Gold, fontWeight = FontWeight.Black, fontSize = 18.sp, letterSpacing = 1.sp)
                        Text("${s.mode.label} · ${statusLabel(s.status)}", color = Palette.Muted, fontSize = 12.sp)
                    }
                },
                actions = {
                    val live = s.wsPublic == WsState.CONNECTED && s.wsBusiness == WsState.CONNECTED
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp)) {
                        Dot(if (live) Palette.Green else if (s.wsPublic == WsState.CONNECTING) Palette.Amber else Palette.Red)
                        Spacer(Modifier.width(6.dp))
                        Text(if (live) "LIVE DATA" else "OFFLINE", color = Palette.Muted, fontSize = 11.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.Black),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Palette.Charcoal) {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, fontSize = 10.sp, maxLines = 1, softWrap = false) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Palette.Black,
                            selectedTextColor = Palette.Gold,
                            indicatorColor = Palette.Gold,
                            unselectedIconColor = Palette.Muted,
                            unselectedTextColor = Palette.Muted,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                0 -> DashboardScreen(s, vm)
                1 -> ControlScreen(s, vm)
                2 -> TradesScreen(s, vm)
                3 -> BacktestScreen(s, vm)
                else -> SettingsScreen(s, vm)
            }
            s.message?.let { msg ->
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Palette.PanelHi)
                        .clickable { vm.dismissMessage() }
                        .padding(14.dp),
                ) {
                    Text(msg, color = Palette.Text, fontSize = 14.sp)
                }
            }
        }
    }
    if (disclaimer) {
        AlertDialog(
            onDismissRequest = { },
            containerColor = Palette.Panel,
            title = { Text("Risk disclaimer", color = Palette.Gold, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Crypto trading carries a high risk of loss. This bot does not guarantee profits; " +
                        "past or simulated results do not predict future results. Start with Paper trading, " +
                        "then OKX Demo, and only risk money you can afford to lose. This app is not financial advice.",
                    color = Palette.Text,
                )
            },
            confirmButton = {
                Button(
                    onClick = { vm.acceptDisclaimer(); disclaimer = false },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Gold, contentColor = Palette.Black),
                ) { Text("I understand", fontWeight = FontWeight.Bold) }
            },
        )
    }
}

fun statusLabel(st: BotStatus): String = when (st) {
    BotStatus.RUNNING -> "Running"
    BotStatus.PAUSED -> "Paused"
    BotStatus.HALTED -> "Halted"
    BotStatus.STOPPED -> "Stopped"
}
