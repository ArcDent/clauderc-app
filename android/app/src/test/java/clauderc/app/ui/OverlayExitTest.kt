package clauderc.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.chat.ChatActions
import clauderc.app.chat.ChatScreen
import clauderc.app.chat.ChatUiState
import clauderc.app.data.Appearance
import clauderc.app.data.UiStyle
import clauderc.app.git.GitActions
import clauderc.app.git.GitConfirm
import clauderc.app.git.GitFailure
import clauderc.app.git.GitOp
import clauderc.app.git.GitScreen
import clauderc.app.git.GitUiState
import clauderc.app.net.ConnectionState
import clauderc.app.net.RelayLink
import clauderc.app.pair.PairMorphPanel
import clauderc.app.pair.PairResult
import clauderc.app.pair.PairUiState
import clauderc.app.pair.PairViewModel
import clauderc.app.protocol.Command
import clauderc.app.protocol.GitBranchesResponse
import clauderc.app.protocol.GitStatusResponse
import clauderc.app.protocol.ModelOption
import clauderc.app.protocol.PairResponse
import clauderc.app.protocol.RemoteBranch
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.sessions.BranchSwitch
import clauderc.app.sessions.CreateSessionMorphPanel
import clauderc.app.sessions.CreateUiState
import clauderc.app.sessions.InkListTab
import clauderc.app.sessions.SessionsScreen
import clauderc.app.sessions.SessionsUiState
import clauderc.app.sessions.groupSessions
import clauderc.app.settings.SettingsScreen
import clauderc.app.testing.branchSessions
import clauderc.app.testing.machine
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.TextAction
import clauderc.app.ui.components.panelConfirm
import clauderc.app.ui.theme.ClaudercTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Verifies every 浮墨 overlay shrinks out before disappearing or executing its action (Section B). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h1400dp")
class OverlayExitTest {
    @get:Rule val compose = createComposeRule()

    private fun openPanel() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun advanceMid() = compose.mainClock.advanceTimeBy(100)
    private fun advanceEnd() = compose.mainClock.advanceTimeBy(500)

    @Test fun cancelledPanelsIgnoreCommitAndSaveDuringExitInTheOtherStyles() {
        var style by mutableStateOf(UiStyle.Tile)
        var open by mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = style) {
                if (open) ClaudercSheet(onDismiss = { open = false }) {
                    val close = LocalMorphClose.current!!
                    val submit = panelConfirm()!!
                    TextAction("取消", onClick = { close(null) })
                    TextAction("提交", onClick = { submit { actions += "提交" } })
                    TextAction("保存", onClick = { submit { actions += "保存" } })
                }
            }
        }
        for (look in listOf(UiStyle.Tile, UiStyle.Clear, UiStyle.Plate)) {
            for (action in listOf("提交", "保存")) {
                compose.runOnUiThread { style = look; open = true }
                openPanel()
                compose.onNodeWithText("取消").performClick()
                compose.mainClock.advanceTimeBy(120)
                compose.onNodeWithText(action).performClick()
                advanceEnd()
                assertEquals("$look $action", emptyList<String>(), actions)
            }
            compose.runOnUiThread { open = true }
            openPanel()
            repeat(2) { compose.onNodeWithText("提交").performClick() }
            advanceEnd()
            assertEquals(listOf("提交"), actions)
            actions.clear()
        }
    }

    @Test fun sessionsConfirmDialogsExitBeforeRunningAndFireOnce() {
        val list = sampleSessions.copy(
            sessions = sampleSessions.sessions.filter { it.id in setOf("s-work", "s-stop") },
        )
        var stopped = 0
        var removed = 0
        var forgotten = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                SessionsScreen(
                    state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(list, emptyMap())),
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> },
                    onStop = { stopped++ }, onRemove = { removed++ }, onForget = { forgotten++ },
                    initialInkTab = InkListTab.All,
                )
            }
        }
        compose.waitForIdle()

        // 1. Stop dialog: cancel and confirm (double-tap fires once).
        compose.onNodeWithTag("sessionRow:s-work").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("停止").performClick()
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(0, stopped)

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("sessionRow:s-work").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("停止").performClick()
        openPanel()
        val stopConfirm = compose.onNode(hasText("停止") and !hasText("「", substring = true))
        stopConfirm.performClick()
        stopConfirm.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals("not called mid-exit", 0, stopped)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals("double-tap runs once", 1, stopped)

        // 2. Remove dialog: cancel and confirm (double-tap fires once).
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("sessionRow:s-stop").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("移出").performClick()
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(0, removed)

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("sessionRow:s-stop").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("移出").performClick()
        openPanel()
        val removeConfirm = compose.onNode(hasText("移出") and !hasText("「", substring = true) and !hasTestTag("swipeAction"))
        removeConfirm.performClick()
        removeConfirm.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        compose.onNodeWithTag("leaving:s-stop").assertDoesNotExist()
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(500)
        assertEquals("double-tap removes once", 1, removed)

        // 3. Forget profile dialog: cancel and confirm (double-tap fires once).
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("forgetProfile:anyrouter.top").performClick()
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(0, forgotten)

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("forgetProfile:anyrouter.top").performClick()
        openPanel()
        val deleteBtn = compose.onNodeWithText("删除")
        deleteBtn.performClick()
        deleteBtn.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, forgotten)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(500)
        assertEquals("double-tap forgets once", 1, forgotten)
    }

    @Test fun confirmingThenDisposingTheSessionsPageRunsEachActionOnce() {
        val list = sampleSessions.copy(sessions = sampleSessions.sessions.filter { it.id in setOf("s-work", "s-stop") })
        var show by mutableStateOf(true)
        val actions = mutableListOf<String>()
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                if (show) SessionsScreen(
                    state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(list, emptyMap())),
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> },
                    onStop = { actions += "stop" }, onRemove = { actions += "remove" }, onForget = { actions += "forget" },
                    initialInkTab = InkListTab.All,
                )
            }
        }
        for ((id, button, action) in listOf(Triple("s-work", "停止", "stop"), Triple("s-stop", "移出", "remove"), Triple("", "删除", "forget"))) {
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { show = true }
            if (id.isEmpty()) compose.onNodeWithTag("forgetProfile:anyrouter.top").performClick()
            else {
                compose.onNodeWithTag("sessionRow:$id").performTouchInput { swipeLeft() }
                compose.onNodeWithContentDescription(button).performClick()
            }
            openPanel()
            compose.onNode(hasText(button) and hasAnyAncestor(hasTestTag("morphPanel"))).performClick()
            assertEquals(0, actions.count { it == action })
            compose.runOnUiThread { show = false }
            advanceEnd()
            assertEquals(1, actions.count { it == action })
        }
        assertEquals(listOf("stop", "remove", "forget"), actions)
    }

    @Test fun settingsClearAllConfirmExitsBeforeClearingAndFiresOnce() {
        var cleared = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                SettingsScreen(
                    look = Appearance(style = UiStyle.Ink),
                    cardAccent = null,
                    wallpaperAvailable = false,
                    onStyle = { _, _ -> }, onMode = { _, _ -> }, onAccent = { _, _ -> },
                    relays = listOf(RelayLink("wss://relay.example.com", "relay.example.com", ConnectionState.Connected)),
                    onClearAll = { cleared++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settingsClearPairingsRow").performScrollTo().performClick()
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(0, cleared)

        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("settingsClearPairingsRow").performScrollTo().performClick()
        openPanel()
        val clearBtn = compose.onNodeWithText("清除")
        clearBtn.performClick()
        clearBtn.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, cleared)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, cleared)
    }

    @Test fun pairNoticesAreDeliveredOnceOnEitherSideOfLeave() {
        val code = "clauderc://pair?relay=wss://relay.example.com&code=9f2c"
        for (known in listOf(false, true)) for (leaveFirst in listOf(false, true)) {
            val scope = CoroutineScope(Dispatchers.Unconfined + Job())
            try {
                val gate = CompletableDeferred<Unit>()
                val notices = mutableListOf<String>()
                var stored = 0
                val vm = PairViewModel(
                    api = { _, _ -> PairResult.Paired(PairResponse("device", "test-token")) },
                    deviceName = "Test phone", onPaired = { stored++ }, appScope = scope,
                    paired = { gate.await(); if (known) setOf("wss://relay.example.com") else emptySet() },
                    onNotice = { notices += it },
                )
                vm.onScanned(code)
                if (leaveFirst) vm.leave()
                gate.complete(Unit)
                if (!leaveFirst) vm.leave()
                repeat(2) { vm.reportSuccessWhileClosing() }
                assertEquals(listOf(if (known) "relay.example.com 上的目标机已经都在列表里" else "已配对 relay.example.com"), notices)
                assertEquals(if (known) 0 else 1, stored)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun sessionsBranchSheetSwitchAskAndPickProfileExitBeforeNextStep() {
        val appDir = "/Users/me/github/clauderc-app"
        val groups = groupSessions(branchSessions, emptyMap()).map { g ->
            g.copy(branches = mapOf(appDir to GitBranchesResponse("dev", listOf("dev", "main"))))
        }
        var state by mutableStateOf(SessionsUiState(machine("m-1", "工作室 Mac mini"), groups))
        val filtered = mutableListOf<String?>()
        val switched = mutableListOf<String>()
        var confirmSwitch = 0
        var dismissSwitch = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                SessionsScreen(
                    state = state,
                    onRefresh = {}, onOpenChat = {}, onCreate = {}, onRename = { _, _ -> }, onStop = {}, onRemove = {},
                    onFilterBranch = { _, _, b -> filtered += b },
                    onSwitchBranch = { _, b -> switched += b },
                    onConfirmSwitch = { confirmSwitch++; state = state.copy(switchAsk = null) },
                    onDismissSwitch = { dismissSwitch++; state = state.copy(switchAsk = null) },
                    initialInkTab = InkListTab.All,
                )
            }
        }
        compose.waitForIdle()

        // Branch filter: shrinks before firing once.
        compose.onNodeWithText("dev").performClick()
        openPanel()
        val allBranches = compose.onNodeWithText("全部分支")
        allBranches.performClick()
        allBranches.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertTrue(filtered.isEmpty())
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(listOf<String?>(null), filtered)

        // Branch switch: shrinks before firing once.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("dev").performClick()
        openPanel()
        val switchBtn = compose.onNode(hasContentDescription("切换到 main"))
        switchBtn.performClick()
        switchBtn.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertTrue(switched.isEmpty())
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(listOf("main"), switched)

        // switchAsk confirm dialog: cancel and confirm (without calling dismiss before confirm).
        compose.mainClock.autoAdvance = true
        state = state.copy(switchAsk = BranchSwitch(appDir, "clauderc-app", "main", "修复重连"))
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, dismissSwitch)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, dismissSwitch)

        compose.mainClock.autoAdvance = true
        state = state.copy(switchAsk = BranchSwitch(appDir, "clauderc-app", "main", "修复重连"))
        openPanel()
        val confirmBtn = compose.onNodeWithText("仍然切换")
        confirmBtn.performClick()
        confirmBtn.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, confirmSwitch)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, confirmSwitch)
        assertEquals("confirm does not trigger dismiss first", 1, dismissSwitch)

        // PickProfile -> RenameDialog: Rename appears only AFTER PickProfile finishes collapsing.
        compose.mainClock.autoAdvance = true
        state = SessionsUiState(machine("m-1", "工作室 Mac mini"), groupSessions(sampleSessions, emptyMap()))
        compose.waitForIdle()
        compose.onNodeWithTag("inkMachinePill").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("管理启动档位名").performClick()
        openPanel()
        compose.onNodeWithText("管理启动档位名").assertIsDisplayed()
        compose.onNode(hasText("anyrouter.top") and hasAnyAncestor(hasTestTag("morphPanel"))).performClick()
        advanceMid()
        compose.onNodeWithText("管理启动档位名").assertExists()
        compose.onNodeWithText("档位名").assertDoesNotExist()
        advanceEnd()
        compose.onNodeWithText("管理启动档位名").assertDoesNotExist()
        compose.onNodeWithText("档位名").assertExists()
    }

    @Test fun gitOverlaysExitBeforeRunningAndFireOnce() {
        val base = GitUiState(
            dir = "/Users/me/github/clauderc-app",
            dirs = listOf("/Users/me/github/clauderc-app", "/Users/me/notes"),
            status = GitStatusResponse(branch = "dev"),
            branches = GitBranchesResponse("dev", listOf("dev", "main"), listOf(RemoteBranch("origin", "feat"))),
        )
        var state by mutableStateOf(base)
        val picked = mutableListOf<String>()
        val ops = mutableListOf<GitOp>()
        var confirmed = 0
        var dismissedConfirm = 0
        var dismissedFailure = 0
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                GitScreen(
                    state,
                    GitActions(
                        onPickDir = { picked += it },
                        onRequest = { op, _ -> ops += op },
                        onConfirm = { confirmed++; state = state.copy(confirm = null) },
                        onDismissConfirm = { dismissedConfirm++; state = state.copy(confirm = null) },
                        onDismissFailure = { dismissedFailure++; state = state.copy(failure = null) },
                    ),
                )
            }
        }
        compose.waitForIdle()

        // 1. Repo dir picker.
        compose.onNodeWithTag("inkMachinePill").performClick()
        openPanel()
        val notes = compose.onNodeWithText("notes")
        notes.performClick()
        notes.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertTrue(picked.isEmpty())
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(listOf("/Users/me/notes"), picked)

        // 2. Branch picker (local + remote).
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("dev").performClick()
        openPanel()
        val mainBranch = compose.onNodeWithText("main")
        mainBranch.performClick()
        mainBranch.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertTrue(ops.isEmpty())
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(listOf<GitOp>(GitOp.Switch("main")), ops)

        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("dev").performClick()
        openPanel()
        val remoteBranch = compose.onNodeWithText("origin/feat")
        remoteBranch.performClick()
        remoteBranch.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(1, ops.size)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(listOf<GitOp>(GitOp.Switch("main"), GitOp.Switch("feat")), ops)

        // 3. Busy & Upstream confirms: cancel & confirm.
        compose.mainClock.autoAdvance = true
        state = state.copy(confirm = GitConfirm.Busy("/Users/me/github/clauderc-app", GitOp.Pull, "修复重连"))
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(1, dismissedConfirm)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, dismissedConfirm)

        compose.mainClock.autoAdvance = true
        state = state.copy(confirm = GitConfirm.Busy("/Users/me/github/clauderc-app", GitOp.Pull, "修复重连"))
        openPanel()
        val busyConfirm = compose.onNodeWithText("仍然拉取")
        busyConfirm.performClick()
        busyConfirm.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, confirmed)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, confirmed)
        assertEquals(1, dismissedConfirm)

        compose.mainClock.autoAdvance = true
        state = state.copy(confirm = GitConfirm.Upstream("/Users/me/github/clauderc-app", "dev"))
        openPanel()
        compose.onNodeWithText("取消").performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(2, dismissedConfirm)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(2, dismissedConfirm)

        compose.mainClock.autoAdvance = true
        state = state.copy(confirm = GitConfirm.Upstream("/Users/me/github/clauderc-app", "dev"))
        openPanel()
        val pushBtn = compose.onNodeWithText("推送")
        pushBtn.performClick()
        pushBtn.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(1, confirmed)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(2, confirmed)
        assertEquals(2, dismissedConfirm)

        // 4. Failure sheet 「好」.
        compose.mainClock.autoAdvance = true
        state = state.copy(failure = GitFailure("推送被拒绝", null, "git push", "rejected"))
        openPanel()
        val okBtn = compose.onNodeWithText("好")
        okBtn.performClick()
        okBtn.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, dismissedFailure)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, dismissedFailure)
    }

    @Test fun chatAttachAndModelSheetExitBeforeLaunchingOrApplying() {
        var photos = 0
        var picks = 0
        val models = mutableListOf<String>()
        val state = ChatUiState(
            loading = false,
            commands = listOf(Command("model", "切换模型")),
            models = listOf(
                ModelOption("opus", "Opus", current = true),
                ModelOption("sonnet", "Sonnet", current = false),
            ),
        )
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                ChatScreen(
                    state,
                    ChatActions(
                        onTakePhoto = { photos++ },
                        onPickImages = { picks++ },
                        onSetModel = { models += it.id },
                    ),
                )
            }
        }
        compose.waitForIdle()

        // 拍照: panel shrinks before launching camera.
        compose.onNodeWithContentDescription("添加图片").performClick()
        openPanel()
        val camera = compose.onNodeWithText("拍照")
        camera.performClick()
        camera.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, photos)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, photos)

        // 从相册选择: panel shrinks before launching gallery.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription("添加图片").performClick()
        openPanel()
        val gallery = compose.onNodeWithText("从相册选择")
        gallery.performClick()
        gallery.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertEquals(0, picks)
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(1, picks)

        // /model: picker shrinks before applying model.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("composer").performTextInput("/mo")
        compose.onNodeWithText("切换模型").performClick()
        openPanel()
        val sonnet = compose.onNodeWithText("Sonnet")
        sonnet.performClick()
        sonnet.performClick()
        advanceMid()
        compose.onNodeWithTag("morphPanel").assertExists()
        assertTrue(models.isEmpty())
        advanceEnd()
        compose.onNodeWithTag("morphPanel").assertDoesNotExist()
        assertEquals(listOf("sonnet"), models)
    }

    @Test fun pairCreateAndTrustExitSmoothlyOnAsyncCompletionAndCancelAndSurviveDispose() {
        var pairOpen by mutableStateOf(true)
        var pairState by mutableStateOf<PairUiState>(PairUiState.Scanning)
        var pairDone = 0
        var pairScans = 0
        var pairClosing = 0
        var scannerCallback: (String) -> Unit = {}
        val latePairs = mutableListOf<PairUiState>()

        var createOpen by mutableStateOf(false)
        var createState by mutableStateOf(CreateUiState(dir = "/Users/me/github/app"))
        var createdId by mutableStateOf<String?>(null)
        val navigated = mutableListOf<String>()
        var trustDismissed = 0
        var trusted = 0
        var submitted = 0
        var createClosing = 0
        var lateCreates = 0

        var showDisposeTest by mutableStateOf(false)
        var disposedActions = 0

        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                if (pairOpen) {
                    PairMorphPanel(
                        state = pairState,
                        onScanned = { pairScans++ },
                        onRescan = {},
                        onDismiss = { pairOpen = false },
                        onDone = { pairDone++ },
                        onClosing = { pairClosing++ },
                        onSuccessWhileClosing = { latePairs += pairState },
                        scanner = { m, callback -> scannerCallback = callback; Box(m) },
                    )
                }
                if (createOpen) {
                    CreateSessionMorphPanel(
                        state = createState,
                        anchor = null,
                        onClose = { createOpen = false },
                        onSubmit = { submitted++ }, onDir = {}, onShowAllDirs = {}, onName = {}, onPrompt = {},
                        onTrust = { trusted++; createState = createState.copy(trusting = true) },
                        onDismissTrust = { trustDismissed++; createState = createState.copy(untrusted = null) },
                        createdSessionId = createdId,
                        onCreatedDone = { navigated += it },
                        onClosing = { createClosing++ },
                        onCreatedWhileClosing = { lateCreates++ },
                    )
                }
                if (showDisposeTest) {
                    SettingsScreen(
                        look = Appearance(style = UiStyle.Ink),
                        cardAccent = null,
                        wallpaperAvailable = false,
                        onStyle = { _, _ -> }, onMode = { _, _ -> }, onAccent = { _, _ -> },
                        relays = listOf(RelayLink("wss://relay.example.com", "relay.example.com", ConnectionState.Connected)),
                        onClearAll = { disposedActions++ },
                    )
                }
            }
        }

        // 1a. PairMorphPanel Paired: shrinks before onDone.
        openPanel()
        pairState = PairUiState.Paired
        Snapshot.sendApplyNotifications()
        advanceMid()
        compose.onNodeWithTag("inkPairMorph").assertExists()
        assertEquals(0, pairDone)
        advanceEnd()
        compose.onNodeWithTag("inkPairMorph").assertDoesNotExist()
        assertEquals(1, pairDone)

        // 1b. PairMorphPanel Known: shrinks before onDone.
        compose.mainClock.autoAdvance = true
        pairState = PairUiState.Scanning
        pairOpen = true
        openPanel()
        pairState = PairUiState.Known("relay.example.com")
        Snapshot.sendApplyNotifications()
        advanceMid()
        compose.onNodeWithTag("inkPairMorph").assertExists()
        assertEquals(1, pairDone)
        advanceEnd()
        compose.onNodeWithTag("inkPairMorph").assertDoesNotExist()
        assertEquals(2, pairDone)

        for (result in listOf(PairUiState.Paired, PairUiState.Known("relay.example.com"))) {
            compose.mainClock.autoAdvance = true
            pairState = PairUiState.Scanning
            pairOpen = true
            openPanel()
            compose.onNodeWithTag("morphScrim").performClick()
            compose.mainClock.advanceTimeBy(120)
            compose.runOnUiThread { scannerCallback("code"); pairState = result }
            advanceEnd()
        }
        assertEquals(listOf(PairUiState.Paired, PairUiState.Known("relay.example.com")), latePairs)
        assertEquals(0, pairScans)
        assertEquals(2, pairDone)
        assertEquals(4, pairClosing)

        // 2a. TrustSheet cancel: shrinks before dismissing.
        compose.mainClock.autoAdvance = true
        createState = CreateUiState(dir = "/Users/me/github/new", untrusted = "/Users/me/github/new")
        createOpen = true
        openPanel()
        compose.onNode(hasText("取消") and hasAnyAncestor(hasTestTag("morphPanel"))).performClick()
        compose.mainClock.advanceTimeBy(120)
        compose.onNodeWithText("信任并新建").performTouchInput { click(center) }
        compose.onNodeWithText("信任并新建").performClick()
        assertEquals(0, trusted)
        compose.onNodeWithText("这个目录还没被信任").assertExists()
        assertEquals(0, trustDismissed)
        advanceEnd()
        compose.onNodeWithText("这个目录还没被信任").assertDoesNotExist()
        assertEquals(1, trustDismissed)

        // 2b. TrustSheet trust-and-create succeeds + CreateSessionMorphPanel closes before navigating.
        compose.mainClock.autoAdvance = true
        createState = CreateUiState(dir = "/Users/me/github/new", untrusted = "/Users/me/github/new")
        openPanel()
        compose.onNodeWithText("信任并新建").performClick()
        compose.onNode(hasText("取消") and hasAnyAncestor(hasTestTag("morphPanel"))).performClick()
        assertEquals(1, trusted)
        createState = createState.copy(untrusted = null, trusting = false)
        createdId = "s-new"
        Snapshot.sendApplyNotifications()
        advanceMid()
        compose.onNodeWithText("这个目录还没被信任").assertExists()
        compose.onNodeWithTag("inkCreateMorph").assertExists()
        assertTrue("does not navigate under the trust sheet", navigated.isEmpty())
        advanceEnd()
        compose.onNodeWithText("这个目录还没被信任").assertDoesNotExist()
        assertEquals(listOf("s-new"), navigated)
        // No page comes in over it here, so the panel gives up waiting after a second.
        compose.mainClock.advanceTimeBy(1_200)
        compose.onNodeWithTag("inkCreateMorph").assertDoesNotExist()

        compose.mainClock.autoAdvance = true
        createdId = null
        createOpen = true
        openPanel()
        compose.onNodeWithText("取消").performClick()
        compose.mainClock.advanceTimeBy(120)
        compose.onNodeWithText("启动").performTouchInput { click(center) }
        compose.onNodeWithText("启动").performClick()
        assertEquals(0, submitted)
        compose.runOnUiThread { createdId = "late" }
        advanceEnd()
        assertEquals(listOf("s-new"), navigated)
        assertEquals(1, lateCreates)
        assertEquals(2, createClosing)

        // Disposing the page mid-exit runs the confirmed action once.
        compose.mainClock.autoAdvance = true
        showDisposeTest = true
        compose.waitForIdle()
        compose.onNodeWithTag("settingsClearPairingsRow").performScrollTo().performClick()
        openPanel()
        compose.onNodeWithText("清除").performClick()
        advanceMid()
        showDisposeTest = false
        Snapshot.sendApplyNotifications()
        advanceEnd()
        assertEquals(1, disposedActions)
    }
}
