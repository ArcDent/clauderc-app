package clauderc.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Whether 「等你时通知」 is on in 设置, kept on this phone; off until the user turns it on. */
class WaitAlertStore(private val store: DataStore<Preferences>) {
    private val key = booleanPreferencesKey("waitAlerts")

    val on: Flow<Boolean> = store.data.map { it[key] == true }

    suspend fun set(value: Boolean) = store.edit { it[key] = value }
}
