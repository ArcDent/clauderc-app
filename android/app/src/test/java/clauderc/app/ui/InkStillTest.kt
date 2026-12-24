package clauderc.app.ui

import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import clauderc.app.testing.session
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.PendingKind
import clauderc.app.protocol.Pending
import clauderc.app.chat.ChatUiState
import clauderc.app.chat.ChatScreen
import clauderc.app.chat.ChatActions
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.machines.InkHubSheet
import clauderc.app.sessions.SlidingColumn
import clauderc.app.testing.machine
import clauderc.app.ui.components.InkOrb
import clauderc.app.ui.theme.ClaudercTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** With the system's animations off, 浮墨's new moves are over at once. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkStillTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        effectContext = object : MotionDurationScale { override val scaleFactor = 0f },
    )

    private fun frames(n: Int) {
        Snapshot.sendApplyNotifications()
        repeat(n) { compose.mainClock.advanceTimeByFrame() }
    }

    @Test fun rowsAndTheOrbAreThereAtOnce() {
        var order by mutableStateOf(listOf("a", "b"))
        var waiting by mutableIntStateOf(0)
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize()) {
                    SlidingColumn(order) { order.forEach { id -> key(id) { Box(Modifier.layoutId(id).fillMaxWidth().height(60.dp).testTag(id)) } } }
                    InkOrb(waiting) {}
                }
            }
        }
        compose.waitForIdle()
        fun top(id: String) = compose.onNodeWithTag(id).fetchSemanticsNode().boundsInRoot.top
        val first = top("a")
        val second = top("b")
        compose.mainClock.autoAdvance = false
        order = listOf("b", "a")
        waiting = 2
        frames(3)
        assertEquals(second, top("a"), 0.5f)
        assertEquals(first, top("b"), 0.5f)
        compose.onNodeWithContentDescription("2 个会话在等你").assertExists()
        compose.onNodeWithText("2", useUnmergedTree = true).assertExists()
        waiting = 0
        frames(4)
        compose.onNodeWithText("2", useUnmergedTree = true).assertDoesNotExist()
    }

    /** The guard against a tap meant for what was there before is no animation: it lasts all the same. */
    @Test fun aNewRequestIsNotAnsweredByATapMeantForTheSendButton() {
        var pending by mutableStateOf<Pending?>(null)
        val allowed = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                ChatScreen(
                    ChatUiState(session = session("a", "甲", SessionState.Working, "default"), loading = false, pending = pending),
                    ChatActions(onAllow = { allowed += it }),
                )
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        for (id in listOf("t-1", "t-2")) {
            pending = Pending(id, PendingKind.PERMISSION, "Bash", buildJsonObject { put("command", "go test $id") })
            frames(6)
            compose.onNodeWithText("允许").performClick()
            frames(1)
            assertFalse("$id was allowed after 100ms", id in allowed)
            compose.mainClock.advanceTimeBy(300)
            compose.onNodeWithText("允许").performClick()
            frames(1)
            assertEquals(id, allowed.last())
        }
    }

    @Test fun aPanelIsGoneAtOnce() {
        var open by mutableStateOf(true)
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                if (open) InkHubSheet(emptyList(), listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "MacBook Pro")), "m-1", { open = false }, {}, {}, {})
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("machineRow:m-2").performClick()
        frames(6)
        assertFalse("shut within a few frames", open)
        assertEquals(0, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }
}
