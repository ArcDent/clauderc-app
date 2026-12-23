package clauderc.app.data

import clauderc.app.protocol.Machine
import clauderc.app.protocol.SessionList
import clauderc.app.ui.needsYou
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
 * away while the next one of the same session is news again. What waits when a machine is first seen is
 * round 0, and a machine that drops off and comes back starts nothing new.
 */
class WaitRounds {
    private val _now = MutableStateFlow<Map<String, Int>>(emptyMap())
    val now: StateFlow<Map<String, Int>> = _now.asStateFlow()

    private val waiting = HashMap<String, Set<String>>()

    /** The rounds the user swiped away or already followed, by [waitKey]. */
    private val passed = HashMap<String, Int>()

    fun follow(scope: CoroutineScope, fleet: Fleet) {
        scope.launch { combine(fleet.machines, fleet.sessions, ::Pair).collect { (machines, sessions) -> update(machines.orEmpty(), sessions) } }
    }

    fun update(machines: List<Machine>, sessions: Map<String, SessionList>) {
        val started = mutableListOf<String>()
        for (m in machines) {
            if (!m.online) continue
            val next = sessions[m.id]?.sessions?.filter(::needsYou)?.mapTo(HashSet()) { waitKey(m.id, it.id) } ?: continue
            waiting.put(m.id, next)?.let { before -> started += next - before }
        }
        if (started.isNotEmpty()) _now.value += started.associateWith { (_now.value[it] ?: 0) + 1 }
    }

    fun round(key: String) = _now.value[key] ?: 0

    fun pass(key: String, round: Int) { passed[key] = round }

    fun isPassed(key: String) = passed[key] == round(key)
}
