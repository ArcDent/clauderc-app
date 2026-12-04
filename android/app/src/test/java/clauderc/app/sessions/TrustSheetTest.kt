package clauderc.app.sessions

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.Fleet
import clauderc.app.net.RemoteException
import clauderc.app.protocol.DirsRecentResponse
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.ModelTier
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionCreateRequest
import clauderc.app.protocol.SessionCreateResponse
import clauderc.app.protocol.SessionList
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.theme.ClaudercTheme
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import clauderc.app.ClaudercNavHost
import clauderc.app.CreateRoute
import clauderc.app.CreateSessionPage
import clauderc.app.HomeRoute
import clauderc.app.data.UiStyle
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Round 5 item 11: session.create answers notTrusted, the sheet names the directory, and
 * 「信任并新建」 sends session.create again with trust set, then opens the new session as usual.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h1400dp")
class TrustSheetTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val dir = "/Users/me/github/new-repo"
    private val trusted = CompletableDeferred<Unit>()
    private val relay = FakeRelay().apply {
        respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(listOf(dir, "/Users/me/github/infra")))
        on(Method.SESSION_CREATE) { s ->
            if (s.decode(SessionCreateRequest.serializer()).trust != true) throw RemoteException(ErrorCode.NOT_TRUSTED, "Claude Code 还没信任这个目录")
            trusted.await()
            ProtocolJson.encodeToJsonElement(SessionCreateResponse.serializer(), SessionCreateResponse("n1"))
        }
    }
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val storeScope = CoroutineScope(Dispatchers.IO + Job())

    @After fun tearDown() {
        scope.cancel()
        storeScope.cancel()
    }

    private val officialModels = mapOf(ModelTier.Main to "claude-opus-5-5")

    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun creates() = relay.sent(Method.SESSION_CREATE).map { it.decode(SessionCreateRequest.serializer()) }

    @Test fun untrustedDirectoryAsksThenTrustsAndCreatesInOneStep() {
        val vm = CreateSessionViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, storeScope))
        val opened = CopyOnWriteArrayList<String>()
        scope.launch { vm.created.collect { opened += it } }
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                val state by vm.state.collectAsState()
                CreateSessionScreen(
                    state, {}, vm::submit, vm::setDir, vm::pickDir, vm::showAllDirs, vm::setName, vm::setPrompt,
                    onTrust = vm::trustAndCreate, onDismissTrust = vm::dismissTrust,
                )
            }
        }
        compose.waitUntil(5_000) { has("new-repo") }
        assertEquals(1, compose.onAllNodes(hasText("~/github/new-repo")).fetchSemanticsNodes().size)
        compose.onNodeWithText("new-repo").performClick()

        // The agent answers notTrusted: the sheet names the directory.
        compose.onNode(hasText("启动") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { has("这个目录还没被信任") }
        compose.onNodeWithText("Claude Code 信任目录后才能在里面启动会话，之后它能读写和运行这里的文件。").assertIsDisplayed()
        assertEquals("the sheet names it beside the list's own row", 2, compose.onAllNodes(hasText("~/github/new-repo")).fetchSemanticsNodes().size)
        compose.onNodeWithText("信任并新建").assertIsDisplayed()
        // The form starts on the account login with its profile's models.
        assertEquals(listOf(SessionCreateRequest(dir, models = officialModels)), creates().map { it.copy(clientReqId = null) })

        // 「取消」 closes it and sends nothing more.
        compose.onNodeWithText("取消").performClick()
        compose.waitUntil(5_000) { !has("这个目录还没被信任") }
        runBlocking { delay(300) }
        compose.waitForIdle()
        assertEquals(1, creates().size)
        assertTrue(opened.isEmpty())

        // Again, and this time 「信任并新建」: session.create with trust, working until it answers.
        compose.onNode(hasText("启动") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { has("信任并新建") }
        compose.onNodeWithText("信任并新建").performClick()
        compose.waitUntil(5_000) { has("正在信任") }
        assertEquals(SessionCreateRequest(dir, models = officialModels, trust = true), creates().last().copy(clientReqId = null))
        assertTrue("not opened before it answers", opened.isEmpty())

        trusted.complete(Unit)
        compose.waitUntil(5_000) { opened.isNotEmpty() }
        assertEquals("the new session opens as after any create", listOf("n1"), opened.toList())
        compose.waitUntil(5_000) { !has("这个目录还没被信任") }
        assertEquals(3, creates().size)
    }

    @Test fun swipingDownTrustSheetDuringTrustingLeavesPageOperableAfterAnswer() {
        val gate = CompletableDeferred<Unit>()
        var failTrust = true
        val localRelay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
            respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(listOf(dir)))
            on(Method.SESSION_CREATE) { s ->
                val req = s.decode(SessionCreateRequest.serializer())
                if (req.trust != true) throw RemoteException(ErrorCode.NOT_TRUSTED, "Claude Code 还没信任这个目录")
                gate.await()
                if (failTrust) throw RemoteException(ErrorCode.INTERNAL, "信任超时")
                ProtocolJson.encodeToJsonElement(SessionCreateResponse.serializer(), SessionCreateResponse("n2"))
            }
        }
        val vm = CreateSessionViewModel("m-1", Fleet(localRelay, scope), localRelay, profileNames(tmp.root, storeScope))
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                val state by vm.state.collectAsState()
                CreateSessionScreen(
                    state, {}, vm::submit, vm::setDir, vm::pickDir, vm::showAllDirs, vm::setName, vm::setPrompt,
                    onTrust = vm::trustAndCreate, onDismissTrust = vm::dismissTrust,
                )
            }
        }
        compose.waitUntil(5_000) { has("new-repo") }
        compose.onNode(hasText("启动") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { has("信任并新建") }
        compose.onNodeWithText("信任并新建").performClick()
        compose.waitUntil(5_000) { has("正在信任") }

        // Dismiss the trust sheet while trusting is still in flight (as a downward swipe does).
        compose.runOnUiThread { vm.dismissTrust() }
        compose.waitUntil(5_000) { !has("这个目录还没被信任") }
        assertEquals(null, vm.state.value.untrusted)
        assertTrue("form stays submitting until the request ends", vm.state.value.submitting)

        // Request ends: page returns to an operable state where 「启动」 works again.
        gate.complete(Unit)
        compose.waitUntil(5_000) { !vm.state.value.submitting }
        compose.waitForIdle()
        compose.onNode(hasText("启动") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { has("这个目录还没被信任") }
    }

    @Test fun systemBackFromCreateReportsNotTrustedOnceDuringTheExitSlide() {
        val answer = CompletableDeferred<Unit>()
        relay.on(Method.SESSION_CREATE) {
            answer.await()
            throw RemoteException(ErrorCode.NOT_TRUSTED, "Claude Code 还没信任这个目录")
        }
        val notices = CopyOnWriteArrayList<String>()
        val vm = CreateSessionViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, storeScope), appScope = scope, onNotice = { notices += it })
        lateinit var nav: NavHostController
        lateinit var back: OnBackPressedDispatcher
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                nav = rememberNavController()
                ClaudercNavHost(nav, startDestination = HomeRoute) {
                    composable<HomeRoute> { Text("会话") }
                    composable<CreateRoute> { CreateSessionPage(vm, nav, it) }
                }
            }
        }
        compose.runOnIdle { nav.navigate(CreateRoute("m-1")) }
        compose.waitUntil(5_000) { has("new-repo") }
        compose.onNodeWithText("启动").performClick()
        compose.waitUntil(5_000) { creates().size == 1 }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { back.onBackPressed(); answer.complete(Unit) }
        compose.mainClock.advanceTimeBy(60)
        assertEquals(listOf("目录未受信任，会话没有建成"), notices.toList())
        compose.onNodeWithText("信任并新建").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1, notices.size)
    }

    @Test fun notTrustedWhileClosingCreateMorphPanelShowsNoticeWithoutTrustSheet() = notTrustedAfterClosingPanel(100)

    @Test fun notTrustedAfterCreateMorphPanelIsGoneShowsNoticeWithoutTrustSheet() = notTrustedAfterClosingPanel(600)

    private fun notTrustedAfterClosingPanel(delayMillis: Long) {
        val gate = CompletableDeferred<Unit>()
        val localRelay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
            respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(listOf(dir)))
            on(Method.SESSION_CREATE) {
                gate.await()
                throw RemoteException(ErrorCode.NOT_TRUSTED, "Claude Code 还没信任这个目录")
            }
        }
        val notices = CopyOnWriteArrayList<String>()
        val vm = CreateSessionViewModel("m-1", Fleet(localRelay, scope), localRelay, profileNames(tmp.root, storeScope), appScope = scope, onNotice = { notices += it })
        var open by androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = clauderc.app.data.UiStyle.Ink) {
                if (open) {
                    val state by vm.state.collectAsState()
                    CreateSessionMorphPanel(
                        machineName = "工作室 Mac mini",
                        state = state,
                        anchor = null,
                        onClose = { open = false },
                        onSubmit = vm::submit,
                        onDir = vm::setDir,
                        onPickDir = vm::pickDir,
                        onShowAllDirs = vm::showAllDirs,
                        onName = vm::setName,
                        onPrompt = vm::setPrompt,
                        onTrust = vm::trustAndCreate,
                        onDismissTrust = vm::dismissTrust,
                        onClosing = vm::leave,
                    )
                }
            }
        }
        compose.waitUntil(5_000) { has("new-repo") }
        compose.onNodeWithText("启动").performClick()
        compose.waitUntil(5_000) { localRelay.sent(Method.SESSION_CREATE).isNotEmpty() }

        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText("取消").performClick()
            compose.mainClock.advanceTimeBy(delayMillis)
            assertEquals(delayMillis < 330, has("新建会话 · 工作室 Mac mini"))
            gate.complete(Unit)
            compose.waitUntil(5_000) { notices.isNotEmpty() }
            compose.mainClock.advanceTimeBy(60)
            assertTrue(!has("这个目录还没被信任") && !has("信任并新建"))
            assertEquals(null, vm.state.value.untrusted)
            compose.mainClock.advanceTimeBy(600)
            assertTrue(!has("这个目录还没被信任") && !has("信任并新建"))
            assertEquals(listOf("目录未受信任，会话没有建成"), notices.toList())
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
