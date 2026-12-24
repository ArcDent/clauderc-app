package clauderc.app.watch

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import clauderc.app.AppContainer
import clauderc.app.ClaudercApp
import kotlinx.coroutines.launch

private const val ACTION_CHECK = "clauderc.app.CHECK_WATCH"
private const val CHECK_EVERY_MILLIS = 15 * 60_000L

private val Context.container: AppContainer get() = (applicationContext as ClaudercApp).container

/** Keeps the process and its connection alive while the phone is locked or the app is off screen; [WaitWatch] does the work. */
class WatchService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // The system may refuse when it brings the service back by itself; then opening the app starts it again.
        runCatching { ServiceCompat.startForeground(this, WATCH_ID, container.notifications.ongoing(), type) }.onFailure {
            stopSelf()
            return START_NOT_STICKY
        }
        container.watch.setRunning(true)
        armCheck(this)
        return START_STICKY
    }

    override fun onDestroy() {
        container.watch.setRunning(false)
        getSystemService(AlarmManager::class.java).cancel(checkIntent(this))
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, WatchService::class.java)
            // A plain start does whenever the app is on screen; from the background only the other one may be allowed.
            runCatching { checkNotNull(context.startService(intent)) }
                .recoverCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WatchService::class.java))
        }
    }
}

private fun checkIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
    context, 0, Intent(context, WatchReceiver::class.java).setAction(ACTION_CHECK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

private fun armCheck(context: Context) = context.getSystemService(AlarmManager::class.java)
    .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CHECK_EVERY_MILLIS, checkIntent(context))

/**
 * Brings [WatchService] back after the phone or the app was updated or restarted, has its connection looked at
 * now and then, and ends it when the user turns the notifications off in the system's settings.
 */
class WatchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = context.container
        val action = intent.action
        val done = goAsync()
        container.scope.launch {
            try {
                if (!container.wantsWatch()) return@launch WatchService.stop(context)
                WatchService.start(context)
                if (action == ACTION_CHECK) {
                    armCheck(context)
                    container.watch.check()
                }
            } finally {
                done.finish()
            }
        }
    }
}
