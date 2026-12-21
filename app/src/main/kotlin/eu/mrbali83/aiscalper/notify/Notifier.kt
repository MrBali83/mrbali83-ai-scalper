package eu.mrbali83.aiscalper.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import eu.mrbali83.aiscalper.R
import eu.mrbali83.aiscalper.core.engine.NotifyKind
import eu.mrbali83.aiscalper.ui.MainActivity
import java.util.concurrent.atomic.AtomicInteger

/** Android notifications. Separate channels implement the sound / vibration settings. */
class Notifier(private val ctx: Context) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private val ids = AtomicInteger(2_000)

    fun ensureChannels() {
        val pattern = longArrayOf(0, 250, 120, 250)
        val service = NotificationChannel(CH_SERVICE, "Bot running", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        val loud = NotificationChannel(CH_LOUD, "Trade alerts (sound + vibration)", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = pattern
        }
        val sound = NotificationChannel(CH_SOUND, "Trade alerts (sound only)", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(false)
        }
        val vibrate = NotificationChannel(CH_VIBRATE, "Trade alerts (vibration only)", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = pattern
        }
        val silent = NotificationChannel(CH_SILENT, "Trade alerts (silent)", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannels(listOf(service, loud, sound, vibrate, silent))
    }

    private fun allowed(): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun post(kind: NotifyKind, title: String, text: String, sound: Boolean, vibrate: Boolean) {
        if (!allowed()) return
        val channel = when {
            sound && vibrate -> CH_LOUD
            sound -> CH_SOUND
            vibrate -> CH_VIBRATE
            else -> CH_SILENT
        }
        val important = kind in setOf(NotifyKind.EMERGENCY, NotifyKind.DAILY_LOSS, NotifyKind.API_DISCONNECTED, NotifyKind.REVIEW_REQUIRED)
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_bot)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setColor(if (important) 0xFFEF4444.toInt() else 0xFFD4AF37.toInt())
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(ids.incrementAndGet(), n)
    }

    fun serviceNotification(text: String): Notification =
        NotificationCompat.Builder(ctx, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_bot)
            .setContentTitle("MRBALI83 AI SCALPER")
            .setContentText(text)
            .setColor(0xFFD4AF37.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .build()

    fun updateService(text: String) {
        if (allowed()) nm.notify(SERVICE_ID, serviceNotification(text))
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val SERVICE_ID = 1001
        const val CH_SERVICE = "bot_service"
        const val CH_LOUD = "alerts_loud"
        const val CH_SOUND = "alerts_sound"
        const val CH_VIBRATE = "alerts_vibrate"
        const val CH_SILENT = "alerts_silent"
    }
}
