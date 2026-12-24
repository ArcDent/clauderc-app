package clauderc.app.sessions

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionState
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w390dp-h720dp")
class ListFoldTest {
    @get:Rule val compose = createComposeRule()
    private val sessions = (1..12).map { session("s$it", "会话 $it", SessionState.Working, "default", it.toLong(), "/d$it") }
    private var nav = 0.dp
    private val list get() = compose.onNodeWithTag("sessionList")
    private lateinit var view: android.view.View
    private fun show(folded: Boolean = false, rows: List<Session> = sessions, closed: Set<String> = sessions.map { it.cwd }.toSet()) {
        val group = SessionGroup(sampleProfiles.first(), "官方", false, null, rows, collapsed = folded, foldedDirs = closed)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                view = LocalView.current
                nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                SessionsScreen(SessionsUiState(machine("m", "电脑"), listOf(group)), {}, {}, {}, { _, _ -> }, {}, {}, initialInkTab = InkListTab.All)
            }
        }
        compose.waitForIdle()
    }

    private fun toggle(title: String) = compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.OnClick)
    private fun top(title: String) = compose.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun frame() { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
    private fun bottomTitle(): String {
        val bottom = list.fetchSemanticsNode().boundsInRoot.bottom
        return (1..12).map { "d$it" }.last { title ->
            val nodes = compose.onAllNodes(androidx.compose.ui.test.hasText(title), true).fetchSemanticsNodes()
            val y = nodes.singleOrNull()?.boundsInRoot?.bottom ?: 0f
            y > 0f && y < bottom - with(compose.density) { 14.dp.toPx() }
        }
    }

    @Test fun directoryTitleStaysStillAndTheCutReversesInPlace() {
        show()
        compose.mainClock.autoAdvance = false
        val head = top("d1")
        val next = top("d2")
        toggle("d1")
        repeat(5) { frame(); assertEquals(head, top("d1"), 1f) }
        val midway = top("d2")
        assertTrue(midway > next && midway < next + with(compose.density) { 84.dp.toPx() })
        toggle("d1")
        frame()
        assertEquals(midway, top("d2"), 1f)
        repeat(16) { frame(); assertEquals(head, top("d1"), 1f) }
        assertEquals(next, top("d2"), 1f)
    }

    @Test fun oneProfileCutNeverShrinksSeveralTitlesAtOnce() {
        show(folded = true)
        compose.mainClock.autoAdvance = false
        val head = top("官方")
        toggle("官方")
        var sawPartial = false
        repeat(24) {
            frame()
            assertEquals(head, top("官方"), 1f)
            val visible = compose.onAllNodes(androidx.compose.ui.test.hasText("d", substring = true), true).fetchSemanticsNodes()
                .filter { it.layoutInfo.isPlaced && it.boundsInRoot.height > 0 }
            val partial = visible.count { it.boundsInRoot.height < it.size.height - 1 }
            assertTrue(partial <= 1)
            if (partial == 1) sawPartial = true
        }
        assertTrue(sawPartial)
        compose.onNodeWithText("d1").assertIsDisplayed()
    }

    @Config(qualifiers = "w360dp-h800dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun profileOnlyBuildsDirectoriesInsideItsNaturalViewport() {
        val rows = (1..15).flatMap { d -> (1..6).map { sessions.first().copy(id = "$d-$it", cwd = "/d$d") } }
        show(rows = rows, closed = emptySet())
        val folder = SemanticsMatcher("folder:") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("folder:") == true }
        fun folders() = compose.onAllNodes(folder, true).fetchSemanticsNodes()
        val limit = folders().count { it.boundsInRoot.height > 0 }
        assertEquals(2, limit)
        val edge = compose.onNodeWithText("官方").fetchSemanticsNode().boundsInRoot.bottom
        val room = list.fetchSemanticsNode().boundsInRoot.bottom - edge
        compose.mainClock.autoAdvance = false
        fun run(frames: Int, opening: Boolean = false) {
            toggle("官方")
            var peak = 0
            repeat(frames) { i ->
                frame()
                val nodes = folders()
                peak = maxOf(peak, nodes.size)
                assertTrue("frame $i: ${nodes.size} folders", nodes.size <= limit)
                if (opening) {
                    // First measure, then the animation's zero-time frame. Neither may show the stack.
                    val t = ((i - 1) * 16f / (room * 0.55f)).coerceIn(0f, 1f)
                    val cut = edge + room * Motion.inkEase.transform(t)
                    assertTrue("frame $i: cut=$cut", nodes.all { it.boundsInRoot.bottom <= cut + 1f })
                }
            }
            assertEquals(limit, peak)
        }
        run(26)
        run(26, opening = true)
        run(6)
        run(26)
        compose.onNodeWithTag("folder:/d2", true).assertIsDisplayed()
    }

    @Test fun animatedOpeningMovesTheNextTitleOneWayAndStopsAboveTheBar() {
        show()
        val title = bottomTitle()
        val next = "d${title.drop(1).toInt() + 1}"
        var y = top(next)
        compose.mainClock.autoAdvance = false
        toggle(title)
        repeat(18) {
            frame()
            val now = top(next)
            assertTrue("$next: $y to $now", now <= y)
            y = now
        }
        val row = compose.onNodeWithTag("sessionRow:s${title.drop(1)}").fetchSemanticsNode()
        assertEquals(with(compose.density) { (84.dp + nav).toPx() }, list.fetchSemanticsNode().boundsInRoot.bottom - row.boundsInRoot.bottom, 2f)
    }

    @Test fun aDirectoryGoneBeforeItsFoldStartsDoesNotHoldTheListBack() {
        fun group(vararg rows: Session) = SessionGroup(sampleProfiles.first(), "官方", false, null, rows.toList())
        var state by mutableStateOf(group(sessions[0], sessions[1]))
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                SessionsScreen(SessionsUiState(machine("m", "电脑"), listOf(state)), {}, {}, {}, { _, _ -> }, {}, {}, initialInkTab = InkListTab.All)
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        toggle("d1")
        state = group(sessions[1])
        compose.mainClock.advanceTimeBy(2_000)
        state = group(sessions[1], sessions[2])
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("d3").assertIsDisplayed()
    }

    @Test fun touchingStopsFollowingButNotTheFold() {
        show()
        val title = bottomTitle()
        val y = top(title)
        compose.mainClock.autoAdvance = false
        toggle(title)
        repeat(5) { frame() }
        val mid = top(title)
        assertTrue(mid < y)
        list.performTouchInput { down(center) }
        repeat(16) { frame() }
        assertEquals(mid, top(title), 1f)
        compose.onNodeWithTag("sessionRow:s${title.drop(1)}").assertIsDisplayed()
        list.performTouchInput { cancel() }
    }

    @Test fun disabledAnimationsRevealAndScrollInOneFrameAndKeepTheSystemInset() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val scale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            show()
            compose.runOnIdle {
                val bars = WindowInsetsCompat.Type.navigationBars()
                ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder().setInsets(bars, Insets.of(0, 0, 0, 24)).setVisible(bars, true).build())
            }
            compose.waitForIdle()
            assertTrue("navigation inset: $nav", nav > 0.dp)
            val title = bottomTitle()
            val before = top(title)
            compose.mainClock.autoAdvance = false
            toggle(title)
            frame()
            val bottom = list.fetchSemanticsNode().boundsInRoot.bottom
            val row = compose.onNodeWithTag("sessionRow:s${title.drop(1)}").fetchSemanticsNode()
            assertTrue(top(title) < before)
            assertEquals(with(compose.density) { (84.dp + nav).toPx() }, bottom - row.boundsInRoot.bottom, 2f)
            toggle(title)
            frame()
            compose.onNodeWithTag("sessionRow:s${title.drop(1)}").assertDoesNotExist()
            compose.mainClock.autoAdvance = true
            list.performScrollToIndex(13)
            val last = compose.onNodeWithText("d12", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.y
            assertEquals(with(compose.density) { (92.dp + nav + 24.dp).toPx() }, bottom - last, 2f)
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
        }
    }
}
