package clauderc.app.sessions

import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.cancel
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.Fleet
import clauderc.app.protocol.Empty
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.ProfileForgetRequest
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.branchSessions
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.mount
import clauderc.app.testing.profileNames
import clauderc.app.testing.recreateDuringClose
import clauderc.app.testing.sampleSessions
import clauderc.app.testing.session
import clauderc.app.net.RemoteException
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.theme.ClaudercTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import clauderc.app.data.UiStyle
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercColors
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import kotlin.math.abs

/**
 * Round 6 on the sessions page: a row slides left to 「停止」 or 「移出」 in place of the ⋮ menu, a
 * removed row folds away before the removal goes out, and unfolding forks draws the line first.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h1400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwipeRowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = org.junit.rules.TemporaryFolder()

    private val opened = mutableListOf<String>()
    private val stopped = mutableListOf<String>()
    private val removed = mutableListOf<String>()

    private fun sessionsState(online: Boolean = true) = SessionsUiState(
        machine("m-1", "工作室 Mac mini", online),
        groupSessions(sampleSessions, emptyMap()),
    )

    private fun show(state: () -> SessionsUiState = { sessionsState() }) {
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                SessionsScreen(
                    state = state(),
                    onRefresh = {},
                    onOpenChat = { opened += it.id },
                    onCreate = {},
                    onRename = { _, _ -> },
                    onStop = { stopped += it.id },
                    onRemove = { removed += it.id },
                    initialInkTab = InkListTab.All,
                )
            }
        }
    }

    private fun row(id: String) = compose.onNodeWithTag("sessionRow:$id")
    private fun actionOf(id: String) = compose.onAllNodes(hasTestTag("swipeAction") and hasAnyAncestor(hasTestTag("sessionRow:$id"))).fetchSemanticsNodes().size
    private fun slide(id: String) {
        row(id).performTouchInput { swipeLeft() }
        compose.waitForIdle()
    }

    @Test fun rowsHaveNoMenuAndATapOpensTheChat() {
        show()
        compose.onNode(hasContentDescription("会话操作")).assertDoesNotExist()
        compose.onNodeWithText("修复重连").performClick()
        assertEquals(listOf("s-work"), opened)
    }

    @Test fun slidingAnotherRowClosesTheFirst() {
        show()
        slide("s-work")
        assertEquals(1, actionOf("s-work"))
        slide("s-idle")
        assertEquals(0, actionOf("s-work"))
        assertEquals(1, actionOf("s-idle"))
    }

    @Test fun aTapWhileARowIsOpenOnlyClosesIt() {
        show()
        slide("s-work")
        compose.onNodeWithText("周报整理").performClick()
        compose.waitForIdle()
        assertTrue(opened.isEmpty())
        assertEquals(0, actionOf("s-work"))
        compose.onNodeWithText("周报整理").performClick()
        assertEquals(listOf("s-idle"), opened)
    }

    @Test fun stoppingAsksFirst() {
        show()
        slide("s-work")
        compose.onNodeWithContentDescription("停止").performClick()
        compose.onNode(hasText("打断当前任务", substring = true)).assertIsDisplayed()
        assertTrue(stopped.isEmpty())
        compose.onNode(hasText("停止") and !hasText("「", substring = true)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("s-work"), stopped)
    }

    @Test fun aConfirmedRemovalFoldsTheRowAwayBeforeItGoesOut() {
        show()
        slide("s-stop")
        compose.onNodeWithContentDescription("移出").performClick()
        compose.onNodeWithText("移出「landing 页」？").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.onNode(hasText("移出") and !hasText("「", substring = true) and !hasTestTag("swipeAction")).performClick()
        // Wait for 浮墨's confirm dialog to finish its morph exit before the row starts folding away.
        compose.mainClock.advanceTimeBy(430)
        val h = heightOf(compose.onNodeWithTag("leaving:s-stop"))
        compose.mainClock.advanceTimeBy(64)
        assertTrue("folding: ${heightOf(compose.onNodeWithTag("leaving:s-stop"))} < $h", heightOf(compose.onNodeWithTag("leaving:s-stop")) in 1 until h)
        assertTrue("not sent while it folds", removed.isEmpty())
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf("s-stop"), removed)
        compose.mainClock.autoAdvance = true
    }

    @Test fun aDrawerDirectorySwitchDoesNotConsumeTheFirstSessionTap() {
        val sessions = listOf(
            session("a", "会话 A", SessionState.Working, "default", cwd = "/repo/alpha"),
            session("b", "会话 B", SessionState.Working, "default", cwd = "/repo/beta"),
        )
        val state = sessionsState().copy(groups = groupSessions(sampleSessions.copy(sessions = sessions), emptyMap()))
        val selection = clauderc.app.Selection().apply { openSessionDir("/repo/alpha") }
        var open by mutableStateOf(false)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                clauderc.app.InkDrawerPages(
                    open = open, machine = state.machine, dirs = dirGroups(sessions), totalSessions = sessions.size,
                    selection = selection, nav = androidx.navigation.compose.rememberNavController(), onScanPairAt = {}, onClose = { open = false },
                ) { _, _ ->
                    SessionsScreen(
                        state = state, onRefresh = {}, onOpenChat = { opened += it.id }, onCreate = {},
                        onRename = { _, _ -> }, onStop = {}, onRemove = {}, dirFilter = selection.sessionDir.collectAsState().value,
                        initialInkTab = InkListTab.All, onOpenDrawer = { open = true },
                    )
                }
            }
        }
        slide("a")
        assertEquals(1, actionOf("a"))
        compose.onNodeWithTag("inkDrawerButton").performClick()
        compose.onNode(hasText("beta") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
        compose.waitForIdle()
        row("b").performTouchInput { click(center) }
        assertEquals(listOf("b"), opened)
    }

    @Test fun removingAndForgettingStillFinishWhenRowsScrollAwayInEveryStyle() {
        val extras = (1..20).map { i -> session("extra-$i", "会话 $i", SessionState.Working, "default", cwd = "/repo/$i") }
        val list = sampleSessions.copy(sessions = listOf(sampleSessions.sessions.first { it.id == "s-stop" }) + extras)
        val state = sessionsState().copy(groups = groupSessions(list, emptyMap()))
        var style by mutableStateOf(UiStyle.Ink)
        var show by mutableStateOf(true)
        val forgotten = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                if (show) SessionsScreen(
                    state = state, onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> },
                    onStop = {}, onRemove = { removed += it.id }, onForget = { forgotten += it.profile.id },
                    initialInkTab = InkListTab.All,
                )
            }
        }
        val scroll = compose.onNodeWithTag("sessionList")
        for (look in UiStyle.entries) {
            for (forget in listOf(false, true)) {
                compose.mainClock.autoAdvance = true
                compose.runOnUiThread { style = look; show = true }
                val rowTag = if (forget) "forgetProfile:anyrouter.top" else "sessionRow:s-stop"
                scroll.performScrollToNode(hasTestTag(rowTag))
                if (forget) compose.onNodeWithTag(rowTag).performClick() else {
                    slide("s-stop")
                    compose.onNodeWithContentDescription("移出").performClick()
                }
                compose.waitForIdle()
                compose.mainClock.autoAdvance = false
                val button = if (forget) "删除" else "移出"
                val sent = if (forget) forgotten else removed
                val before = sent.size
                compose.onNode(hasText(button) and !hasTestTag("swipeAction")).performClick()
                if (look == UiStyle.Ink) compose.mainClock.advanceTimeBy(384)
                else compose.mainClock.advanceTimeBy(32)
                assertEquals("not sent while $look folds the row", before, sent.size)
                scroll.performScrollToIndex(0)
                compose.mainClock.advanceTimeByFrame()
                assertEquals(before + 1, sent.size)
                compose.runOnUiThread { show = false }
                compose.mainClock.advanceTimeBy(600)
                assertEquals(before + 1, sent.size)
            }
        }
    }

    private fun heightOf(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().size.height

    // ---------- round 12: the stop button drawn as each style draws its rewind button ----------

    private class StopShots(val c: ClaudercColors, val density: Float, val cx: Float, val cy: Float, val rest: PixelMap, val held: PixelMap, val after: PixelMap) {
        fun dp(v: Float) = v * density
    }

    /** 修复重连 slid open in [style]: its stop button at rest, just pressed, and once a cancelled press has let go. */
    private fun stopShots(style: UiStyle): StopShots {
        var colors: ClaudercColors? = null
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                colors = Clauderc.colors
                SessionsScreen(SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(sampleSessions, emptyMap())), {}, {}, {}, { _, _ -> }, {}, {}, initialInkTab = InkListTab.All)
            }
        }
        slide("s-work")
        val button = compose.onNode(hasTestTag("swipeAction") and hasAnyAncestor(hasTestTag("sessionRow:s-work")))
        // No word under it any more; it is read out as 「停止」.
        val node = button.fetchSemanticsNode()
        assertEquals(listOf("停止"), node.config.getOrNull(SemanticsProperties.ContentDescription))
        assertTrue("no word: ${node.config.getOrNull(SemanticsProperties.Text)}", node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        val d = compose.density.density
        val b = node.boundsInRoot
        compose.mainClock.autoAdvance = false
        val rest = compose.onRoot().captureToImage().toPixelMap()
        button.performTouchInput { down(center) }
        // Allow for clickable's delay in a scrollable list and the style's press-in tween.
        compose.mainClock.advanceTimeBy(250)
        val held = compose.onRoot().captureToImage().toPixelMap()
        button.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(400)
        val after = compose.onRoot().captureToImage().toPixelMap()
        compose.mainClock.autoAdvance = true
        return StopShots(colors!!, d, b.center.x, b.center.y, rest, held, after)
    }

    private fun PixelMap.at(x: Float, y: Float) = this[x.toInt(), y.toInt()]

    private fun distance(a: Color, b: Color) = (abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)) / 3

    private fun assertNear(what: String, want: Color, got: Color, tolerance: Float = 0.06f) =
        assertTrue("$what: $got, want $want", distance(want, got) < tolerance)

    /** The pixel in the square [r]dp round the button's middle that stands out most from [back]. */
    private fun StopShots.strongest(px: PixelMap, r: Float, back: Color): Color {
        var best = back
        for (x in (cx - dp(r)).toInt() until (cx + dp(r)).toInt()) for (y in (cy - dp(r)).toInt() until (cy + dp(r)).toInt()) {
            if (distance(px[x, y], back) > distance(best, back)) best = px[x, y]
        }
        return best
    }

    /** Pixels in the square [r]dp round the button's middle within reach of [color]. */
    private fun StopShots.count(px: PixelMap, r: Float, color: Color): Int {
        var n = 0
        for (x in (cx - dp(r)).toInt() until (cx + dp(r)).toInt()) for (y in (cy - dp(r)).toInt() until (cy + dp(r)).toInt()) {
            if (distance(px[x, y], color) < 0.2f) n++
        }
        return n
    }

    private fun StopShots.assertBackAtRest() {
        for (x in (cx - dp(24f)).toInt() until (cx + dp(24f)).toInt()) for (y in (cy - dp(24f)).toInt() until (cy + dp(24f)).toInt()) {
            assertEquals("back at rest at ($x, $y)", rest[x, y], after[x, y])
        }
    }

    /** The glass stop button has a bare icon at rest and a tinted, flattened face when held. */
    @Test fun clearsStopButtonIsTheBareRedSymbol() {
        val s = stopShots(UiStyle.Clear)
        val c = s.c
        assertNear("the symbol is red", c.danger, s.strongest(s.rest, 12f, c.bg))
        for ((dx, dy) in listOf(16f to 0f, -16f to 0f, 0f to 16f, 0f to -16f)) assertNear("no circle at ($dx, $dy)", c.bg, s.rest.at(s.cx + s.dp(dx), s.cy + s.dp(dy)), 0.02f)
        val red = s.count(s.rest, 14f, c.danger)
        val pressed = s.count(s.held, 14f, c.danger)
        assertTrue("the red symbol still shows while held", red > 0 && pressed > 0)
        assertTrue("a tint appears behind it when held", distance(s.held.at(s.cx + s.dp(10f), s.cy), c.bg) > 0.02f)
        s.assertBackAtRest()
    }

    /** 印版: a 40dp square in a 1.5dp red line round a red symbol; pressed it fills red under a white symbol. */
    @Test fun platesStopButtonIsASquareInARedLine() {
        val s = stopShots(UiStyle.Plate)
        val c = s.c
        assertNear("the red line", c.danger, s.rest.at(s.cx - s.dp(19.25f), s.cy))
        assertNear("nothing fills it", c.bg, s.rest.at(s.cx - s.dp(15f), s.cy), 0.02f)
        assertNear("square corners", c.danger, s.rest.at(s.cx - s.dp(19.25f), s.cy - s.dp(19.25f)))
        assertNear("the symbol is red", c.danger, s.strongest(s.rest, 10f, c.bg))
        assertNear("pressed, it fills red", c.danger, s.held.at(s.cx - s.dp(15f), s.cy))
        val icon = s.strongest(s.held, 13f, c.danger)
        assertTrue("pressed, the antialiased symbol turns white: $icon", distance(Color.White, icon) < distance(c.danger, icon))
        s.assertBackAtRest()
    }

    /** The soft-card stop button darkens the face and keeps its red symbol. */
    @Test fun tilesStopButtonIsACardCircle() {
        val s = stopShots(UiStyle.Tile)
        val c = s.c
        assertNear("the card inside", c.card, s.rest.at(s.cx - s.dp(15f), s.cy))
        assertNear("the symbol is red", c.danger, s.strongest(s.rest, 10f, c.card))
        assertNear("pressed, the face darkens", c.line, s.held.at(s.cx - s.dp(12f), s.cy))
        assertNear("pressed, the symbol is red", c.danger, s.strongest(s.held, 9f, c.line), 0.1f)
        s.assertBackAtRest()
    }

    @Test fun unfoldingDrawsTheLineBeforeTheForksGrowAndFoldingIsTheReverse() {
        var folded by mutableStateOf(emptySet<String>())
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                val groups = groupSessions(branchSessions, emptyMap()).map { it.copy(foldedForks = folded) }
                SessionsScreen(SessionsUiState(machine("m-1", "工作室 Mac mini"), groups), {}, {}, {}, { _, _ -> }, {}, {}, initialInkTab = InkListTab.All)
            }
        }
        fun line() = compose.onNodeWithTag("treeLine:s1", useUnmergedTree = true).fetchSemanticsNode().size.height
        fun forks() = compose.onNodeWithTag("forks:s1").fetchSemanticsNode().size.height
        val fullLine = line()
        val fullForks = forks()
        assertTrue("line $fullLine forks $fullForks", fullLine > 0 && fullForks > 0)

        compose.mainClock.autoAdvance = false
        // Folding: the forks shrink first while the line stays whole, then the line goes back up.
        folded = setOf("s1")
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(64)
        assertEquals(fullLine, line())
        forks().let { assertTrue("forks $it of $fullForks", it in 1 until fullForks) }
        compose.mainClock.advanceTimeBy(150)
        compose.onNodeWithTag("forks:s1").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, line())

        // Unfolding: the line comes down first, the forks still shut; then they grow along it.
        folded = emptySet()
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(48)
        val partway = line()
        assertTrue("line on its way: $partway of $fullLine", partway in 1 until fullLine)
        compose.onNodeWithTag("forks:s1").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(150)
        assertEquals(fullLine, line())
        forks().let { assertTrue("forks $it of $fullForks", it in 1 until fullForks) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(fullForks, forks())
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription("收起 1 个 fork").assertExists()
    }

    @Test fun refusedRemovalRestoresTheRowAndInFlightStopHidesRemove() {
        val stopGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val relay = clauderc.app.testing.FakeRelay().apply {
            respond(clauderc.app.protocol.Method.MACHINES_LIST, clauderc.app.protocol.MachinesListResponse.serializer(), clauderc.app.protocol.MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(clauderc.app.protocol.Method.SESSIONS_SUBSCRIBE, clauderc.app.protocol.SessionList.serializer(), sampleSessions)
            fail(clauderc.app.protocol.Method.SESSION_REMOVE, clauderc.app.protocol.ErrorCode.INTERNAL, "移出被拒")
            on(clauderc.app.protocol.Method.SESSION_STOP) {
                stopGate.await()
                kotlinx.serialization.json.JsonObject(emptyMap())
            }
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined + kotlinx.coroutines.Job())
        val storeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.Job())
        try {
            val vm = SessionsViewModel("m-1", clauderc.app.data.Fleet(relay, scope), relay, clauderc.app.testing.profileNames(tmp.root, storeScope))
            compose.setContent {
                val s by vm.state.collectAsState()
                ClaudercTheme(darkTheme = false) {
                    SessionsScreen(s, vm::refresh, {}, {}, { _, _ -> }, vm::stop, vm::remove, initialInkTab = InkListTab.All)
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText("landing 页")).fetchSemanticsNodes().isNotEmpty() }

            // Remove s-stop: folds away, agent refuses, row comes back whole.
            slide("s-stop")
            compose.onNodeWithContentDescription("移出").performClick()
            compose.onNode(hasText("移出") and !hasText("「", substring = true) and !hasTestTag("swipeAction")).performClick()
            compose.waitUntil(5_000) { relay.sent(clauderc.app.protocol.Method.SESSION_REMOVE).isNotEmpty() }
            compose.waitForIdle()
            assertTrue("refused removal restored row height", heightOf(row("s-stop")) > 0)
            compose.onNodeWithText("landing 页").assertIsDisplayed()

            // Stop s-work: while session.stop is in flight, swiping left must not offer 「移出」.
            slide("s-work")
            compose.onNodeWithContentDescription("停止").performClick()
            compose.onNode(hasText("停止") and !hasText("「", substring = true)).performClick()
            compose.waitForIdle()
            assertTrue("s-work is marked stopping while in flight", "s-work" in vm.state.value.stopping)
            slide("s-work")
            assertEquals("no swipe action while stop is in flight", 0, actionOf("s-work"))
            assertEquals(0, compose.onAllNodes(hasContentDescription("移出")).fetchSemanticsNodes().size)
            stopGate.complete(Unit)
        } finally {
            scope.cancel()
            storeScope.cancel()
        }
    }

    @Test fun rowComposedWhileStoppingOffersRemoveAfterStop() {
        val work = sampleSessions.sessions.single { it.id == "s-work" }
        val stoppedList = sampleSessions.copy(sessions = sampleSessions.sessions.map {
            if (it.id == work.id) it.copy(state = SessionState.Stopped) else it
        })
        val stopGate = CompletableDeferred<Unit>()
        val relay = FakeRelay().apply {
            on(Method.SESSION_STOP) {
                stopGate.await()
                JsonObject(emptyMap())
            }
            on(Method.SESSIONS_SUBSCRIBE) {
                ProtocolJson.encodeToJsonElement(SessionList.serializer(), if (stopGate.isCompleted) stoppedList else sampleSessions)
            }
        }
        var visible by mutableStateOf(true)
        withStopScreen(relay, visible = { visible }) { vm ->
            compose.runOnIdle { vm.stop(work) }
            compose.waitUntil(5_000) { work.id in vm.state.value.stopping && relay.sent(Method.SESSION_STOP).isNotEmpty() }
            compose.runOnIdle { visible = false }
            row(work.id).assertDoesNotExist()
            compose.runOnIdle { visible = true }
            row(work.id).assertIsDisplayed()

            stopGate.complete(Unit)
            compose.waitUntil(5_000) { vm.state.value.stopping.isEmpty() }
            slide(work.id)
            assertRemove(work.id)
        }
    }

    @Test fun rowComposedOfflineOffersRemoveWhenOnline() {
        var state by mutableStateOf(sessionsState(online = false))
        show { state }
        row("s-stop").assertIsDisplayed()

        compose.runOnIdle { state = state.copy(machine = state.machine!!.copy(online = true)) }
        slide("s-stop")
        assertRemove("s-stop")
    }

    @Test fun goingOfflineClosesTheSwipeWithoutConsumingTheNextTap() {
        var state by mutableStateOf(sessionsState())
        show { state }
        slide("s-stop")
        assertRemove("s-stop")

        compose.runOnIdle { state = state.copy(machine = state.machine!!.copy(online = false)) }
        assertEquals(0, actionOf("s-stop"))
        compose.runOnIdle { state = state.copy(machine = state.machine!!.copy(online = true)) }
        compose.onNodeWithText("周报整理").performClick()
        assertEquals(listOf("s-idle"), opened)
    }

    @Test fun stopReplyUnlocksRemoveBeforeTheListRefreshReturns() {
        val work = sampleSessions.sessions.single { it.id == "s-work" }
        val refreshStarted = CompletableDeferred<Unit>()
        val refreshGate = CompletableDeferred<Unit>()
        val relay = FakeRelay().apply {
            respond(Method.SESSION_STOP, Empty.serializer(), Empty())
            on(Method.SESSIONS_SUBSCRIBE) {
                if (sent(Method.SESSION_STOP).isNotEmpty()) {
                    refreshStarted.complete(Unit)
                    refreshGate.await()
                }
                ProtocolJson.encodeToJsonElement(SessionList.serializer(), sampleSessions)
            }
        }
        withStopScreen(relay) { vm ->
            compose.runOnIdle { vm.stop(work) }
            compose.waitUntil(5_000) { refreshStarted.isCompleted }
            compose.waitForIdle()

            val state = vm.state.value
            assertFalse(work.id in state.stopping)
            assertEquals(SessionState.Stopped, state.groups.orEmpty().flatMap { it.sessions }.single { it.id == work.id }.state)
            slide(work.id)
            assertRemove(work.id)
        }
    }

    @Test fun inkActiveShowsTheIdleRootBeforeItsPendingForkWithoutAFoldButton() {
        val root = session("root", "clauderc 协议", SessionState.Idle, "default")
            .copy(lastActiveAt = Instant.now().minusSeconds(3_600))
        val fork = session("fork", "补错误码测试", SessionState.Pending, "default").copy(forkOf = root.id)
        val work = sampleSessions.sessions.single { it.id == "s-work" }
        val groups = groupSessions(sampleSessions.copy(sessions = listOf(work, fork, root)), emptyMap())
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                SessionsScreen(SessionsUiState(machine("m-1", "工作室 Mac mini"), groups), {}, {}, {}, { _, _ -> }, {}, {})
            }
        }

        val positions = listOf("root", "fork", "s-work").map { row(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top }
        assertTrue(positions[0] < positions[1] && positions[1] < positions[2])
        compose.onNodeWithTag("treeLine:root", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("收起 1 个 fork").assertDoesNotExist()
    }

    @Test fun inkActiveKeepsAStoppedRowUntilSwitchingTabs() = withStoppedActiveRow {
        slide("s-work")
        assertRemove("s-work")
        compose.onNodeWithTag("brushTab:1").performClick()
        compose.onNodeWithTag("brushTab:0").performClick()
        row("s-work").assertDoesNotExist()
    }

    @Test fun pullingToRefreshClearsTheStoppedRowsFromInkActive() = withStoppedActiveRow { relay ->
        val before = relay.sent(Method.SESSIONS_SUBSCRIBE).size
        compose.onNodeWithTag("sessionList").performTouchInput { swipeDown() }
        compose.waitUntil(5_000) { relay.sent(Method.SESSIONS_SUBSCRIBE).size > before }
        row("s-work").assertDoesNotExist()
    }

    @Test fun leavingCompositionClearsTheStoppedRowsFromInkActive() {
        var visible by mutableStateOf(true)
        withStoppedActiveRow(visible = { visible }) {
            compose.runOnIdle { visible = false }
            row("s-work").assertDoesNotExist()
            compose.runOnIdle { visible = true }
            compose.onNodeWithTag("brushTab:0").assertIsDisplayed()
            row("s-work").assertDoesNotExist()
        }
    }

    @Test fun theStateLineChangesFromStoppingToStoppedWhenTheRequestReturns() {
        val stopGate = CompletableDeferred<Unit>()
        val relay = FakeRelay().apply {
            on(Method.SESSION_STOP) { stopGate.await(); JsonObject(emptyMap()) }
            on(Method.SESSIONS_SUBSCRIBE) {
                ProtocolJson.encodeToJsonElement(SessionList.serializer(), if (stopGate.isCompleted) stoppedSessions() else sampleSessions)
            }
        }
        withStopScreen(relay) { vm ->
            stopWork()
            compose.waitUntil(5_000) { "s-work" in vm.state.value.stopping }
            stateLine("s-work", "正在停止").assertIsDisplayed()

            stopGate.complete(Unit)
            compose.waitUntil(5_000) { "s-work" !in vm.state.value.stopping }
            stateLine("s-work", "已停止").assertIsDisplayed()
            stateLine("s-work", "正在停止").assertDoesNotExist()
        }
    }

    @Test fun onlyAnEmptyEndpointCanBeForgottenAndAnOldAgentRestoresIt() {
        val forgetGate = CompletableDeferred<Unit>()
        val id = "anyrouter.top"
        val list = sampleSessions.copy(sessions = sampleSessions.sessions.filter { it.id in setOf("s-q", "s-stop") }
            + sampleSessions.sessions.single { it.id == "s-work" }.copy(profileId = "api.anthropic.com"))
        val relay = FakeRelay().apply {
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), list)
            on(Method.PROFILE_FORGET) {
                forgetGate.await()
                throw RemoteException(ErrorCode.UNKNOWN_METHOD, "unknownMethod")
            }
        }
        withStopScreen(relay) { vm ->
            val button = compose.onNodeWithTag("forgetProfile:$id")
            compose.onNodeWithTag("forgetProfile:default").assertDoesNotExist()
            compose.onNodeWithTag("forgetProfile:api.anthropic.com").assertDoesNotExist()
            compose.onNodeWithTag("forgetProfile:other").assertDoesNotExist()
            button.assertIsDisplayed().performClick()
            compose.onNodeWithText("删除档位「$id」？").assertIsDisplayed()
            compose.onNodeWithText("自动回来", substring = true).assertIsDisplayed()
            assertTrue(relay.sent(Method.PROFILE_FORGET).isEmpty())
            compose.onNodeWithText("删除").performClick()

            compose.waitUntil(5_000) { relay.sent(Method.PROFILE_FORGET).isNotEmpty() }
            assertEquals(ProfileForgetRequest(id), relay.sent(Method.PROFILE_FORGET).single().decode(ProfileForgetRequest.serializer()))
            compose.onNodeWithText(id).assertDoesNotExist()
            button.assertDoesNotExist()

            forgetGate.complete(Unit)
            compose.waitUntil(5_000) { vm.state.value.forgetFailed > 0 }
            compose.onNodeWithText("这台目标机的程序还不支持删除档位").assertIsDisplayed()
            compose.onNodeWithText(id).assertIsDisplayed()
            button.assertIsDisplayed()
        }
    }

    @Test fun confirmAndRenameDialogsCloseWhenMachineChangesWithoutSendingToEither() {
        val m1 = machine("m-1", "工作室 Mac mini")
        val m2 = machine("m-2", "家里的 iMac")
        val list = sampleSessions.copy(
            sessions = sampleSessions.sessions.filter { it.id in setOf("s-work", "s-stop") },
        )
        val groups = groupSessions(list, emptyMap())
        var currentMachine by mutableStateOf(m1)
        var switchAsk by mutableStateOf<BranchSwitch?>(null)
        val forgotten = mutableListOf<Pair<String, String>>()
        val removedByMachine = mutableListOf<Pair<String, String>>()
        val stoppedByMachine = mutableListOf<Pair<String, String>>()
        val renamedByMachine = mutableListOf<Pair<String, String>>()
        val switchedByMachine = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                SessionsScreen(
                    state = SessionsUiState(currentMachine, groups, switchAsk = switchAsk),
                    onRefresh = {},
                    onOpenChat = {},
                    onCreate = {},
                    onRename = { id, _ -> renamedByMachine += currentMachine.id to id },
                    onStop = { stoppedByMachine += currentMachine.id to it.id },
                    onRemove = { removedByMachine += currentMachine.id to it.id },
                    onForget = { forgotten += currentMachine.id to it.profile.id },
                    onConfirmSwitch = { switchedByMachine += currentMachine.id },
                    onDismissSwitch = { switchAsk = null },
                    initialInkTab = InkListTab.All,
                )
            }
        }
        compose.waitForIdle()

        // 1. ConfirmForget open when m-1 disappears and m-2 takes over -> closes without sending to either.
        compose.onNodeWithTag("forgetProfile:anyrouter.top").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("删除档位「anyrouter.top」？").assertIsDisplayed()
        compose.runOnUiThread { currentMachine = m2 }
        compose.waitForIdle()
        compose.onNodeWithText("删除档位「anyrouter.top」？").assertDoesNotExist()
        assertTrue(forgotten.isEmpty())

        // 2. ConfirmRemove open when machine switches -> closes without sending.
        compose.runOnUiThread { currentMachine = m1 }
        compose.waitForIdle()
        slide("s-stop")
        compose.onNodeWithContentDescription("移出").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("移出「landing 页」？").assertIsDisplayed()
        compose.runOnUiThread { currentMachine = m2 }
        compose.waitForIdle()
        compose.onNodeWithText("移出「landing 页」？").assertDoesNotExist()
        assertTrue(removedByMachine.isEmpty())

        // 3. ConfirmStop open when machine switches -> closes without sending.
        compose.runOnUiThread { currentMachine = m1 }
        compose.waitForIdle()
        slide("s-work")
        compose.onNodeWithContentDescription("停止").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("停止「修复重连」？").assertIsDisplayed()
        compose.runOnUiThread { currentMachine = m2 }
        compose.waitForIdle()
        compose.onNodeWithText("停止「修复重连」？").assertDoesNotExist()
        assertTrue(stoppedByMachine.isEmpty())

        // 4. RenameDialog open when machine switches -> closes without saving.
        compose.runOnUiThread { currentMachine = m1 }
        compose.waitForIdle()
        compose.onNode(hasText("anyrouter.top") and hasClickAction() and hasAnyAncestor(hasTestTag("sessionList"))).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("档位名").assertIsDisplayed()
        compose.runOnUiThread { currentMachine = m2 }
        compose.waitForIdle()
        compose.onNodeWithText("档位名").assertDoesNotExist()
        assertTrue(renamedByMachine.isEmpty())

        compose.runOnUiThread {
            currentMachine = m1
            switchAsk = BranchSwitch("/p/app", "app", "dev", "修复重连")
        }
        compose.onNodeWithText("仍然切换").assertIsDisplayed()
        compose.runOnUiThread { currentMachine = m2 }
        compose.onNodeWithText("仍然切换").assertDoesNotExist()
        compose.runOnUiThread { currentMachine = m1 }
        compose.onNodeWithText("仍然切换").assertDoesNotExist()
        assertTrue(switchedByMachine.isEmpty())
    }

    @Test fun sessionAndProfileConfirmationsSurviveRecreationAndCancelDoesNotSend() {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        }
        val names = profileNames(tmp.root, scope)
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, names, appScope = scope)
        fun mount() = compose.mount {
            val state by vm.state.collectAsState()
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                SessionsScreen(state, vm::refresh, {}, {}, vm::rename, vm::stop, vm::remove, initialInkTab = InkListTab.All, onForget = vm::forget)
            }
        }
        fun confirmAndRotate(button: String) {
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText(button) and !hasTestTag("swipeAction")).performClick()
            compose.recreateDuringClose()
            mount()
        }
        try {
            mount()
            waitForOnlineList(vm)
            fun rename() = compose.onNode(hasText("anyrouter.top") and hasClickAction()).performClick()
            rename()
            val renameInput = compose.onNode(hasAnyAncestor(hasTestTag("morphPanel")) and hasSetTextAction())
            renameInput.performTextReplacement("自建")
            confirmAndRotate("取消")
            assertTrue(runBlocking { names.names("m-1").first().isEmpty() })
            rename()
            renameInput.performTextReplacement("自建")
            confirmAndRotate("保存")
            compose.waitUntil(5_000) { compose.waitForIdle(); vm.state.value.groups.orEmpty().any { it.title == "自建" } }
            compose.onNode(hasText("自建") and hasClickAction()).performClick()
            confirmAndRotate("恢复默认")
            compose.waitUntil(5_000) { compose.waitForIdle(); vm.state.value.groups.orEmpty().any { it.title == "anyrouter.top" } }

            for ((id, button, method) in listOf(Triple("s-work", "停止", Method.SESSION_STOP), Triple("s-stop", "移出", Method.SESSION_REMOVE), Triple("anyrouter.top", "删除", Method.PROFILE_FORGET))) {
                for (answer in listOf("取消", button)) {
                    if (method == Method.PROFILE_FORGET) compose.onNodeWithTag("forgetProfile:$id").performClick()
                    else {
                        slide(id)
                        compose.onNodeWithContentDescription(button).performClick()
                    }
                    confirmAndRotate(answer)
                    if (answer == "取消") assertTrue(relay.sent(method).isEmpty())
                    else assertEquals("m-1", relay.sent(method).single().machine)
                }
            }
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
        }
    }

    @Test fun removingRowIgnoresTapSwipeAndAccessibilityActionsAndRecoversOnFailure() {
        val removeGate = CompletableDeferred<Unit>()
        val relay = FakeRelay().apply {
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
            on(Method.SESSION_REMOVE) {
                removeGate.await()
                throw RemoteException(ErrorCode.INTERNAL, "没有移出：worktree 里还有未保存改动")
            }
        }
        val openedChats = mutableListOf<String>()
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val storeScope = CoroutineScope(Dispatchers.IO + Job())
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, storeScope))
        try {
            compose.setContent {
                val state by vm.state.collectAsState()
                ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                    val snack = remember { SnackState() }
                    LaunchedEffect(vm) { vm.messages.collect { snack.show(it) } }
                    SessionsScreen(
                        state, vm::refresh, { openedChats += it.id }, {}, { _, _ -> }, vm::stop, vm::remove,
                        initialInkTab = InkListTab.All, onForget = vm::forget, snack = snack,
                    )
                }
            }
            waitForOnlineList(vm)
            row("s-stop").assertIsDisplayed()

            slide("s-stop")
            compose.onNodeWithContentDescription("移出").performClick()
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText("移出") and !hasText("「", substring = true) and !hasTestTag("swipeAction")).performClick()
            // Advance past morph dialog exit into the middle of the row fold animation.
            compose.mainClock.advanceTimeBy(430 + 64)
            compose.onNodeWithTag("leaving:s-stop").assertExists()

            // While folding: tap must not open chat, swipe must not reveal button, TalkBack must have no remove action.
            val actions = row("s-stop").fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)
            assertTrue("folding row must not expose TalkBack remove action: $actions", actions.isNullOrEmpty())
            assertFalse(hasClickAction().matches(row("s-stop").fetchSemanticsNode()))
            row("s-stop").performTouchInput { click(center) }
            assertTrue("folding row must not open chat", openedChats.isEmpty())
            row("s-stop").performTouchInput { swipeLeft(durationMillis = 48) }
            assertEquals("folding row must not expose swipe action", 0, actionOf("s-stop"))
            compose.onNodeWithTag("leaving:s-stop").assertExists()

            // Finish fold -> exactly one session.remove request sent.
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(1, relay.sent(Method.SESSION_REMOVE).size)

            // Failure restores the row to full visibility and interactivity.
            compose.mainClock.autoAdvance = true
            removeGate.complete(Unit)
            compose.waitUntil(5_000) { compose.waitForIdle(); vm.state.value.removeFailed == 1 }
            compose.waitForIdle()
            row("s-stop").assertIsDisplayed()
            val restoredActions = row("s-stop").fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)
            assertTrue("restored row exposes TalkBack remove action again", restoredActions?.any { it.label == "移出" } == true)
            compose.onNodeWithText("landing 页").performClick()
            assertEquals(listOf("s-stop"), openedChats)
            slide("s-stop")
            assertEquals(1, actionOf("s-stop"))
        } finally {
            compose.mainClock.autoAdvance = true
            vm.viewModelScope.cancel()
            scope.cancel()
            storeScope.cancel()
        }
    }

    private fun stoppedSessions() = sampleSessions.copy(sessions = sampleSessions.sessions.map {
        if (it.id == "s-work") it.copy(state = SessionState.Stopped) else it
    })

    private fun stopWork() {
        slide("s-work")
        compose.onNodeWithContentDescription("停止").performClick()
        compose.onNodeWithText("停止").performClick()
    }

    private fun stateLine(id: String, text: String) = compose.onNode(
        hasText(text, substring = true) and hasAnyAncestor(hasTestTag("sessionRow:$id")), useUnmergedTree = true,
    )

    private fun withStoppedActiveRow(visible: () -> Boolean = { true }, test: (FakeRelay) -> Unit) {
        val relay = FakeRelay().apply {
            respond(Method.SESSION_STOP, Empty.serializer(), Empty())
            on(Method.SESSIONS_SUBSCRIBE) {
                ProtocolJson.encodeToJsonElement(SessionList.serializer(), if (sent(Method.SESSION_STOP).isEmpty()) sampleSessions else stoppedSessions())
            }
        }
        withStopScreen(relay, visible, InkListTab.Active) { vm ->
            stopWork()
            compose.waitUntil(5_000) {
                // The working symbols on 浮墨's 活跃 never let Compose go idle, so run the view model's queued updates here.
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                vm.state.value.stopping.isEmpty() && vm.state.value.groups.orEmpty().flatMap { it.sessions }
                    .any { it.id == "s-work" && it.state == SessionState.Stopped }
            }
            row("s-work").assertIsDisplayed()
            stateLine("s-work", "已停止").assertIsDisplayed()
            test(relay)
        }
    }

    private fun assertRemove(id: String) {
        assertEquals(1, actionOf(id))
        compose.onNodeWithContentDescription("移出").assertIsDisplayed()
    }

    private fun waitForOnlineList(vm: SessionsViewModel) {
        compose.waitUntil("session list loaded and machine online", 5_000) {
            // DataStore resumes the view model on the Android main looper, not the Compose clock.
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            val state = vm.state.value
            state.groups != null && state.machine?.online == true
        }
    }

    private fun withStopScreen(
        relay: FakeRelay,
        visible: () -> Boolean = { true },
        inkTab: InkListTab = InkListTab.All,
        test: (SessionsViewModel) -> Unit,
    ) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val storeScope = CoroutineScope(Dispatchers.IO + Job())
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, storeScope))
        try {
            compose.setContent {
                val state by vm.state.collectAsState()
                ClaudercTheme(darkTheme = false) {
                    val snack = remember { SnackState() }
                    LaunchedEffect(vm) { vm.messages.collect { snack.show(it) } }
                    if (visible()) {
                        SessionsScreen(
                            state, vm::refresh, {}, {}, { _, _ -> }, vm::stop, vm::remove,
                            initialInkTab = inkTab, onForget = vm::forget, snack = snack,
                        )
                    }
                }
            }
            waitForOnlineList(vm)
            row("s-work").assertIsDisplayed()
            test(vm)
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
            storeScope.cancel()
        }
    }
}
