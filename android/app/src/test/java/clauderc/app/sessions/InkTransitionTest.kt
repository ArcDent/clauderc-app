package clauderc.app.sessions

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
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
import clauderc.app.data.UiStyle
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
import clauderc.app.ui.components.GrowSwap
import clauderc.app.ui.components.SwapIn
import clauderc.app.ui.components.growSwap
import clauderc.app.ui.components.rememberGrowSwap
import clauderc.app.ui.components.rememberSwapIn
import clauderc.app.ui.components.swapIn
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.InkLightColors
import clauderc.app.ui.theme.Motion
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.hypot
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
    @get:Rule val compose = createComposeRule()

    private fun flushFrame() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun shot(): ImageBitmap = compose.onRoot().captureToImage()

    private fun ImageBitmap.at(x: Int, y: Int): Color {
        val px = IntArray(1)
        readPixels(px, startX = x.coerceIn(0, width - 1), startY = y.coerceIn(0, height - 1), width = 1, height = 1)
        return Color(px[0])
    }

    private fun colorDiff(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    /** Count of sampled pixels inside [bounds] whose color changed more than [eps] between [a] and [b]. */
    private fun diffPixels(a: ImageBitmap, b: ImageBitmap, x0: Int, y0: Int, x1: Int, y1: Int, eps: Float = 0.04f): Int {
        val pa = a.toPixelMap()
        val pb = b.toPixelMap()
        var n = 0
        for (y in y0.coerceIn(0, pa.height) until y1.coerceIn(0, pa.height) step 2) {
            for (x in x0.coerceIn(0, pa.width) until x1.coerceIn(0, pa.width) step 2) {
                if (colorDiff(pa[x, y], pb[x, y]) > eps) n++
            }
        }
        return n
    }

    private fun assertColorClose(msg: String, expected: Color, actual: Color, tol: Float = 0.03f) {
        assertTrue("$msg: expected $expected got $actual", colorDiff(expected, actual) <= tol)
    }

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

    @Test fun swapInStartsTransparentMidFlightContinuesAndRespectsSystemScaleAndStyle() {
        var key by mutableStateOf("a")
        var enabled by mutableStateOf(true)
        var style by mutableStateOf(UiStyle.Ink)
        lateinit var swap: SwapIn
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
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

        // Non-Ink styles stay at terminal state.
        for (other in listOf(UiStyle.Tile, UiStyle.Clear, UiStyle.Plate)) {
            style = other
            flushFrame()
            key = "other-${other.name}"
            flushFrame()
            assertEquals("$other stays settled", 1f, swap.progress, 0.001f)
        }

        // System animator scale = 0 stays at terminal state in Ink.
        style = UiStyle.Ink
        flushFrame()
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

    @Test fun growSwapCoreCurveScalePixelsRapidTapLifecycleAndDisabled() {
        val bg = InkLightColors.bg
        val oldColor = Color(0xFFD9534F)
        val newColor = Color(0xFF2E7D32)
        val thirdColor = Color(0xFF1565C0)
        var phase by mutableStateOf(0)
        var show by mutableStateOf(true)
        var style by mutableStateOf(UiStyle.Ink)
        val owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        lateinit var grow: GrowSwap

        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ClaudercTheme(darkTheme = false, style = style) {
                    Box(Modifier.fillMaxSize().background(bg)) {
                        if (show) {
                            grow = rememberGrowSwap()
                            Box(Modifier.fillMaxSize().growSwap(grow, bg, InkLightColors.fg).testTag("stage")) {
                                val fill = when (phase) {
                                    0 -> oldColor
                                    1 -> newColor
                                    else -> thirdColor
                                }
                                // Leave a bg margin around a central card so 0.94 -> 1.0 scaling shifts its edge visibly.
                                Box(Modifier.fillMaxSize().background(bg)) {
                                    Box(Modifier.padding(40.dp).fillMaxSize().background(fill))
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val before = shot()
        val tapAt = Offset(before.width * 0.2f, before.height * 0.25f)

        // Start grow from off-center point: 0.94 -> 1.0 scale, 440ms on cubic-bezier(0.35, 0, 0.15, 1), soft edge 28dp.
        assertEquals(440, Motion.INK_GROW_MS)
        assertEquals(0.94f, Motion.INK_GROW_FROM, 0.0001f)
        assertEquals(28.dp, Motion.INK_GROW_EDGE)
        compose.runOnUiThread { grow.start(tapAt) { phase = 1 } }
        flushFrame()
        assertTrue("grow running on frame 0", grow.running)
        assertEquals("scale starts at 0.94", 0.94f, grow.contentScale, 0.005f)
        assertEquals("center x matches tap", tapAt.x, grow.localCenter().x, 1.5f)
        assertEquals("center y matches tap", tapAt.y, grow.localCenter().y, 1.5f)

        // Quarter and half progress follow inkGrowEase; at quarter (s ~ 0.96) the 40dp card edge shifts visibly
        // toward center, exposing the unscaled opaque bg (never leaking oldColor).
        compose.mainClock.advanceTimeBy(110)
        val qScale = grow.contentScale
        val qProg = grow.progress
        assertEquals("quarter progress matches inkGrowEase", Motion.inkGrowEase.transform(110f / 440f), qProg, 0.08f)
        assertTrue("scale between 0.94 and 1 at quarter: $qScale", qScale > 0.94f && qScale < 1f)
        val cardTopEdgePx = with(compose.density) { 40.dp.toPx() }
        val scaledEdgeSampleY = (cardTopEdgePx + 2f).toInt()
        // The rim shade lies over it here, at most 11% of the ink.
        assertColorClose("scaled-in margin shows opaque bg, not oldColor", bg, shot().at(tapAt.x.toInt(), scaledEdgeSampleY), tol = 0.11f)

        compose.mainClock.advanceTimeBy(110)
        val midScale = grow.contentScale
        val edgePx = with(compose.density) { Motion.INK_GROW_EDGE.toPx() }
        val rMid = grow.radiusPx(edgePx)
        assertTrue("scale grew monotonically ($qScale -> $midScale)", midScale > qScale && midScale < 1f)
        val mid = shot()
        // Inside (r - edge): new content color; outside r (far corner): old content color untouched.
        val nearPt = Offset(tapAt.x + 12f, tapAt.y + 12f)
        val farPt = Offset(before.width - 60f, before.height - 60f)
        assertTrue("near inside circle, far outside", hypot(nearPt.x - tapAt.x, nearPt.y - tapAt.y) < rMid - edgePx && hypot(farPt.x - tapAt.x, farPt.y - tapAt.y) > rMid + 4f)
        assertColorClose("inside circle shows new content", newColor, mid.at(nearPt.x.toInt(), nearPt.y.toInt()))
        assertColorClose("outside circle keeps old content unchanged", oldColor, mid.at(farPt.x.toInt(), farPt.y.toInt()))

        // Settles cleanly at end with no old picture left.
        compose.mainClock.advanceTimeBy(300)
        assertFalse("grow finished after 440ms", grow.running)
        assertNull("old snapshot released", grow.snapshot)
        assertEquals("scale settled at 1", 1f, grow.contentScale, 0.001f)
        val end = shot()
        assertColorClose("card top edge reaches final position at scale 1", newColor, end.at(tapAt.x.toInt(), scaledEdgeSampleY))
        assertColorClose("far corner is new content at end", newColor, end.at(farPt.x.toInt(), farPt.y.toInt()))
        compose.mainClock.advanceTimeBy(300)
        assertTrue("settled frame stays identical", end.asAndroidBitmap().sameAs(shot().asAndroidBitmap()))

        // Rapid double-tap mid-flight replaces snapshot cleanly (never stacks two layers or stalls half-revealed).
        val tap2 = Offset(before.width * 0.8f, before.height * 0.2f)
        compose.runOnUiThread { grow.start(tapAt) { phase = 2 } }
        flushFrame()
        compose.mainClock.advanceTimeBy(140)
        assertTrue("first rapid grow active", grow.running)
        compose.runOnUiThread { grow.start(tap2) { phase = 0 } }
        flushFrame()
        assertTrue("second rapid grow active with single snapshot", grow.running)
        assertEquals("center switched to second tap", tap2.x, grow.localCenter().x, 1.5f)
        compose.mainClock.advanceTimeBy(500)
        assertFalse("rapid grow settled cleanly", grow.running)
        assertColorClose("settled on final target phase 0", oldColor, shot().at(farPt.x.toInt(), farPt.y.toInt()))

        // Going to background (ON_STOP) releases snapshot immediately.
        compose.runOnUiThread { grow.start(tapAt) { phase = 1 } }
        flushFrame()
        compose.mainClock.advanceTimeBy(120)
        assertTrue(grow.running)
        compose.runOnUiThread { owner.currentState = Lifecycle.State.CREATED }
        flushFrame()
        assertFalse("ON_STOP clears grow immediately", grow.running)
        assertNull("ON_STOP releases snapshot", grow.snapshot)

        // Leaving composition releases snapshot immediately.
        compose.runOnUiThread { owner.currentState = Lifecycle.State.RESUMED }
        flushFrame()
        compose.runOnUiThread { grow.start(tapAt) { phase = 2 } }
        flushFrame()
        compose.mainClock.advanceTimeBy(100)
        assertTrue(grow.running)
        show = false
        flushFrame()
        assertFalse("dispose clears grow immediately", grow.running)
        assertNull("dispose releases snapshot", grow.snapshot)

        // System animations off jumps directly to terminal state.
        show = true
        flushFrame()
        shot()
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            compose.runOnUiThread { grow.start(tapAt) { phase = 0 } }
            flushFrame()
            assertFalse("animations off skips grow", grow.running)
            assertNull(grow.snapshot)
            assertColorClose("animations off shows final color immediately", oldColor, shot().at(farPt.x.toInt(), farPt.y.toInt()))
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun aChangeStillWaitingForTheOldPictureIsNotLost() {
        val gate = CompletableDeferred<ImageBitmap?>()
        lateinit var grow: GrowSwap
        compose.setContent {
            val scope = rememberCoroutineScope()
            val layer = rememberGraphicsLayer()
            grow = remember { GrowSwap(scope, layer, page = false) { gate.await() } }
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                Box(Modifier.fillMaxSize().growSwap(grow, InkLightColors.bg, InkLightColors.fg))
            }
        }
        compose.waitForIdle()
        shot()
        val made = mutableListOf<Int>()
        compose.runOnUiThread {
            grow.start(Offset.Zero) { made += 1 }
            assertEquals("waits for the picture", emptyList<Int>(), made)
            // Tapped again before the picture came, or the app left the screen: the first change is made at once.
            grow.start(Offset.Zero) { made += 2 }
            assertEquals(listOf(1), made)
            grow.clear()
            assertEquals(listOf(1, 2), made)
            grow.start(Offset.Zero) { made += 3 }
            grow.dispose()
            assertEquals("a page that is gone has nothing left to change", listOf(1, 2), made)
        }
    }

    @Test fun tappingBackBeforeCaptureReturnsKeepsTheCurrentBrushTab() {
        val capture = CompletableDeferred<ImageBitmap?>()
        var selected by mutableStateOf(0)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                val scope = rememberCoroutineScope()
                val layer = rememberGraphicsLayer()
                val grow = remember { GrowSwap(scope, layer, page = false) { capture.await() } }
                Box(Modifier.fillMaxSize().growSwap(grow, InkLightColors.bg, InkLightColors.fg)) {
                    InkBrushTabs(listOf("A" to null, "B" to null), selected, onSelect = { next, at ->
                        if (next == selected) grow.cancelPending() else grow.start(at) { selected = next }
                    })
                }
            }
        }
        val before = shot()
        compose.onNodeWithTag("brushTab:1").performTouchInput { click(center) }
        assertEquals(0, selected)
        compose.onNodeWithTag("brushTab:0").performTouchInput { click(center) }
        capture.complete(before)
        compose.waitForIdle()
        assertEquals(0, selected)
    }

    private class DrawerPages {
        val selection = Selection()
        var machineId by mutableStateOf("m-1")
        var settingsTaps = 0
        lateinit var nav: NavHostController
        lateinit var grow: GrowSwap
    }

    /** The drawer, held open, over one plain page per tab and a chat page. */
    private fun drawerPages(capture: (suspend () -> ImageBitmap?)? = null): DrawerPages {
        val p = DrawerPages()
        val dirs = dirGroups(listOf("app", "api").map { session(it, it, SessionState.Working, "default", cwd = "/Users/me/github/$it") })
        p.selection.openSessionDir("/Users/me/github/app")
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                p.nav = rememberNavController()
                val scope = rememberCoroutineScope()
                val layer = rememberGraphicsLayer()
                p.grow = if (capture == null) rememberGrowSwap(page = true) else remember { GrowSwap(scope, layer, page = true) { capture() } }
                InkDrawerPages(
                    open = true, machine = machine(p.machineId, p.machineId), dirs = dirs, totalSessions = 2,
                    selection = p.selection, nav = p.nav, onScanPairAt = {}, onClose = {}, pageGrow = p.grow,
                ) { _, _ ->
                    ClaudercNavHost(p.nav, startDestination = HomeRoute, instantPop = { true }) {
                        composable<HomeRoute> {
                            val tab by p.selection.tab.collectAsState()
                            when (tab) {
                                MainTab.Sessions -> Box(Modifier.fillMaxSize().background(Color.Red))
                                MainTab.Git -> Box(Modifier.fillMaxSize().background(Color.Green))
                                MainTab.Settings -> Box(Modifier.fillMaxSize().background(Color.Blue).testTag("settingsPage"))
                            }
                        }
                        composable<ChatRoute> { Box(Modifier.fillMaxSize().background(Color.Yellow)) }
                    }
                }
            }
        }
        compose.waitForIdle()
        shot()
        compose.mainClock.autoAdvance = false
        return p
    }

    private fun tapDir(name: String) =
        compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("inkDrawer"))).performTouchInput { click(center) }

    /** The colour of the page's middle, as the drawer leaves it. */
    private fun DrawerPages.pageColor(): Color {
        val at = grow.coordinates!!.let { it.localToWindow(Offset(it.size.width * 0.2f, it.size.height * 0.9f)) }
        return shot().at(at.x.toInt(), at.y.toInt())
    }

    @Test fun movingOnEndsTheGrowingPageAtOnce() {
        val p = drawerPages()
        tapDir("api")
        flushFrame()
        assertTrue(p.grow.running)
        assertEquals("/Users/me/github/api", p.selection.sessionDir.value)
        compose.runOnUiThread { p.selection.tab.value = MainTab.Settings }
        compose.mainClock.advanceTimeByFrame()
        assertFalse("another tab", p.grow.running)
        assertColorClose("no old picture over the new tab", Color.Blue, p.pageColor())

        compose.mainClock.advanceTimeBy(500)
        tapDir("app")
        flushFrame()
        assertTrue(p.grow.running)
        compose.runOnUiThread { p.machineId = "m-2" }
        compose.mainClock.advanceTimeByFrame()
        assertFalse("another machine", p.grow.running)

        compose.mainClock.advanceTimeBy(500)
        tapDir("api")
        flushFrame()
        assertTrue(p.grow.running)
        compose.runOnUiThread { p.nav.navigate(ChatRoute("m-2", "s")) }
        compose.mainClock.advanceTimeByFrame()
        assertFalse("away from home", p.grow.running)
    }

    @Test fun movingOnBeforeTheOldPictureIsTakenDropsTheWaitingDir() {
        val picture = CompletableDeferred<ImageBitmap?>()
        val p = drawerPages { picture.await() }
        tapDir("api")
        compose.runOnUiThread { p.selection.tab.value = MainTab.Settings }
        compose.mainClock.advanceTimeByFrame()
        picture.complete(shot())
        compose.mainClock.advanceTimeBy(100)
        assertEquals(MainTab.Settings, p.selection.tab.value)
        assertEquals("/Users/me/github/app", p.selection.sessionDir.value)
    }

    @Test fun tappingTheShownDirAgainCancelsTheOneStillWaiting() {
        val picture = CompletableDeferred<ImageBitmap?>()
        val p = drawerPages { picture.await() }
        tapDir("api")
        assertEquals("/Users/me/github/app", p.selection.sessionDir.value)
        tapDir("app")
        picture.complete(shot())
        compose.mainClock.advanceTimeBy(100)
        assertEquals("/Users/me/github/app", p.selection.sessionDir.value)
        assertFalse(p.grow.running)
    }

    @Test fun draggingTheBrushTabsWhileTheyGrowLeavesOneLayerOfTabs() {
        val list = SessionList(
            sessions = (1..20).map { i -> session("work-$i", "活跃任务 $i", SessionState.Working, "default", minutesAgo = i.toLong()) },
            profiles = sampleProfiles,
        )
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                Box(Modifier.fillMaxSize().background(InkLightColors.bg)) {
                    SessionsScreen(
                        state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(list, emptyMap())),
                        onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        shot()
        compose.mainClock.autoAdvance = false
        val rest = compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("brushTab:1").performTouchInput { click(center) }
        flushFrame()
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithTag("sessionList").performTouchInput {
            down(rest.center)
            repeat(6) { moveBy(Offset(0f, -12f)) }
        }
        compose.mainClock.advanceTimeByFrame()
        val moved = compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot
        assertTrue("the tabs moved up: $rest -> $moved", moved.top < rest.top - 10f)
        val first = shot()
        compose.mainClock.advanceTimeBy(600)
        val settled = shot()
        assertEquals("nothing of the old picture under the tabs", 0, diffPixels(first, settled, 0, moved.bottom.toInt() + 2, first.width, rest.bottom.toInt()))
        compose.onNodeWithTag("sessionList").performTouchInput { up() }
    }

    @Test fun inkBrushTabsReportsPressedPointAndAccessibilityCenterFallback() {
        var pickedTabAt = Offset.Zero
        var selectedBrush by mutableStateOf(0)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                InkBrushTabs(
                    labels = listOf("活跃" to null, "全部" to null),
                    selected = selectedBrush,
                    onSelect = { idx, at -> selectedBrush = idx; pickedTabAt = at },
                )
            }
        }
        compose.waitForIdle()
        val tab1 = compose.onNodeWithTag("brushTab:1")
        val tab1Bounds = tab1.fetchSemanticsNode().boundsInRoot
        val offCenter = Offset(tab1Bounds.width * 0.85f, tab1Bounds.height * 0.3f)
        tab1.performTouchInput { click(offCenter) }
        compose.waitForIdle()
        assertEquals("tap x matches press point", tab1Bounds.left + offCenter.x, pickedTabAt.x, 2f)
        assertEquals("tap y matches press point", tab1Bounds.top + offCenter.y, pickedTabAt.y, 2f)

        val tab0 = compose.onNodeWithTag("brushTab:0")
        val tab0Bounds = tab0.fetchSemanticsNode().boundsInRoot
        tab0.performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals("accessibility click falls back to center x", tab0Bounds.center.x, pickedTabAt.x, 2f)
        assertEquals("accessibility click falls back to center y", tab0Bounds.center.y, pickedTabAt.y, 2f)
    }

    @Test fun sessionsTabSwitchesAndViewAllGrowFromTapScrollTopAndKeepBrushTabsInteractive() {
        val bg = InkLightColors.bg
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
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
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
        val beforeAll = shot()
        // Tap off-center on the right side of 「全部」.
        compose.onNodeWithTag("brushTab:1").performTouchInput { click(Offset(width * 0.85f, height * 0.5f)) }
        flushFrame()
        assertEquals("list returned to top on 全部", tabsTopAtRest, compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top, 2f)
        assertTrue("brush tabs stay visible and untouched", maxContrast(compose.onNodeWithTag("inkBrushTabs"), bg) > 0.5f)
        compose.onNodeWithText("默认").assertExists()

        // Mid-grow (~100ms, r ~ 240dp): near tap (just below brush tabs) shows new 全部 rows while far bottom still keeps old 活跃 pixels.
        compose.mainClock.advanceTimeBy(100)
        val midAll = shot()
        val tabsBottom = compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.bottom.toInt()
        val topBandDiff = diffPixels(beforeAll, midAll, 0, tabsBottom + 4, beforeAll.width, tabsBottom + 140)
        val bottomBandDiff = diffPixels(beforeAll, midAll, 0, beforeAll.height - 200, beforeAll.width, beforeAll.height - 100)
        assertTrue("near tap already shows new 全部 content (diff=$topBandDiff)", topBandDiff > 20)
        assertEquals("far bottom outside circle still keeps old 活跃 pixels", 0, bottomBandDiff)

        val row = compose.onNodeWithTag("sessionRow:work-1")
        row.performTouchInput { click(center) }
        row.performTouchInput { down(center) }
        assertTrue(opened.isEmpty())
        compose.mainClock.advanceTimeBy(420)
        row.performTouchInput { up() }
        assertTrue("a press that began during grow stays blocked", opened.isEmpty())
        row.performTouchInput { click(center) }
        assertEquals(listOf("work-1"), opened)
        val endAll = shot()
        compose.mainClock.advanceTimeBy(200)
        assertTrue("全部 settled with no old picture left", endAll.asAndroidBitmap().sameAs(shot().asAndroidBitmap()))

        // Rapid double-tap (全部 -> 活跃 -> 全部 mid-flight) settles cleanly without stacking or stalling.
        compose.onNodeWithTag("brushTab:0").performClick()
        flushFrame()
        compose.mainClock.advanceTimeBy(120)
        compose.onNodeWithTag("brushTab:1").performTouchInput { click(center) }
        flushFrame()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("默认").assertIsDisplayed()
        val settledRapid = shot()
        compose.mainClock.advanceTimeBy(200)
        assertTrue("rapid tap settled cleanly", settledRapid.asAndroidBitmap().sameAs(shot().asAndroidBitmap()))

        // Scroll down on 全部, switch back to 活跃 (also tests accessibility OnClick fallback to element center).
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("sessionList").performTouchInput {
            swipeUp(startY = bottom * 0.6f, endY = bottom * 0.6f - 40f, durationMillis = 800)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        shot()
        compose.onNodeWithTag("brushTab:0").performSemanticsAction(SemanticsActions.OnClick)
        flushFrame()
        assertEquals("list returned to top on 活跃", tabsTopAtRest, compose.onNodeWithTag("inkBrushTabs").fetchSemanticsNode().boundsInRoot.top, 2f)
        assertTrue("brush tabs stay visible switching back", maxContrast(compose.onNodeWithTag("inkBrushTabs"), bg) > 0.5f)
        compose.mainClock.advanceTimeBy(500)
        assertTrue("活跃 settled visible", maxContrast(compose.onNodeWithTag("sessionRow:work-1"), bg) > 0.5f)

        // Empty 活跃 -> tap 「查看全部 N 个会话」 grows from the tapped button while brush tabs stay untouched.
        compose.mainClock.autoAdvance = true
        groups = groupSessions(stoppedOnly, emptyMap())
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val beforeViewAll = shot()
        compose.onNode(hasText("查看全部", substring = true)).performTouchInput { click(Offset(width * 0.7f, height * 0.5f)) }
        flushFrame()
        compose.mainClock.advanceTimeBy(100)
        val midViewAll = shot()
        assertTrue("brush tabs stay visible on 查看全部", maxContrast(compose.onNodeWithTag("inkBrushTabs"), bg) > 0.5f)
        assertTrue("new 全部 rows appeared near tap", diffPixels(beforeViewAll, midViewAll, 0, tabsBottom + 4, beforeViewAll.width, tabsBottom + 220) > 20)
        assertEquals("bottom far outside circle still shows old empty screen", 0, diffPixels(beforeViewAll, midViewAll, 0, beforeViewAll.height - 200, beforeViewAll.width, beforeViewAll.height - 100))
        compose.mainClock.advanceTimeBy(450)
        val endViewAll = shot()
        assertTrue("settled after 查看全部", maxContrast(compose.onNodeWithTag("sessionRow:stop-1"), bg) > 0.5f)
        compose.mainClock.advanceTimeBy(200)
        assertTrue("no old layer left after 查看全部", endViewAll.asAndroidBitmap().sameAs(shot().asAndroidBitmap()))
    }

    @Test fun sessionsRefreshStatusUpdateAndTransientMissingDirDoNotSwapIn() {
        val bg = InkLightColors.bg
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
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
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

        // Dir briefly disappearing on refresh (effectiveDirFilter flickers) does not trigger swapIn.
        val withoutA = SessionList(listOf(session("s2", "其他任务", SessionState.Working, "default", cwd = dirB)), sampleProfiles)
        state = state.copy(groups = groupSessions(withoutA, emptyMap()))
        flushFrame()
        assertTrue("transient missing dir stays opaque", maxContrast(compose.onNodeWithTag("sessionRow:s2"), bg) > 0.5f)
        state = state.copy(groups = groupSessions(withA, emptyMap()))
        flushFrame()
        assertTrue("dir returning stays opaque", maxContrast(compose.onNodeWithTag("sessionRow:s1"), bg) > 0.5f)
    }

    @Test fun sessionsDirSwitchAndMachineSwitchSwapInOnceAndScrollTop() {
        val bg = InkLightColors.bg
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
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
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
        compose.onNodeWithTag("sessionList").performScrollToIndex(2)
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

        // Clear dir filter via 「清除目录筛选」 button (no grow tap) still uses swapIn.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("inkFilterNote").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("清除目录筛选").performClick()
        flushFrame()
        assertTrue("clear filter starts transparent via swapIn", maxContrast(compose.onNodeWithTag("sessionRow:a-1"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(450)
        assertTrue("clear filter settles opaque", maxContrast(compose.onNodeWithTag("sessionRow:a-1"), bg) > 0.5f)

        // Switch machine -> transparent on frame 0, scrolled to top, settled after 380ms.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("sessionList").performScrollToIndex(2)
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
                ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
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
        val bg = InkLightColors.bg
        val commitA = Commit(hash = "a000001", author = "林舟", time = T0, subject = "仓库甲提交", edges = listOf(Edge(0, 0)))
        val commitB = Commit(hash = "b000001", author = "林舟", time = T0, subject = "仓库乙提交", edges = listOf(Edge(0, 0)))
        var state by mutableStateOf(GitUiState(dir = "/Users/me/github/app", loading = true))
        var machineId by mutableStateOf("m-1")
        var cacheHit by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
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
        val bg = InkLightColors.bg
        val cardBg = InkLightColors.card
        var page by mutableStateOf(0)
        var sessState by mutableStateOf(SessionsUiState(machine = machine("m-1", "工作室 Mac mini"), groups = null))
        var chatState by mutableStateOf(ChatUiState(loading = true))
        var agentState by mutableStateOf(ChatUiState(loading = true))
        var termState by mutableStateOf(TermUiState(loading = true, screen = null))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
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

    @Test fun nonInkStylesAndSystemAnimationsOffSkipSwapInOnScreens() {
        val list = sampleSessions
        val m1 = machine("m-1", "工作室 Mac mini")
        val m2 = machine("m-2", "家里的 iMac")
        var style by mutableStateOf(UiStyle.Tile)
        var state by mutableStateOf(SessionsUiState(m1, groupSessions(list, emptyMap())))
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                Box(Modifier.fillMaxSize().background(Clauderc.colors.bg)) {
                    SessionsScreen(
                        state = state,
                        onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                        initialInkTab = InkListTab.All,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        // Tile, Clear, Plate never fade when switching machine.
        for (other in listOf(UiStyle.Tile, UiStyle.Clear, UiStyle.Plate)) {
            style = other
            flushFrame()
            val bg = clauderc.app.ui.theme.palette(other, dark = false).bg
            state = SessionsUiState(if (state.machine?.id == "m-1") m2 else m1, groupSessions(list, emptyMap()))
            flushFrame()
            assertTrue("$other stays immediately opaque on machine switch", maxContrast(compose.onNodeWithTag("sessionRow:s-work"), bg) > 0.5f)
        }

        // Ink with system animator duration scale = 0 skips GrowSwap and stays immediately settled on tab switch.
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            style = UiStyle.Ink
            flushFrame()
            compose.onNodeWithTag("brushTab:0").performClick()
            flushFrame()
            assertTrue(
                "Ink with system animations off stays opaque on tab switch",
                maxContrast(compose.onNodeWithTag("sessionRow:s-work"), InkLightColors.bg) > 0.5f,
            )
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun gitTabsGrowFromTapKeepChromeAndScrollAndCommitReturnSwapsInAndOtherStylesUnchanged() {
        val bg = InkLightColors.bg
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
        var style by mutableStateOf(UiStyle.Ink)
        var gitState by mutableStateOf(GitUiState(dir = "/Users/me/github/app", status = status, commits = commits))
        val requested = mutableListOf<clauderc.app.git.GitOp>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                Box(Modifier.fillMaxSize().background(Clauderc.colors.bg)) {
                    GitScreen(gitState, GitActions(onTab = { gitState = gitState.copy(tab = it) }, onRequest = { op, _ -> requested += op }), currentMachineId = "m-1")
                }
            }
        }
        compose.waitForIdle()
        // Scroll timeline down first so we can verify its scroll position survives tab switches.
        compose.onNodeWithTag("timeline").performScrollToIndex(8)
        compose.waitForIdle()
        compose.onNodeWithText("提交记录 8").assertIsDisplayed()

        compose.mainClock.autoAdvance = false
        val beforeStatus = shot()
        compose.onNodeWithTag("brushTab:1").performTouchInput { click(Offset(width * 0.8f, height * 0.5f)) }
        flushFrame()
        // 浮墨 drops AnimatedContent horizontal slide: timeline leaves immediately, changes mounts directly.
        compose.onNodeWithTag("timeline").assertDoesNotExist()
        compose.onNodeWithTag("changes").assertExists()
        compose.mainClock.advanceTimeBy(100)
        val midStatus = shot()
        val opsTop = compose.onNodeWithTag("gitOpsBar").fetchSemanticsNode().boundsInRoot.top.toInt()
        // Near tap (top of pane) shows new changes content; far bottom (above commit bar) still matches old timeline pixels.
        assertTrue("top of git pane shows new changes mid-grow", diffPixels(beforeStatus, midStatus, 0, opsTop, beforeStatus.width, opsTop + 140) > 20)
        assertEquals(
            "lower git pane outside circle still shows old timeline",
            0,
            diffPixels(beforeStatus, midStatus, 0, beforeStatus.height - 320, beforeStatus.width, beforeStatus.height - 230),
        )
        assertTrue("brush tabs stay visible mid-grow", maxContrast(compose.onNodeWithTag("inkBrushTabs"), bg) > 0.5f)
        compose.onNodeWithTag("gitCommitBar").assertExists()
        val unstage = compose.onNodeWithContentDescription("取消暂存")
        unstage.performTouchInput { click(center) }
        assertTrue(requested.isEmpty())

        compose.mainClock.advanceTimeBy(420)
        unstage.performTouchInput { click(center) }
        assertEquals(listOf(clauderc.app.git.GitOp.Unstage("src/A.kt")), requested)
        val endStatus = shot()
        compose.mainClock.advanceTimeBy(200)
        assertTrue("git changes settled with no old layer", endStatus.asAndroidBitmap().sameAs(shot().asAndroidBitmap()))

        // Scroll changes down, tap 时间线 -> timeline keeps its previous scroll index (8).
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("changes").performScrollToIndex(6)
        compose.waitForIdle()
        compose.onNodeWithText("File5.kt").assertIsDisplayed()
        compose.onNodeWithTag("brushTab:0").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("提交记录 8").assertIsDisplayed()

        // Tap 改动 again -> changes kept its scroll position too.
        compose.onNodeWithTag("brushTab:1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("File5.kt").assertIsDisplayed()

        // Programmatic switch back to 时间线 (as after commit, no tap point) uses SwapIn (transparent + shifted on frame 0).
        compose.mainClock.autoAdvance = false
        gitState = gitState.copy(tab = GitTab.Log)
        flushFrame()
        assertTrue("commit return to timeline starts transparent via swapIn", maxContrast(compose.onNodeWithText("提交记录 8"), bg) < 0.01f)
        compose.mainClock.advanceTimeBy(420)
        assertTrue("commit return settles opaque", maxContrast(compose.onNodeWithText("提交记录 8"), bg) > 0.5f)

        // Non-Ink styles (Clear, Tile, Plate) keep their existing AnimatedContent transitions (both panes coexist mid-swap).
        for (other in listOf(UiStyle.Clear, UiStyle.Tile, UiStyle.Plate)) {
            compose.mainClock.autoAdvance = true
            style = other
            gitState = gitState.copy(tab = GitTab.Log)
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("改动", substring = true).performClick()
            flushFrame()
            compose.mainClock.advanceTimeBy(100)
            compose.onNodeWithTag("timeline").assertExists()
            compose.onNodeWithTag("changes").assertExists()
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithTag("timeline").assertDoesNotExist()
            compose.onNodeWithTag("changes").assertExists()
        }
    }

    @Test fun drawerDirPickGrowsFromPinnedTapAcrossDrawerCloseAndReplacesTabAndChatTransitions() {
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
            lateinit var pageGrow: GrowSwap
            var sessionsSwap: SwapIn? = null
            val opened = mutableListOf<String>()
            var navTaps = 0
            val chatColor = Color(0xFF1E3A5F)
            val gitColor = Color(0xFF2D4A22)
            val settingsColor = Color(0xFF5A2A44)

            compose.setContent {
                ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                    nav = rememberNavController()
                    pageGrow = rememberGrowSwap(page = true)
                    InkDrawerPages(
                        open = drawerOpen,
                        machine = machine("m-1", "工作室 Mac mini"),
                        dirs = dirs,
                        totalSessions = list.sessions.size,
                        selection = selection,
                        nav = nav,
                        onScanPairAt = {},
                        onClose = { drawerOpen = false },
                        pageGrow = pageGrow,
                        navBar = {
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 16.dp)
                                    .size(200.dp, 48.dp)
                                    .background(Color(0xFFE07A5F))
                                    .clickable { navTaps++ }
                                    .testTag("fakeNavBar"),
                            )
                        },
                    ) { instantPop, instantTabSwap ->
                        ClaudercNavHost(nav, startDestination = HomeRoute, instantPop = instantPop) {
                            composable<HomeRoute> {
                                HomeTabsContent(selection, fleet, instantTabSwap = instantTabSwap) { tab, _ ->
                                    when (tab) {
                                        MainTab.Sessions -> {
                                            val dir by selection.sessionDir.collectAsState()
                                            val inkTab by selection.sessionTab.collectAsState()
                                            sessionsSwap = rememberSwapIn(Triple("m-1", inkTab, dir))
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
            val fullWidth = compose.onRoot().fetchSemanticsNode().size.width.toFloat()

            // 1. Open drawer on Sessions and pick current 「全部目录」 -> no grow, only closes drawer.
            drawerOpen = true
            compose.waitForIdle()
            compose.onNode(hasText("全部目录") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            compose.waitForIdle()
            assertFalse("picking current 全部目录 does not grow", pageGrow.running)
            assertFalse("drawer closed", drawerOpen)

            // 2. Open drawer on Sessions and pick a specific dir (api): center stays pinned to window tap across 340ms drawer close.
            drawerOpen = true
            compose.waitForIdle()
            shot()
            val cardAtOpen = pageGrow.coordinates!!.localToWindow(Offset.Zero)
            assertTrue("card shifted right while drawer open: x=${cardAtOpen.x}", cardAtOpen.x > fullWidth * 0.4f)
            val apiRow = compose.onNode(hasText("api") and hasAnyAncestor(hasTestTag("inkDrawer")))
            val apiBounds = apiRow.fetchSemanticsNode().boundsInRoot
            val tapLocal = Offset(apiBounds.width * 0.3f, apiBounds.height * 0.65f)
            val expectedWindowTap = Offset(apiBounds.left + tapLocal.x, apiBounds.top + tapLocal.y)

            compose.mainClock.autoAdvance = false
            apiRow.performTouchInput { click(tapLocal) }
            flushFrame()
            assertTrue("drawer dir pick started grow", pageGrow.running)
            assertEquals("inner swapIn suppressed during grow", 1f, requireNotNull(sessionsSwap).progress, 0.001f)
            assertEquals("page starts at 0.9", Motion.INK_GROW_PAGE_FROM, pageGrow.contentScale, 0.005f)
            val edge = with(compose.density) { Motion.INK_GROW_EDGE.toPx() }
            val startAt = pageGrow.localCenter()
            assertEquals("the circle starts at the page's edge", hypot(minOf(0f, startAt.x), maxOf(0f, -startAt.y)), pageGrow.radiusPx(edge), 24f)
            val window = compose.onRoot().fetchSemanticsNode().size
            assertEquals(
                "and has to cover the page as it lies full size, not as the drawer leaves it",
                hypot(maxOf(expectedWindowTap.x, window.width - expectedWindowTap.x), maxOf(expectedWindowTap.y, window.height - expectedWindowTap.y)),
                pageGrow.farthest, 2f,
            )

            // Start (~16ms), middle (~170ms, card scaling back up), and late (~380ms, drawer settled, grow still active):
            // localCenter mapped back to window always equals the exact tap point.
            val checkPoints = listOf(16L, 154L, 210L)
            var prevCardX = Float.MAX_VALUE
            for (dt in checkPoints) {
                compose.mainClock.advanceTimeBy(dt)
                assertTrue("grow still active at +$dt", pageGrow.running)
                val coords = pageGrow.coordinates!!
                val winCenter = coords.localToWindow(pageGrow.localCenter())
                assertEquals("pinned window x at +$dt", expectedWindowTap.x, winCenter.x, 2f)
                assertEquals("pinned window y at +$dt", expectedWindowTap.y, winCenter.y, 2f)
                val cardX = coords.localToWindow(Offset.Zero).x
                assertTrue("drawer card returns left ($cardX <= $prevCardX)", cardX <= prevCardX + 0.5f)
                prevCardX = cardX
            }
            assertEquals("drawer card back to x=0 by 380ms", 0f, pageGrow.coordinates!!.localToWindow(Offset.Zero).x, 1.5f)
            assertTrue("the page still grows after the drawer has closed", pageGrow.running)
            val bodyRow = compose.onNodeWithTag("sessionRow:b-1")
            bodyRow.performTouchInput { click(center) }
            assertTrue(opened.isEmpty())
            compose.onNodeWithTag("fakeNavBar").performTouchInput { click(center) }
            assertEquals(1, navTaps)
            compose.mainClock.advanceTimeBy(420)
            bodyRow.performTouchInput { click(center) }
            assertEquals(listOf("b-1"), opened)
            assertFalse("drawer grow finished", pageGrow.running)
            assertEquals("inner swapIn never replayed", 1f, requireNotNull(sessionsSwap).progress, 0.001f)
            compose.onNodeWithTag("inkFilterNote").assertIsDisplayed()

            // Picking the ALREADY selected dir api on Sessions (All) does not grow.
            compose.mainClock.autoAdvance = true
            drawerOpen = true
            compose.waitForIdle()
            shot()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText("api") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            flushFrame()
            assertFalse("picking same dir on Sessions does not grow", pageGrow.running)
            compose.mainClock.advanceTimeBy(400)

            // 3. From Git tab: horizontal slide is suppressed, only pageGrow runs once, old Git pixels stay outside circle.
            compose.mainClock.autoAdvance = true
            selection.tab.value = MainTab.Git
            compose.waitForIdle()
            drawerOpen = true
            compose.waitForIdle()
            shot()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText("app") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            flushFrame()
            assertTrue("grow started from Git", pageGrow.running)
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithTag("gitTabPage").assertDoesNotExist()
            assertEquals("inner swapIn suppressed from Git", 1f, requireNotNull(sessionsSwap).progress, 0.001f)
            compose.mainClock.advanceTimeBy(88)
            val midFromGit = shot()
            val farCorner = Offset(midFromGit.width - 30f, midFromGit.height - 200f)
            val navBarCenter = compose.onNodeWithTag("fakeNavBar").fetchSemanticsNode().boundsInRoot.center
            assertColorClose("far corner outside circle still shows old Git page", gitColor, midFromGit.at(farCorner.x.toInt(), farCorner.y.toInt()))
            assertColorClose("navBar stays outside pageGrow", Color(0xFFE07A5F), midFromGit.at(navBarCenter.x.toInt(), navBarCenter.y.toInt()))
            val nearGitTap = pageGrow.coordinates!!.localToWindow(pageGrow.localCenter())
            assertTrue("near tap inside circle shows new Sessions content, not old Git", colorDiff(gitColor, midFromGit.at((nearGitTap.x + 20f).toInt(), (nearGitTap.y + 20f).toInt())) > 0.2f)
            compose.mainClock.advanceTimeBy(700)
            assertFalse(pageGrow.running)
            assertEquals("inner swapIn stays settled after Git grow", 1f, requireNotNull(sessionsSwap).progress, 0.001f)

            // 4. From Settings tab: horizontal slide suppressed, only pageGrow runs once, old Settings pixels stay outside circle.
            compose.mainClock.autoAdvance = true
            selection.tab.value = MainTab.Settings
            compose.waitForIdle()
            drawerOpen = true
            compose.waitForIdle()
            shot()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText("全部目录") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            flushFrame()
            assertTrue("grow started from Settings", pageGrow.running)
            compose.mainClock.advanceTimeBy(32)
            compose.onNodeWithTag("settingsTabPage").assertDoesNotExist()
            assertEquals("inner swapIn suppressed from Settings", 1f, requireNotNull(sessionsSwap).progress, 0.001f)
            compose.mainClock.advanceTimeBy(88)
            val midFromSettings = shot()
            assertColorClose("far corner outside circle still shows old Settings page", settingsColor, midFromSettings.at(farCorner.x.toInt(), farCorner.y.toInt()))
            val nearSettingsTap = pageGrow.coordinates!!.localToWindow(pageGrow.localCenter())
            assertTrue("near tap inside circle shows new Sessions content, not old Settings", colorDiff(settingsColor, midFromSettings.at((nearSettingsTap.x + 20f).toInt(), (nearSettingsTap.y + 20f).toInt())) > 0.2f)
            compose.mainClock.advanceTimeBy(700)
            assertFalse(pageGrow.running)

            // 5. From ChatRoute: NavHost pop animation is skipped for this return, old Chat pixels stay outside circle, grow runs once.
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { nav.navigate(ChatRoute("m-1", "a-1")) }
            compose.waitForIdle()
            compose.onNodeWithTag("chatPage").assertIsDisplayed()
            drawerOpen = true
            compose.waitForIdle()
            shot()
            compose.mainClock.autoAdvance = false
            compose.onNode(hasText("api") and hasAnyAncestor(hasTestTag("inkDrawer"))).performClick()
            flushFrame()
            assertTrue("grow started from Chat", pageGrow.running)
            compose.mainClock.advanceTimeBy(48)
            compose.onNodeWithTag("chatPage").assertDoesNotExist()
            compose.mainClock.advanceTimeBy(72)
            val midFromChat = shot()
            assertColorClose("far corner outside circle still shows old Chat page", chatColor, midFromChat.at(farCorner.x.toInt(), farCorner.y.toInt()))
            val nearChatTap = pageGrow.coordinates!!.localToWindow(pageGrow.localCenter())
            assertTrue("near tap inside circle shows new Sessions content, not old Chat", colorDiff(chatColor, midFromChat.at((nearChatTap.x + 20f).toInt(), (nearChatTap.y + 20f).toInt())) > 0.2f)
            compose.mainClock.advanceTimeBy(700)
            assertFalse(pageGrow.running)
            compose.onNodeWithTag("inkFilterNote").assertIsDisplayed()

            // Normal Chat push + pop afterwards STILL plays NavHost's pop slide animation (one-shot suppress reset).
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
