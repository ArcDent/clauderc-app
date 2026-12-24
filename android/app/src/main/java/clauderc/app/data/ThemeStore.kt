package clauderc.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 跟随系统 / 浅色 / 深色. */
enum class ThemeMode { System, Light, Dark }

/** The accent: the default one, wallpaper dynamic colour (Android 12+), or one of eight presets. */
enum class AccentChoice(val rgb: Long?) {
    Default(null),
    Wallpaper(null),
    Blue(0x007AFF),
    Purple(0xCB30E0),
    Pink(0xFF2D55),
    Red(0xFF383C),
    Orange(0xFF8D28),
    Yellow(0xFFCC00),
    Green(0x34C759),
    Gray(0x8E8E93),
}

data class Appearance(
    val mode: ThemeMode = ThemeMode.System,
    val accent: AccentChoice = AccentChoice.Default,
)

/** What the user picked in 设置 for the look of the app, kept on this phone. */
class ThemeStore(private val store: DataStore<Preferences>) {
    private val modeKey = stringPreferencesKey("appearance|mode")
    private val accentKey = stringPreferencesKey("appearance|accent")

    val appearance: Flow<Appearance> = store.data.map { prefs ->
        val default = Appearance()
        Appearance(
            mode = ThemeMode.entries.firstOrNull { it.name == prefs[modeKey] } ?: default.mode,
            accent = AccentChoice.entries.firstOrNull { it.name == prefs[accentKey] } ?: default.accent,
        )
    }

    suspend fun setMode(mode: ThemeMode) = store.edit { it[modeKey] = mode.name }

    suspend fun setAccent(accent: AccentChoice) = store.edit { it[accentKey] = accent.name }
}
