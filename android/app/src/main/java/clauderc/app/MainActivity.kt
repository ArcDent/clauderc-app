package clauderc.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercRoot
import clauderc.app.watch.chatTarget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {
    private val container get() = (application as ClaudercApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openTapped(intent)
        // A few bytes on disk; reading them first keeps the first frame from showing the wrong theme.
        val initial = runBlocking { container.theme.appearance.first() }
        setContent {
            val look by container.theme.appearance.collectAsStateWithLifecycle(initial)
            ClaudercRoot(look) {
                val dark = Clauderc.colors.isDark
                SideEffect { themedSystemBars(dark) }
                ClaudercNav(container)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openTapped(intent)
    }

    private fun openTapped(intent: Intent) {
        intent.chatTarget()?.let { container.opening.value = it }
    }

    override fun onResume() {
        super.onResume()
        container.update.onResume()
    }

    override fun onPause() {
        container.update.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) container.update.onFocus() else container.update.onBlur()
    }
}

/** Status and navigation bar icons follow the theme picked in 设置, not the system's. */
fun ComponentActivity.themedSystemBars(dark: Boolean) {
    enableEdgeToEdge(
        SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
        SystemBarStyle.auto(Color.argb(0xE6, 0xFF, 0xFF, 0xFF), Color.argb(0x80, 0x1B, 0x1B, 0x1B)) { dark },
    )
}
