package clauderc.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.chat.AgentHeader
import clauderc.app.chat.AgentScreen
import clauderc.app.chat.ChatActions
import clauderc.app.chat.ChatUiState
import clauderc.app.data.Appearance
import clauderc.app.data.Fleet
import clauderc.app.git.CommitMorphPanel
import clauderc.app.git.DiffMorphPanel
import clauderc.app.git.GitActions
import clauderc.app.git.GitScreen
import clauderc.app.git.GitUiState
import clauderc.app.git.Loadable
import clauderc.app.net.RemoteException
import clauderc.app.protocol.Commit
import clauderc.app.protocol.DirsRecentResponse
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.GitDiffResponse
import clauderc.app.protocol.GitStatusResponse
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.Ref
import clauderc.app.protocol.RefKind
import clauderc.app.protocol.SessionCreateRequest
import clauderc.app.protocol.SessionCreateResponse
import clauderc.app.protocol.SessionList
import clauderc.app.sessions.ACCOUNT_PRESET
import clauderc.app.sessions.CreateField
import clauderc.app.sessions.CreateSessionMorphPanel
import clauderc.app.sessions.CreateSessionViewModel
import clauderc.app.settings.SettingsScreen
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.theme.ClaudercTheme
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 浮墨's new-session panel, commits and 关于 in round 26 (design/ui-mockup/demo.html). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkPagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val storeScope = CoroutineScope(Dispatchers.IO + Job())

    @After fun stop() { scope.cancel(); storeScope.cancel() }

    private val answer = CompletableDeferred<Unit>()
    private var fails = false
    private val relay = FakeRelay().apply {
        respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(listOf("/Users/me/github/clauderc-app", "/Users/me/github/infra")))
        on(Method.SESSION_CREATE) {
            answer.await()
            if (fails) throw RemoteException(ErrorCode.DIR_NOT_FOUND, "no such directory")
            ProtocolJson.encodeToJsonElement(SessionCreateResponse.serializer(), SessionCreateResponse("n-1"))
        }
    }
    private val opened = mutableListOf<String>()

    private fun panel(): CreateSessionViewModel {
        val vm = CreateSessionViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, storeScope))
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                val state by vm.state.collectAsState()
                var created by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
                androidx.compose.runtime.LaunchedEffect(vm) { vm.created.collect { created = it } }
                var open by androidx.compose.runtime.remember { mutableStateOf(true) }
                if (open) CreateSessionMorphPanel(
                    state, null, { open = false }, vm::submit, vm::setDir, vm::showAllDirs, vm::setName, vm::setPrompt,
                    onPreset = vm::pickPreset, onUrl = vm::setUrl, onKey = vm::setKey, onToggleKey = vm::toggleKey, onModel = vm::setModel, onDismissNote = vm::dismissNote,
                    createdSessionId = created, onCreatedDone = { opened += it },
                )
            }
        }
        compose.waitUntil(5_000) { vm.state.value.recent.isNotEmpty() }
        compose.waitForIdle()
        return vm
    }

    private fun has(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun row(name: String) = compose.onNodeWithTag("createRow:$name")

    @Test fun theFormFoldsIntoOneRowEachAndOneOpensAtATime() {
        val vm = panel()
        compose.onNodeWithText("新建会话").assertIsDisplayed()
        assertEquals("/Users/me/github/clauderc-app", vm.state.value.dir)
        assertEquals(ACCOUNT_PRESET, vm.state.value.preset)
        compose.onNode(hasText("clauderc-app") and hasTestTag("createRow:Dir")).assertIsDisplayed()
        assertTrue("everything is folded", !has("createDir") && !has("apiKey"))
        val prompt = compose.onNodeWithTag("createPrompt").fetchSemanticsNode().boundsInRoot
        assertTrue("the first message leads", prompt.bottom <= row("Dir").fetchSemanticsNode().boundsInRoot.top)

        row("Dir").performClick()
        compose.waitForIdle()
        assertTrue(has("createDir"))
        row("Models").performClick()
        compose.waitForIdle()
        assertTrue("one shuts the other", !has("createDir") && has("model:Main"))
        row("Dir").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("infra").performClick()
        compose.waitForIdle()
        assertEquals("/Users/me/github/infra", vm.state.value.dir)
        assertTrue("picked, so it folds", !has("createDir"))
        compose.onNode(hasText("infra") and hasTestTag("createRow:Dir")).assertIsDisplayed()

        row("Preset").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("自己填").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("its address and key are filled in here", has("apiKey"))
    }

    @Test fun aFailureKeepsWhatWasTypedAndOpensTheRowItIsIn() {
        fails = true
        val vm = panel()
        compose.onNodeWithTag("createPrompt").performTextInput("先看一下目录")
        compose.onNodeWithTag("createName").performTextInput("新会话名")
        row("Dir").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("createDir").performTextReplacement("/Users/me/gone")
        row("Dir").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("启动").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("正在启动").assertIsNotEnabled()
        answer.complete(Unit)
        compose.waitUntil(5_000) { vm.state.value.note != null }
        compose.waitForIdle()
        compose.onNodeWithTag("formNote").assertIsDisplayed()
        assertTrue("its row is open", has("createDir"))
        assertTrue("and marked wrong", CreateField.Dir in vm.state.value.badFields)
        compose.onNode(hasText("先看一下目录") and hasTestTag("createPrompt")).assertExists()
        compose.onNode(hasText("新会话名") and hasTestTag("createName")).assertExists()
        compose.onNodeWithText("启动").assertIsDisplayed()
        assertTrue(opened.isEmpty())
    }

    @Test fun oneThatStartedOpensWithoutWaitingForThePanel() {
        answer.complete(Unit)
        panel()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("启动").performClick()
        var frames = 0
        while (opened.isEmpty() && frames++ < 60) compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf("n-1"), opened)
        assertTrue("the panel is still leaving", has("inkCreateMorph"))
        val sent = relay.sent(Method.SESSION_CREATE).single().decode(SessionCreateRequest.serializer())
        assertEquals("/Users/me/github/clauderc-app", sent.cwd)
        assertEquals(null, sent.prompt)
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) { !has("inkCreateMorph") }
    }

    @Test fun aCommitsSubjectLeadsAndItsBranchSitsByTheHash() {
        val c = Commit("a1b2c3d4e5", emptyList(), "arcdent", Instant.now().minusSeconds(600), "修复断线后不重连", listOf(Ref("main", RefKind.Branch), Ref("v1.4.0", RefKind.Tag)))
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                GitScreen(GitUiState(dir = "/Users/me/github/clauderc-app", commits = listOf(c), status = GitStatusResponse(branch = "main")), GitActions())
            }
        }
        compose.waitForIdle()
        fun inMeta(text: String) = compose.onNode(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("commitMeta:${c.hash}")), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val subject = compose.onNodeWithText(c.subject, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val branch = inMeta("main")
        val hash = inMeta("a1b2c3d")
        assertTrue("one line", branch.top < hash.bottom && hash.top < branch.bottom)
        assertTrue("the branch first", branch.right <= hash.left)
        assertTrue("under the subject", branch.top >= subject.bottom - 1f)
    }

    @Test fun aboutListsEachMachinesClaudeCode() {
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                SettingsScreen(
                    Appearance(), false, { _, _ -> }, { _, _ -> }, versionName = "1.4.0",
                    machines = listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "MacBook Pro", online = false).copy(claudeVersion = "2.1.356")),
                )
            }
        }
        compose.onNodeWithTag("settingsAboutRow").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Claude Code 2.1.330").assertIsDisplayed()
        compose.onNodeWithText("Claude Code 2.1.356").assertIsDisplayed()
        compose.onNodeWithText("MacBook Pro").assertIsDisplayed()
    }

    @Test fun theSubagentPageNamesItselfInThePillAndGoesBackFromTheRoundButton() {
        var backs = 0
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                AgentScreen(ChatUiState(loading = false), AgentHeader("读一遍连接管理", "Explore"), ChatActions(onBack = { backs++ }))
            }
        }
        val pill = compose.onNodeWithText("读一遍连接管理 · Explore").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals("the name in the middle", 195 * compose.density.density, pill.center.x, 12 * compose.density.density)
        compose.onNodeWithContentDescription("返回").assertIsDisplayed().performClick()
        assertEquals(1, backs)
    }

    @Test fun theCommitAndDiffPanelsNameWhatTheyShowAndClose() {
        var diff by mutableStateOf(false)
        var closed = 0
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                if (diff) DiffMorphPanel("internal/relay/conn.go", "未暂存", Loadable(GitDiffResponse("conn.go", patch = "@@ -1,1 +1,2 @@\n-old\n+new\n+more")), anchor = null, onClose = { closed++ })
                else CommitMorphPanel("/Users/me/github/clauderc-app", "a1b2c3d4e5", canGoBack = false, Loadable(), anchor = null, onBackParent = {}, onClose = { closed++ }, onOpenParent = {}, onOpenFileAt = { _, _ -> })
            }
        }
        compose.onNodeWithText("a1b2c3d · clauderc-app").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.waitForIdle()
        assertEquals(1, closed)
        diff = true
        compose.onNodeWithText("conn.go").assertIsDisplayed()
        compose.onNodeWithText("未暂存").assertIsDisplayed()
        compose.onNodeWithText("+2").assertIsDisplayed()
        compose.onNodeWithText("−1").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.waitForIdle()
        assertEquals(2, closed)
    }
}
