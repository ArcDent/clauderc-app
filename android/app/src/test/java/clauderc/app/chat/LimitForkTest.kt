package clauderc.app.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import clauderc.app.data.Fleet
import clauderc.app.protocol.AutoResume
import clauderc.app.protocol.ChatAutoResumeRequest
import clauderc.app.protocol.ChatAutoResumeResponse
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.ChatSendRequest
import clauderc.app.protocol.ChatSendResponse
import clauderc.app.protocol.ChatStateEvent
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.Limit
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionCreateRequest
import clauderc.app.protocol.SessionCreateResponse
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.sampleSessions
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Round 6 items 4 and 5 on the phone: the usage limit's auto-send, and Fork and Worktree from the chat page. */
@OptIn(ExperimentalCoroutinesApi::class)
class LimitForkTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher + Job())
    private val relay = FakeRelay()
    private val resets = Instant.parse("2026-11-19T14:40:00Z")
    private val limit = Limit("fiveHour", "You've hit your 5-hour limit · resets 10:40pm (Asia/Shanghai)", resets)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mac-mini"))))
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, limit = limit))
        relay.respond(Method.CHAT_SEND, ChatSendResponse.serializer(), ChatSendResponse())
    }

    @After fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun viewModel(
        cache: ChatCache = ChatCache(),
        onNotice: (String) -> Unit = {},
    ) = ChatViewModel("m-1", "s-need", relay, Fleet(relay, scope), scope, compress = { it }, cache = cache, background = dispatcher, onNotice = onNotice)

    private fun pageIn(
        store: ViewModelStore,
        cache: ChatCache = ChatCache(),
        onNotice: (String) -> Unit = {},
    ): ChatViewModel = ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = viewModel(cache, onNotice) as T
        },
    )[ChatViewModel::class.java]

    private fun answerAutoResume(text: String?) = relay.respond(
        Method.CHAT_AUTO_RESUME, ChatAutoResumeResponse.serializer(),
        ChatAutoResumeResponse(limit.copy(autoResume = text?.let { AutoResume(it, resets.plusSeconds(60)) })),
    )

    @Test fun theSwitchSendsTheTypedTextAndTheRowGoesWithTheLimit() = runTest(dispatcher) {
        val vm = viewModel()
        assertEquals(limit, vm.state.value.limit)
        assertEquals("继续", vm.state.value.resumeText)
        answerAutoResume("继续")
        vm.setAutoResume(true)
        val req = relay.sent(Method.CHAT_AUTO_RESUME).single().decode(ChatAutoResumeRequest.serializer())
        assertEquals(ChatAutoResumeRequest("s-need", on = true, text = "继续"), req)
        assertEquals(AutoResume("继续", resets.plusSeconds(60)), vm.state.value.limit?.autoResume)
        // The text typed while it is on goes to the agent once typing pauses.
        answerAutoResume("接着把测试改完")
        vm.typedResume("接着把测试改完")
        assertEquals(1, relay.sent(Method.CHAT_AUTO_RESUME).size)
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)
        assertEquals("接着把测试改完", relay.sent(Method.CHAT_AUTO_RESUME).last().decode(ChatAutoResumeRequest.serializer()).text)
        // Off sends no text.
        answerAutoResume(null)
        vm.setAutoResume(false)
        assertEquals(ChatAutoResumeRequest("s-need", on = false), relay.sent(Method.CHAT_AUTO_RESUME).last().decode(ChatAutoResumeRequest.serializer()))
        assertNull(vm.state.value.limit?.autoResume)
        assertEquals("接着把测试改完", vm.state.value.resumeText)
        // The limit lifted: chat.state no longer carries it.
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", SessionState.Idle))
        assertNull(vm.state.value.limit)
    }

    @Test fun aSettingTheAgentKeepsComesBackWithThePage() = runTest(dispatcher) {
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(limit = limit.copy(autoResume = AutoResume("接着改测试", resets.plusSeconds(60)))))
        val vm = viewModel()
        assertEquals("接着改测试", vm.state.value.limit?.autoResume?.text)
        assertEquals("接着改测试", vm.state.value.resumeText)
    }

    @Test fun aRefusedSwitchGoesBackAndSaysWhy() = runTest(dispatcher) {
        val vm = viewModel()
        relay.fail(Method.CHAT_AUTO_RESUME, ErrorCode.INVALID_PARAMS, "会话没有停在用量限额上")
        vm.setAutoResume(true)
        assertNull(vm.state.value.limit?.autoResume)
        assertEquals("会话没有停在用量限额上", withTimeout(1_000) { vm.messages.first() })
        // Nothing typed, nothing to turn on.
        vm.typedResume(" ")
        vm.setAutoResume(true)
        assertEquals(1, relay.sent(Method.CHAT_AUTO_RESUME).size)
    }

    @Test fun forkSendsTheCommandAndLeavesThePicturesAlone() = runTest(dispatcher) {
        val vm = viewModel()
        vm.addImage("a.jpg", 100) { byteArrayOf(1, 2, 3) }
        vm.state.first { it.attachments.size == 1 }
        assertTrue(vm.fork("  试试另一种写法 "))
        val sent = relay.sent(Method.CHAT_SEND).single().decode(ChatSendRequest.serializer())
        assertEquals("/fork 试试另一种写法", sent.text)
        assertNull(sent.images)
        assertEquals(1, vm.state.value.attachments.size)
        assertTrue(vm.fork(""))
        assertEquals("/fork", relay.sent(Method.CHAT_SEND).last().decode(ChatSendRequest.serializer()).text)
    }

    @Test fun worktreeCopiesThisSessionInTheSessionsDirectory() = runTest(dispatcher) {
        relay.respond(Method.SESSION_CREATE, SessionCreateResponse.serializer(), SessionCreateResponse("s-wt"))
        val vm = viewModel()
        vm.state.first { it.session != null }
        vm.createWorktree("wt-1119-1530", " 先跑测试 ")
        val req = relay.sent(Method.SESSION_CREATE).single().decode(SessionCreateRequest.serializer())
        assertTrue("worktree create carries clientReqId", !req.clientReqId.isNullOrEmpty())
        assertEquals(SessionCreateRequest("/Users/me/github/clauderc-app", prompt = "先跑测试", worktree = "wt-1119-1530", fromSession = "s-need"), req.copy(clientReqId = null))
        assertEquals("s-wt", withTimeout(1_000) { vm.created.first() })
        assertEquals(false, vm.state.value.creatingWorktree)
    }

    @Test fun aBadWorktreeNameIsNotSentAndARefusalIsShown() = runTest(dispatcher) {
        val vm = viewModel()
        vm.state.first { it.session != null }
        vm.createWorktree("a b", "")
        assertTrue(relay.sent(Method.SESSION_CREATE).isEmpty())
        assertEquals(WORKTREE_NAME_RULE, vm.state.value.worktreeError)
        relay.fail(Method.SESSION_CREATE, ErrorCode.INTERNAL, "fatal: a branch named 'worktree-wt' already exists")
        vm.createWorktree("wt", "")
        assertEquals("fatal: a branch named 'worktree-wt' already exists", vm.state.value.worktreeError)
        vm.clearWorktreeError()
        assertNull(vm.state.value.worktreeError)
    }

    @Test fun theSuggestedNameIsTheMonthDayAndTime() {
        assertEquals("wt-1119-1530", worktreeName(LocalDateTime.of(2026, 11, 19, 15, 30)))
        assertEquals("wt-0102-0905", worktreeName(LocalDateTime.of(2027, 1, 2, 9, 5)))
        assertTrue(WORKTREE_NAME.matches("wt-0102-0905"))
        listOf("a b", "a/b", "-x", ".x", "x".repeat(65)).forEach { assertTrue(it, !WORKTREE_NAME.matches(it)) }
    }

    @Test fun rapidAutoResumeTextEditsAreNotOverwrittenByStaleReply() = runTest(dispatcher) {
        val vm = viewModel()
        answerAutoResume("继续")
        vm.setAutoResume(true)

        val gates = mutableListOf<kotlinx.coroutines.CompletableDeferred<Unit>>()
        val sentTexts = mutableListOf<String?>()
        relay.on(Method.CHAT_AUTO_RESUME) { sent ->
            val req = sent.decode(ChatAutoResumeRequest.serializer())
            sentTexts += req.text
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            val out = limit.copy(autoResume = req.text?.let { AutoResume(it, resets.plusSeconds(60)) })
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(ChatAutoResumeResponse.serializer(), ChatAutoResumeResponse(out))
        }

        // First edit goes out after the debounce pause.
        vm.typedResume("先跑单元测试")
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)
        assertEquals(listOf("先跑单元测试"), sentTexts)

        // Second edit starts debouncing while the first reply is still in flight; stale reply must not overwrite input.
        vm.typedResume("只跑协议包测试")
        gates[0].complete(Unit)
        assertEquals("stale reply while typing must not overwrite resumeText", "只跑协议包测试", vm.state.value.resumeText)

        // Second edit goes out, then a third edit queues behind it before the second answers.
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)
        assertEquals(listOf("先跑单元测试", "只跑协议包测试"), sentTexts)
        vm.typedResume("跑完顺便发报告")
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)

        // Second reply arrives late: input and autoResume keep the final text.
        gates[1].complete(Unit)
        assertEquals("跑完顺便发报告", vm.state.value.resumeText)
        assertEquals("跑完顺便发报告", vm.state.value.limit?.autoResume?.text)
        assertEquals(listOf("先跑单元测试", "只跑协议包测试", "跑完顺便发报告"), sentTexts)
        gates[2].complete(Unit)
        assertEquals("跑完顺便发报告", vm.state.value.resumeText)
        assertEquals("跑完顺便发报告", vm.state.value.limit?.autoResume?.text)
    }

    @Test fun autoResumeTimeoutKeepsQueueAliveAndShowsTimeoutMessage() = runTest(dispatcher) {
        val vm = viewModel()
        var attempt = 0
        relay.on(Method.CHAT_AUTO_RESUME) { req ->
            attempt++
            if (attempt == 1) {
                withTimeout(1) { awaitCancellation() }
            }
            val decoded = req.decode(ChatAutoResumeRequest.serializer())
            val out = limit.copy(autoResume = decoded.text?.let { AutoResume(it, resets.plusSeconds(60)) })
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(ChatAutoResumeResponse.serializer(), ChatAutoResumeResponse(out))
        }

        vm.setAutoResume(true)
        testScheduler.advanceUntilIdle()
        assertNull(vm.state.value.limit?.autoResume)
        assertEquals("目标机没有回应，自动发送设置可能没保存", withTimeout(1_000) { vm.messages.first() })

        // Queue stays alive after timeout: a second toggle still goes out and succeeds.
        vm.setAutoResume(true)
        testScheduler.advanceUntilIdle()
        assertEquals(2, relay.sent(Method.CHAT_AUTO_RESUME).size)
        assertEquals("继续", vm.state.value.limit?.autoResume?.text)
    }

    @Test fun autoResumeDrainsQueuedOffAfterPageClosedWithoutSuccessNotice() = runTest(dispatcher) {
        val chatCache = ChatCache()
        val notices = mutableListOf<String>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val sent = mutableListOf<ChatAutoResumeRequest>()
        relay.on(Method.CHAT_AUTO_RESUME) { req ->
            val decoded = req.decode(ChatAutoResumeRequest.serializer())
            sent += decoded
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            val out = limit.copy(autoResume = decoded.text?.let { AutoResume(it, resets.plusSeconds(60)) })
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(ChatAutoResumeResponse.serializer(), ChatAutoResumeResponse(out))
        }

        val store = ViewModelStore()
        val vm = pageIn(store, chatCache, onNotice = { notices += it })
        vm.setAutoResume(true)
        vm.setAutoResume(false)
        store.clear()

        assertEquals(listOf(true), sent.map { it.on })
        gates[0].complete(Unit)
        assertEquals(listOf(true, false), sent.map { it.on })
        gates[1].complete(Unit)
        assertEquals(false, sent.last().on)
        assertEquals(emptyList<String>(), notices)
    }

    @Test fun autoResumeFailureAfterPageClosedReportsViaNotice() = runTest(dispatcher) {
        val chatCache = ChatCache()
        val notices = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            withTimeout(1) { awaitCancellation() }
        }

        val store = ViewModelStore()
        val vm = pageIn(store, chatCache, onNotice = { notices += it })
        vm.setAutoResume(true)
        store.clear()

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("目标机没有回应，自动发送设置可能没保存"), notices)
    }

    @Test fun doubleFailedAutoResumeRollsBackToConfirmedValue() = runTest(dispatcher) {
        val vm = viewModel()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }

        // Agent confirmed autoResume=null. Tap on then off before either answers; both fail.
        vm.setAutoResume(true)
        vm.setAutoResume(false)
        assertNull(vm.state.value.limit?.autoResume)

        gates[0].complete(Unit)
        gates[1].complete(Unit)
        // Must roll back to agent-confirmed null, not the optimistic ON value from the first tap.
        assertNull(vm.state.value.limit?.autoResume)
        assertEquals("保存失败", withTimeout(1_000) { vm.messages.first() })

        // First edit succeeds (confirmed ON), second edit fails -> rolls back to ON while keeping newer limit fields.
        val gates2 = mutableListOf<CompletableDeferred<Unit>>()
        var call = 0
        relay.on(Method.CHAT_AUTO_RESUME) { req ->
            val idx = ++call
            val decoded = req.decode(ChatAutoResumeRequest.serializer())
            val gate = CompletableDeferred<Unit>()
            gates2 += gate
            gate.await()
            if (idx == 2) throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "第二次失败")
            val out = limit.copy(autoResume = decoded.text?.let { AutoResume(it, resets.plusSeconds(60)) })
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(ChatAutoResumeResponse.serializer(), ChatAutoResumeResponse(out))
        }

        vm.setAutoResume(true)
        vm.setAutoResume(false)
        gates2[0].complete(Unit)
        val refreshed = limit.copy(text = "Updated limit copy", autoResume = null)
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", SessionState.Idle, limit = refreshed))
        gates2[1].complete(Unit)
        assertEquals(AutoResume("继续", resets.plusSeconds(60)), vm.state.value.limit?.autoResume)
        assertEquals("Updated limit copy", vm.state.value.limit?.text)
        assertEquals("第二次失败", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun autoResumeFailuresWhileTypingRollBackToConfirmedValue() = runTest(dispatcher) {
        val vm = viewModel()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }

        // Agent confirmed autoResume=null. Turn it on and edit the text before the save answers.
        vm.setAutoResume(true)
        vm.typedResume("接着改测试")
        // The first save fails before typing pauses, so the switch stays on for the next save.
        gates[0].complete(Unit)
        assertEquals("继续", vm.state.value.limit?.autoResume?.text)
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)
        assertEquals("接着改测试", relay.sent(Method.CHAT_AUTO_RESUME).last().decode(ChatAutoResumeRequest.serializer()).text)
        gates[1].complete(Unit)
        // Neither save reached the agent: the switch goes back to off.
        assertNull(vm.state.value.limit?.autoResume)
        assertEquals("保存失败", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun reopenedAutoResumeRollsBackToOldPageSuccess() = reopenedResumeFailure(newerPush = false)
    @Test fun reopenedAutoResumeRollsBackToNewerPush() = reopenedResumeFailure(newerPush = true)
    @Test fun reopenedAutoResumeIgnoresOldReceiptAfterNewerPush() = reopenedResumeFailure(newerPush = true, pushFirst = true)

    private fun reopenedResumeFailure(newerPush: Boolean, pushFirst: Boolean = false) = runTest(dispatcher) {
        val shared = ChatCache()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val saved = limit.copy(autoResume = AutoResume("继续", resets.plusSeconds(60)))
        relay.on(Method.CHAT_AUTO_RESUME) {
            first.await()
            ProtocolJson.encodeToJsonElement(ChatAutoResumeResponse.serializer(), ChatAutoResumeResponse(saved))
        }
        val store = ViewModelStore()
        pageIn(store, shared).setAutoResume(true)
        store.clear()
        val vm = viewModel(shared)
        relay.on(Method.CHAT_AUTO_RESUME) {
            second.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        vm.typedResume("新文字")
        vm.setAutoResume(true)
        val latest = if (newerPush) saved.copy(autoResume = AutoResume("另一台设备的文字", resets.plusSeconds(60))) else saved
        val push = { relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", limit = latest, rev = 2)) }
        if (newerPush && pushFirst) push()
        first.complete(Unit)
        if (newerPush && !pushFirst) push()
        assertEquals("新文字", vm.state.value.limit?.autoResume?.text)
        second.complete(Unit)
        assertEquals(latest, vm.state.value.limit)
    }

    @Test fun rejectedAutoResumeOnReopenedPageRollsBackToItsOwnRead() = runTest(dispatcher) {
        val cache = ChatCache()
        val store = ViewModelStore()
        relay.on(Method.CHAT_AUTO_RESUME) { withTimeout(10) { awaitCancellation() } }
        pageIn(store, cache).setAutoResume(true)
        store.clear()

        val read = limit.copy(autoResume = AutoResume("接着改测试", resets.plusSeconds(60)))
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(limit = read))
        val reopened = viewModel(cache)
        relay.fail(Method.CHAT_AUTO_RESUME, ErrorCode.INTERNAL, "保存失败")
        reopened.setAutoResume(false)
        assertNull(reopened.state.value.limit?.autoResume)
        testScheduler.advanceUntilIdle()
        assertEquals("保存失败", withTimeout(1_000) { reopened.messages.first() })
        assertEquals(read, reopened.state.value.limit)
    }

    @Test fun clearingDraftAfterDeferredFailureRestoresSwitchAndReportsOriginalReason() = runTest(dispatcher) {
        val vm = viewModel()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "会话没有停在用量限额上")
        }
        vm.setAutoResume(true)
        vm.typedResume("接着改测试")
        gate.complete(Unit)
        assertEquals("继续", vm.state.value.limit?.autoResume?.text)
        vm.typedResume("")
        testScheduler.advanceUntilIdle()
        assertEquals(1, relay.sent(Method.CHAT_AUTO_RESUME).size)
        assertNull(vm.state.value.limit?.autoResume)
        assertEquals("", vm.state.value.resumeText)
        assertEquals("会话没有停在用量限额上", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun failedAutoResumeOffShowsTheTextTheAgentWillSend() = failedAutoResumeOff(edited = false)
    @Test fun failedAutoResumeOffKeepsTheUsersEdit() = failedAutoResumeOff(edited = true)

    private fun failedAutoResumeOff(edited: Boolean) = runTest(dispatcher) {
        val on = limit.copy(autoResume = AutoResume("继续测试", resets.plusSeconds(60)))
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, limit = on))
        val vm = viewModel()
        assertEquals("继续测试", vm.state.value.resumeText)
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        if (edited) vm.typedResume("改过的文字")
        vm.setAutoResume(false)
        val changed = limit.copy(autoResume = AutoResume("只生成报告", resets.plusSeconds(60)))
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", limit = changed, rev = 2))
        assertNull(vm.state.value.limit?.autoResume)
        gate.complete(Unit)
        assertEquals(changed, vm.state.value.limit)
        assertEquals(if (edited) "改过的文字" else "只生成报告", vm.state.value.resumeText)
    }

    @Test fun clearingDraftAfterDeferredFailureUsesLatestConfirmedPush() = runTest(dispatcher) {
        val vm = viewModel()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        vm.setAutoResume(true)
        vm.typedResume("接着改测试")
        gate.complete(Unit)
        val saved = limit.copy(autoResume = AutoResume("另一台设备的文字", resets.plusSeconds(60)))
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", limit = saved, rev = 2))
        assertEquals("接着改测试", vm.state.value.resumeText)
        vm.typedResume("")
        assertEquals(saved, vm.state.value.limit)
        assertEquals("", vm.state.value.resumeText)
        assertEquals("保存失败", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun savedEditDiscardsDeferredFailureBeforeDraftIsCleared() = runTest(dispatcher) {
        val notices = mutableListOf<String>()
        val vm = viewModel(onNotice = { notices += it })
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        vm.setAutoResume(true)
        vm.typedResume("接着改测试")
        gate.complete(Unit)
        answerAutoResume("接着改测试")
        advanceTimeBy(DRAFT_SAVE_MILLIS + 1)
        vm.setForeground(false)
        vm.typedResume("")
        assertEquals("接着改测试", vm.state.value.limit?.autoResume?.text)
        assertTrue(notices.isEmpty())
    }

    @Test fun oldLimitSuccessCannotChangeRollbackForNewResetTime() = runTest(dispatcher) {
        val vm = viewModel()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            val saved = limit.copy(autoResume = AutoResume("继续", resets.plusSeconds(60)))
            ProtocolJson.encodeToJsonElement(ChatAutoResumeResponse.serializer(), ChatAutoResumeResponse(saved))
        }
        vm.setAutoResume(true)
        val later = limit.copy(resetsAt = resets.plusSeconds(86400))
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", SessionState.Idle, limit = later))
        relay.fail(Method.CHAT_AUTO_RESUME, ErrorCode.INTERNAL, "保存失败")
        vm.setAutoResume(true)
        assertEquals("继续", vm.state.value.limit?.autoResume?.text)
        gate.complete(Unit)
        assertEquals("保存失败", withTimeout(1_000) { vm.messages.first() })
        assertEquals(later, vm.state.value.limit)
    }

    @Test fun autoResumeFailureWhilePausedOnBackStackReportsViaNoticeAndRollsBack() = runTest(dispatcher) {
        val notices = mutableListOf<String>()
        val vm = viewModel(onNotice = { notices += it })
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_AUTO_RESUME) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }

        vm.setAutoResume(true)
        assertEquals("继续", vm.state.value.limit?.autoResume?.text)
        // Chat leaves foreground (e.g. terminal opened) while staying alive on the back stack.
        vm.setForeground(false)

        gate.complete(Unit)
        assertEquals(listOf("保存失败"), notices)
        assertNull(vm.state.value.limit?.autoResume)
    }
}
