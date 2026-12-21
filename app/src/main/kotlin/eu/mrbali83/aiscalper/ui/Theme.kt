package eu.mrbali83.aiscalper.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.math.abs

object Palette {
    val Black = Color(0xFF000000)
    val Charcoal = Color(0xFF111113)
    val Panel = Color(0xFF1A1A1D)
    val PanelHi = Color(0xFF25252A)
    val Gold = Color(0xFFD4AF37)
    val GoldLight = Color(0xFFFFD54F)
    val GoldDim = Color(0xFF7A6522)
    val Green = Color(0xFF22C55E)
    val Red = Color(0xFFEF4444)
    val Amber = Color(0xFFF59E0B)
    val Blue = Color(0xFF60A5FA)
    val Text = Color(0xFFEDEDED)
    val Muted = Color(0xFF9CA3AF)
    val Line = Color(0xFF2E2E33)
}

@Composable
fun ScalperTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = Palette.Gold,
        onPrimary = Palette.Black,
        secondary = Palette.GoldLight,
        onSecondary = Palette.Black,
        background = Palette.Black,
        onBackground = Palette.Text,
        surface = Palette.Charcoal,
        onSurface = Palette.Text,
        surfaceVariant = Palette.Panel,
        onSurfaceVariant = Palette.Muted,
        error = Palette.Red,
        outline = Palette.Line,
    )
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}

object Fmt {
    fun money(x: Double): String = String.format(Locale.US, "%,.2f", x)
    fun signed(x: Double): String = (if (x >= 0) "+" else "−") + String.format(Locale.US, "%,.2f", abs(x))
    fun pct(x: Double): String = if (x.isNaN()) "n/a" else String.format(Locale.US, "%.2f%%", x)
    fun signedPct(x: Double): String = if (x.isNaN()) "n/a" else (if (x >= 0) "+" else "−") + String.format(Locale.US, "%.2f%%", abs(x))
    fun num(x: Double, d: Int = 2): String = if (x.isNaN()) "n/a" else String.format(Locale.US, "%.${d}f", x)
    fun price(x: Double): String = when {
        x <= 0.0 || x.isNaN() -> "—"
        x >= 1000 -> String.format(Locale.US, "%,.2f", x)
        x >= 1 -> String.format(Locale.US, "%.4f", x)
        else -> String.format(Locale.US, "%.6f", x)
    }
    fun qty(x: Double): String = String.format(Locale.US, "%.6f", x).trimEnd('0').trimEnd('.')
    fun compact(x: Double): String = when {
        x >= 1e9 -> String.format(Locale.US, "%.2fB", x / 1e9)
        x >= 1e6 -> String.format(Locale.US, "%.2fM", x / 1e6)
        x >= 1e3 -> String.format(Locale.US, "%.1fK", x / 1e3)
        else -> String.format(Locale.US, "%.0f", x)
    }
    fun pnlColor(x: Double): Color = when {
        x > 0 -> Palette.Green
        x < 0 -> Palette.Red
        else -> Palette.Text
    }
}
