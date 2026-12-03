package clauderc.app.settings

import android.content.Context

data class PendingUpdate(val versionCode: Long, val savedAtMillis: Long)

interface PendingUpdateStore {
    fun load(): PendingUpdate?
    fun save(value: PendingUpdate?)
}

class PrefsPendingUpdateStore(context: Context) : PendingUpdateStore {
    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)

    override fun load(): PendingUpdate? =
        if (prefs.contains("versionCode")) PendingUpdate(prefs.getLong("versionCode", 0), prefs.getLong("savedAtMillis", 0)) else null

    override fun save(value: PendingUpdate?) {
        val edit = prefs.edit()
        if (value == null) edit.clear() else edit.putLong("versionCode", value.versionCode).putLong("savedAtMillis", value.savedAtMillis)
        // Android 11 can kill the process when the user grants install permission.
        edit.commit()
    }
}
