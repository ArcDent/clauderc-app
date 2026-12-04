package clauderc.app.git

import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.protocol.Commit
import clauderc.app.protocol.CommitFile
import clauderc.app.protocol.Edge
import clauderc.app.protocol.DirBusyResponse
import clauderc.app.protocol.DirsRecentResponse
import clauderc.app.protocol.FileChange
import clauderc.app.protocol.FileStatus
import clauderc.app.protocol.GitDiffResponse
import clauderc.app.protocol.GitDiffRequest
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.GitBranchesResponse
import clauderc.app.protocol.GitCommitResponse
import clauderc.app.protocol.GitLogResponse
import clauderc.app.protocol.GitPushRequest
import clauderc.app.protocol.GitSwitchRequest
import clauderc.app.protocol.GitShowResponse
import clauderc.app.protocol.GitStatusResponse
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.Method
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.RemoteBranch
import clauderc.app.protocol.Ref
import clauderc.app.protocol.RefKind
import clauderc.app.testing.T0
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.mount
import clauderc.app.testing.recreateDuringClose
import androidx.compose.ui.graphics.Color
import clauderc.app.data.Fleet
import clauderc.app.data.UiStyle
import clauderc.app.AppNoticeHost
import clauderc.app.ClaudercNavHost
import clauderc.app.GitTabContent
import clauderc.app.HomeRoute
import clauderc.app.InkDiffMorphHost
import clauderc.app.InkDiffTarget
import clauderc.app.net.RemoteException
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.InkDarkColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Tasks 14.1 to 14.3: what the git pages show and send. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
class GitScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val status = GitStatusResponse(
        branch = "dev", upstream = "origin/dev", ahead = 2, behind = 0,
        staged = listOf(FileStatus("internal/protocol/errors.go", change = FileChange.Added)),
        unstaged = listOf(FileStatus("AGENTS.md", change = FileChange.Modified), FileStatus("scripts/e2e-claude/run.py", change = FileChange.Untracked)),
    )

    private fun commits(n: Int) = (0 until n).map { i ->
        Commit(
            hash = "c%06d".format(i), parents = listOf("c%06d".format(i + 1)), author = "林舟", time = T0.minusSeconds(i * 600L),
            subject = "提交 $i", refs = if (i == 0) listOf(Ref("dev", RefKind.Branch), Ref("v0.0.1", RefKind.Tag)) else null,
            lane = 0, edges = listOf(Edge(0, 0)),
        )
    }

    private fun show(state: GitUiState, actions: GitActions = GitActions(), style: UiStyle = UiStyle.Clear) {
        compose.setContent { ClaudercTheme(darkTheme = false, style = style) { GitScreen(state, actions) } }
    }

    private val base = GitUiState(dir = "/Users/me/github/clauderc-app", dirs = listOf("/Users/me/github/clauderc-app", "/Users/me/notes"), status = status, commits = commits(30), hasMore = true)

    @Test fun timelineShowsRefsAndLoadsMoreAtTheBottom() {
        var more = 0
        show(base, GitActions(onLoadMore = { more++ }))
        compose.onNodeWithText("~/github/clauderc-app").assertIsDisplayed()
        compose.onNode(hasText("HEAD → dev", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("↑2 ↓0 origin/dev").assertIsDisplayed()
        assertEquals(0, more)
        compose.onNodeWithTag("timeline").performScrollToIndex(30)
        compose.waitForIdle()
        assertTrue(more >= 1)
        compose.onNodeWithText("继续加载更早的提交").assertIsDisplayed()
    }

    @Test fun repositoryCanBeSwitchedFromRecentDirectories() {
        val picked = mutableListOf<String>()
        show(base, GitActions(onPickDir = { picked += it }))
        compose.onNodeWithText("~/github/clauderc-app").performClick()
        compose.onNodeWithText("最近的目录").assertIsDisplayed()
        compose.onNodeWithText("notes").performClick()
        assertEquals(listOf("/Users/me/notes"), picked)
    }

    @Test fun notARepository() {
        show(base.copy(dir = "/Users/me/notes", notRepo = true))
        compose.onNodeWithText("不是 git 仓库").assertIsDisplayed()
        compose.onNodeWithText("换一个目录").assertIsDisplayed()
        compose.onNodeWithText("时间线").assertDoesNotExist()
    }

    @Test fun statusGroupsFilesAndSupportsBulkAndSingleStageOps() {
        val ops = mutableListOf<GitOp>()
        show(base.copy(tab = GitTab.Status), GitActions(onRequest = { op, _ -> ops += op }))
        compose.onNodeWithText("拉取").assertIsDisplayed()
        compose.onNodeWithText("推送 2").assertIsDisplayed()
        compose.onNodeWithText("已暂存 · 1").assertIsDisplayed()
        compose.onNodeWithText("未暂存 · 2").assertIsDisplayed()
        compose.onNodeWithText("errors.go").assertIsDisplayed()
        compose.onNodeWithText("AGENTS.md").assertIsDisplayed()
        compose.onNodeWithText("根目录").assertIsDisplayed()
        compose.onNodeWithText("未跟踪").assertIsDisplayed()
        compose.onNodeWithText("改动(3)").assertIsDisplayed()
        compose.onNodeWithContentDescription("取消暂存").performClick()
        compose.onNodeWithText("全部取消").performClick()
        compose.onNodeWithText("全部暂存").performClick()
        assertEquals(
            listOf<GitOp>(
                GitOp.Unstage("internal/protocol/errors.go"),
                GitOp.UnstageAll(listOf("internal/protocol/errors.go")),
                GitOp.StageAll(listOf("AGENTS.md", "scripts/e2e-claude/run.py")),
            ),
            ops,
        )
    }

    @Test fun cleanWorkspaceShowsDemoAlignedEmptyState() {
        val clean = status.copy(staged = emptyList(), unstaged = emptyList(), behind = 3, ahead = 0)
        show(base.copy(tab = GitTab.Status, status = clean), style = UiStyle.Ink)
        compose.onNodeWithText("拉取 3").assertIsDisplayed()
        compose.onNodeWithText("推送").assertIsDisplayed()
        compose.onNodeWithTag("gitCleanEmpty").assertIsDisplayed()
        compose.onNodeWithText("工作区干净").assertIsDisplayed()
        compose.onNodeWithText("当前分支没有未提交的改动").assertIsDisplayed()
        compose.onNodeWithText("全部暂存").assertDoesNotExist()
        compose.onNodeWithText("全部取消").assertDoesNotExist()
    }

    @Test fun busyAndUpstreamConfirmations() {
        var confirmed = 0
        show(base.copy(tab = GitTab.Status, confirm = GitConfirm.Busy("/Users/me/github/clauderc-app", GitOp.Commit("x"), "clauderc 协议")), GitActions(onConfirm = { confirmed++ }))
        compose.onNodeWithText("claude 正在这个目录工作").assertIsDisplayed()
        compose.onNode(hasText("「clauderc 协议」正在改 clauderc-app", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("仍然提交").performClick()
        assertEquals(1, confirmed)
    }

    @Test fun upstreamConfirmation() {
        show(base.copy(tab = GitTab.Status, confirm = GitConfirm.Upstream("/Users/me/github/clauderc-app", "feat-x")))
        compose.onNodeWithText("feat-x 还没有上游").assertIsDisplayed()
        compose.onNode(hasText("origin/feat-x", substring = true)).assertIsDisplayed()
    }

    @Test fun gitConfirmationsSendOnceAfterRecreationAndCancelDoesNotSend() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mac"))))
            respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(base.dirs))
            respond(Method.GIT_STATUS, GitStatusResponse.serializer(), status)
            respond(Method.GIT_LOG, GitLogResponse.serializer(), GitLogResponse())
            respond(Method.GIT_BRANCHES, GitBranchesResponse.serializer(), GitBranchesResponse("dev", listOf("dev", "main"), listOf(RemoteBranch("origin", "feat"))))
            respond(Method.GIT_COMMIT, GitCommitResponse.serializer(), GitCommitResponse("abcd1234"))
            on(Method.GIT_PUSH) {
                if (!it.decode(GitPushRequest.serializer()).setUpstream) throw RemoteException(ErrorCode.NEEDS_CONFIRMATION, "没有上游")
                JsonObject(emptyMap())
            }
        }
        val dir = requireNotNull(base.dir)
        val vm = GitViewModel("m-1", dir, relay, Fleet(relay, scope), appScope = scope)
        var style by mutableStateOf(UiStyle.Ink)
        fun mount() = compose.mount {
            val state by vm.state.collectAsState()
            ClaudercTheme(darkTheme = false, style = style) {
                GitScreen(
                    state, GitActions(
                        onLoadBranches = vm::loadBranches, onRequest = vm::request,
                        onConfirm = vm::confirm, onDismissConfirm = vm::dismissConfirm, onMessage = vm::setMessage,
                        onPickDir = vm::setDir,
                    ),
                )
            }
        }
        fun rotateAfter(click: () -> Unit) {
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            click()
            compose.recreateDuringClose()
            mount()
        }
        try {
            vm.setTab(GitTab.Status)
            mount()
            compose.waitUntil(5_000) { vm.state.value.status != null }
            compose.onNodeWithTag("inkMachinePill").performClick()
            rotateAfter { compose.onNodeWithText("notes").performClick() }
            assertEquals("/Users/me/notes", vm.state.value.dir)
            compose.runOnUiThread { vm.setDir(dir) }
            relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
            for (branch in listOf("main", "origin/feat")) {
                compose.onNodeWithText("dev").performClick()
                rotateAfter { compose.onNodeWithText(branch).performClick() }
            }
            assertEquals(listOf(GitSwitchRequest(dir, "main"), GitSwitchRequest(dir, "feat")), relay.sent(Method.GIT_SWITCH).map { it.decode(GitSwitchRequest.serializer()) })

            for ((i, look) in UiStyle.entries.withIndex()) {
                compose.runOnUiThread { style = look }
                compose.onNodeWithTag("gitCommitBar").performClick()
                compose.onNodeWithTag("commitMessageInput").performTextInput("修复重连")
                rotateAfter { compose.onNodeWithTag("commitSubmitButton").performClick() }
                assertEquals("commit in $look", i + 1, relay.sent(Method.GIT_COMMIT).size)
            }
            compose.runOnUiThread { style = UiStyle.Ink }

            compose.onNodeWithText("推送 2").performClick()
            rotateAfter { compose.onNodeWithText("推送").performClick() }
            assertEquals(listOf(false, true), relay.sent(Method.GIT_PUSH).map { it.decode(GitPushRequest.serializer()).setUpstream })

            relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(true))
            compose.onNodeWithText("拉取").performClick()
            rotateAfter { compose.onNodeWithText("仍然拉取").performClick() }
            assertEquals(1, relay.sent(Method.GIT_PULL).size)
            compose.onNodeWithText("仍然拉取").assertDoesNotExist()
            assertEquals("已拉取", runBlocking { withTimeout(5_000) { vm.messages.first { it == "已拉取" } } })

            compose.onNodeWithText("拉取").performClick()
            rotateAfter { compose.onNodeWithText("取消").performClick() }
            assertEquals(1, relay.sent(Method.GIT_PULL).size)
            compose.onNodeWithText("仍然拉取").assertDoesNotExist()

            relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
            compose.onNodeWithText("推送 2").performClick()
            rotateAfter { compose.onNodeWithText("取消").performClick() }
            compose.onNodeWithText("dev 还没有上游").assertDoesNotExist()
            assertEquals(listOf(false, true, false), relay.sent(Method.GIT_PUSH).map { it.decode(GitPushRequest.serializer()).setUpstream })

            for (close in listOf({ pressDialogBack() }, { compose.onNodeWithTag("morphScrim").performClick(); Unit })) {
                relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(true))
                compose.onNodeWithText("拉取").performClick()
                compose.onNodeWithText("仍然拉取").assertIsDisplayed()
                rotateAfter(close)
                compose.onNodeWithText("仍然拉取").assertDoesNotExist()
                assertEquals(1, relay.sent(Method.GIT_PULL).size)

                relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
                compose.onNodeWithText("推送 2").performClick()
                compose.onNodeWithText("dev 还没有上游").assertIsDisplayed()
                rotateAfter(close)
                compose.onNodeWithText("dev 还没有上游").assertDoesNotExist()
            }
            assertEquals(listOf(false, true, false, false, false), relay.sent(Method.GIT_PUSH).map { it.decode(GitPushRequest.serializer()).setUpstream })
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
        }
    }

    private fun pressDialogBack() = compose.runOnUiThread {
        (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
    }

    @Test fun nonInkBackDuringPushConfirmationDoesNotSendAWriteOnTheWayOut() {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mac"))))
            respond(Method.GIT_STATUS, GitStatusResponse.serializer(), status)
        }
        val vm = GitViewModel("m-1", base.dir, relay, Fleet(relay, scope), appScope = scope)
        var style by mutableStateOf(UiStyle.Tile)
        try {
            vm.setTab(GitTab.Status)
            compose.setContent {
                val state by vm.state.collectAsState()
                ClaudercTheme(darkTheme = false, style = style) {
                    GitScreen(state, GitActions(onRequest = vm::request, onConfirm = vm::confirm, onDismissConfirm = vm::dismissConfirm))
                }
            }
            for (look in listOf(UiStyle.Tile, UiStyle.Clear, UiStyle.Plate)) {
                compose.runOnIdle { style = look }
                for (busy in listOf(true, false)) {
                    relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(busy))
                    relay.fail(Method.GIT_PUSH, ErrorCode.NEEDS_CONFIRMATION, "没有上游")
                    compose.onNodeWithText("推送 2").performClick()
                    val confirm = compose.onNodeWithText(if (busy) "仍然推送" else "推送")
                    confirm.assertIsDisplayed()
                    val sentBeforeBack = relay.sent(Method.GIT_PUSH).size
                    compose.mainClock.autoAdvance = false
                    pressDialogBack()
                    compose.mainClock.advanceTimeBy(100)
                    confirm.performClick()
                    compose.mainClock.advanceTimeBy(600)
                    compose.mainClock.autoAdvance = true
                    confirm.assertDoesNotExist()
                    assertEquals("$look, busy=$busy", sentBeforeBack, relay.sent(Method.GIT_PUSH).size)
                }
            }
        } finally {
            compose.mainClock.autoAdvance = true
            vm.viewModelScope.cancel()
            scope.cancel()
        }
    }

    @Test fun branchSheetListsOccupiedWorktreeBranchesWithoutAllowingSwitch() {
        val requested = mutableListOf<GitOp>()
        val branches = GitBranchesResponse("dev", listOf("dev", "occupied", "free"), worktreeBranches = listOf("occupied"))
        show(base.copy(tab = GitTab.Status, branches = branches), GitActions(onRequest = { op, _ -> requested += op }), style = UiStyle.Ink)
        compose.onNodeWithText("dev").performClick()
        compose.onNodeWithText("occupied").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("free").performClick()
        compose.waitForIdle()
        assertEquals(listOf(GitOp.Switch("free")), requested)
    }

    @Test fun branchSheetClosesWhenTheMachineChanges() {
        var machineId by mutableStateOf("m-1")
        val uncached = base.copy(tab = GitTab.Status)
        var state by mutableStateOf(uncached.copy(branches = GitBranchesResponse("dev", listOf("dev"))))
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                GitScreen(state, GitActions(), currentMachineId = machineId)
            }
        }
        compose.onNodeWithText("dev").performClick()
        val sheet = compose.onNodeWithText("切换分支")
        sheet.assertIsDisplayed()
        compose.runOnIdle { state = state.copy(branches = GitBranchesResponse("dev", listOf("dev", "main"))) }
        compose.onNodeWithText("main").assertIsDisplayed()
        compose.runOnIdle {
            machineId = "m-2"
            state = uncached
        }
        sheet.assertDoesNotExist()
    }

    @Test fun pullResultIsShownOnceInCommitAndDiffPanelsOpenedFromGitTab() {
        val commit = commits(1).single()
        val path = "changed.txt"
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mac"))))
            respond(Method.GIT_STATUS, GitStatusResponse.serializer(), status)
            respond(Method.GIT_LOG, GitLogResponse.serializer(), GitLogResponse(listOf(commit)))
            respond(Method.GIT_SHOW, GitShowResponse.serializer(), GitShowResponse(
                commit.hash, emptyList(), commit.author, commit.time, "Commit details", listOf(CommitFile(path, added = 1)),
            ))
            respond(Method.GIT_DIFF, GitDiffResponse.serializer(), GitDiffResponse(path, patch = "@@ -0,0 +1 @@\n+new line\n"))
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val vm = GitViewModel("m-1", base.dir, relay, Fleet(relay, scope), appScope = scope)
        try {
            compose.setContent {
                ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                    val nav = rememberNavController()
                    AppNoticeHost(nav, remember { emptyFlow<String>() }) {
                        ClaudercNavHost(nav, startDestination = HomeRoute) {
                            composable<HomeRoute> { GitTabContent(vm, relay, "m-1", nav) }
                        }
                    }
                }
            }
            for (openDiff in listOf(false, true)) {
                val answer = CompletableDeferred<Unit>()
                relay.on(Method.GIT_PULL) { answer.await(); JsonObject(emptyMap()) }
                compose.runOnIdle { vm.request(GitOp.Pull) }
                compose.onNodeWithText(commit.subject).performClick()
                compose.onNodeWithTag("inkCommitMorph").assertIsDisplayed()
                if (openDiff) {
                    compose.onNodeWithText(path).performClick()
                    compose.onNodeWithTag("inkDiffMorph").assertIsDisplayed()
                }
                compose.runOnIdle { answer.complete(Unit) }
                compose.onNode(hasText("已拉取") and hasAnyAncestor(isDialog())).assertIsDisplayed()
                compose.onAllNodesWithText("已拉取").assertCountEquals(1)
                compose.mainClock.advanceTimeBy(4_600)
                if (openDiff) compose.onNode(hasContentDescription("关闭") and hasAnyAncestor(hasTestTag("inkDiffMorph"))).performClick()
                compose.onNode(hasContentDescription("关闭") and hasAnyAncestor(hasTestTag("inkCommitMorph"))).performClick()
                compose.onNodeWithTag("inkCommitMorph").assertDoesNotExist()
            }
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
        }
    }

    @Test fun partialDiffKeepsTheOpenedSideWhenStagingFailsOrIsCancelled() {
        val dir = requireNotNull(base.dir)
        val file = FileStatus("partial.txt")
        val relay = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mac"))))
            respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(listOf(dir)))
            respond(Method.GIT_STATUS, GitStatusResponse.serializer(), status.copy(staged = listOf(file), unstaged = listOf(file)))
            on(Method.GIT_DIFF) {
                val line = if (it.decode(GitDiffRequest.serializer()).staged) "index-only diff" else "working-tree diff"
                ProtocolJson.encodeToJsonElement(GitDiffResponse.serializer(), GitDiffResponse(file.path, patch = "@@ -0,0 +1 @@\n+$line\n"))
            }
            respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
            fail(Method.GIT_STAGE, ErrorCode.GIT_FAILED, "fatal: could not stage")
        }
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val vm = GitViewModel("m-1", dir, relay, Fleet(relay, scope), appScope = scope)
        var target by mutableStateOf<InkDiffTarget?>(null)
        try {
            vm.setTab(GitTab.Status)
            compose.setContent {
                ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                    val state by vm.state.collectAsState()
                    GitScreen(state, GitActions(
                        onOpenDiffAt = { path, staged, rect -> target = InkDiffTarget(dir, path, null, staged, rect, false) },
                        onDismissFailure = vm::dismissFailure, onDismissConfirm = vm::dismissConfirm,
                    ))
                    target?.let {
                        InkDiffMorphHost(relay, "m-1", it, state, vm::request, onClose = { target = null })
                    }
                }
            }
            val inDiff = hasAnyAncestor(hasTestTag("inkDiffMorph"))
            compose.waitUntil(5_000) { relay.sent(Method.GIT_STATUS).isNotEmpty() }
            compose.onAllNodesWithText(file.path)[0].performClick()
            compose.onNodeWithText("index-only diff").assertIsDisplayed()
            compose.onNode(hasText("取消暂存") and inDiff).assertIsDisplayed()
            compose.onNode(hasContentDescription("关闭") and inDiff).performClick()

            compose.onAllNodesWithText(file.path)[1].performClick()
            compose.onNodeWithText("working-tree diff").assertIsDisplayed()
            compose.onNodeWithText("暂存此文件").performClick()
            compose.waitUntil(5_000) { vm.state.value.failure != null }
            compose.onNodeWithText("好").performClick()
            compose.onNodeWithText("working-tree diff").assertIsDisplayed()
            compose.onNodeWithText("暂存此文件").assertIsDisplayed()

            relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(true))
            compose.onNodeWithText("暂存此文件").performClick()
            compose.waitUntil(5_000) { vm.state.value.confirm != null }
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithText("working-tree diff").assertIsDisplayed()
            compose.onNodeWithText("暂存此文件").assertIsDisplayed()
            assertEquals(listOf(true, false), relay.sent(Method.GIT_DIFF).map { it.decode(GitDiffRequest.serializer()).staged })
            assertEquals(1, relay.sent(Method.GIT_STAGE).size)
            assertTrue(relay.sent(Method.GIT_UNSTAGE).isEmpty())

            relay.respond(Method.GIT_STATUS, GitStatusResponse.serializer(), GitStatusResponse(branch = "dev"))
            compose.runOnIdle { vm.refresh() }
            compose.onNodeWithTag("inkDiffMorph").assertDoesNotExist()
        } finally {
            vm.viewModelScope.cancel()
            scope.cancel()
        }
    }

    @Test fun fileStageActionsAreDisabledWhileAWriteIsRunning() {
        show(base.copy(tab = GitTab.Status, running = true))
        compose.onNodeWithContentDescription("取消暂存").assertIsNotEnabled()
        compose.onNodeWithText("全部取消").assertIsNotEnabled()
        compose.onNodeWithText("全部暂存").assertIsNotEnabled()
        for (node in compose.onAllNodesWithContentDescription("暂存").fetchSemanticsNodes().indices) {
            compose.onAllNodesWithContentDescription("暂存")[node].assertIsNotEnabled()
        }
    }

    @Test fun failedLoadMoreShowsAClickableRetryInsteadOfASpinner() {
        var retried = 0
        show(base.copy(moreFailed = true, loadingMore = false), GitActions(onLoadMore = { retried++ }))
        compose.onNodeWithTag("timeline").performScrollToIndex(30)
        compose.waitForIdle()
        assertEquals("scrolling to a failed footer does not loop automatically", 0, retried)
        compose.onNodeWithText("继续加载更早的提交").assertDoesNotExist()
        compose.onNodeWithText("加载失败，点此重试").assertIsDisplayed().performClick()
        assertEquals(1, retried)
    }

    @Test fun failureShowsGitsRawOutput() {
        show(base.copy(tab = GitTab.Status, failure = failureOf(GitOp.Push(), "gitFailed", " ! [rejected]        dev -> dev (fetch first)")))
        compose.onNodeWithText("推送被拒绝").assertIsDisplayed()
        compose.onNode(hasText("[rejected]", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("$ git push", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("时间线和改动已刷新").assertIsDisplayed()
    }

    @Test fun commitDetailShowsCountsAndBinaryFiles() {
        val opened = mutableListOf<String>()
        val show = GitShowResponse(
            hash = "7c2e0d4aa", parents = listOf("5b81aa0ff"), author = "林舟", time = T0,
            message = "定义协议信封\n\n- Decode 遇到 v 不等于 1 时返回错误",
            files = listOf(
                CommitFile("internal/protocol/envelope_test.go", added = 112, deleted = 3),
                CommitFile("design/ui-mockup/preview.png", binary = true),
            ),
        )
        compose.setContent { ClaudercTheme(darkTheme = false) { CommitScreen("7c2e0d4aa", Loadable(show), onBack = {}, onOpenFile = { opened += it.path }) } }
        compose.onNodeWithText("定义协议信封").assertIsDisplayed()
        compose.onNodeWithText("2 个文件").assertIsDisplayed()
        compose.onAllNodesWithText("+112").assertCountEquals(2)
        compose.onAllNodesWithText("−3").assertCountEquals(2)
        compose.onNodeWithText("二进制文件已更改").assertIsDisplayed()
        compose.onNodeWithText("5b81aa0").assertIsDisplayed()
        compose.onNodeWithText("envelope_test.go").performClick()
        compose.onNodeWithText("preview.png").performClick()
        assertEquals(listOf("internal/protocol/envelope_test.go"), opened)
    }

    @Test fun longDiffStartsFoldedAndExpands() {
        val patch = "@@ -0,0 +1,1284 @@\n" + (1..1284).joinToString("\n") { "+line $it" }
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                DiffScreen("internal/protocol/testdata/chat_items.json", "7c2e0d4", Loadable(GitDiffResponse("chat_items.json", patch = patch, collapsed = true)), onBack = {})
            }
        }
        compose.onNodeWithText("1,284 行差异，已折叠").assertIsDisplayed()
        compose.onNodeWithText("line 1").assertDoesNotExist()
        compose.onNodeWithText("展开").performClick()
        compose.onNodeWithText("line 1").assertIsDisplayed()
    }

    @Test fun shortDiffShowsAddedAndDeletedLines() {
        val patch = "@@ -1,2 +1,2 @@\n import (\n-\t\"testing\"\n+\t\"errors\"\n"
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                DiffScreen("internal/protocol/envelope_test.go", "7c2e0d4", Loadable(GitDiffResponse("envelope_test.go", patch = patch)), onBack = {})
            }
        }
        compose.onNodeWithText("    \"testing\"").assertIsDisplayed()
        compose.onNodeWithText("    \"errors\"").assertIsDisplayed()
        compose.onNodeWithText("+1").assertIsDisplayed()
    }

    @Test fun binaryDiffShowsAHintOnly() {
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                DiffScreen("preview.png", "7c2e0d4", Loadable(GitDiffResponse("preview.png", binary = true)), onBack = {})
            }
        }
        compose.onNodeWithText("二进制文件已更改，不显示内容").assertIsDisplayed()
    }

    @Test fun diffGroupsAdjacentDelAndAddWithoutBackgroundFillAndShowsAlignedHeader() {
        val patch = "@@ -1,3 +1,4 @@\n package protocol\n-var oldA = 1\n-var oldB = 2\n+var newA = 1\n+var newB = 2\n+var newC = 3\n"
        val blocks = groupDiffLines(parsePatch(patch))
        val del = blocks.filterIsInstance<DiffBlock.Group>().first { it.kind == DiffKind.Del }
        val add = blocks.filterIsInstance<DiffBlock.Group>().first { it.kind == DiffKind.Add }
        assertTrue("adjacent Del joins Add", del.joinNext && !del.joinPrev)
        assertTrue("adjacent Add joins Del", add.joinPrev && !add.joinNext)
        assertEquals(Color.Transparent, diffLineColors(DiffKind.Del, InkDarkColors).first)
        assertEquals(Color.Transparent, diffLineColors(DiffKind.Add, InkDarkColors).first)

        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                DiffScreen("envelope.go", "7c2e0d4", Loadable(GitDiffResponse("envelope.go", patch = patch)), onBack = {})
            }
        }
        compose.onNodeWithTag("diffHeader").assertIsDisplayed()
        compose.onNodeWithText("旧").assertIsDisplayed()
        compose.onNodeWithText("新").assertIsDisplayed()
        compose.onNodeWithText("代码差异").assertIsDisplayed()
        compose.onNodeWithTag("diffDelGroup").assertIsDisplayed()
        compose.onNodeWithTag("diffAddGroup").assertIsDisplayed()
    }

    @Test fun plateGitShowsPendingStampSeal() {
        var jumped = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Plate) {
                GitScreen(base, GitActions(), pendingCount = 2, onOpenPending = { jumped++ })
            }
        }
        compose.onNodeWithTag("pendingJumpBadge").assertIsDisplayed().performClick()
        assertEquals(1, jumped)
    }

    @Test fun inkGitShowsFloatingTopBarBrushTabsAndMachineDirSwitcher() {
        var drawerOpened = 0
        val pickedDirs = mutableListOf<String>()
        val openedCommits = mutableListOf<String>()
        val tabs = mutableListOf<GitTab>()
        val m1 = clauderc.app.testing.machine("m-1", "工作室 Mac mini")
        val m2 = clauderc.app.testing.machine("m-2", "家里的 iMac")
        val switchedMachines = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                GitScreen(
                    base,
                    GitActions(
                        onTab = { tabs += it },
                        onPickDir = { pickedDirs += it },
                        onOpenCommitAt = { hash, _ -> openedCommits += hash },
                    ),
                    onOpenDrawer = { drawerOpened++ },
                    machines = listOf(m1, m2),
                    currentMachineId = "m-1",
                    onSelectMachine = { switchedMachines += it.id },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("inkDrawerButton").assertIsDisplayed().performClick()
        assertEquals(1, drawerOpened)
        compose.onNodeWithTag("inkBrushTabs").assertIsDisplayed()
        compose.onNodeWithText("3").assertIsDisplayed()
        compose.onNodeWithTag("brushTab:1").performClick()
        assertEquals(listOf(GitTab.Status), tabs)

        // Center pill opens recent directory morph panel (without machine switcher).
        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("最近的目录").assertIsDisplayed()
        compose.onNodeWithText("家里的 iMac").assertDoesNotExist()
        compose.onNodeWithText("notes").performClick()
        compose.waitForIdle()
        assertEquals(listOf("/Users/me/notes"), pickedDirs)

        // Tapping a commit triggers Ink's morph commit callback.
        compose.onNodeWithText("提交 0").performClick()
        assertEquals(listOf("c000000"), openedCommits)
    }

    @Test fun inkCommitAndDiffMorphPanelsSupportParentBackAndWorkingTreeStaging() {
        val show = GitShowResponse(
            hash = "7c2e0d4aa", parents = listOf("5b81aa0ff"), author = "林舟", time = T0,
            message = "定义协议信封",
            files = listOf(CommitFile("internal/protocol/envelope.go", added = 12, deleted = 2)),
        )
        val parentsOpened = mutableListOf<String>()
        val filesOpened = mutableListOf<String>()
        var backed = 0
        var stageToggled = 0
        val patch = "@@ -1,2 +1,2 @@\n-old\n+new\n"
        var showDiff by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                if (!showDiff) {
                    CommitMorphPanel(
                        dir = "/Users/me/github/clauderc-app",
                        hash = "7c2e0d4aa",
                        canGoBack = true,
                        state = Loadable(show),
                        anchor = null,
                        onBackParent = { backed++ },
                        onClose = {},
                        onOpenParent = { parentsOpened += it },
                        onOpenFileAt = { f, _ -> filesOpened += f.path },
                    )
                } else {
                    DiffMorphPanel(
                        path = "internal/protocol/envelope.go",
                        subtitle = "未暂存",
                        state = Loadable(GitDiffResponse("envelope.go", patch = patch)),
                        anchor = null,
                        staged = false,
                        onToggleStage = { stageToggled++ },
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("inkCommitMorph").assertIsDisplayed()
        compose.onNodeWithTag("commitParent:5b81aa0").performClick()
        assertEquals(listOf("5b81aa0ff"), parentsOpened)
        compose.onNodeWithText("envelope.go").performClick()
        assertEquals(listOf("internal/protocol/envelope.go"), filesOpened)
        compose.onNode(androidx.compose.ui.test.hasContentDescription("上一条提交")).performClick()
        assertEquals(1, backed)

        showDiff = true
        compose.waitForIdle()
        compose.onNodeWithTag("inkDiffMorph").assertIsDisplayed()
        compose.onNodeWithTag("diffHeader").assertIsDisplayed()
        compose.onNodeWithText("暂存此文件").assertIsDisplayed().performClick()
        assertEquals(1, stageToggled)
    }

    @Test fun plateGitShowsHeaderTabs2BranchPillAndOpensSlipPanel() {
        val tabs = mutableListOf<GitTab>()
        val pickedDirs = mutableListOf<String>()
        var refreshed = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Plate) {
                GitScreen(
                    base.copy(dirs = listOf("/Users/me/github/clauderc-app", "/Users/me/github/api")),
                    GitActions(
                        onRefresh = { refreshed++ },
                        onTab = { tabs += it },
                        onPickDir = { pickedDirs += it },
                    ),
                    pendingCount = 2,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("plateGitHeader").assertIsDisplayed()
        compose.onNodeWithTag("plateTabs2").assertIsDisplayed()
        compose.onNodeWithTag("plateBranchPill").assertIsDisplayed()
        compose.onNodeWithContentDescription("刷新").performClick()
        assertEquals(1, refreshed)
        compose.onNodeWithText("改动").performClick()
        assertEquals(listOf(GitTab.Status), tabs)
        compose.onNodeWithTag("plateGitWhere").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("plateSlip").assertIsDisplayed()
        compose.onNodeWithText("api").performClick()
        assertEquals(listOf("/Users/me/github/api"), pickedDirs)
    }

    @Test fun clearGitShowsSegLensAndOpensDropPanel() {
        val pickedDirs = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Clear) {
                GitScreen(
                    base.copy(dirs = listOf("/Users/me/github/clauderc-app", "/Users/me/github/api")),
                    GitActions(onPickDir = { pickedDirs += it }),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("clearGitHeader").assertIsDisplayed()
        compose.onNodeWithTag("clearSegLens").assertIsDisplayed()
        compose.onNodeWithTag("clearGitWhere").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("clearDrop").assertIsDisplayed()
        compose.onNodeWithText("api").performClick()
        assertEquals(listOf("/Users/me/github/api"), pickedDirs)
    }

    @Test fun tileGitShowsGroupedHeaderPendingCookieAndOpensBottomSheet() {
        val pickedDirs = mutableListOf<String>()
        var jumped = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                GitScreen(
                    base.copy(dirs = listOf("/Users/me/github/clauderc-app", "/Users/me/github/api")),
                    GitActions(onPickDir = { pickedDirs += it }),
                    pendingCount = 3,
                    onOpenPending = { jumped++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("tileGitHeader").assertIsDisplayed()
        compose.onNodeWithTag("pendingJumpBadge").assertIsDisplayed().performClick()
        assertEquals(1, jumped)
        compose.onNodeWithTag("tileGitWhere").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("tileSheet").assertIsDisplayed()
        compose.onNodeWithText("api").performClick()
        assertEquals(listOf("/Users/me/github/api"), pickedDirs)
    }

    @Test fun inkCommitAndDiffMorphPanelsExpandSmoothlyFromLoadingAndAcrossParentSwitch() {
        val show1 = GitShowResponse(
            hash = "7c2e0d4aa",
            parents = listOf("5b81aa0ff"),
            author = "林舟",
            time = T0,
            message = "定义协议信封\n\n- 完整编解码与错误码测试",
            files = (1..8).map { CommitFile("internal/protocol/file_$it.go", added = it * 10, deleted = it) },
        )
        val show2 = GitShowResponse(
            hash = "5b81aa0ff",
            parents = emptyList(),
            author = "林舟",
            time = T0,
            message = "初始提交",
            files = listOf(CommitFile("README.md", added = 12, deleted = 0)),
        )
        var commitState by mutableStateOf(Loadable<GitShowResponse>())
        var hash by mutableStateOf("7c2e0d4aa")
        var canBack by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = true, style = UiStyle.Ink) {
                CommitMorphPanel(
                    dir = "/Users/me/github/clauderc-app",
                    hash = hash,
                    canGoBack = canBack,
                    state = commitState,
                    anchor = null,
                    onBackParent = { hash = "7c2e0d4aa"; canBack = false; commitState = Loadable(show1) },
                    onClose = {},
                    onOpenParent = { hash = it; canBack = true; commitState = Loadable() },
                    onOpenFileAt = { _, _ -> },
                )
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val hLoading = compose.onNodeWithTag("inkCommitMorph").fetchSemanticsNode().boundsInRoot.height

        commitState = Loadable(show1)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val hStart = compose.onNodeWithTag("inkCommitMorph").fetchSemanticsNode().boundsInRoot.height
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        val hMid = compose.onNodeWithTag("inkCommitMorph").fetchSemanticsNode().boundsInRoot.height

        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val hLoaded = compose.onNodeWithTag("inkCommitMorph").fetchSemanticsNode().boundsInRoot.height
        assertTrue("commit panel does not snap on first frame (loading=$hLoading start=$hStart loaded=$hLoaded)", hStart < hLoaded)
        assertTrue("commit panel expands smoothly (loading=$hLoading mid=$hMid loaded=$hLoaded)", hMid > hLoading && hMid < hLoaded)

        // Switching to a parent commit transitions smoothly without snapping.
        compose.onNodeWithTag("commitParent:5b81aa0").performClick()
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        commitState = Loadable(show2)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        compose.onNodeWithText("初始提交").assertIsDisplayed()
    }

    @Test fun commitCapsuleBarShowsHintWhenNothingStagedAndOpensModalWithDraftAcrossAllStyles() {
        // 0 staged -> tapping commit bar shows guidance snackbar without opening modal.
        val noStaged = status.copy(staged = emptyList())
        var curStyle by mutableStateOf(UiStyle.Ink)
        var uiState by mutableStateOf(base.copy(tab = GitTab.Status, status = noStaged))
        val ops = mutableListOf<GitOp>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = curStyle) {
                GitScreen(
                    uiState,
                    GitActions(
                        onMessage = { uiState = uiState.copy(message = it) },
                        onRequest = { op, _ -> ops += op },
                    ),
                )
            }
        }
        compose.onNodeWithTag("gitCommitBar").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("先点右侧 + 暂存要提交的文件").assertIsDisplayed()
        compose.onNodeWithTag("commitMessageInput").assertDoesNotExist()

        // Clean workspace hides commit bar completely.
        uiState = uiState.copy(status = status.copy(staged = emptyList(), unstaged = emptyList()))
        compose.waitForIdle()
        compose.onNodeWithTag("gitCommitBar").assertDoesNotExist()

        // With staged files: opens style-specific overlay for all 4 styles, keeps draft on cancel, and submits when non-blank.
        uiState = base.copy(tab = GitTab.Status)
        compose.waitForIdle()
        val expectedTagByStyle = listOf(
            UiStyle.Ink to "morphPanel",
            UiStyle.Plate to "plateSlip",
            UiStyle.Clear to "clearDrop",
            UiStyle.Tile to "tileSheet",
        )
        expectedTagByStyle.forEach { (style, overlayTag) ->
            curStyle = style
            compose.waitForIdle()
            compose.onNodeWithTag("gitCommitBar").assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag(overlayTag).assertIsDisplayed()
            compose.onNodeWithText("提交改动").assertIsDisplayed()
            compose.onNodeWithTag("commitSubmitButton").assertIsNotEnabled()
            compose.onNodeWithText("取消").performClick()
            compose.waitForIdle()
        }

        // Draft persists after cancel and displays in the compact bottom capsule; submitting dispatches GitOp.Commit.
        curStyle = UiStyle.Ink
        compose.waitForIdle()
        compose.onNodeWithTag("gitCommitBar").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("commitMessageInput").performTextInput("对齐改动页与提交底栏")
        compose.onNodeWithText("取消").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("对齐改动页与提交底栏").assertIsDisplayed()

        compose.onNodeWithTag("gitCommitBar").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("commitSubmitButton").performClick()
        compose.waitForIdle()
        assertEquals(listOf<GitOp>(GitOp.Commit("对齐改动页与提交底栏")), ops)
    }

    @Test fun diffScreenAndInkDiffMorphHandleUltraLongLinesAndHugeExpandedGroupsWithoutCrashing() {
        val hugeLine = "data:image/png;base64," + "A".repeat(20_000)
        val longLinePatch = "@@ -0,0 +1,2 @@\n+<img src=\"$hugeLine\" />\n+<p>done</p>\n"
        val bigGroupPatch = "@@ -0,0 +1,5000 @@\n" + (1..5000).joinToString("\n") { "+row $it" }
        var mode by mutableStateOf(0)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                when (mode) {
                    0 -> DiffScreen("reports/icon-redesign/index.html", "未暂存", Loadable(GitDiffResponse("index.html", patch = longLinePatch)), onBack = {})
                    1 -> DiffMorphPanel(
                        path = "reports/icon-redesign/index.html",
                        subtitle = "未暂存",
                        state = Loadable(GitDiffResponse("index.html", patch = longLinePatch)),
                        anchor = null,
                        staged = false,
                        onToggleStage = {},
                        onClose = {},
                    )
                    else -> DiffScreen("big.txt", "未暂存", Loadable(GitDiffResponse("big.txt", patch = bigGroupPatch, collapsed = true)), onBack = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("diff").assertIsDisplayed()
        compose.onNode(hasText("已省略后", substring = true)).assertIsDisplayed()

        mode = 1
        compose.waitForIdle()
        compose.onNodeWithTag("inkDiffMorph").assertIsDisplayed()
        compose.onNodeWithTag("diff").assertIsDisplayed()
        compose.onNode(hasText("已省略后", substring = true)).assertIsDisplayed()

        mode = 2
        compose.waitForIdle()
        compose.onNodeWithText("5,000 行差异，已折叠").assertIsDisplayed()
        compose.onNodeWithText("展开").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("diff").assertIsDisplayed()
        compose.onNodeWithText("row 1").assertIsDisplayed()
    }
}
