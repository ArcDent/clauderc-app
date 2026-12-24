package clauderc.app.watch

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import clauderc.app.MainActivity
import clauderc.app.R
import clauderc.app.data.waitKey
import clauderc.app.machines.PendingEntry
import clauderc.app.sessions.display
import clauderc.app.ui.waitWord

private const val WAIT_CHANNEL = "wait"
private const val WATCH_CHANNEL = "watch"
private const val WAIT_ID = 1

/** The one that [WatchService] has to show while it runs. */
const val WATCH_ID = 2

/** The session a notification leads to. */
data class ChatTarget(val machineId: String, val sessionId: String)

private const val EXTRA_MACHINE = "clauderc.machine"
private const val EXTRA_SESSION = "clauderc.session"

/** Null unless the user has just tapped a notification; an intent brought back from the recent apps is an old tap. */
fun Intent.chatTarget(): ChatTarget? {
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    return ChatTarget(getStringExtra(EXTRA_MACHINE) ?: return null, getStringExtra(EXTRA_SESSION) ?: return null)
}

/** One notification per session that waits for the user, tagged with its [waitKey]. */
class WaitNotifications(private val context: Context) : WaitSink {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clauderc:watch").apply { setReferenceCounted(false) }

    init {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(WAIT_CHANNEL, "等你", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(WATCH_CHANNEL, "后台连接", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            ),
        )
    }

    /** Whether the system lets them through: the permission and the channel, which the user may turn off there. */
    fun allowed(): Boolean = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(WAIT_CHANNEL).importance != NotificationManager.IMPORTANCE_NONE

    /** Whether the user granted the permission itself; before Android 13 there is none. */
    fun permitted(): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun shown(): Set<String> = manager.activeNotifications.filter { it.id == WAIT_ID }.mapNotNullTo(HashSet()) { it.tag }

    override fun show(entry: PendingEntry, named: Boolean, quiet: Boolean) {
        val s = entry.session
        val text = listOfNotNull(waitWord(s), s.detail?.trim()?.takeIf { it.isNotEmpty() }).joinToString(" · ")
        val key = waitKey(entry.machineId, s.id)
        val open = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            // Pending intents that differ only in their extras would be the same one.
            .setData(Uri.fromParts("clauderc", key, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_MACHINE, entry.machineId)
            .putExtra(EXTRA_SESSION, s.id)
        manager.notify(
            key, WAIT_ID,
            NotificationCompat.Builder(context, WAIT_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(display(s))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSubText(entry.machineName.takeIf { named })
                .setContentIntent(activity(open))
                .setAutoCancel(true)
                .setOnlyAlertOnce(quiet)
                .build(),
        )
    }

    override fun drop(key: String) = manager.cancel(key, WAIT_ID)

    override fun stayAwake(millis: Long) = lock.acquire(millis)

    fun ongoing(): Notification = NotificationCompat.Builder(context, WATCH_CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("有会话等你时会通知你")
        .setContentIntent(activity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)))
        .setOngoing(true)
        .build()

    private fun activity(intent: Intent) = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}
