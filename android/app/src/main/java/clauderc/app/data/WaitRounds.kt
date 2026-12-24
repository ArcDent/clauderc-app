package clauderc.app.data

import clauderc.app.protocol.Machine
import clauderc.app.protocol.SessionList
import clauderc.app.ui.needsYou
import clauderc.app.ui.waitWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Names a session across machines. */
fun waitKey(machineId: String, sessionId: String) = "$machineId/$sessionId"

/**
 * Counts how often each session has started to wait for the user, so a wait that was swiped away stays
 * away while the next one of the same session is news again; so is one that asks for something else by now.
 * What waits when a machine is first seen is round 0, and a machine that drops off and comes back starts nothing new.
 */
class WaitRounds {
    private val _now = MutableStateFlow<Map<String, Int>>(emptyMap())
    val now: StateFlow<Map<String, Int>> = _now.asStateFlow()

    /** Per machine the sessions that wait, each with what for. */
    private val waiting = HashMap<String, Map<String, String>>()

    /** Per machine the connection and [SessionList.rev] of the list last taken in. */
    private val heard = HashMap<String, Pair<String?, Long>>()

    /** The rounds the user swiped away or already followed, by [waitKey]. */
    private val passed = HashMap<String, Int>()

    /**
     * Takes in what the pages' [fleet] hears while the app is [visible]. Off screen the watch has to be the first
     * to know, so what the pages still hear then waits until the app is back; the lists of before are not news again.
     */
    fun follow(scope: CoroutineScope, fleet: Fleet, visible: StateFlow<Boolean>) {
        val taken = HashMap<String, SessionList>()
        scope.launch {
            combine(fleet.machines, fleet.sessions, visible, ::Triple).collect { (machines, sessions, seen) ->
                if (!seen) return@collect
                val online = machines.orEmpty().filter { it.online }
                val fresh = online.mapNotNull { m -> sessions[m.id]?.takeIf { taken.put(m.id, it) !== it }?.let { m.id to it } }.toMap()
                update(online, fresh)
            }
        }
    }

    /** Takes in who waits now and returns those that just started to; the pages and the watch in the background both call it. */
    @Synchronized
    fun update(machines: List<Machine>, sessions: Map<String, SessionList>): List<String> {
        val started = mutableListOf<String>()
        for (m in machines) {
            if (!m.online) continue
            val list = sessions[m.id] ?: continue
            val rev = list.rev ?: 0L
            // The pages and the watch hear the same machine over two connections, and one may lag behind.
            val last = heard[m.id]
            if (rev > 0L && last != null && m.connId != null && m.connId == last.first && rev < last.second) continue
            heard[m.id] = m.connId to rev
            val next = list.sessions.filter(::needsYou).associate { waitKey(m.id, it.id) to waitWord(it) }
            waiting.put(m.id, next)?.let { before -> started += next.filter { (key, word) -> before[key] != word }.keys }
        }
        if (started.isNotEmpty()) _now.value += started.associateWith { (_now.value[it] ?: 0) + 1 }
        return started
    }

    fun round(key: String) = _now.value[key] ?: 0

    fun pass(key: String, round: Int) { passed[key] = round }

    fun isPassed(key: String) = passed[key] == round(key)
}
