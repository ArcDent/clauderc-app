package clauderc.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 跟随系统 / 浅色 / 深色. */
enum class ThemeMode { System, Light, Dark }

data class Appearance(
    val mode: ThemeMode = ThemeMode.System,
)

/** What the user picked in 设置 for the look of the app, kept on this phone. */
class ThemeStore(private val store: DataStore<Preferences>) {
    private val modeKey = stringPreferencesKey("appearance|mode")

    val appearance: Flow<Appearance> = store.data.map { prefs ->
        val default = Appearance()
        Appearance(
            mode = ThemeMode.entries.firstOrNull { it.name == prefs[modeKey] } ?: default.mode,
        )
    }

    suspend fun setMode(mode: ThemeMode) = store.edit { it[modeKey] = mode.name }
}
