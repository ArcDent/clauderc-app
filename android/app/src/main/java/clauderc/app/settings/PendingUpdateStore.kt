package clauderc.app.settings

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class PendingUpdate(val versionCode: Long, val savedAtMillis: Long)

@Serializable
data class VerifiedUpdate(
    val version: String,
    val versionCode: Long,
    val path: String,
    val sha256: String,
    val verifiedAtMillis: Long,
    val opened: Boolean,
)

interface PendingUpdateStore {
    fun load(): PendingUpdate?
    fun save(value: PendingUpdate?)
    fun loadVerified(): VerifiedUpdate?
    fun saveVerified(value: VerifiedUpdate?)
}

class PrefsPendingUpdateStore(context: Context) : PendingUpdateStore {
    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)

    override fun load(): PendingUpdate? =
        if (prefs.contains("versionCode")) PendingUpdate(prefs.getLong("versionCode", 0), prefs.getLong("savedAtMillis", 0)) else null

    override fun save(value: PendingUpdate?) {
        val edit = prefs.edit()
        if (value == null) edit.remove("versionCode").remove("savedAtMillis")
        else edit.putLong("versionCode", value.versionCode).putLong("savedAtMillis", value.savedAtMillis)
        // Android 11 can kill the process when the user grants install permission.
        edit.commit()
    }

    override fun loadVerified(): VerifiedUpdate? =
        // Read when the app starts, so a record another version wrote must not crash it.
        prefs.getString("verified", null)?.let { runCatching { Json.decodeFromString<VerifiedUpdate>(it) }.getOrNull() }

    override fun saveVerified(value: VerifiedUpdate?) {
        val edit = prefs.edit()
        if (value == null) edit.remove("verified")
        else edit.putString("verified", Json.encodeToString(value))
        edit.commit()
    }
}
