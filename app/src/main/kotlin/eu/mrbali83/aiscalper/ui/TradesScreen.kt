package eu.mrbali83.aiscalper.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.data.EventEntity
import eu.mrbali83.aiscalper.engine.UiState
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss")

private fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(TIME)

@Composable
fun TradesScreen(s: UiState, vm: MainViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SegmentButton("TRADES (${s.trades.size})", tab == 0, Modifier.weight(1f)) { tab = 0 }
            SegmentButton("EVENT LOG", tab == 1, Modifier.weight(1f)) { tab = 1 }
            SegmentButton("EXPORT CSV", false, Modifier.weight(1f)) {
                scope.launch {
                    val uri = vm.exportCsv() ?: return@launch
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/csv")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, "MRBALI83 AI SCALPER trades")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Export trades"))
                }
            }
        }
        LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 80.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tab == 0) {
                if (s.trades.isEmpty()) item { EmptyNote("No closed trades yet.") }
                items(s.trades, key = { it.id }) { TradeRow(it) }
            } else {
                if (s.events.isEmpty()) item { EmptyNote("No events yet.") }
                items(s.events, key = { it.id }) { EventRow(it) }
            }
        }
    }
}

@Composable
private fun TradeRow(t: ClosedTrade) {
    GoldCard(t.instId.replace("-", "/") + " · " + t.mode.label, trailing = { Text(Fmt.signed(t.netPnl), color = Fmt.pnlColor(t.netPnl), fontWeight = FontWeight.Bold) }) {
        Row(Modifier.fillMaxWidth()) {
            StatCell("Entry", Fmt.price(t.entryPrice), Modifier.weight(1f))
            StatCell("Exit", Fmt.price(t.exitPrice), Modifier.weight(1f))
            StatCell("Size", Fmt.qty(t.qty), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            StatCell("Fees", Fmt.money(t.fees), Modifier.weight(1f), Palette.Amber)
            StatCell("R multiple", Fmt.num(t.rMultiple), Modifier.weight(1f), Fmt.pnlColor(t.rMultiple))
            StatCell("Exit", t.exitReason.label, Modifier.weight(1f))
        }
        Text("${time(t.entryTime)} → ${time(t.exitTime)}", color = Palette.Muted, fontSize = 12.sp)
        Text(t.strategy, color = Palette.Muted, fontSize = 12.sp)
    }
}

@Composable
private fun EventRow(e: EventEntity) {
    val color = when (e.level) {
        "ERROR" -> Palette.Red
        "WARN" -> Palette.Amber
        else -> Palette.Text
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row {
            Text(time(e.ts), color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(e.category, color = Palette.Gold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(e.message, color = color, fontSize = 13.sp)
        HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 6.dp))
    }
}
