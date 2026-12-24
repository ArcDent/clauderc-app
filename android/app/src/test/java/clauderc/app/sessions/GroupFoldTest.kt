package clauderc.app.sessions

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.Fleet
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.SessionList
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.theme.ClaudercTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A folded profile group keeps only its header, with the counts, and stays folded when the page is rebuilt. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h1400dp")
class GroupFoldTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val relay = FakeRelay().apply {
        respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
    }
    private val fleetScope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val storeScope = CoroutineScope(Dispatchers.IO + Job())

    @After fun tearDown() {
        fleetScope.cancel()
        storeScope.cancel()
    }

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private val fleet by lazy { Fleet(relay, fleetScope) }
    private val store by lazy { profileNames(tmp.root, storeScope) }
    private var vm by mutableStateOf<SessionsViewModel?>(null)

    private fun show() {
        vm = SessionsViewModel("m-1", fleet, relay, store)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                val current = vm!!
                val state by current.state.collectAsState()
                SessionsScreen(state, {}, {}, {}, { _, _ -> }, {}, {}, onToggle = current::toggle, initialInkTab = InkListTab.All)
            }
        }
    }

    @Test fun foldShowsCountsAndSurvivesRebuild() {
        runBlocking { store.rename("m-1", "api.anthropic.com", "官方") }
        show()
        compose.waitUntil(5_000) { has("迁移脚本审查") && has("官方") }

        compose.onNodeWithText("官方").performClick()
        compose.waitUntil(5_000) { !has("迁移脚本审查") }
        compose.onNode(hasText("官方") and hasText("2 个会话") and hasText("1 个等你")).assertIsDisplayed()
        compose.onNodeWithText("周报整理").assertIsDisplayed()

        // A new view model reads the fold back from the phone's settings.
        compose.runOnUiThread { vm = SessionsViewModel("m-1", fleet, relay, store) }
        compose.waitUntil(5_000) { has("2 个会话") && has("1 个等你") && !has("迁移脚本审查") }

        compose.onNodeWithText("官方").performClick()
        compose.waitUntil(5_000) { has("迁移脚本审查") }
        compose.onNodeWithText("迁移脚本审查").assertIsDisplayed()
    }

    @Test fun aSavedFoldNeverHidesTheEmptyProfileOrItsDeleteButton() {
        runBlocking { store.setCollapsed("m-1", "anyrouter.top", true) }
        show()
        compose.waitUntil(5_000) { has("没有会话") }
        compose.onNodeWithText("anyrouter.top").assert(!hasClickAction())
        compose.onNodeWithTag("forgetProfile:anyrouter.top").assertIsDisplayed()
        compose.onNodeWithText("0 个会话").assertDoesNotExist()
        compose.runOnUiThread { vm = SessionsViewModel("m-1", fleet, relay, store) }
        compose.waitUntil(5_000) { has("没有会话") }
        compose.onNodeWithTag("forgetProfile:anyrouter.top").assertIsDisplayed()
    }
}
