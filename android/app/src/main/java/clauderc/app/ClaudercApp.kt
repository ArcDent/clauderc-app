package clauderc.app

import android.app.Application
import androidx.lifecycle.ProcessLifecycleOwner
import clauderc.app.net.ForegroundBinder
import clauderc.app.net.NetworkWatcher
import kotlinx.coroutines.cancel

class ClaudercApp : Application() {
    lateinit var container: AppContainer
        internal set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Connect while any screen is visible, disconnect in the background (design D10).
        ProcessLifecycleOwner.get().lifecycle.addObserver(ForegroundBinder(container.connection))
        ProcessLifecycleOwner.get().lifecycle.addObserver(ForegroundBinder(container.watch))
        NetworkWatcher(container::onNetworkChanged).register(this)
    }

    /** Phones never call this; Robolectric does after each test, whose container would otherwise work on into the next ones. */
    override fun onTerminate() {
        container.scope.cancel()
        super.onTerminate()
    }
}
