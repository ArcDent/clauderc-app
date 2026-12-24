package clauderc.app.watch

import clauderc.app.data.Fleet
import clauderc.app.data.WaitRounds
import clauderc.app.data.waitKey
import clauderc.app.machines.PendingEntry
import clauderc.app.machines.collectPendingOnline
import clauderc.app.net.ConnectionState
import clauderc.app.net.ForegroundAware
import clauderc.app.net.RelayHub
import clauderc.app.net.RelayLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The phone's side of [WaitWatch]: its notifications, and keeping the processor on for a moment. */
interface WaitSink {
    /** The sessions with a notification up, by [waitKey]. */
    fun shown(): Set<String>

    /**
     * Tells that [entry] waits for the user; [named] when the machine's name is needed to tell sessions apart.
     * [quiet] only changes what the notification that is up says.
     */
    fun show(entry: PendingEntry, named: Boolean, quiet: Boolean = false)
    fun drop(key: String)

    /** Keeps the phone from sleeping for the next [millis], instead of what was asked before. */
    fun stayAwake(millis: Long)
}

/** For a request and its answer to get through. */
private const val SETTLE_MILLIS = 5_000L

/** For a line to be dialled again. */
private const val DIAL_MILLIS = 60_000L

/** After this many failed attempts the phone may sleep between them. */
private const val DIAL_ATTEMPTS = 5

private const val CHECK_TIMEOUT_MILLIS = 10_000L

/**
 * Watches for sessions that start to wait for the user while the app is off screen, over a connection of
 * its own: the one of the pages closes then, so that no chat or terminal keeps a computer busy for nobody.
 * It runs only while [WatchService] does. What waited before is no news, as in [WaitRounds], which the pages
 * share: what they last showed is where the watch goes on from.
 */
class WaitWatch(
    scope: CoroutineScope,
    /** Relay connections for this alone; they are open only while the watch is on. */
    private val hub: RelayHub,
    private val waits: WaitRounds,
    private val sink: WaitSink,
) : ForegroundAware {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    private val running = MutableStateFlow(false)
    private val on get() = running.value && !_visible.value

    init {
        scope.launch {
            combine(running, _visible) { r, v -> r && !v }.distinctUntilChanged().collectLatest { if (it) watch() }
        }
    }

    /** The app came on screen, where everything can be seen, or left it. */
    override fun setForeground(value: Boolean) {
        _visible.value = value
        if (value) sink.shown().forEach(sink::drop)
    }

    fun setRunning(value: Boolean) { running.value = value }

    /** The machines as the watch sees them; null while it is off. */
    @Volatile
    private var fleet: Fleet? = null

    /** The line that stood beside each waiting session last. */
    private val said = HashMap<String, String?>()

    private suspend fun watch(): Nothing = try {
        coroutineScope {
            val fleet = Fleet(hub, this, background = true)
            this@WaitWatch.fleet = fleet
            said.clear()
            launch { combine(fleet.machines, fleet.sessions, ::Pair).collect { report(fleet) } }
            launch { stayAwakeWhileDialling() }
            hub.setForeground(true)
            awaitCancellation()
        }
    } finally {
        fleet = null
        hub.setForeground(false)
        // One may have gone up while the app was coming on screen.
        if (_visible.value) sink.shown().forEach(sink::drop)
    }

    private fun report(fleet: Fleet) {
        val machines = fleet.machines.value.orEmpty()
        val sessions = fleet.sessions.value
        val started = waits.update(machines, sessions)
        val waiting = collectPendingOnline(machines, sessions).associateBy { waitKey(it.machineId, it.session.id) }
        val shown = sink.shown()
        for ((key, entry) in waiting) {
            val news = key in started
            val changed = said.put(key, entry.session.detail) != entry.session.detail
            if (news || changed && key in shown) sink.show(entry, named = machines.size > 1, quiet = !news)
        }
        // A machine that is offline or not read yet says nothing about its sessions; one that is no longer paired is over with.
        val told = machines.filter { it.online && it.id in sessions }.map { waitKey(it.id, "") }
        val all = fleet.machines.value != null && hub.allListed
        for (key in shown - waiting.keys) {
            if (told.any(key::startsWith) || all && machines.none { key.startsWith(waitKey(it.id, "")) }) sink.drop(key)
        }
        said.keys.retainAll { key -> key in waiting || told.none(key::startsWith) }
    }

    /** A sleeping phone would put off the next attempt until something else wakes it. */
    private suspend fun stayAwakeWhileDialling() {
        val tries = HashMap<String, Int>()
        fun RelayLink.dialling(): Boolean {
            when (state) {
                is ConnectionState.Waiting -> tries[relay] = state.attempt
                ConnectionState.Connected -> tries.remove(relay)
                else -> Unit
            }
            return (state is ConnectionState.Waiting || state is ConnectionState.Connecting) && (tries[relay] ?: 0) < DIAL_ATTEMPTS
        }
        hub.links.collect { links -> sink.stayAwake(if (links.count { it.dialling() } > 0) DIAL_MILLIS else SETTLE_MILLIS) }
    }

    /** The network changed: a connection of the watch is dialled again. */
    fun onNetworkChanged() {
        if (!on) return
        sink.stayAwake(DIAL_MILLIS)
        hub.onNetworkChanged()
    }

    /**
     * Finds out whether the relays are still there, and dials them again if not. A phone asleep does not
     * notice a connection that died without a word.
     */
    suspend fun check() {
        if (!on) return
        sink.stayAwake(CHECK_TIMEOUT_MILLIS + SETTLE_MILLIS)
        val alive = hub.links.value.all { it.state is ConnectionState.Connected } &&
            withTimeoutOrNull(CHECK_TIMEOUT_MILLIS) { fleet?.reload() } == true
        if (!alive) onNetworkChanged()
    }
}
