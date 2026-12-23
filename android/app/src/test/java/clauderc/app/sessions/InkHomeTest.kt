package clauderc.app.sessions

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.ChatRoute
import clauderc.app.ClaudercNavHost
import clauderc.app.HomeRoute
import clauderc.app.data.UiStyle
import clauderc.app.machines.InkHubSheet
import clauderc.app.machines.InkStatusPanel
import clauderc.app.machines.PendingEntry
import clauderc.app.protocol.Account
import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.Machine
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionCache
import clauderc.app.protocol.SessionContext
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.UsageWindow
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import clauderc.app.ui.components.InkOrb
import clauderc.app.ui.components.LocalCacheNow
import clauderc.app.ui.components.LocalPushEdge
import clauderc.app.ui.components.OrbCount
import clauderc.app.ui.components.PushEdge
import clauderc.app.ui.components.pushEdge
import clauderc.app.ui.theme.ClaudercTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 浮墨's home in round 26 (design/ui-mockup/demo.html): the rows, their order, the search, the orb and the two panels. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkHomeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.now()
    private fun live(id: String, name: String, state: SessionState = SessionState.Idle, minutesAgo: Long = 3, dir: String = "clauderc-app", percent: Int = 10, detail: String? = null) =
        session(id, name, state, "default", cwd = "/Users/me/github/$dir", context = SessionContext(percent * 1_000, 100_000))
            .copy(lastActiveAt = now.minusSeconds(minutesAgo * 60), detail = detail)

    private fun Session.cached(minutes: Long) = copy(cache = SessionCache(now.plusSeconds(minutes * 60 + 30), CacheTtl.OneHour))
    private fun ui(vararg s: Session, m: Machine = machine("m-1", "工作室 Mac mini")) = SessionsUiState(m, groupSessions(SessionList(s.toList(), sampleProfiles), emptyMap()))

    private fun home(tab: InkListTab = InkListTab.Active, state: () -> SessionsUiState) {
        compose.setContent {
            CompositionLocalProvider(LocalCacheNow provides { now.toEpochMilli() }) {
                ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                    SessionsScreen(state(), {}, {}, {}, { _, _ -> }, {}, {}, initialInkTab = tab)
                }
            }
        }
    }

    private fun top(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().top
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()
    private fun inRow(id: String, tag: String) = compose.onAllNodes(hasTestTag(tag) and hasAnyAncestor(hasTestTag("sessionRow:$id")), useUnmergedTree = true).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }

    @Test fun aRowHasOneTimeAndTellsTheContextFromHalfOn() {
        val long = "要不要把 internal/protocol 下面的样例全部重新生成一遍，并且顺手把旧的那几份删掉？这会动到两端的测试"
        home {
            ui(
                live("wait", "协议样例", SessionState.Pending, detail = long),
                live("cached", "缓存倒计时", percent = 50, detail = long).cached(40),
                live("plain", "没有缓存", percent = 49, minutesAgo = 4),
            )
        }
        assertEquals("the cache's minutes stand for the time", 0, inRow("cached", "rowTime"))
        assertEquals(1, inRow("plain", "rowTime"))
        assertEquals(1, inRow("wait", "rowTime"))
        compose.onNodeWithText("40 分钟", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("4 分", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("50%", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("49% is not worth a word", 1, compose.onAllNodesWithText("%", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)

        val one = bounds("rowSub:cached").height
        assertEquals("who waits may take two lines", one * 2, bounds("rowSub:wait").height)
        // A plain row is 74dp: 12 + 24 + 4 + 22 + 12. The first after the waiting ones stands 12dp off.
        assertEquals(74f, bounds("activeRow:plain").height.value, 1f)
        assertEquals(12f, (top("activeRow:cached") - bounds("activeRow:wait").bottom).value, 1f)
        assertEquals(0f, (top("activeRow:plain") - bounds("activeRow:cached").bottom).value, 1f)
    }

    @Test fun shortOfRoomTheTimeGoesFirstAndThenTheNameIsCut() {
        val name = "把整个中转服务器的重连逻辑重写一遍再补上测试并整理文档"
        home { ui(live("cached", name).cached(40), live("plain", name), live("short", "短名").cached(40)) }
        assertEquals("no room for the time", 0, inRow("plain", "rowTime"))
        val shown = compose.onAllNodesWithText("40 分钟", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.width }
        assertEquals(2, shown.size)
        assertTrue("next to a long name only the ring is left: $shown", shown.min() <= 1f && shown.max() > 20f)
        val title = compose.onAllNodesWithText(name, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue("the name stays on the page: $title", title.all { it.right <= 336 * compose.density.density + 1 })
    }

    @Test fun rowsKeepTheirPlacesUnderAFingerAndMoveOnceItIsLeftAlone() {
        var state by mutableStateOf(ui(live("a", "甲", minutesAgo = 1), live("b", "乙", minutesAgo = 2), live("c", "丙", minutesAgo = 3)))
        home { state }
        fun order() = listOf("a", "b", "c").sortedBy { top("activeRow:$it").value }.joinToString("")
        fun set(next: SessionsUiState) { state = next; Snapshot.sendApplyNotifications(); compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame() }
        assertEquals("abc", order())
        compose.mainClock.autoAdvance = false

        compose.onNodeWithTag("sessionRow:a").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        set(ui(live("a", "甲", minutesAgo = 3), live("b", "乙", SessionState.Pending, minutesAgo = 2), live("c", "丙", minutesAgo = 1)))
        assertEquals("abc", order())
        compose.onNodeWithText("待确认", substring = true, useUnmergedTree = true).assertExists()
        set(ui(live("a", "甲", minutesAgo = 3), live("b", "乙", minutesAgo = 2), live("c", "丙", SessionState.Pending, minutesAgo = 1)))
        assertEquals("abc", order())

        compose.onNodeWithTag("sessionRow:a").performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(599, ignoreFrameDuration = true)
        assertEquals("still waiting for the list to settle", "abc", order())
        // From 600ms on the rows set off, and 240ms later they are there.
        compose.mainClock.advanceTimeBy(2, ignoreFrameDuration = true)
        compose.mainClock.advanceTimeBy(240 + 64)
        assertEquals("only the last order was taken", "cba", order())
    }

    @Test fun directoriesAndTheirRowsStayPutWhileTheListIsTouched() {
        fun list(first: String) = ui(
            live("a", "甲", minutesAgo = if (first == "a") 1 else 9, dir = "one"), live("b", "乙", minutesAgo = if (first == "b") 1 else 9, dir = "one"),
            live("c", "丙", minutesAgo = if (first == "b") 0 else 20, dir = "two"),
        )
        var state by mutableStateOf(list("a"))
        home(InkListTab.All) { state }
        fun order() = listOf("a", "b", "c").sortedBy { top("sessionRow:$it").value }.joinToString("")
        assertEquals("abc", order())
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("sessionRow:a").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        state = list("b")
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        assertEquals("abc", order())
        compose.onNodeWithTag("sessionRow:a").performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(LIST_SETTLE_MS + 400)
        assertEquals("cba", order())
    }

    @Test fun aNewOrderSlidesInAndASettledListIsStill() {
        var state by mutableStateOf(ui(live("a", "甲", minutesAgo = 1), live("b", "乙", minutesAgo = 2)))
        home { state }
        compose.mainClock.autoAdvance = false
        fun drawn(id: String) = compose.onNodeWithTag("activeRow:$id", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val a = drawn("a")
        val b = drawn("b")
        state = ui(live("a", "甲", minutesAgo = 4), live("b", "乙", minutesAgo = 2))
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(64)
        assertTrue("on its way down: $a < ${drawn("a")} < $b", drawn("a") > a && drawn("a") < b)
        compose.mainClock.advanceTimeBy(300)
        assertEquals(b, drawn("a"), 1f)
        assertEquals(a, drawn("b"), 1f)
    }

    @Test fun aDirectoryRowStaysOnOneLine() {
        val dir = "a-very-long-directory-name-that-never-fits-on-a-phone"
        home(InkListTab.All) {
            ui(
                live("x", "一", SessionState.Pending, dir = dir).copy(branch = "feature/an-equally-long-branch-name-to-fight-for-the-room"),
                live("y", "二", dir = "notes"), live("z", "三", dir = "notes"),
            )
        }
        val count = bounds("dirCount:/Users/me/github/$dir")
        compose.onNodeWithText("1 个等你", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("2 个", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("the count is whole: $count", count.right <= 360.dp && count.width > 50.dp)
        val name = compose.onNodeWithText(dir, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val branch = compose.onNodeWithText("feature/", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("name ${name.width}", name.width >= 64.dp)
        assertTrue("one line", name.height < 24.dp && branch.height < 24.dp)
        assertTrue("in a row", name.right <= branch.left && branch.right <= count.left)
    }

    @Test fun anOfflineMachineTellsWhenItWasLastThere() {
        home { SessionsUiState(machine("m-3", "dev-linux", online = false), null) }
        compose.onNodeWithText("已离线 · 最后在线", substring = true).assertIsDisplayed()
        compose.onNodeWithText("正在读取会话").assertDoesNotExist()
    }

    // ---- search ----

    private val found = listOf(
        live("s1", "Relay 断线重连", minutesAgo = 30, dir = "relay-svc"),
        live("s2", "部署脚本", minutesAgo = 5, dir = "infra", detail = "等 relay 重启"),
        live("s3", "周报整理", minutesAgo = 90, dir = "notes").copy(branch = "relay-notes"),
        live("s4", "读论文", minutesAgo = 1, dir = "papers"),
    )

    @Test fun searchLooksAtNameDirectoryProgressAndBranch() {
        val dir = { s: Session -> s.cwd.substringAfterLast('/') }
        assertEquals(listOf("s1", "s2", "s3"), searchSessions(found, "relay", dir).map { it.id })
        assertEquals(listOf("s2"), searchSessions(found, " INFRA ", dir).map { it.id })
        assertEquals("with nothing typed the last used come first", listOf("s4", "s2", "s1", "s3"), searchSessions(found, "", dir).map { it.id })
        assertEquals(emptyList<Session>(), searchSessions(found, "zzz", dir))
    }

    @Test fun theDrawerTurnsIntoTheSearchAndBackGoesStepByStep() {
        var open by mutableStateOf(true)
        val opened = mutableListOf<String>()
        val dirs = List(20) { i -> dirGroups(listOf(live("d$i", "会话 $i", dir = "dir-$i"))).single() }
        lateinit var view: android.view.View
        fun keyboard(up: Boolean) {
            compose.runOnUiThread {
                val type = WindowInsetsCompat.Type.ime()
                ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder().setInsets(type, Insets.of(0, 0, 0, if (up) 300 else 0)).setVisible(type, up).build())
            }
            compose.waitForIdle()
        }
        fun back() { compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle() }
        compose.setContent {
            view = androidx.compose.ui.platform.LocalView.current
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                InkPushDrawerHost(
                    open, machine("m-1", "工作室 Mac mini"), dirs, 20, null, { _, _ -> }, {}, { open = false },
                    sessions = found, onOpenSession = { opened += it.id },
                ) { Box(Modifier.fillMaxSize().background(Color.Red)) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("全部目录").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, -120f)); moveBy(androidx.compose.ui.geometry.Offset(0f, -200f)); up() }
        compose.waitForIdle()
        val scrolled = compose.onNodeWithText("dir-3").getUnclippedBoundsInRoot().top

        compose.onNodeWithTag("inkDrawerFind").performClick()
        compose.waitForIdle()
        assertTrue("the page is off the screen", compose.onNodeWithTag("inkAppLayer").fetchSemanticsNode().positionInRoot.x >= 360 * compose.density.density)
        assertTrue("the field takes the width", bounds("sessionSearch").width > 200.dp)
        assertEquals(listOf("s4", "s2", "s1", "s3"), hits())
        compose.onNodeWithTag("sessionSearch").performTextInput("relay")
        compose.waitForIdle()
        assertEquals(listOf("s1", "s2", "s3"), hits())
        val title = compose.onNodeWithTag("searchHit:s1").fetchSemanticsNode().config[SemanticsProperties.Text].first { it.text == "Relay 断线重连" }
        val hit = title.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals("Relay", title.text.substring(hit.start, hit.end))
        compose.onNodeWithTag("sessionSearch").performTextInput("zzz")
        compose.waitForIdle()
        compose.onNodeWithText("没有匹配的会话").assertIsDisplayed()

        keyboard(true)
        back()
        compose.onNodeWithTag("sessionSearch").assertIsDisplayed()
        keyboard(false)
        back()
        assertTrue("back returns to the drawer first", open)
        compose.onNodeWithTag("inkDrawerFind").assertIsDisplayed()
        assertEquals("scrolled as it was", scrolled.value, compose.onNodeWithText("dir-3").getUnclippedBoundsInRoot().top.value, 1f)

        compose.onNodeWithTag("inkDrawerFind").performClick()
        compose.waitForIdle()
        assertEquals("a new search starts empty", 4, hits().size)
        compose.onNodeWithTag("searchHit:s2").performClick()
        compose.waitForIdle()
        assertEquals(listOf("s2"), opened)
        assertFalse(open)
        assertEquals(0f, compose.onNodeWithTag("inkAppLayer").fetchSemanticsNode().positionInRoot.x, 0.5f)
    }

    private fun hits() = listOf("s1", "s2", "s3", "s4").filter { compose.onAllNodesWithTag("searchHit:$it").fetchSemanticsNodes().isNotEmpty() }
        .sortedBy { top("searchHit:$it").value }

    // ---- orb and panels ----

    @Test fun theOrbRollsOnlyBetweenNumbersAndNeverShowsZero() {
        val count = OrbCount(2)
        assertFalse("nothing new on the first look", count.update(2))
        assertTrue(count.update(3))
        assertEquals(1, count.number.roll)
        assertFalse(count.update(1))
        assertEquals(-1, count.number.roll)
        assertFalse(count.update(0))
        assertEquals("the last number fades out", 1, count.number.value)
        assertTrue(count.update(4))
        assertEquals("from nobody to somebody it only fades in", 0, count.number.roll)

        var waiting by mutableIntStateOf(0)
        compose.setContent { ClaudercTheme(darkTheme = true, style = UiStyle.Ink) { InkOrb(waiting) {} } }
        compose.onNodeWithContentDescription("换目标机").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        for (n in listOf(2, 3, 1, 0)) {
            waiting = n
            Snapshot.sendApplyNotifications()
            repeat(16) {
                compose.mainClock.advanceTimeByFrame()
                compose.onNodeWithText("0", useUnmergedTree = true).assertDoesNotExist()
            }
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithContentDescription("换目标机").assertIsDisplayed()
    }

    private val machines = listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "MacBook Pro"), machine("m-3", "dev-linux", online = false))
    private val waiting = listOf(
        PendingEntry("m-1", "工作室 Mac mini", live("p1", "协议样例", SessionState.Pending, detail = "go vet ./...")),
        PendingEntry("m-2", "MacBook Pro", live("p2", "实验数据表").copy(jobState = "blocked", detail = "按周拆吗？")),
    )

    @Test fun theOrbPanelListsWhoWaitsThenTheMachines() {
        var pending by mutableStateOf(waiting)
        val picked = mutableListOf<String>()
        var shown by mutableStateOf(true)
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                if (shown) InkHubSheet(pending, machines, "m-1", { shown = false }, {}, { picked += it.id }, {})
            }
        }
        compose.onNodeWithText("等你").assertIsDisplayed()
        compose.onNodeWithText("工作室 Mac mini · 待确认 · go vet ./...").assertIsDisplayed()
        compose.onNodeWithText("MacBook Pro · 等你回复 · 按周拆吗？").assertIsDisplayed()
        compose.onNodeWithTag("machineRow:m-1").assertIsSelected()
        compose.onNodeWithText("离线 · ", substring = true).assertExists()
        compose.onNodeWithText("添加目标机").assertExists()

        pending = emptyList()
        compose.waitForIdle()
        compose.onNodeWithText("等你").assertDoesNotExist()
        compose.onNodeWithText("目标机").assertIsDisplayed()
        compose.onNodeWithTag("machineRow:m-3").performClick()
        compose.waitForIdle()
        assertEquals("an offline machine can be looked at", listOf("m-3"), picked)
        assertFalse(shown)
    }

    @Test fun thePillPanelIsAboutTheCurrentMachineOnly() {
        val usage = UsageResponse(true, UsageWindow(37.0), UsageWindow(64.0), account = Account("u", "me@example.com", "Max 5x"))
        var m by mutableStateOf(machines[0])
        compose.setContent { ClaudercTheme(darkTheme = true, style = UiStyle.Ink) { InkStatusPanel(m, usage, 2, null, {}, onManageProfiles = {}) } }
        compose.onNodeWithText("37%").assertIsDisplayed()
        compose.onNodeWithText("me@example.com").assertIsDisplayed()
        compose.onNodeWithText("每周重置时预热").assertIsDisplayed()
        compose.onNodeWithText("管理启动档位名").assertIsDisplayed()
        compose.onNodeWithText("中转服务器").assertDoesNotExist()
        compose.onNodeWithText("MacBook Pro").assertDoesNotExist()
        m = machines[2]
        compose.waitForIdle()
        compose.onNodeWithText("37%").assertDoesNotExist()
        compose.onNodeWithText("dev-linux").assertIsDisplayed()
    }

    private lateinit var nav: NavHostController

    /** Home with its panel open and a chat page that reports its edge, on the app's own page transitions. */
    private fun panelOverPages() {
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                CompositionLocalProvider(LocalPushEdge provides androidx.compose.runtime.remember { PushEdge() }) {
                    nav = rememberNavController()
                    var hub by androidx.compose.runtime.remember { mutableStateOf(true) }
                    ClaudercNavHost(nav, startDestination = HomeRoute) {
                        composable<HomeRoute> { Text("首页") }
                        composable<ChatRoute> { Box(Modifier.fillMaxSize().pushEdge().background(Color.Blue).testTag("chat")) }
                    }
                    if (hub) InkHubSheet(waiting, machines, "m-1", { hub = false }, { nav.navigate(ChatRoute("m-1", "p1")) }, {}, {})
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("waitingRow:p1").performClick()
    }

    private fun panels() = compose.onAllNodes(isDialog()).fetchSemanticsNodes().size
    private fun edge() = compose.onNodeWithTag("chat").fetchSemanticsNode().positionInRoot.x

    @Test fun aPageOpensFromThePanelWithoutWaitingForIt() {
        panelOverPages()
        compose.mainClock.advanceTimeBy(60)
        val x = edge()
        assertTrue("coming in at $x", x > 0f && x < 360 * compose.density.density)
        assertEquals("the panel leaves with the old page", 1, panels())
        // 280ms from the first frame of the push, and two more for the panel to notice.
        compose.mainClock.advanceTimeBy(290)
        assertEquals(0f, edge(), 0.5f)
        assertEquals("nothing is left over the page", 0, panels())
    }

    @Test fun goingBackHalfwayLeavesNoScrim() {
        panelOverPages()
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, panels())
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0, panels())
        compose.onNodeWithText("首页").assertIsDisplayed()
        compose.onNodeWithTag("chat").assertDoesNotExist()
    }
}
