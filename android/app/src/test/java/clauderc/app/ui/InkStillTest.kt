package clauderc.app.ui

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
import clauderc.app.data.UiStyle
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
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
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

    @Test fun aPanelIsGoneAtOnce() {
        var open by mutableStateOf(true)
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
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
