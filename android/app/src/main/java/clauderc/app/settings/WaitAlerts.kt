package clauderc.app.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import clauderc.app.AppContainer
import kotlinx.coroutines.launch

/**
 * 「等你时通知」 as 设置 shows it, and what turning it does. It is on only while the system lets the
 * notifications through; turning it on asks for that first, then for the battery exemption without which the
 * system cuts the connection of a phone that lies locked for long.
 */
@Composable
internal fun rememberWaitAlerts(container: AppContainer): Pair<Boolean, (Boolean) -> Unit> {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val on by container.waitAlertsOn.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(container.notifications.allowed()) }
    // The user may come back from the system's settings.
    LifecycleResumeEffect(Unit) {
        allowed = container.notifications.allowed()
        onPauseOrDispose {}
    }
    fun save(value: Boolean) {
        container.scope.launch { container.waitAlerts.set(value) }
        if (value) context.askForBatteryExemption()
    }
    fun canAsk() = Build.VERSION.SDK_INT >= 33 && activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
    var couldAsk by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = container.notifications.allowed()
        when {
            allowed -> save(true)
            // Refused for good earlier on: the system no longer asks, only its settings can change that.
            !couldAsk && !canAsk() -> context.openNotificationSettings()
            else -> container.notice("没有通知权限，开不了")
        }
    }
    return Pair(on && allowed) { value ->
        when {
            !value || allowed -> save(value)
            Build.VERSION.SDK_INT >= 33 && !container.notifications.permitted() -> {
                couldAsk = canAsk()
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> context.openNotificationSettings()
        }
    }
}

private fun Context.openNotificationSettings() {
    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
}

@SuppressLint("BatteryLife")
private fun Context.askForBatteryExemption() {
    if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) return
    // Some phones have no such page; the notifications then work as far as the system lets them.
    runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null))) }
}
