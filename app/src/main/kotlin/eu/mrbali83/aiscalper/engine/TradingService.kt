package eu.mrbali83.aiscalper.engine

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import eu.mrbali83.aiscalper.core.engine.BotStatus
import eu.mrbali83.aiscalper.notify.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the trading engine alive while the app UI is closed.
 * It never starts trading by itself: after a restart the bot is always STOPPED (START_NOT_STICKY).
 */
class TradingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        BotRuntime.init(applicationContext)
        val n = BotRuntime.notifier.serviceNotification("Starting…")
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifier.SERVICE_ID, n, type)
        acquireWakeLock()
        scope.launch {
            BotRuntime.ui.map { serviceText(it) }.distinctUntilChanged().collect { BotRuntime.notifier.updateService(it) }
        }
        scope.launch {
            delay(8_000) // grace period while START is being processed
            while (isActive) {
                if (!keepAlive(BotRuntime.ui.value)) {
                    stopSelf()
                    break
                }
                delay(5_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun keepAlive(s: UiState): Boolean =
        s.status == BotStatus.RUNNING || s.status == BotStatus.PAUSED || s.positions.isNotEmpty() || s.busy

    private fun serviceText(s: UiState): String {
        val st = when (s.status) {
            BotStatus.RUNNING -> "Running"
            BotStatus.PAUSED -> "Paused"
            BotStatus.HALTED -> "Halted"
            BotStatus.STOPPED -> "Stopped"
        }
        return "$st · ${s.mode.label} · ${s.activePairs.size} pairs · ${s.positions.size} open"
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MRBALI83:TradingEngine").apply {
            setReferenceCounted(false)
            acquire(WAKE_MS)
        }
        scope.launch {
            while (isActive) {
                delay(WAKE_MS - 600_000L)
                wakeLock?.acquire(WAKE_MS)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val WAKE_MS = 6 * 60 * 60 * 1000L

        fun start(ctx: Context): Boolean = try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, TradingService::class.java))
            true
        } catch (e: Exception) {
            false
        }
    }
}
