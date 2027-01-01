package clauderc.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The look picked in 设置 starts at the system mode and the default accent, and survives restart. */
class ThemeStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun startsAtTheDefaultsAndReadsBackWhatWasSet() = runTest {
        val file = File(tmp.root, "settings.preferences_pb")
        val job = Job()
        val first = ThemeStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + job), produceFile = { file }))

        assertEquals(Appearance(ThemeMode.System), first.appearance.first())

        first.setMode(ThemeMode.Dark)
        job.cancelAndJoin()

        // A new data store on the same file, as after the app restarts.
        val second = ThemeStore(PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { file }))
        assertEquals(Appearance(ThemeMode.Dark), second.appearance.first())
    }

    /** Earlier versions had more looks to pick from; what they left in the file changes nothing. */
    @Test fun aLookPickedInAnEarlierVersionIsPassedOver() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { File(tmp.root, "old.preferences_pb") })
        store.edit {
            it[stringPreferencesKey("appearance|accent")] = "Green"
            it[stringPreferencesKey("appearance|style")] = "Tile"
            it[stringPreferencesKey("appearance|plateInk")] = "Blue"
            it[stringPreferencesKey("appearance|mode")] = "Dark"
        }
        val mode = ThemeStore(store).appearance.first().mode
        assertEquals(ThemeMode.Dark, mode)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFD97757), clauderc.app.ui.theme.palette(mode == ThemeMode.Dark).accent)
    }
}
