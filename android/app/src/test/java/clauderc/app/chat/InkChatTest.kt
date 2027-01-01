package clauderc.app.chat

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.ChatRoute
import clauderc.app.ClaudercNavHost
import clauderc.app.HomeRoute
import clauderc.app.Selection
import clauderc.app.data.WaitRounds
import clauderc.app.machines.PendingEntry
import clauderc.app.openNext
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.Pending
import clauderc.app.protocol.PendingKind
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.ToolCall
import clauderc.app.protocol.ToolResult
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import clauderc.app.ui.theme.ClaudercTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 浮墨's chat in round 26 (design/ui-mockup/demo.html): the 「下一个」 bar, back to the latest, the request panel and the spacing. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkChatTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val rounds = WaitRounds()
    private val next by lazy { NextUp(rounds, "m-1", "a") }
    private var waiting by mutableStateOf(emptyList<PendingEntry>())
    private var state by mutableStateOf(chat())
    private val jumps = mutableListOf<String>()
    private lateinit var view: View

    private fun reply(seq: Long, text: String = "第 $seq 条") = ChatItem(seq, ItemKind.ASSISTANT, text = text)
    private fun mine(seq: Long, text: String = "我的 $seq") = ChatItem(seq, ItemKind.USER, text = text)
    private fun chat(items: List<ChatItem> = (1L..60L).map(::reply)) =
        ChatUiState(session = session("a", "甲", SessionState.Idle, "default"), loading = false, items = items)

    private fun entry(id: String, name: String, machineId: String = "m-1") =
        PendingEntry(machineId, if (machineId == "m-1") "工作室 Mac mini" else "MacBook Pro", session(id, name, SessionState.Pending, "default"),
            os = if (machineId == "m-1") "darwin" else "ubuntu")

    /** Exactly these wait from now on. */
    private fun wait(vararg entries: PendingEntry) {
        val machines = listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "MacBook Pro"))
        rounds.update(machines, machines.associate { m -> m.id to SessionList(entries.filter { it.machineId == m.id }.map { it.session }, sampleProfiles) })
        waiting = entries.toList()
        Snapshot.sendApplyNotifications()
    }

    private fun show(actions: ChatActions = ChatActions(onOpenNextPending = { if (next.take()) jumps += it.session.id })) {
        wait()
        next
        compose.setContent {
            view = LocalView.current
            ClaudercTheme(darkTheme = true) { ChatScreen(state, actions, waiting = waiting, rounds = rounds.now.value, next = next) }
        }
        compose.waitForIdle()
    }

    private fun update(s: ChatUiState) { state = s; Snapshot.sendApplyNotifications(); compose.waitForIdle() }
    /** The way back to the latest shows a moment after the news. */
    private fun settle() { compose.mainClock.advanceTimeBy(300); compose.waitForIdle() }
    private fun bars() = compose.onAllNodesWithTag("nextBar").fetchSemanticsNodes().size
    private fun orbs() = compose.onAllNodesWithTag("toLatest").fetchSemanticsNodes().size
    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun dp(v: Int) = v * compose.density.density

    private fun keyboard(up: Boolean) {
        compose.runOnUiThread {
            val type = WindowInsetsCompat.Type.ime()
            ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder().setInsets(type, Insets.of(0, 0, 0, if (up) 300 else 0)).setVisible(type, up).build())
        }
        compose.waitForIdle()
    }

    private val permission = Pending("t-1", PendingKind.PERMISSION, "Bash", buildJsonObject { put("command", "go test ./...") })

    // ---- 「下一个」 ----

    @Test fun theBarUsesBothMachinesIconsAndOnlyNamesThemForAccessibility() {
        show()
        wait(entry("b", "重构路由层"))
        compose.waitForIdle()
        compose.onNodeWithText("下一个 · 重构路由层").assertIsDisplayed()
        compose.onNodeWithText("工作室 Mac mini").assertDoesNotExist()
        val one = bounds("nextBar").height
        assertEquals(dp(48), one, 1f)
        compose.onNodeWithContentDescription("下一个，工作室 Mac mini 上的 重构路由层").assertIsDisplayed()
        compose.onNodeWithTag("nextOs:macos", useUnmergedTree = true).assertIsDisplayed()
        wait()
        compose.waitForIdle()
        assertEquals(0, bars())
        wait(entry("c", "实验数据表", "m-2"))
        compose.waitForIdle()
        compose.onNodeWithText("MacBook Pro").assertDoesNotExist()
        compose.onNodeWithContentDescription("下一个，MacBook Pro 上的 实验数据表").assertIsDisplayed()
        compose.onNodeWithTag("nextOs:ubuntu", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(one, bounds("nextBar").height, 1f)

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("nextBar").performClick()
        compose.onNodeWithTag("nextBar").performClick()
        assertEquals(listOf("c"), jumps)
    }

    @Test fun theBarFollowsTheFingerAndGoesOnlyPastAThird() {
        show()
        wait(entry("b", "重构路由层"))
        compose.waitForIdle()
        val x = bounds("nextBar").left
        fun swipe(dx: Float) = compose.onNodeWithTag("nextBar").performTouchInput { down(center); moveBy(Offset(viewConfiguration.touchSlop + 1f, 0f)); moveBy(Offset(dx, 0f)); up() }
        swipe(dp(60))
        compose.waitForIdle()
        assertEquals("not far enough", x, bounds("nextBar").left, 0.5f)
        swipe(dp(200))
        compose.waitForIdle()
        assertEquals(0, bars())
        assertTrue(jumps.isEmpty())
        wait()
        compose.waitForIdle()
        wait(entry("b", "重构路由层"))
        compose.waitForIdle()
        assertEquals("it waits anew", 1, bars())
    }

    @Test fun theBarQueuesBehindTheKeyboardAndThisChatsOwnRequest() {
        show()
        keyboard(true)
        wait(entry("b", "重构路由层"))
        compose.waitForIdle()
        assertEquals(0, bars())
        keyboard(false)
        assertEquals(1, bars())
        update(state.copy(pending = permission))
        assertEquals(0, bars())
        // Answered, and the machine has not said yet that it went through.
        update(state.copy(pending = null, answering = true))
        assertEquals(0, bars())
        update(state.copy(answering = false))
        assertEquals(1, bars())
    }

    @Test fun typingParksTheSameOfferAndTasksWithoutLosingTheBottom() {
        state = state.copy(tasks = listOf(clauderc.app.protocol.ChatTask("1", "检查改动", status = "in_progress")))
        show()
        wait(entry("b", "别的会话"))
        compose.waitForIdle()
        val offer = next.offer!!
        keyboard(true)
        assertEquals(0, bars())
        compose.onNodeWithTag("taskBar").assertDoesNotExist()
        update(state.copy(items = state.items + reply(61)))
        settle()
        assertEquals(0, orbs())
        keyboard(false)
        assertEquals(1, bars())
        assertTrue(offer === next.offer)
        compose.onNodeWithTag("taskBar").assertIsDisplayed()
        keyboard(true)
        wait()
        compose.waitForIdle()
        keyboard(false)
        assertEquals(0, bars())
    }

    // ---- back to the latest ----

    @Test fun theOrbShowsOnlyForNewsBelowAndMakesRoomBesideTheBar() {
        show()
        assertEquals(0, orbs())
        update(state.copy(items = state.items + reply(61)))
        settle()
        assertEquals("the list followed", 0, orbs())
        compose.onNodeWithTag("chatList").performScrollToIndex(20)
        compose.waitForIdle()
        assertEquals("nothing new yet", 0, orbs())
        val reading = compose.onNodeWithText("第 41 条").getUnclippedBoundsInRoot().top
        update(state.copy(items = state.items + reply(62)))
        settle()
        assertEquals(1, orbs())
        wait(entry("b", "一个长得在这一行里放不下所以要截断的会话名字，它后面还有更多字"))
        compose.waitForIdle()
        assertTrue("side by side", bounds("nextBar").right <= bounds("toLatest").left)
        assertEquals(dp(40), bounds("toLatest").width, 0.5f)
        assertEquals("what is read stays put", reading.value, compose.onNodeWithText("第 41 条").getUnclippedBoundsInRoot().top.value, 1f)

        compose.onNodeWithTag("toLatest").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("第 62 条").assertIsDisplayed()
        assertEquals(0, orbs())
        assertTrue("above the bar", compose.onNodeWithText("第 62 条").fetchSemanticsNode().boundsInRoot.bottom <= bounds("nextBar").top)
    }

    @Test fun aDragStopsTheWayDownAndBringsTheOrbBack() {
        show()
        compose.onNodeWithTag("chatList").performScrollToIndex(30)
        update(state.copy(items = state.items + reply(61)))
        settle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("toLatest").performClick()
        compose.mainClock.advanceTimeBy(80)
        compose.onNodeWithTag("chatList").performTouchInput { down(center); moveBy(Offset(0f, 60f)); moveBy(Offset(0f, 200f)) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1, orbs())
        compose.onNodeWithTag("chatList").performTouchInput { up() }
    }

    // ---- the request ----

    @Test fun aRequestTakesTheInputAwayAndGivesTheDraftBack() {
        show()
        compose.onNodeWithTag("composer").performTextInput("写到一半")
        update(state.copy(pending = permission))
        compose.onNodeWithTag("composer").assertDoesNotExist()
        compose.onNodeWithText("待确认").assertIsDisplayed()
        update(state.copy(pending = null, answering = true))
        assertEquals("写到一半", compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        // It did not go through: the question is back.
        update(state.copy(pending = permission, answering = false))
        compose.onNodeWithText("go test ./...").assertIsDisplayed()
    }

    @Test fun theIslandKeepsItsBottomEdgeAndChangesHeightOneWay() {
        show()
        update(state.copy(pending = permission))
        val tall = bounds("inkChatIsland")
        compose.mainClock.autoAdvance = false
        state = state.copy(pending = null)
        Snapshot.sendApplyNotifications()
        val heights = List(16) {
            compose.mainClock.advanceTimeByFrame()
            bounds("inkChatIsland").also { b -> assertEquals("frame $it", tall.bottom, b.bottom, 1f) }.height
        }
        heights.zipWithNext().forEach { (a, b) -> assertTrue("only ever shorter: $heights", b <= a + 0.5f) }
        assertTrue("settled within 240ms: $heights", heights.last() < tall.height / 2 && heights.takeLast(2).distinct().size == 1)
    }

    // ---- spacing ----

    @Test fun aTurnIsSetOffByTwentyFourAndWhatBelongsTogetherByEight() {
        val tool = ToolCall("t", "Bash", "Bash(ls)", buildJsonObject { put("command", "ls") }, ToolResult("ok"))
        state = chat(listOf(mine(1, "早的一句"), reply(2, "回复甲"), ChatItem(3, ItemKind.TOOL, tool = tool), reply(4, "回复乙"), mine(5, "新的一轮"), mine(6, "连着一句")))
        show()
        val mine = compose.onAllNodesWithTag("userBubble", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.sortedBy { it.top }
        val replies = compose.onAllNodesWithTag("reply", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.sortedBy { it.top }
        assertEquals("the reply to it", dp(8), replies[0].top - mine[0].bottom, 1f)
        assertEquals("a new turn", dp(24), mine[1].top - replies[1].bottom, 1f)
        assertEquals("said right after", dp(8), mine[2].top - mine[1].bottom, 1f)
        val row = replies[1].top - replies[0].bottom - 2 * dp(8)
        assertTrue("the tool row is ${row / dp(1)}dp tall", row >= dp(40) - 1f)
    }

    // ---- where back leads ----

    private lateinit var nav: NavHostController
    private val selection = Selection()

    /** Pages of the real routes: each a list of messages kept in [texts], with the app's own way to the next one. */
    private fun pages(texts: (String) -> List<ChatItem>) {
        wait()
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                nav = rememberNavController()
                ClaudercNavHost(nav, startDestination = HomeRoute) {
                    composable<HomeRoute> { Text("列表") }
                    composable<ChatRoute> { e ->
                        val r = e.toRoute<ChatRoute>()
                        val up = viewModel { NextUp(rounds, r.machineId, r.sessionId) }
                        var own by androidx.compose.runtime.remember { mutableStateOf(r.sessionId != "a" || startsAsking) }
                        val s = ChatUiState(session = session(r.sessionId, r.sessionId, SessionState.Idle, "default"), loading = false, items = texts(r.sessionId), pending = if (own) permission else null)
                        Box(Modifier.fillMaxSize()) {
                            ChatScreen(
                                s,
                                ChatActions(onBack = { nav.popBackStack() }, onAllow = { own = false }, onOpenNextPending = { nav.openNext(selection, it, up, r, e) }),
                                waiting = waiting.filter { it.session.id != r.sessionId }, rounds = rounds.now.value, next = up,
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnUiThread { nav.navigate(ChatRoute("m-1", "a")) }
        compose.waitForIdle()
    }

    private var startsAsking = false
    private fun at() = nav.currentBackStackEntry!!.toRoute<ChatRoute>().sessionId
    private fun go() { compose.onNodeWithTag("nextBar").performClick(); compose.waitForIdle() }
    private fun allow() { compose.onNodeWithText("允许").performClick(); compose.waitForIdle() }
    private fun back() { compose.onNodeWithContentDescription("返回").performClick(); compose.waitForIdle() }

    @Test fun aNewWaitLeavesThisChatUnderItAndLaterOnesReplaceEachOther() {
        var a by mutableStateOf((1L..60L).map(::reply))
        pages { if (it == "a") a else listOf(reply(1, "在 $it 里")) }
        compose.onNodeWithTag("chatList").performScrollToIndex(20)
        compose.waitForIdle()
        val place = compose.onNodeWithText("第 40 条").getUnclippedBoundsInRoot().top

        wait(entry("b", "乙"))
        compose.waitForIdle()
        go()
        assertEquals("b", at())
        a = a + (61L..64L).map(::reply)
        wait(entry("c", "丙", "m-2"))
        allow()
        go()
        assertEquals("c", at())
        assertEquals("m-2", selection.machineId.value)
        back()
        assertEquals("a", at())
        assertEquals("where it was left", place.value, compose.onNodeWithText("第 40 条").getUnclippedBoundsInRoot().top.value, 1f)
        settle()
        assertEquals("with news below", 1, orbs())
        back()
        compose.onNodeWithText("列表").assertIsDisplayed()
    }

    @Test fun aChatThatIsDealtWithGivesItsPlaceAway() {
        startsAsking = true
        pages { listOf(reply(1, "在 $it 里")) }
        wait(entry("c", "丙"))
        allow()
        go()
        assertEquals("c", at())
        back()
        compose.onNodeWithText("列表").assertIsDisplayed()
    }

    @Test fun theNextOneBeingTheChatBelowLeadsBackToIt() {
        pages { listOf(reply(1, "在 $it 里")) }
        wait(entry("b", "乙"))
        compose.waitForIdle()
        go()
        wait(entry("a", "甲"))
        allow()
        go()
        assertEquals("a", at())
        back()
        compose.onNodeWithText("列表").assertIsDisplayed()
    }
}
