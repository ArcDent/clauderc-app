package clauderc.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import clauderc.app.protocol.HandbackImage
import clauderc.app.protocol.ProtocolJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
data class HandbackRecord(val id: String, val claim: String, val text: String, val images: List<HandbackImage>, val localSend: String?)

/**
 * Text typed into a session's composer and not sent yet, kept on the phone per machine id and
 * session id. Only the text: pictures waiting to go out are not kept.
 */
class DraftStore(private val store: DataStore<Preferences>) {
    private fun prefix(machineId: String) = "draft|$machineId|"
    private fun key(machineId: String, sessionId: String) = stringPreferencesKey(prefix(machineId) + sessionId)
    private fun keptKey(machineId: String, sessionId: String) = stringPreferencesKey("draft-send|$machineId|$sessionId")
    private fun handbackPrefix(machineId: String, sessionId: String) = "handback|$machineId|$sessionId|"
    private fun handbackKey(machineId: String, sessionId: String, id: String) = stringPreferencesKey(handbackPrefix(machineId, sessionId) + id)
    private fun decodeHandback(value: String) = ProtocolJson.decodeFromString(HandbackRecord.serializer(), value)

    /** Session id to draft, for one machine. */
    fun drafts(machineId: String): Flow<Map<String, String>> = store.data.map { prefs ->
        val prefix = prefix(machineId)
        prefs.asMap().entries
            .filter { it.key.name.startsWith(prefix) }
            .associate { it.key.name.removePrefix(prefix) to it.value as String }
    }

    fun draft(machineId: String, sessionId: String): Flow<String> = store.data.map { it[key(machineId, sessionId)].orEmpty() }

    /** Blank text removes the draft. */
    suspend fun set(machineId: String, sessionId: String, text: String) = set(machineId, sessionId, text, keptSend = null)

    internal suspend fun set(machineId: String, sessionId: String, text: String, keptSend: String?) {
        store.edit { it.writeDraft(machineId, sessionId, text, keptSend) }
    }

    private fun MutablePreferences.writeDraft(machineId: String, sessionId: String, text: String, keptSend: String?) {
        val draft = key(machineId, sessionId)
        if (text.isBlank()) remove(draft) else this[draft] = text
        val owner = keptKey(machineId, sessionId)
        if (keptSend == null) remove(owner) else this[owner] = keptSend
    }

    internal suspend fun keptSend(machineId: String, sessionId: String): String? = store.data.first()[keptKey(machineId, sessionId)]

    /** Removes the draft when it is still [text], so words typed after it was sent stay. */
    suspend fun clear(machineId: String, sessionId: String, text: String) {
        store.edit { prefs ->
            val k = key(machineId, sessionId)
            if (prefs[k]?.trim() == text.trim()) {
                prefs.remove(k)
                prefs.remove(keptKey(machineId, sessionId))
            }
        }
    }

    suspend fun handbacks(machineId: String, sessionId: String): List<HandbackRecord> {
        val prefix = handbackPrefix(machineId, sessionId)
        return store.data.first().asMap().entries.filter { it.key.name.startsWith(prefix) }.map { decodeHandback(it.value as String) }
    }

    suspend fun putHandback(machineId: String, sessionId: String, record: HandbackRecord) {
        store.edit { prefs ->
            val k = handbackKey(machineId, sessionId, record.id)
            if (prefs[k] == null) prefs[k] = ProtocolJson.encodeToString(HandbackRecord.serializer(), record)
        }
    }

    suspend fun mergeHandback(machineId: String, sessionId: String, id: String, text: String, keptSend: String? = null): Boolean {
        val k = handbackKey(machineId, sessionId, id)
        var merged = false
        store.edit { prefs ->
            if (prefs[k] == null) return@edit
            prefs.remove(k)
            prefs.writeDraft(machineId, sessionId, text, keptSend)
            merged = true
        }
        return merged
    }

    suspend fun removeHandback(machineId: String, sessionId: String, id: String) {
        store.edit { it.remove(handbackKey(machineId, sessionId, id)) }
    }
}
