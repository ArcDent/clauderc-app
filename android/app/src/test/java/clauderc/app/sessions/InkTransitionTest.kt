package clauderc.app.sessions

import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.ChatRoute
import clauderc.app.ClaudercNavHost
import clauderc.app.HomeRoute
import clauderc.app.HomeTabsContent
import clauderc.app.InkDrawerPages
import clauderc.app.MainTab
import clauderc.app.Selection
import clauderc.app.chat.AgentHeader
import clauderc.app.chat.AgentScreen
import clauderc.app.chat.ChatActions
import clauderc.app.chat.ChatScreen
import clauderc.app.chat.ChatUiState
import clauderc.app.chat.TermUiState
import clauderc.app.chat.TerminalScreen
import clauderc.app.data.Fleet
import clauderc.app.git.GitActions
import clauderc.app.git.GitScreen
import clauderc.app.git.GitTab
import clauderc.app.git.GitUiState
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.Commit
import clauderc.app.protocol.Edge
import clauderc.app.protocol.FileChange
import clauderc.app.protocol.FileStatus
import clauderc.app.protocol.GitStatusResponse
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.TermScreen
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.T0
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.sampleSessions
import clauderc.app.testing.session
import clauderc.app.ui.components.ContentSwap
import clauderc.app.ui.components.SwapIn
import clauderc.app.ui.components.rememberSwapIn
import clauderc.app.ui.components.swapIn
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.LightColors
import clauderc.app.ui.theme.Motion
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 浮墨 swap-in and first-load fade transitions across Sessions, Git, Chat, Agent and Terminal. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkTransitionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun flushFrame() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun tick(ms: Long) = compose.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)

    /** Max channel difference from [bg] inside [node]'s bounds; ~0 means fully transparent. */
    private fun maxContrast(node: SemanticsNodeInteraction, bg: Color): Float {
        val px = compose.onRoot().captureToImage().toPixelMap()
        val b = node.fetchSemanticsNode().boundsInRoot
        val x0 = b.left.toInt().coerceIn(0, px.width)
        val x1 = b.right.toInt().coerceIn(x0, px.width)
        val y0 = b.top.toInt().coerceIn(0, px.height)
        val y1 = b.bottom.toInt().coerceIn(y0, px.height)
        var best = 0f
        for (y in y0 until y1 step 2) for (x in x0 until x1 step 2) {
            val p = px[x, y]
            val d = maxOf(abs(p.red - bg.red), abs(p.green - bg.green), abs(p.blue - bg.blue))
            if (d > best) best = d
        }
        return best
    }

    private fun manySessions(prefix: String, state: SessionState = SessionState.Working, cwd: String = "/Users/me/github/app"): SessionList =
        SessionList(
            sessions = (1..20).map { i -> session("$prefix-$i", "$prefix 会话 $i", state, "default", cwd = cwd, minutesAgo = i.toLong()) },
            profiles = sampleProfiles,
        )

    @Test fun swapInStartsTransparentMidFlightContinuesAndRespectsSystemScale() {
        var key by mutableStateOf("a")
        var enabled by mutableStateOf(true)
        lateinit var swap: SwapIn
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                swap = rememberSwapIn(key = key, shift = true, enabled = enabled)
                Box(Modifier.size(40.dp).swapIn(swap).background(Clauderc.colors.fg).testTag("box"))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("first composition does not play", 1f, swap.progress, 0.001f)

        // Key change sets progress = 0 synchronously on the first frame.
        key = "b"
        flushFrame()
        assertEquals("first frame transparent", 0f, swap.progress, 0.001f)
        compose.mainClock.advanceTimeBy(120)
        val mid = swap.progress
        assertTrue("mid-flight: $mid", mid > 0.1f && mid < 0.95f)

        // Another key change while still running finishes without restarting from 0.
        key = "c"
        flushFrame()
        assertTrue("continues without restart: ${swap.progress} >= $mid", swap.progress >= mid)
        compose.mainClock.advanceTimeBy(Motion.INK_SWAP_IN_MS.toLong())
        assertEquals("settled at 1", 1f, swap.progress, 0.001f)

        // Disabled skips animation and does not replay once re-enabled.
        enabled = false
        key = "d"
        flushFrame()
        assertEquals(1f, swap.progress, 0.001f)
        enabled = true
        flushFrame()
        assertEquals("no replay after re-enabling", 1f, swap.progress, 0.001f)

        // System animator scale = 0 stays at terminal state.
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            key = "no-anim"
            flushFrame()
            assertEquals("system animations off stays settled", 1f, swap.progress, 0.001f)
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun leavingCancelsButBackgroundingCommitsThePendingChoice() {
        val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        var visible by mutableStateOf(true)
        var machineId by mutableStateOf("m-1")
        val choices = mutableListOf<InkListTab>()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ClaudercTheme(darkTheme = false) {
                    if (visible) SessionsScreen(
                        state = SessionsUiState(machine(machineId, "Mac"), groupSessions(sampleSessions, emptyMap())),
                        onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                        onInkTabChange = { choices += it },
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun start() { compose.onNodeWithTag("brushTab:1").performClick(); tick(45) }
        start()
        machineId = "m-2"
        tick(400)
        start()
        visible = false
        tick(160)
        assertTrue(choices.isEmpty())
        visible = true
        flushFrame()
        start()
        compose.runOnUiThread { owner.currentState = Lifecycle.State.CREATED }
        assertEquals(listOf(InkListTab.All), choices)
        flushFrame()
        compose.onNodeWithText("默认").assertIsDisplayed()
    }

    @Test fun tabsReverseWithoutScrollingThenReplaceTheListAndViewAllMovesFocus() {
        val bg = LightColors.bg
        val activeOnly = SessionList(
            sessions = (1..20).map { i -> session("work-$i", "活跃任务 $i", SessionState.Working, "default", minutesAgo = i.toLong()) } +
                listOf(session("stop-1", "旧的归档会话", SessionState.Stopped, "default", minutesAgo = 900L)),
            profiles = sampleProfiles,
        )
        val stoppedOnly = SessionList(
            sessions = (1..12).map { i -> session("stop-$i", "已停会话 $i", SessionState.Stopped, "default", minutesAgo = 600L + i) },
            profiles = sampleProfiles,
        )
        var groups by mutableStateOf(groupSessions(activeOnly, emptyMap()))
        val opened = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize().background(bg)) {
                    SessionsScreen(
                        state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groups),
                        onRefresh = {}, onOpenChat = { opened += it.id }, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        val tabsTopAtRest = compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top
        // Slow drag so brush tabs move up without flinging off-screen; switching must scroll back to top.
        compose.onNodeWithTag("sessionList").performTouchInput {
            swipeUp(startY = bottom * 0.6f, endY = bottom * 0.6f - 40f, durationMillis = 800)
        }
        compose.waitForIdle()
        assertTrue(
            "list scrolled down before switching to 全部",
            compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top < tabsTopAtRest - 4f,
        )

        compose.mainClock.autoAdvance = false
        val tabs = compose.onNodeWithTag("inkBrushTabs")
        val top = tabs.fetchSemanticsNode().boundsInRoot.top
        val all = compose.onNodeWithTag("brushTab:1")
        all.performClick()
        tick(45)
        all.assertIsSelected()
        compose.onNodeWithTag("brushTab:0").performClick()
        tick(120)
        assertEquals(top, tabs.fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithTag("activeRow:work-1").assertExists()
        all.performClick()
        tick(89)
        compose.onNodeWithTag("activeRow:work-1", true).assertExists()
        compose.onNodeWithTag("activeRow:work-1").assertDoesNotExist()
        compose.onNodeWithText("默认", useUnmergedTree = true).assertDoesNotExist()
        tick(7)
        compose.onNodeWithTag("activeRow:work-1", true).assertDoesNotExist()
        compose.onNodeWithText("默认", useUnmergedTree = true).assertExists()
        assertEquals(tabsTopAtRest, tabs.fetchSemanticsNode().boundsInRoot.top, 2f)
        assertTrue(maxContrast(tabs, bg) > 0.5f)
        val row = compose.onNodeWithTag("sessionRow:work-1", true)
        tick(83)
        row.performTouchInput { click(center) }
        assertTrue(opened.isEmpty())
        tick(2)
        row.performTouchInput { click(center) }
        assertEquals(listOf("work-1"), opened)
        tick(200)
        compose.onNodeWithTag("brushTab:0").performSemanticsAction(SemanticsActions.OnClick)
        tick(800)
        groups = groupSessions(stoppedOnly, emptyMap())
        flushFrame()
        compose.onNodeWithText("查看全部 12 个会话").performClick()
        tick(64)
        compose.onNodeWithText("当前没有活跃的会话", useUnmergedTree = true).assertExists()
        tick(48)
        all.assertIsSelected().assertIsFocused()
        compose.onNodeWithText("当前没有活跃的会话", useUnmergedTree = true).assertDoesNotExist()
        tick(300)
        compose.onNodeWithTag("sessionRow:stop-1").assertIsDisplayed()
    }

    @Test fun sessionsRefreshStatusUpdateAndTransientMissingDirDoNotSwapIn() {
        val bg = LightColors.bg
        val dirA = "/Users/me/github/app"
        val dirB = "/Users/me/github/other"
        val withA = SessionList(
            listOf(
                session("s1", "主任务", SessionState.Working, "default", cwd = dirA),
                session("s2", "其他任务", SessionState.Working, "default", cwd = dirB),
            ),
            sampleProfiles,
        )
        var state by mutableStateOf(SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(withA, emptyMap())))
        var dirFilter by mutableStateOf<String?>(dirA)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                SessionsScreen(
                    state = state,
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    dirFilter = dirFilter,
                    onSelectDirFilter = { dirFilter = it },
                    initialInkTab = InkListTab.All,
                )
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        // Refreshing and session state update do not trigger swapIn.
        state = state.copy(refreshing = true)
        flushFrame()
        assertTrue("refreshing stays opaque", maxContrast(compose.onNodeWithTag("sessionRow:s1"), bg) > 0.5f)
        val updated = withA.copy(sessions = withA.sessions.map { if (it.id == "s1") it.copy(state = SessionState.Idle) else it })
        state = state.copy(refreshing = false, groups = groupSessions(updated, emptyMap()))
        flushFrame()
        assertTrue("status update stays opaque", maxContrast(compose.onNodeWithTag("sessionRow:s1"), bg) > 0.5f)

        // Losing the last match keeps the filter and the empty view opaque.
        val withoutA = SessionList(listOf(session("s2", "其他任务", SessionState.Working, "default", cwd = dirB)), sampleProfiles)
        state = state.copy(groups = groupSessions(withoutA, emptyMap()))
        flushFrame()
        compose.onNodeWithTag("sessionRow:s2").assertDoesNotExist()
        assertTrue("transient missing dir stays opaque", maxContrast(compose.onNodeWithText("没有会话"), bg) > 0.5f)
        state = state.copy(groups = groupSessions(withA, emptyMap()))
        flushFrame()
        assertTrue("dir returning stays opaque", maxContrast(compose.onNodeWithTag("sessionRow:s1"), bg) > 0.5f)
    }

    @Test fun sessionsDirSwitchAndMachineSwitchSwapInOnceAndScrollTop() {
        val bg = LightColors.bg
        val dirA = "/Users/me/github/app"
        val dirB = "/Users/me/github/api"
        val m1Sessions = SessionList(
            (1..16).map { i -> session("a-$i", "应用会话 $i", SessionState.Working, "default", cwd = dirA, minutesAgo = i.toLong()) } +
                listOf(session("b-1", "接口会话 1", SessionState.Working, "default", cwd = dirB)),
            sampleProfiles,
        )
        val m2Sessions = manySessions("m2", SessionState.Working, cwd = dirA)
        var state by mutableStateOf(SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(m1Sessions, emptyMap())))
        var dirFilter by mutableStateOf<String?>(null)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                // In the app the root drawer host paints the page background under the sessions list.
                Box(Modifier.fillMaxSize().background(bg)) {
                    SessionsScreen(
                        state = state,
                        onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                        dirFilter = dirFilter,
                        onSelectDirFilter = { dirFilter = it },
                        initialInkTab = InkListTab.All,
                    )
                }
            }
        }
        compose.waitForIdle()
        val tabsTopAtRest = compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("sessionList").performScrollToKey("dir:m-1:default:$dirB")
        compose.waitForIdle()
        compose.onNodeWithTag("inkBrushTabs").assertIsNotDisplayed()

        // Switch directory -> transparent on frame 0, scrolled to top, settled after 380ms.
        compose.mainClock.autoAdvance = false
        dirFilter = dirB
        flushFrame()
        assertEquals("dir switch scrolls to top", tabsTopAtRest, compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top, 2f)
        assertTrue("brush tabs stay opaque on dir switch", maxContrast(compose.onNodeWithTag("inkBrushTabs"), bg) > 0.5f)
        assertTrue("dir switch starts transparent", maxContrast(compose.onNodeWithTag("sessionRow:b-1"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("dir switch settles opaque", maxContrast(compose.onNodeWithTag("sessionRow:b-1"), bg) > 0.5f)

        val note = compose.onNodeWithText("只看", substring = true, useUnmergedTree = true)
        val before = maxContrast(note, bg)
        compose.onNodeWithContentDescription("清除目录筛选").performClick()
        tick(80)
        assertEquals(dirB, dirFilter)
        val fading = maxContrast(note, bg)
        assertTrue("filter fades: $before to $fading", fading > 0f && fading < before)
        tick(16)
        note.assertDoesNotExist()
        assertTrue(maxContrast(compose.onNodeWithTag("sessionRow:a-1", true), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("clear filter settles opaque", maxContrast(compose.onNodeWithTag("sessionRow:a-1"), bg) > 0.5f)

        // Switch machine -> transparent on frame 0, scrolled to top, settled after 380ms.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("sessionList").performScrollToKey("dir:m-1:default:$dirB")
        compose.waitForIdle()
        compose.onNodeWithTag("inkBrushTabs").assertIsNotDisplayed()
        compose.mainClock.autoAdvance = false
        state = SessionsUiState(machine("m-2", "家里的 iMac"), groupSessions(m2Sessions, emptyMap()))
        flushFrame()
        assertEquals("machine switch scrolls to top", tabsTopAtRest, compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top, 2f)
        assertTrue("machine switch starts transparent", maxContrast(compose.onNodeWithTag("sessionRow:m2-1"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("machine switch settles opaque", maxContrast(compose.onNodeWithTag("sessionRow:m2-1"), bg) > 0.5f)
    }

    @Test fun openSessionDirFromGitOrSettingsLandsOnAllWithOnlyTabSlide() {
        val selection = Selection()
        selection.tab.value = MainTab.Git
        selection.sessionTab.value = InkListTab.Active
        selection.openSessionDir("/Users/me/github/clauderc-app")
        assertEquals(MainTab.Sessions, selection.tab.value)
        assertEquals("/Users/me/github/clauderc-app", selection.sessionDir.value)
        assertEquals(InkListTab.All, selection.sessionTab.value)

        // Selecting 「全部目录」 (null) keeps the current sessionTab as-is.
        selection.tab.value = MainTab.Settings
        selection.openSessionDir(null)
        assertEquals(MainTab.Sessions, selection.tab.value)
        assertEquals(null, selection.sessionDir.value)
        assertEquals(InkListTab.All, selection.sessionTab.value)

        selection.sessionTab.value = InkListTab.Active
        selection.tab.value = MainTab.Settings
        selection.openSessionDir(null)
        assertEquals(InkListTab.Active, selection.sessionTab.value)

        // Full HomeTabsContent: switching from Git/Settings via openSessionDir disables inner swapIn during tab slide and does not replay after.
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        try {
            val fleet = Fleet(relay, scope)
            val liveSel = Selection().apply { tab.value = MainTab.Git }
            var swapRef: SwapIn? = null
            compose.setContent {
                ClaudercTheme(darkTheme = false) {
                    HomeTabsContent(liveSel, fleet) { tab, _ ->
                        when (tab) {
                            MainTab.Sessions -> {
                                val dir by liveSel.sessionDir.collectAsState()
                                val inkTab by liveSel.sessionTab.collectAsState()
                                swapRef = rememberSwapIn(Triple("m-1", inkTab, dir))
                                SessionsScreen(
                                    state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(sampleSessions, emptyMap())),
                                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                                    dirFilter = dir,
                                    initialInkTab = inkTab,
                                    onInkTabChange = { liveSel.sessionTab.value = it },
                                )
                            }
                            else -> Box(Modifier.testTag("tab:${tab.name}"))
                        }
                    }
                }
            }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            liveSel.openSessionDir("/Users/me/github/clauderc-app")
            flushFrame()
            assertEquals("lands on 全部", InkListTab.All, liveSel.sessionTab.value)
            val fromGitSwap = swapRef!!
            assertEquals("no inner swapIn during tab slide from Git", 1f, fromGitSwap.progress, 0.001f)
            compose.mainClock.advanceTimeBy(500)
            assertEquals("no replay after tab slide finishes from Git", 1f, fromGitSwap.progress, 0.001f)
            compose.onNodeWithTag("inkFilterNote").assertIsDisplayed()

            // Same from Settings tab with Active still selected.
            compose.mainClock.autoAdvance = true
            liveSel.sessionTab.value = InkListTab.Active
            liveSel.sessionDir.value = null
            liveSel.tab.value = MainTab.Settings
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            liveSel.openSessionDir("/Users/me/github/clauderc-app")
            flushFrame()
            assertEquals("lands on 全部 from Settings", InkListTab.All, liveSel.sessionTab.value)
            val fromSettingsSwap = requireNotNull(swapRef)
            assertEquals("no inner swapIn during tab slide from Settings", 1f, fromSettingsSwap.progress, 0.001f)
            compose.mainClock.advanceTimeBy(500)
            assertEquals("no replay after tab slide finishes from Settings", 1f, fromSettingsSwap.progress, 0.001f)
            compose.onNodeWithTag("inkFilterNote").assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test fun gitMachineSwitchAndFirstLoadFadeOnceWithoutReplayingOnRefreshOrCacheHit() {
        val bg = LightColors.bg
        val commitA = Commit(hash = "a000001", author = "林舟", time = T0, subject = "仓库甲提交", edges = listOf(Edge(0, 0)))
        val commitB = Commit(hash = "b000001", author = "林舟", time = T0, subject = "仓库乙提交", edges = listOf(Edge(0, 0)))
        var state by mutableStateOf(GitUiState(dir = "/Users/me/github/app", loading = true))
        var machineId by mutableStateOf("m-1")
        var cacheHit by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize().background(bg)) {
                    if (!cacheHit) {
                        GitScreen(state, GitActions(), currentMachineId = machineId)
                    } else {
                        GitScreen(
                            GitUiState(dir = "/Users/me/github/app", loading = false, status = GitStatusResponse(branch = "dev"), commits = listOf(commitA)),
                            GitActions(),
                            currentMachineId = "m-1",
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        // Cold load: spinner -> content fades in once (alpha 0 -> 1, no shift).
        state = state.copy(loading = false, status = GitStatusResponse(branch = "dev"), commits = listOf(commitA))
        flushFrame()
        val firstFrameContrast = maxContrast(compose.onNodeWithText("仓库甲提交"), bg)
        assertTrue("first frame after git load is transparent (contrast=$firstFrameContrast)", firstFrameContrast < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("git content settles opaque", maxContrast(compose.onNodeWithText("仓库甲提交"), bg) > 0.5f)

        // Refresh does not replay.
        state = state.copy(loading = true)
        flushFrame()
        state = state.copy(loading = false)
        flushFrame()
        assertTrue("git refresh stays opaque", maxContrast(compose.onNodeWithText("仓库甲提交"), bg) > 0.5f)

        // Switching machine enters once.
        machineId = "m-2"
        state = state.copy(commits = listOf(commitB))
        flushFrame()
        assertTrue("git machine switch starts transparent", maxContrast(compose.onNodeWithText("仓库乙提交"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("git machine switch settles opaque", maxContrast(compose.onNodeWithText("仓库乙提交"), bg) > 0.5f)

        // Cache hit on Git stays immediately opaque.
        cacheHit = true
        flushFrame()
        assertTrue("git cache hit is immediately opaque", maxContrast(compose.onNodeWithText("仓库甲提交"), bg) > 0.5f)
    }

    @Test fun firstLoadFadesOnceOnSessionsChatAgentAndTerminalAndSkipsCacheAndUpdates() {
        val bg = LightColors.bg
        val cardBg = LightColors.card
        var page by mutableStateOf(0)
        var sessState by mutableStateOf(SessionsUiState(machine = machine("m-1", "工作室 Mac mini"), groups = null))
        var chatState by mutableStateOf(ChatUiState(loading = true))
        var agentState by mutableStateOf(ChatUiState(loading = true))
        var termState by mutableStateOf(TermUiState(loading = true, screen = null))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                when (page) {
                    // In the app the root drawer host paints the page background under the sessions list.
                    0 -> Box(Modifier.fillMaxSize().background(bg)) { SessionsScreen(sessState, {}, {}, {}, { _, _ -> }, {}, {}, initialInkTab = InkListTab.All) }
                    1 -> ChatScreen(chatState, ChatActions())
                    2 -> AgentScreen(agentState, AgentHeader("读代码", "Explore"), ChatActions())
                    3 -> TerminalScreen(termState, onBack = {}, onKey = {})
                    // Cache hit: already loaded on first composition.
                    else -> ChatScreen(ChatUiState(loading = false, items = listOf(ChatItem(1, ItemKind.ASSISTANT, text = "缓存命中的回复"))), ChatActions())
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        // 1. Sessions cold load -> fade once; refresh stays opaque.
        sessState = sessState.copy(groups = groupSessions(sampleSessions, emptyMap()))
        flushFrame()
        assertTrue("sessions first load starts transparent", maxContrast(compose.onNodeWithTag("sessionRow:s-work"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("sessions first load settles opaque", maxContrast(compose.onNodeWithTag("sessionRow:s-work"), bg) > 0.5f)

        // 2. Chat cold load -> fade once (alpha only, no vertical shift); new message does not replay.
        page = 1
        flushFrame()
        chatState = ChatUiState(loading = false, items = listOf(ChatItem(1, ItemKind.USER, text = "首屏聊天消息")))
        flushFrame()
        val chatTopFrame0 = compose.onNodeWithText("首屏聊天消息").fetchSemanticsNode().boundsInRoot.top
        assertTrue("chat first load starts transparent", maxContrast(compose.onNodeWithText("首屏聊天消息"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        val chatTopSettled = compose.onNodeWithText("首屏聊天消息").fetchSemanticsNode().boundsInRoot.top
        assertEquals("chat first load has no vertical shift", chatTopSettled, chatTopFrame0, 0.5f)
        assertTrue("chat first load settles opaque", maxContrast(compose.onNodeWithText("首屏聊天消息"), bg) > 0.5f)
        chatState = chatState.copy(items = chatState.items + ChatItem(2, ItemKind.USER, text = "第二条消息"))
        flushFrame()
        assertTrue("new chat message stays opaque", maxContrast(compose.onNodeWithText("首屏聊天消息"), bg) > 0.5f)

        // 3. Agent cold load -> fade once; new message does not replay.
        page = 2
        flushFrame()
        agentState = ChatUiState(loading = false, items = listOf(ChatItem(1, ItemKind.USER, text = "子代理首条")))
        flushFrame()
        assertTrue("agent first load starts transparent", maxContrast(compose.onNodeWithText("子代理首条"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("agent first load settles opaque", maxContrast(compose.onNodeWithText("子代理首条"), bg) > 0.5f)
        agentState = agentState.copy(items = agentState.items + ChatItem(2, ItemKind.USER, text = "子代理后续"))
        flushFrame()
        assertTrue("agent update stays opaque", maxContrast(compose.onNodeWithText("子代理首条"), bg) > 0.5f)

        // 4. Terminal cold load -> fade once; continuous terminal output does not replay.
        page = 3
        flushFrame()
        termState = TermUiState(loading = false, screen = TermScreen("s1", listOf("❯ 首屏终端输出")))
        flushFrame()
        assertTrue("terminal first load starts transparent", maxContrast(compose.onNodeWithTag("termText"), cardBg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("terminal first load settles opaque", maxContrast(compose.onNodeWithTag("termText"), cardBg) > 0.5f)
        termState = TermUiState(loading = false, screen = TermScreen("s1", listOf("❯ 首屏终端输出", "❯ 连续输出")))
        flushFrame()
        assertTrue("terminal continuous output stays opaque", maxContrast(compose.onNodeWithTag("termText"), cardBg) > 0.5f)

        // 5. Cache hit: never fades.
        page = 4
        flushFrame()
        assertTrue("cache hit is immediately opaque", maxContrast(compose.onNodeWithText("缓存命中的回复"), bg) > 0.5f)
    }

    @Test fun systemAnimationsOffMakesTheNewListClickableAtOnce() {
        val list = sampleSessions
        val m1 = machine("m-1", "工作室 Mac mini")
        val opened = mutableListOf<String>()
        val state = SessionsUiState(m1, groupSessions(list, emptyMap()))
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize().background(Clauderc.colors.bg)) {
                    SessionsScreen(
                        state = state,
                        onRefresh = {}, onOpenChat = { opened += it.id }, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                        initialInkTab = InkListTab.All,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            compose.onNodeWithTag("brushTab:0").performClick()
            flushFrame()
            assertTrue(
                "Ink with system animations off stays opaque on tab switch",
                maxContrast(compose.onNodeWithTag("sessionRow:s-work"), LightColors.bg) > 0.5f,
            )
            compose.onNodeWithTag("sessionRow:s-work").performTouchInput { click(center) }
            assertEquals(listOf("s-work"), opened)
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun gitPanesSwapWhileTheCommitBarComesAndGoesAndCommitReturnSwapsIn() {
        val bg = LightColors.bg
        val commits = (0 until 25).map { i ->
            Commit(hash = "c%06d".format(i), author = "林舟", time = T0, subject = "提交记录 $i", edges = listOf(Edge(0, 0)))
        }
        val status = GitStatusResponse(
            branch = "dev",
            upstream = "origin/dev",
            ahead = 1,
            staged = listOf(FileStatus("src/A.kt", change = FileChange.Modified)),
            unstaged = (1..15).map { FileStatus("src/File$it.kt", change = FileChange.Modified) },
        )
        var gitState by mutableStateOf(GitUiState(dir = "/Users/me/github/app", status = status, commits = commits))
        val requested = mutableListOf<clauderc.app.git.GitOp>()
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize().background(Clauderc.colors.bg)) {
                    GitScreen(gitState, GitActions(onTab = { gitState = gitState.copy(tab = it) }, onRequest = { op, _ -> requested += op }), currentMachineId = "m-1")
                }
            }
        }
        compose.waitForIdle()
        // A new tab selection must reset the destination scroll position.
        compose.onNodeWithTag("timeline").performScrollToIndex(8)
        compose.waitForIdle()
        compose.onNodeWithText("提交记录 8").assertIsDisplayed()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("brushTab:1").performClick()
        tick(80)
        compose.onNodeWithTag("timeline", true).assertExists()
        compose.onNodeWithTag("changes", true).assertDoesNotExist()
        // The commit bar has its own entrance, from the tap on.
        compose.onNodeWithTag("gitCommitBar").assertExists()
        compose.onNodeWithTag("brushTab:1").assertIsSelected()
        tick(32)
        compose.onNodeWithTag("timeline", true).assertDoesNotExist()
        compose.onNodeWithTag("changes", true).assertExists()
        compose.onNodeWithTag("gitCommitBar").assertExists()
        val unstage = compose.onNodeWithContentDescription("取消暂存", useUnmergedTree = true)
        unstage.performTouchInput { click(center) }
        assertTrue(requested.isEmpty())

        compose.mainClock.advanceTimeBy(420)
        unstage.performTouchInput { click(center) }
        assertEquals(listOf(clauderc.app.git.GitOp.Unstage("src/A.kt")), requested)

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("changes").performScrollToIndex(6)
        compose.waitForIdle()
        compose.onNodeWithText("File5.kt").assertIsDisplayed()
        compose.onNodeWithTag("brushTab:0").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("提交记录 0").assertIsDisplayed()
        compose.onNodeWithTag("gitCommitBar").assertDoesNotExist()

        compose.onNodeWithTag("brushTab:1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("A.kt").assertIsDisplayed()

        // Returning to the timeline after a commit still uses the programmatic entrance.
        compose.mainClock.autoAdvance = false
        gitState = gitState.copy(tab = GitTab.Log)
        flushFrame()
        assertTrue("commit return to timeline starts transparent via swapIn", maxContrast(compose.onNodeWithText("提交记录 0"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(420)
        assertTrue("commit return settles opaque", maxContrast(compose.onNodeWithText("提交记录 0"), bg) > 0.5f)
    }

    @Test fun aTabTappedWhileTheGitPageStillSlidesInIsTaken() {
        val relay = FakeRelay().apply { respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini")))) }
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        try {
            val fleet = Fleet(relay, scope)
            val selection = Selection()
            var git by mutableStateOf(GitUiState(dir = "/x/app", status = GitStatusResponse(branch = "dev"), commits = listOf(Commit(hash = "c1", author = "林舟", time = T0, subject = "提交", edges = listOf(Edge(0, 0))))))
            compose.setContent {
                ClaudercTheme(darkTheme = false) {
                    HomeTabsContent(selection, fleet) { tab, _ ->
                        if (tab == MainTab.Git) GitScreen(git, GitActions(onTab = { git = git.copy(tab = it) })) else Box(Modifier.fillMaxSize())
                    }
                }
            }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            selection.tab.value = MainTab.Git
            compose.waitForIdle()
            tick(100)
            compose.onNodeWithTag("brushTab:1").performSemanticsAction(SemanticsActions.OnClick)
            tick(600)
            assertEquals(GitTab.Status, git.tab)
        } finally {
            scope.cancel()
        }
    }

    @Test fun drawerCommitsBeforeClosingAndSkipsTabAndChatTransitions() {
        val dirA = "/Users/me/github/app"
        val dirB = "/Users/me/github/api"
        val list = SessionList(
            sessions = (1..8).map { i -> session("a-$i", "应用会话 $i", SessionState.Working, "default", cwd = dirA, minutesAgo = i.toLong()) } +
                (1..6).map { i -> session("b-$i", "接口会话 $i", SessionState.Working, "default", cwd = dirB, minutesAgo = 20L + i) },
            profiles = sampleProfiles,
        )
        val dirs = dirGroups(list.sessions)
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), list)
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        try {
            val fleet = Fleet(relay, scope)
            val selection = Selection()
            var drawerOpen by mutableStateOf(false)
            lateinit var nav: NavHostController
            lateinit var swap: ContentSwap<SessionTarget>
            val opened = mutableListOf<String>()
            val chatColor = Color(0xFF1E3A5F)
            val gitColor = Color(0xFF2D4A22)
            val settingsColor = Color(0xFF5A2A44)

            compose.setContent {
                ClaudercTheme(darkTheme = false) {
                    nav = rememberNavController()
                    InkDrawerPages(
                        open = drawerOpen,
                        machine = machine("m-1", "工作室 Mac mini"),
                        dirs = dirs,
                        totalSessions = list.sessions.size,
                        selection = selection,
                        nav = nav,
                        onScanPairAt = {},
                        onClose = { drawerOpen = false },
                    ) {
                        swap = requireNotNull(LocalSessionSwap.current)
                        ClaudercNavHost(nav, startDestination = HomeRoute) {
                            composable<HomeRoute> {
                                HomeTabsContent(selection, fleet) { tab, _ ->
                                    when (tab) {
                                        MainTab.Sessions -> {
                                            val dir by selection.sessionDir.collectAsState()
                                            val inkTab by selection.sessionTab.collectAsState()
                                            SessionsScreen(
                                                state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(list, emptyMap())),
                                                onRefresh = {}, onOpenChat = { opened += it.id }, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                                                dirFilter = dir,
                                                initialInkTab = inkTab,
                                                onInkTabChange = { selection.sessionTab.value = it },
                                                onOpenDrawer = { drawerOpen = true },
                                            )
                                        }
                                        MainTab.Git -> Box(Modifier.fillMaxSize().background(gitColor).testTag("gitTabPage"))
                                        MainTab.Settings -> Box(Modifier.fillMaxSize().background(settingsColor).testTag("settingsTabPage"))
                                    }
                                }
                            }
                            composable<ChatRoute> {
                                Box(Modifier.fillMaxSize().background(chatColor).testTag("chatPage")) {
                                    Text("聊天正文", color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            fun pick(name: String) {
                compose.mainClock.autoAdvance = true
                drawerOpen = true
                compose.waitForIdle()
                compose.mainClock.autoAdvance = false
                compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            }
            fun x() = compose.onNodeWithTag("inkAppLayer").fetchSemanticsNode().positionInRoot.x
            pick("api")
            val openX = x()
            tick(89)
            assertTrue(drawerOpen)
            assertEquals(openX, x(), 0.1f)
            assertNull(selection.sessionDir.value)
            compose.onNodeWithTag("brushTab:0").assertIsSelected()
            tick(7)
            assertFalse(drawerOpen)
            assertEquals(dirB, selection.sessionDir.value)
            compose.onNodeWithTag("brushTab:1").assertIsSelected()
            compose.onNodeWithTag("inkFilterNote").assertExists()
            assertEquals(0f, swap.alpha)
            tick(329)
            val body = compose.onNodeWithTag("sessionRow:b-1", true)
            body.performTouchInput { click(center) }
            assertTrue(opened.isEmpty())
            tick(16)
            assertEquals(0f, x(), 0.1f)
            body.performTouchInput { click(center) }
            assertEquals(listOf("b-1"), opened)
            pick("api")
            assertFalse(swap.running)
            assertFalse(drawerOpen)
            // Neither back nor another tab makes the closing drawer jump.
            fun closing(name: String, disturb: Boolean): List<Float> {
                pick(name)
                tick(160)
                assertFalse(drawerOpen)
                return (0..5).map { i ->
                    if (disturb && i == 1) compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                    // Not performClick, which moves the clock.
                    if (disturb && i == 3) compose.onNodeWithTag("brushTab:0").performSemanticsAction(SemanticsActions.OnClick)
                    flushFrame()
                    x()
                }
            }
            val left = closing("app", disturb = false)
            assertTrue("$left", left.all { it > 0f } && left.zipWithNext().all { (a, b) -> b < a })
            tick(500)
            pick("api")
            tick(500)
            closing("app", disturb = true).zip(left).forEach { (now, plain) -> assertEquals("$left", plain, now, 1f) }
            tick(500)
            assertEquals(0f, x(), 0.1f)
            assertEquals(dirA, selection.sessionDir.value)
            assertEquals(InkListTab.Active, selection.sessionTab.value)
            assertFalse(swap.running)
            compose.onNodeWithTag("brushTab:1").performClick()
            tick(500)

            pick("api")
            tick(45)
            compose.onNode(hasText("app") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            tick(120)
            assertEquals(dirA, selection.sessionDir.value)
            assertFalse(swap.running)
            pick("api")
            tick(45)
            compose.runOnUiThread { selection.tab.value = MainTab.Git }
            tick(120)
            assertEquals(MainTab.Git, selection.tab.value)
            assertEquals(dirA, selection.sessionDir.value)
            assertFalse(swap.running)
            for (old in listOf("gitTabPage", "settingsTabPage", "chatPage")) {
                compose.mainClock.autoAdvance = true
                compose.runOnUiThread {
                    if (old == "settingsTabPage") selection.tab.value = MainTab.Settings
                    if (old == "chatPage") nav.navigate(ChatRoute("m-1", "a-1"))
                }
                compose.waitForIdle()
                pick("api")
                tick(80)
                compose.onNodeWithTag(old, true).assertExists()
                assertTrue(drawerOpen && swap.alpha in 0.01f..0.95f)
                tick(16)
                compose.onNodeWithTag(old, true).assertDoesNotExist()
                compose.onNodeWithTag("inkFilterNote").assertExists()
                assertEquals(0f, swap.alpha)
                val map = compose.onRoot().captureToImage().toPixelMap()
                assertEquals("no old page in the exposed strip", LightColors.bg, map[map.width - 25, map.height / 2])
                assertEquals(MainTab.Sessions, selection.tab.value)
                tick(400)
            }

            // A normal back gesture still slides the chat off to the right.
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { nav.navigate(ChatRoute("m-1", "a-1")) }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { nav.popBackStack() }
            flushFrame()
            compose.mainClock.advanceTimeBy(100)
            val chatX = compose.onNodeWithTag("chatPage", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x
            assertTrue("normal pop still slides chat off to the right: x=$chatX", chatX > 0f)
            compose.mainClock.advanceTimeBy(500)
        } finally {
            scope.cancel()
        }
    }
}
