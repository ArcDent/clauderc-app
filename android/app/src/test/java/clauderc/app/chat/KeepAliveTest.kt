package clauderc.app.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import clauderc.app.data.Fleet
import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.ChatKeepAliveRequest
import clauderc.app.protocol.ChatKeepAliveResponse
import clauderc.app.protocol.ChatOpenResponse
import clauderc.app.protocol.ChatStateEvent
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.KeepAlive
import clauderc.app.protocol.KeepAliveAttempt
import clauderc.app.protocol.KeepAliveEnd
import clauderc.app.protocol.KeepAliveMode
import clauderc.app.protocol.KeepAliveSkip
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionCache
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.components.CacheClock
import clauderc.app.ui.components.cacheFace
import clauderc.app.ui.components.keepAliveLeftPrefix
import clauderc.app.ui.components.keepAliveLeftValue
import clauderc.app.ui.components.keepAliveNote
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeepAliveTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher + Job())
    private val relay = FakeRelay()
    private val now = Instant.parse("2026-12-08T10:00:00Z")
    private val baseCache = SessionCache(expiresAt = now.plusSeconds(46 * 60), ttl = CacheTtl.OneHour)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mac-mini"))))
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, cache = baseCache))
    }

    @After fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun viewModel(
        cache: ChatCache = ChatCache(),
        fleet: Fleet = Fleet(relay, scope),
        onNotice: (String) -> Unit = {},
    ) = ChatViewModel(
        "m-1", "s-need", relay, fleet, scope,
        now = { now.toEpochMilli() }, compress = { it }, cache = cache, background = dispatcher, onNotice = onNotice,
    )

    private fun pageIn(
        store: ViewModelStore,
        cache: ChatCache = ChatCache(),
        fleet: Fleet = Fleet(relay, scope),
        onNotice: (String) -> Unit = {},
    ): ChatViewModel = ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = viewModel(cache, fleet, onNotice) as T
        },
    )[ChatViewModel::class.java]

    @Test fun keepAliveSendsModeWithDefaultLeadFiveAndOmitsLeadWhenOff() = runTest(dispatcher) {
        val vm = viewModel()
        assertEquals(baseCache, vm.state.value.cache)

        val serverOn = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, until = now.plusSeconds(3 * 3600)))
        relay.respond(Method.CHAT_KEEP_ALIVE, ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(serverOn))
        vm.setKeepAlive(KeepAliveMode.ThreeHours)
        assertEquals(
            ChatKeepAliveRequest("s-need", KeepAliveMode.ThreeHours, leadMinutes = 5),
            relay.sent(Method.CHAT_KEEP_ALIVE).single().decode(ChatKeepAliveRequest.serializer()),
        )
        assertEquals(serverOn, vm.state.value.cache)

        val serverLead = serverOn.copy(keepAlive = serverOn.keepAlive!!.copy(leadMinutes = 12))
        relay.respond(Method.CHAT_KEEP_ALIVE, ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(serverLead))
        vm.setKeepAlive(KeepAliveMode.ThreeHours, 12)
        assertEquals(
            ChatKeepAliveRequest("s-need", KeepAliveMode.ThreeHours, leadMinutes = 12),
            relay.sent(Method.CHAT_KEEP_ALIVE).last().decode(ChatKeepAliveRequest.serializer()),
        )
        assertEquals(12, vm.state.value.cache?.keepAlive?.leadMinutes)

        val serverOff = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.Off, 12))
        relay.respond(Method.CHAT_KEEP_ALIVE, ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(serverOff))
        vm.setKeepAlive(KeepAliveMode.Off)
        val offReq = relay.sent(Method.CHAT_KEEP_ALIVE).last().decode(ChatKeepAliveRequest.serializer())
        assertEquals(ChatKeepAliveRequest("s-need", KeepAliveMode.Off, leadMinutes = null), offReq)
        assertNull(offReq.leadMinutes)
        assertEquals(KeepAliveMode.Off, vm.state.value.cache?.keepAlive?.mode)
    }

    @Test fun rapidKeepAliveEditsDropStaleRepliesAndRollbackOnError() = runTest(dispatcher) {
        val vm = viewModel()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val sent = mutableListOf<ChatKeepAliveRequest>()
        relay.on(Method.CHAT_KEEP_ALIVE) { req ->
            val decoded = req.decode(ChatKeepAliveRequest.serializer())
            sent += decoded
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            val out = baseCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
        }

        vm.setKeepAlive(KeepAliveMode.OneHour, 5)
        vm.setKeepAlive(KeepAliveMode.EightHours, 8)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        assertEquals(8, vm.state.value.cache?.keepAlive?.leadMinutes)

        // First reply finishes late; optimistic 8h/8 stays untouched while the second request runs.
        gates[0].complete(Unit)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        assertEquals(2, sent.size)
        gates[1].complete(Unit)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        assertEquals(8, vm.state.value.cache?.keepAlive?.leadMinutes)

        // Agent error rolls back to the last confirmed cache and surfaces the agent's message.
        relay.fail(Method.CHAT_KEEP_ALIVE, ErrorCode.INVALID_PARAMS, "会话已经停止，不能自动续期")
        vm.setKeepAlive(KeepAliveMode.Always, 10)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        assertEquals(8, vm.state.value.cache?.keepAlive?.leadMinutes)
        assertEquals("会话已经停止，不能自动续期", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun cacheFollowsChatStateAndSessionsChangedEvents() = runTest(dispatcher) {
        val vm = viewModel()
        val fromState = baseCache.copy(
            expiresAt = now.plusSeconds(60 * 60),
            keepAlive = KeepAlive(KeepAliveMode.Always, 5, last = KeepAliveAttempt(now)),
        )
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", SessionState.Idle, cache = fromState))
        assertEquals(fromState, vm.state.value.cache)

        val fromList = fromState.copy(expiresAt = now.plusSeconds(55 * 60))
        val updatedList = sampleSessions.copy(sessions = sampleSessions.sessions.map { if (it.id == "s-need") it.copy(cache = fromList) else it })
        relay.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), updatedList)
        assertEquals(fromList, vm.state.value.cache)
    }

    @Test fun keepAliveNoteFormatsEveryRule() {
        val z = ZoneOffset.UTC
        val t = Instant.parse("2026-12-08T10:00:00Z")
        val exp = Instant.parse("2026-12-08T10:50:00Z")
        val c = SessionCache(exp, CacheTtl.OneHour)

        assertEquals("", keepAliveNote(c, t.toEpochMilli(), z))
        assertEquals("已关：时长到了", keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.Off, 5, ended = KeepAliveEnd.TimeUp)), t.toEpochMilli(), z))
        assertEquals("已关：会话已停止", keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.Off, 5, ended = KeepAliveEnd.Stopped)), t.toEpochMilli(), z))
        assertEquals("已关：卡在限额", keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.Off, 5, ended = KeepAliveEnd.Limit)), t.toEpochMilli(), z))

        assertEquals(
            "等下一条回复后开始",
            keepAliveNote(c.copy(expiresAt = t, keepAlive = KeepAlive(KeepAliveMode.Always, 5)), t.toEpochMilli(), z),
        )

        val skipAt = Instant.parse("2026-12-08T09:58:00Z")
        assertEquals(
            "上次 09:58 没发：电脑输入框有字",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, last = KeepAliveAttempt(skipAt, KeepAliveSkip.Input))), t.toEpochMilli(), z),
        )
        assertEquals(
            "上次 09:58 没发：5 小时用量超过 90%",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, last = KeepAliveAttempt(skipAt, KeepAliveSkip.Usage))), t.toEpochMilli(), z),
        )
        assertEquals(
            "上次 09:58 没发：有待确认或对话框",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, last = KeepAliveAttempt(skipAt, KeepAliveSkip.Blocked))), t.toEpochMilli(), z),
        )
        assertEquals(
            "上次 09:58 没发：没等到回答",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, last = KeepAliveAttempt(skipAt, KeepAliveSkip.Failed))), t.toEpochMilli(), z),
        )

        // Always mode omits "HH:MM 关".
        assertEquals(
            "下次 10:45",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.Always, 5)), t.toEpochMilli(), z),
        )
        // Next clamps to now when expiresAt - lead is already in the past.
        assertEquals(
            "上次 09:58 已续上 · 下次 10:00 · 13:00 关",
            keepAliveNote(
                c.copy(
                    expiresAt = Instant.parse("2026-12-08T10:03:00Z"),
                    keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 10, until = Instant.parse("2026-12-08T13:00:00Z"), last = KeepAliveAttempt(skipAt)),
                ),
                t.toEpochMilli(),
                z,
            ),
        )
        // Next is omitted when it is not earlier than until (after or equal).
        assertEquals(
            "上次 09:58 已续上 · 10:30 关",
            keepAliveNote(
                c.copy(
                    expiresAt = Instant.parse("2026-12-08T10:50:00Z"),
                    keepAlive = KeepAlive(KeepAliveMode.OneHour, 5, until = Instant.parse("2026-12-08T10:30:00Z"), last = KeepAliveAttempt(skipAt)),
                ),
                t.toEpochMilli(),
                z,
            ),
        )
        assertEquals(
            "10:45 关",
            keepAliveNote(
                c.copy(
                    expiresAt = Instant.parse("2026-12-08T10:50:00Z"),
                    keepAlive = KeepAlive(KeepAliveMode.OneHour, 5, until = Instant.parse("2026-12-08T10:45:00Z")),
                ),
                t.toEpochMilli(),
                z,
            ),
        )
    }

    @Test fun keepAliveTimeoutKeepsQueueAliveAndShowsTimeoutMessage() = runTest(dispatcher) {
        val vm = viewModel()
        var attempt = 0
        relay.on(Method.CHAT_KEEP_ALIVE) { req ->
            attempt++
            if (attempt == 1) {
                withTimeout(1) { awaitCancellation() }
            }
            val decoded = req.decode(ChatKeepAliveRequest.serializer())
            val out = baseCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
        }

        vm.setKeepAlive(KeepAliveMode.ThreeHours, 5)
        testScheduler.advanceUntilIdle()
        assertNull(vm.state.value.cache?.keepAlive)
        assertEquals("目标机没有回应，缓存自动续期的设置可能没保存", withTimeout(1_000) { vm.messages.first() })

        // Queue stays alive after timeout: a second edit still goes out and succeeds.
        vm.setKeepAlive(KeepAliveMode.EightHours, 7)
        testScheduler.advanceUntilIdle()
        assertEquals(2, relay.sent(Method.CHAT_KEEP_ALIVE).size)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        assertEquals(7, vm.state.value.cache?.keepAlive?.leadMinutes)
    }

    @Test fun keepAliveFailureRollsBackToLastConfirmedAndPreservesFreshCacheFields() = runTest(dispatcher) {
        val vm = viewModel()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var callIndex = 0
        relay.on(Method.CHAT_KEEP_ALIVE) { req ->
            val idx = ++callIndex
            val decoded = req.decode(ChatKeepAliveRequest.serializer())
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            if (idx == 2) throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
            val out = baseCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
        }

        // First edit (1h) starts; second edit (8h) queues behind it.
        vm.setKeepAlive(KeepAliveMode.OneHour, 5)
        vm.setKeepAlive(KeepAliveMode.EightHours, 10)
        // First succeeds: confirmedKeepAlive becomes 1h, UI stays at optimistic 8h.
        gates[0].complete(Unit)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)

        // Meanwhile chat.state pushes a newer expiresAt while the second edit is in flight.
        val refreshedExpires = now.plusSeconds(59 * 60)
        relay.event(
            Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(),
            ChatStateEvent("s-need", SessionState.Idle, cache = SessionCache(refreshedExpires, CacheTtl.OneHour)),
        )
        assertEquals(refreshedExpires, vm.state.value.cache?.expiresAt)

        // Second edit fails: rolls back keepAlive to first edit's 1h without overwriting refreshedExpires.
        gates[1].complete(Unit)
        assertEquals(KeepAliveMode.OneHour, vm.state.value.cache?.keepAlive?.mode)
        assertEquals(5, vm.state.value.cache?.keepAlive?.leadMinutes)
        assertEquals(refreshedExpires, vm.state.value.cache?.expiresAt)
        assertEquals("保存失败", withTimeout(1_000) { vm.messages.first() })

        // If cache is cleared while a failing request is in flight, rollback must not resurrect it.
        val clearGate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_KEEP_ALIVE) {
            clearGate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "已清空")
        }
        vm.setKeepAlive(KeepAliveMode.ThreeHours, 5)
        relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", SessionState.Idle, cache = null))
        assertNull(vm.state.value.cache)
        clearGate.complete(Unit)
        assertNull(vm.state.value.cache)
    }

    @Test fun rapidLeadStepAccumulatesDeltaInSingleFrame() = runTest(dispatcher) {
        val vm = viewModel()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        relay.on(Method.CHAT_KEEP_ALIVE) { req ->
            val decoded = req.decode(ChatKeepAliveRequest.serializer())
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            val out = baseCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
        }

        vm.setKeepAlive(KeepAliveMode.ThreeHours, 5)
        gates[0].complete(Unit)
        assertEquals(5, vm.state.value.cache?.keepAlive?.leadMinutes)

        // Two rapid "+" taps before the first reply returns accumulate +2 (5 -> 7).
        vm.stepKeepAliveLead(1)
        vm.stepKeepAliveLead(1)
        assertEquals(7, vm.state.value.cache?.keepAlive?.leadMinutes)
        gates[1].complete(Unit)
        gates[2].complete(Unit)

        val lastReq = relay.sent(Method.CHAT_KEEP_ALIVE).last().decode(ChatKeepAliveRequest.serializer())
        assertEquals(7, lastReq.leadMinutes)
        assertEquals(7, vm.state.value.cache?.keepAlive?.leadMinutes)
        assertFalse(vm.state.value.cache?.keepAlive?.mode == KeepAliveMode.Off)
    }

    @Test fun keepAliveLeftPrefixAndValueMatchAllThreeStates() {
        val t = now.toEpochMilli()
        val clock = CacheClock(t, t)
        val overMinute = SessionCache(now.plusSeconds(46 * 60), CacheTtl.OneHour)
        val underMinute = SessionCache(now.plusSeconds(35), CacheTtl.OneHour)
        val expired = SessionCache(now.minusSeconds(10), CacheTtl.OneHour)

        assertEquals("缓存还剩 ", keepAliveLeftPrefix(overMinute, clock))
        assertEquals("46 分钟", keepAliveLeftValue(overMinute, clock))

        assertEquals("缓存还剩", keepAliveLeftPrefix(underMinute, clock))
        assertEquals("不到 1 分钟", keepAliveLeftValue(underMinute, clock))

        assertEquals("缓存", keepAliveLeftPrefix(expired, clock))
        assertEquals("已过期", keepAliveLeftValue(expired, clock))
    }

    @Test fun keepAliveDrainsQueuedOffAfterPageClosedWithoutSuccessNotice() = runTest(dispatcher) {
        val chatCache = ChatCache()
        val fleet = Fleet(relay, scope)
        val notices = mutableListOf<String>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val sent = mutableListOf<ChatKeepAliveRequest>()
        relay.on(Method.CHAT_KEEP_ALIVE) { req ->
            val decoded = req.decode(ChatKeepAliveRequest.serializer())
            sent += decoded
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            val out = baseCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
        }

        val store = ViewModelStore()
        val vm = pageIn(store, chatCache, fleet, onNotice = { notices += it })
        vm.setKeepAlive(KeepAliveMode.OneHour)
        vm.setKeepAlive(KeepAliveMode.Off)
        store.clear()

        assertEquals(listOf(KeepAliveMode.OneHour), sent.map { it.mode })
        gates[0].complete(Unit)
        assertEquals(listOf(KeepAliveMode.OneHour, KeepAliveMode.Off), sent.map { it.mode })
        gates[1].complete(Unit)
        assertEquals(KeepAliveMode.Off, sent.last().mode)
        assertEquals(emptyList<String>(), notices)
    }

    @Test fun keepAliveFailureAfterPageClosedReportsViaNotice() = runTest(dispatcher) {
        val chatCache = ChatCache()
        val fleet = Fleet(relay, scope)
        val notices = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_KEEP_ALIVE) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INVALID_PARAMS, "会话已经停止，不能自动续期")
        }

        val store = ViewModelStore()
        val vm = pageIn(store, chatCache, fleet, onNotice = { notices += it })
        vm.setKeepAlive(KeepAliveMode.ThreeHours)
        store.clear()

        gate.complete(Unit)
        assertEquals(listOf("会话已经停止，不能自动续期"), notices)
    }

    @Test fun reopenedChatPageSharesKeepAliveQueueOrderAndFollowsAgentState() = runTest(dispatcher) {
        val chatCache = ChatCache()
        val fleet = Fleet(relay, scope)
        val notices = mutableListOf<String>()
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        val sent = mutableListOf<ChatKeepAliveRequest>()
        relay.on(Method.CHAT_KEEP_ALIVE) { req ->
            val decoded = req.decode(ChatKeepAliveRequest.serializer())
            sent += decoded
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            val out = baseCache.copy(keepAlive = KeepAlive(decoded.mode, decoded.leadMinutes ?: 5))
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(out))
        }

        val store1 = ViewModelStore()
        val vm1 = pageIn(store1, chatCache, fleet, onNotice = { notices += it })
        vm1.setKeepAlive(KeepAliveMode.OneHour)
        store1.clear()

        // Reopen while the first request is still in flight: UI reflects agent's pushed cache (no keepAlive yet).
        val store2 = ViewModelStore()
        val vm2 = pageIn(store2, chatCache, fleet, onNotice = { notices += it })
        assertNull(vm2.state.value.cache?.keepAlive)

        // Queue a new change from the reopened page: waits behind the first change on the same queue.
        vm2.setKeepAlive(KeepAliveMode.EightHours, 9)
        assertEquals(listOf(KeepAliveMode.OneHour), sent.map { it.mode })
        gates[0].complete(Unit)
        assertEquals(listOf(KeepAliveMode.OneHour, KeepAliveMode.EightHours), sent.map { it.mode })
        assertEquals(KeepAliveMode.EightHours, vm2.state.value.cache?.keepAlive?.mode)
        gates[1].complete(Unit)
        assertEquals(KeepAliveMode.EightHours, vm2.state.value.cache?.keepAlive?.mode)
        assertEquals(9, vm2.state.value.cache?.keepAlive?.leadMinutes)
        assertEquals(emptyList<String>(), notices)
        store2.clear()
    }

    @Test fun reopenedChatPageKeepsAgentStateWhenOldPageKeepAliveTimesOut() = runTest(dispatcher) {
        val chatCache = ChatCache()
        val fleet = Fleet(relay, scope)
        val notices = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_KEEP_ALIVE) {
            gate.await()
            withTimeout(1) { awaitCancellation() }
        }

        val store1 = ViewModelStore()
        val vm1 = pageIn(store1, chatCache, fleet, onNotice = { notices += it })
        vm1.setKeepAlive(KeepAliveMode.OneHour)
        store1.clear()

        // Reopen: agent reports a newer confirmed keep-alive state while vm1's call is still pending.
        val serverCache = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 8, until = now.plusSeconds(3 * 3600)))
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, cache = serverCache))
        val store2 = ViewModelStore()
        val vm2 = pageIn(store2, chatCache, fleet, onNotice = { notices += it })
        assertEquals(serverCache, vm2.state.value.cache)

        // vm1's request times out: vm2 shows the timeout message but keeps the agent's real state.
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals("目标机没有回应，缓存自动续期的设置可能没保存", withTimeout(1_000) { vm2.messages.first() })
        assertEquals(serverCache, vm2.state.value.cache)
        assertEquals(emptyList<String>(), notices)
        store2.clear()
    }

    @Test fun reopenedKeepAliveRollsBackToOldPageSuccess() = reopenedKeepAliveFailure(newerPush = false)
    @Test fun reopenedKeepAliveRollsBackToNewerPush() = reopenedKeepAliveFailure(newerPush = true)
    @Test fun reopenedKeepAliveIgnoresOldReceiptAfterNewerPush() = reopenedKeepAliveFailure(newerPush = true, pushFirst = true)

    private fun reopenedKeepAliveFailure(newerPush: Boolean, pushFirst: Boolean = false) = runTest(dispatcher) {
        val shared = ChatCache()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val saved = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.OneHour, 5))
        relay.on(Method.CHAT_KEEP_ALIVE) {
            first.await()
            ProtocolJson.encodeToJsonElement(ChatKeepAliveResponse.serializer(), ChatKeepAliveResponse(saved))
        }
        val store = ViewModelStore()
        pageIn(store, shared).setKeepAlive(KeepAliveMode.OneHour)
        store.clear()
        val vm = viewModel(shared)
        relay.on(Method.CHAT_KEEP_ALIVE) {
            second.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        vm.setKeepAlive(KeepAliveMode.EightHours)
        val latest = if (newerPush) saved.copy(keepAlive = KeepAlive(KeepAliveMode.OneHour, 8)) else saved
        val push = { relay.event(Method.CHAT_STATE, "m-1", ChatStateEvent.serializer(), ChatStateEvent("s-need", cache = latest, rev = 2)) }
        if (newerPush && pushFirst) push()
        first.complete(Unit)
        if (newerPush && !pushFirst) push()
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        second.complete(Unit)
        assertEquals(latest, vm.state.value.cache)
    }

    @Test fun rejectedKeepAliveBeforeOpenRollsBackToOpenSnapshot() = runTest(dispatcher) {
        val listCache = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.OneHour, 5))
        relay.respond(
            Method.SESSIONS_SUBSCRIBE, SessionList.serializer(),
            sampleSessions.copy(sessions = sampleSessions.sessions.map { if (it.id == "s-need") it.copy(cache = listCache) else it }),
        )
        val opened = CompletableDeferred<Unit>()
        val serverCache = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 8))
        relay.on(Method.CHAT_OPEN) {
            opened.await()
            ProtocolJson.encodeToJsonElement(ChatOpenResponse.serializer(), ChatOpenResponse(state = SessionState.Idle, cache = serverCache, rev = 5))
        }
        val rejected = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_KEEP_ALIVE) {
            rejected.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        val vm = viewModel()
        assertEquals(listCache, vm.state.value.cache)
        vm.setKeepAlive(KeepAliveMode.EightHours)
        opened.complete(Unit)
        assertEquals(KeepAliveMode.EightHours, vm.state.value.cache?.keepAlive?.mode)
        rejected.complete(Unit)
        assertEquals(serverCache, vm.state.value.cache)
    }

    @Test fun rejectedKeepAliveOnReopenedPageRollsBackToItsOwnRead() = runTest(dispatcher) {
        val cache = ChatCache()
        val store = ViewModelStore()
        relay.on(Method.CHAT_KEEP_ALIVE) { withTimeout(10) { awaitCancellation() } }
        pageIn(store, cache).setKeepAlive(KeepAliveMode.OneHour)
        store.clear()

        val serverCache = baseCache.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 8))
        relay.respond(Method.CHAT_OPEN, ChatOpenResponse.serializer(), ChatOpenResponse(cache = serverCache))
        val reopened = viewModel(cache)
        relay.fail(Method.CHAT_KEEP_ALIVE, ErrorCode.INTERNAL, "保存失败")
        reopened.setKeepAlive(KeepAliveMode.EightHours)
        assertEquals(KeepAliveMode.EightHours, reopened.state.value.cache?.keepAlive?.mode)
        testScheduler.advanceUntilIdle()
        assertEquals("保存失败", withTimeout(1_000) { reopened.messages.first() })
        assertEquals(serverCache, reopened.state.value.cache)
    }

    @Test fun keepAliveFailureWhilePausedOnBackStackReportsViaNoticeAndRollsBack() = runTest(dispatcher) {
        val notices = mutableListOf<String>()
        val vm = viewModel(onNotice = { notices += it })
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_KEEP_ALIVE) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INVALID_PARAMS, "会话已经停止，不能自动续期")
        }

        vm.setKeepAlive(KeepAliveMode.ThreeHours)
        assertEquals(KeepAliveMode.ThreeHours, vm.state.value.cache?.keepAlive?.mode)
        vm.setForeground(false)

        gate.complete(Unit)
        assertEquals(listOf("会话已经停止，不能自动续期"), notices)
        assertNull(vm.state.value.cache?.keepAlive)

        // Returning to foreground restores local page snackbar routing.
        vm.setForeground(true)
        val gate2 = CompletableDeferred<Unit>()
        relay.on(Method.CHAT_KEEP_ALIVE) {
            gate2.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INVALID_PARAMS, "再次失败")
        }
        vm.setKeepAlive(KeepAliveMode.OneHour)
        gate2.complete(Unit)
        assertEquals("再次失败", withTimeout(1_000) { vm.messages.first() })
        assertEquals(listOf("会话已经停止，不能自动续期"), notices)
    }

    @Test fun cacheFaceAndKeepAliveNoteWhileWorking() {
        val z = ZoneOffset.UTC
        val t = Instant.parse("2026-12-08T10:00:00Z")
        val clock = CacheClock(t.toEpochMilli(), t.toEpochMilli())
        val skipAt = Instant.parse("2026-12-08T09:58:00Z")
        val expiredSkipped = SessionCache(
            expiresAt = t.minusSeconds(60),
            ttl = CacheTtl.OneHour,
            keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, until = Instant.parse("2026-12-08T13:00:00Z"), last = KeepAliveAttempt(skipAt, KeepAliveSkip.Input)),
        )

        val barWorking = cacheFace(expiredSkipped, clock, forBar = true, working = true)
        assertTrue(barWorking.working)
        assertTrue(barWorking.keepAliveOn)
        assertFalse(barWorking.warn)
        assertFalse(barWorking.expired)
        assertEquals(1f, barWorking.share, 0f)
        assertEquals("", barWorking.text)
        assertEquals("Claude 工作中，回复结束后开始倒计时", barWorking.label)

        val barWorkingOff = cacheFace(SessionCache(t.plusSeconds(120), CacheTtl.OneHour), clock, forBar = true, working = true)
        assertTrue(barWorkingOff.working)
        assertFalse(barWorkingOff.keepAliveOn)
        assertFalse(barWorkingOff.warn)
        assertEquals(1f, barWorkingOff.share, 0f)
        assertEquals("", barWorkingOff.text)

        val rowFace = cacheFace(SessionCache(t.plusSeconds(20 * 60), CacheTtl.OneHour), clock, forBar = false, working = true)
        assertFalse(rowFace.working)
        assertEquals("20 分钟", rowFace.text)

        // Working keepAliveNote: off stays unchanged; on omits 「下次」 and 「等下一条回复后开始」.
        val c = SessionCache(t.plusSeconds(50 * 60), CacheTtl.OneHour)
        assertEquals("已关：时长到了", keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.Off, 5, ended = KeepAliveEnd.TimeUp)), t.toEpochMilli(), z, working = true))
        assertEquals("", keepAliveNote(c.copy(expiresAt = t, keepAlive = KeepAlive(KeepAliveMode.Always, 5)), t.toEpochMilli(), z, working = true))
        assertEquals(
            "13:00 关",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, until = Instant.parse("2026-12-08T13:00:00Z"))), t.toEpochMilli(), z, working = true),
        )
        assertEquals(
            "上次 09:58 已续上 · 13:00 关",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.ThreeHours, 5, until = Instant.parse("2026-12-08T13:00:00Z"), last = KeepAliveAttempt(skipAt))), t.toEpochMilli(), z, working = true),
        )
        assertEquals(
            "上次 09:58 没发：电脑输入框有字 · 13:00 关",
            keepAliveNote(expiredSkipped, t.toEpochMilli(), z, working = true),
        )
        assertEquals(
            "上次 09:58 没发：5 小时用量超过 90%",
            keepAliveNote(c.copy(keepAlive = KeepAlive(KeepAliveMode.Always, 5, last = KeepAliveAttempt(skipAt, KeepAliveSkip.Usage))), t.toEpochMilli(), z, working = true),
        )
    }

    @Test fun keepAliveErrorMessagesUseNewName() = runTest(dispatcher) {
        val vm = viewModel()
        relay.fail(Method.CHAT_KEEP_ALIVE, ErrorCode.UNKNOWN_METHOD, "")
        vm.setKeepAlive(KeepAliveMode.OneHour)
        assertEquals("这台目标机的程序还不支持缓存自动续期", withTimeout(1_000) { vm.messages.first() })

        relay.fail(Method.CHAT_KEEP_ALIVE, ErrorCode.INTERNAL, "")
        vm.setKeepAlive(KeepAliveMode.OneHour)
        assertEquals("设置缓存自动续期失败", withTimeout(1_000) { vm.messages.first() })

        relay.on(Method.CHAT_KEEP_ALIVE) { throw IllegalStateException("断开了") }
        vm.setKeepAlive(KeepAliveMode.OneHour)
        assertEquals("设置缓存自动续期失败：断开了", withTimeout(1_000) { vm.messages.first() })
    }
}
