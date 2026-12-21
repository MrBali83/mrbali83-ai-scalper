package eu.mrbali83.aiscalper.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun GoldCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth().border(1.dp, Palette.Line, RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Palette.Panel),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 3.dp, height = 14.dp).background(Palette.Gold))
                Spacer(Modifier.width(8.dp))
                Text(title.uppercase(), color = Palette.Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
fun StatCell(label: String, value: String, modifier: Modifier = Modifier, color: Color = Palette.Text) {
    Column(modifier.padding(vertical = 2.dp)) {
        Text(label, color = Palette.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Two-column grid of label/value pairs. */
@Composable
fun StatGrid(items: List<Triple<String, String, Color>>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (l, v, c) -> StatCell(l, v, Modifier.weight(1f), c) }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun LineRow(label: String, value: String, color: Color = Palette.Text) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
    }
}

@Composable
fun Pill(text: String, color: Color, filled: Boolean = false) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (filled) color else color.copy(alpha = 0.15f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = if (filled) Palette.Black else color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Dot(color: Color, size: Dp = 9.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Palette.Gold else Palette.PanelHi)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, color = if (selected) Palette.Black else Palette.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SegmentButton(text: String, selected: Boolean, modifier: Modifier = Modifier, accent: Color = Palette.Gold, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) accent else Palette.PanelHi)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) Palette.Black else Palette.Text, fontWeight = FontWeight.Bold, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
    }
}

@Composable
fun RowScope.ActionButton(text: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.weight(1f).height(52.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = if (color == Palette.Red || color == Palette.PanelHi) Palette.Text else Palette.Black,
            disabledContainerColor = Palette.PanelHi,
            disabledContentColor = Palette.Muted,
        ),
    ) {
        Text(text, fontWeight = FontWeight.Bold, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun ScoreBar(score: Int, threshold: Int) {
    val color = when {
        score >= threshold -> Palette.Green
        score >= threshold - 15 -> Palette.Amber
        else -> Palette.Muted
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Signal strength", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text("$score / 100", color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (score / 100f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = color,
            trackColor = Palette.PanelHi,
        )
        Text("Entry threshold $threshold", color = Palette.Muted, fontSize = 11.sp)
    }
}

/** Close price with EMA9 (gold) and EMA21 (blue) overlays. */
@Composable
fun PriceChart(closes: List<Double>, ema9: List<Double>, ema21: List<Double>, modifier: Modifier = Modifier) {
    if (closes.size < 2) {
        Box(modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
            Text("Loading chart…", color = Palette.Muted, fontSize = 12.sp)
        }
        return
    }
    val all = (closes + ema9 + ema21).filter { !it.isNaN() }
    val min = all.minOrNull() ?: 0.0
    val max = all.maxOrNull() ?: 1.0
    val up = closes.last() >= closes.first()
    Canvas(modifier.fillMaxWidth().height(140.dp)) {
        val span = (max - min).takeIf { it > 0 } ?: 1.0
        fun pt(i: Int, n: Int, v: Double) = Offset(i * size.width / (n - 1).coerceAtLeast(1), (size.height * (1 - (v - min) / span)).toFloat())
        for (k in 1..3) {
            val y = size.height * k / 4f
            drawLine(Palette.Line, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        fun line(values: List<Double>, color: Color, width: Float) {
            val path = Path()
            var started = false
            values.forEachIndexed { i, v ->
                if (v.isNaN()) return@forEachIndexed
                val p = pt(i, values.size, v)
                if (!started) { path.moveTo(p.x, p.y); started = true } else path.lineTo(p.x, p.y)
            }
            if (started) drawPath(path, color, style = Stroke(width = width))
        }
        line(ema21, Palette.Blue.copy(alpha = 0.8f), 2f)
        line(ema9, Palette.Gold.copy(alpha = 0.9f), 2f)
        line(closes, if (up) Palette.Green else Palette.Red, 3f)
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirmLabel: String, danger: Boolean = false, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Panel,
        title = { Text(title, color = if (danger) Palette.Red else Palette.Gold, fontWeight = FontWeight.Bold) },
        text = { Text(text, color = Palette.Text) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = if (danger) Palette.Red else Palette.Gold, contentColor = if (danger) Palette.Text else Palette.Black),
            ) { Text(confirmLabel, fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Palette.Muted) } },
    )
}

@Composable
fun EmptyNote(text: String) {
    Text(text, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = TextAlign.Center)
}
