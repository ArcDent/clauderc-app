package clauderc.app.sessions

import clauderc.app.data.Fleet
import clauderc.app.net.RemoteException
import clauderc.app.protocol.Account
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.Machine
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.UsageStale
import clauderc.app.protocol.UsageWindow
import clauderc.app.protocol.Warmup
import clauderc.app.protocol.WarmupFailure
import clauderc.app.protocol.WarmupOutcome
import clauderc.app.protocol.WarmupResult
import clauderc.app.protocol.WarmupSetRequest
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleSessions
import clauderc.app.ui.components.WarmupUiState
import clauderc.app.ui.components.warmupNote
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WarmupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher + Job())
    private val relay = FakeRelay()
    private val account1 = Account("acc-1", "lin@example.com", "Max 5x")
    private val account2 = Account("acc-2", "ops@example.com", "Pro")
    private val lastOk = WarmupResult(Instant.parse("2026-12-08T22:41:00Z"), WarmupOutcome.Sent)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
    }

    @After fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun sameAccountSecondMachineBlocksToggleWithoutSendingWarmupSet() = runTest(dispatcher) {
        relay.respond(
            Method.MACHINES_LIST,
            MachinesListResponse.serializer(),
            MachinesListResponse(
                listOf(
                    machine("m-1", "工作室 Mac mini", online = true),
                    machine("m-2", "MacBook Pro", online = true),
                    machine("m-3", "dev-linux", online = false),
                    machine("m-4", "other-acc", online = true),
                ),
            ),
        )
        relay.on(Method.USAGE_GET) { req ->
            val acc = if (req.machine == "m-4") account2 else account1
            ProtocolJson.encodeToJsonElement(
                UsageResponse.serializer(),
                UsageResponse(available = true, fiveHour = UsageWindow(62.0), sevenDay = UsageWindow(71.0), account = acc),
            )
        }
        relay.on(Method.WARMUP_GET) { req ->
            val w = if (req.machine == "m-1") Warmup(weekly = false, fiveHour = true, last = lastOk) else Warmup(weekly = false, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm2 = SessionsViewModel("m-2", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm2.state.first { it.usage?.account == account1 } }
        vm2.openUsage()
        withTimeout(2_000) { vm2.state.first { it.warmup.peerMachineName == "工作室 Mac mini" } }

        // Only m-2 and same-account online peer m-1 received warmup.get (not offline m-3, not different-account m-4).
        assertEquals(setOf("m-1", "m-2"), relay.sent(Method.WARMUP_GET).map { it.machine }.toSet())
        assertTrue(vm2.state.value.warmup.away)
        assertTrue(vm2.state.value.warmup.fiveHour)
        assertFalse(vm2.state.value.warmup.weekly)

        // Trying to toggle on m-2 sends no warmup.set and surfaces the peer toast.
        vm2.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("已在 工作室 Mac mini 开着", withTimeout(1_000) { vm2.messages.first() })
    }

    @Test fun warmupSwitchSendsOnlyWithBothFlagsAndRollsBackOnError() = runTest(dispatcher) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        relay.respond(Method.WARMUP_GET, Warmup.serializer(), Warmup(weekly = false, fiveHour = true, last = lastOk))

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local != null } }

        val updated = Warmup(weekly = true, fiveHour = true, last = lastOk)
        relay.respond(Method.WARMUP_SET, Warmup.serializer(), updated)
        vm.toggleWarmupWeekly()
        assertEquals(
            WarmupSetRequest(weekly = true, fiveHour = true, only = "weekly"),
            relay.sent(Method.WARMUP_SET).single().decode(WarmupSetRequest.serializer()),
        )
        assertEquals(updated, vm.state.value.warmup.local)

        relay.fail(Method.WARMUP_SET, ErrorCode.INTERNAL, "无法保存预热设置")
        vm.toggleWarmupFiveHour()
        assertEquals(
            WarmupSetRequest(weekly = true, fiveHour = false, only = "fiveHour"),
            relay.sent(Method.WARMUP_SET).last().decode(WarmupSetRequest.serializer()),
        )
        assertEquals(updated, vm.state.value.warmup.local)
        assertEquals("无法保存预热设置", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun warmupTimeoutKeepsQueueAliveAndRefreshUsageTimeoutShowsFailure() = runTest(dispatcher) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        val initial = Warmup(weekly = false, fiveHour = false)
        relay.respond(Method.WARMUP_GET, Warmup.serializer(), initial)

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local == initial } }

        var attempt = 0
        relay.on(Method.WARMUP_SET) { req ->
            attempt++
            if (attempt == 1) withTimeout(1) { awaitCancellation() }
            val decoded = req.decode(WarmupSetRequest.serializer())
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), Warmup(decoded.weekly, decoded.fiveHour))
        }

        vm.toggleWarmupWeekly()
        testScheduler.advanceUntilIdle()
        assertEquals(initial, vm.state.value.warmup.local)
        assertEquals(1, relay.sent(Method.WARMUP_GET).size)
        assertEquals("目标机没有回应，预热设置可能没保存", withTimeout(1_000) { vm.messages.first() })

        // Queue stays alive after timeout: second toggle still goes out and succeeds.
        vm.toggleWarmupFiveHour()
        testScheduler.advanceUntilIdle()
        assertEquals(2, relay.sent(Method.WARMUP_SET).size)
        assertEquals(Warmup(weekly = false, fiveHour = true), vm.state.value.warmup.local)

        // refreshUsage timeout emits 「刷新用量失败」 instead of cancelling silently.
        relay.on(Method.USAGE_GET) { withTimeout(1) { awaitCancellation() } }
        vm.refreshUsage()
        testScheduler.advanceUntilIdle()
        assertEquals("刷新用量失败", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun warmupFirstSucceedsSecondFailsRollsBackToFirstConfirmed() = runTest(dispatcher) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        relay.respond(Method.WARMUP_GET, Warmup.serializer(), Warmup(weekly = false, fiveHour = false))

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local != null } }

        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var call = 0
        relay.on(Method.WARMUP_SET) { req ->
            val idx = ++call
            val decoded = req.decode(WarmupSetRequest.serializer())
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            if (idx == 2) throw RemoteException(ErrorCode.INTERNAL, "第二次失败")
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), Warmup(decoded.weekly, decoded.fiveHour))
        }

        // Tap weekly then fiveHour before first finishes.
        vm.toggleWarmupWeekly()
        vm.toggleWarmupFiveHour()
        assertEquals(Warmup(weekly = true, fiveHour = true), vm.state.value.warmup.local)

        // First succeeds (weekly=true, fiveHour=false); second fails -> rolls back to first confirmed value.
        gates[0].complete(Unit)
        assertEquals(Warmup(weekly = true, fiveHour = true), vm.state.value.warmup.local)
        gates[1].complete(Unit)
        assertEquals(Warmup(weekly = true, fiveHour = false), vm.state.value.warmup.local)
        assertEquals("第二次失败", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun rapidWarmupTogglesInSingleFrameSendBothEnabled() = runTest(dispatcher) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        relay.respond(Method.WARMUP_GET, Warmup.serializer(), Warmup(weekly = false, fiveHour = false))

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local != null } }

        val gates = mutableListOf<CompletableDeferred<Unit>>()
        relay.on(Method.WARMUP_SET) { req ->
            val decoded = req.decode(WarmupSetRequest.serializer())
            val gate = CompletableDeferred<Unit>()
            gates += gate
            gate.await()
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), Warmup(decoded.weekly, decoded.fiveHour))
        }

        // Toggle both switches in the same frame before any reply arrives.
        vm.toggleWarmupWeekly()
        vm.toggleWarmupFiveHour()
        assertEquals(Warmup(weekly = true, fiveHour = true), vm.state.value.warmup.local)

        gates[0].complete(Unit)
        gates[1].complete(Unit)
        assertEquals(
            WarmupSetRequest(weekly = true, fiveHour = true, only = "fiveHour"),
            relay.sent(Method.WARMUP_SET).last().decode(WarmupSetRequest.serializer()),
        )
        assertEquals(Warmup(weekly = true, fiveHour = true), vm.state.value.warmup.local)
    }

    @Test fun queuedWarmupEditIsNotReplacedByAnEditToTheOtherSwitch() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(false, false))
        val gate = CompletableDeferred<Unit>()
        var saved = Warmup(false, true)
        relay.on(Method.WARMUP_SET) { req ->
            val edit = req.decode(WarmupSetRequest.serializer())
            gate.await()
            saved = if (edit.only == "weekly") saved.copy(weekly = edit.weekly) else saved.copy(fiveHour = edit.fiveHour)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), saved)
        }
        vm.toggleWarmupWeekly()
        vm.toggleWarmupFiveHour()
        vm.toggleWarmupWeekly()
        gate.complete(Unit)
        assertEquals(listOf("weekly", "fiveHour", "weekly"), relay.sent(Method.WARMUP_SET).map { it.decode(WarmupSetRequest.serializer()).only })
        assertEquals(Warmup(false, false), vm.state.value.warmup.local)
    }

    @Test fun loadingBlocksToggleAndNeverSendsWithUnloadedLocal() = runTest(dispatcher) {
        relay.respond(
            Method.MACHINES_LIST,
            MachinesListResponse.serializer(),
            MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "MacBook Pro"))),
        )
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        val ownGate = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_GET) { req ->
            if (req.machine == "m-1") ownGate.await()
            val w = if (req.machine == "m-1") Warmup(weekly = false, fiveHour = true) else Warmup(weekly = false, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }

        // Open panel while own warmup.get is still in flight: tapping must NOT send warmup.set or wipe fiveHour.
        vm.openUsage()
        vm.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("正在读取预热设置", withTimeout(1_000) { vm.messages.first() })

        // Complete initial load -> now local has fiveHour = true.
        ownGate.complete(Unit)
        withTimeout(2_000) { vm.state.first { it.warmup.local?.fiveHour == true } }

        // Trigger a second load (e.g. peer comes online) that stays pending while we turn OFF fiveHour.
        val peerGate = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_GET) { req ->
            if (req.machine == "m-2") peerGate.await()
            val w = if (req.machine == "m-1") Warmup(weekly = false, fiveHour = true) else Warmup(weekly = true, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }
        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(weekly = false, fiveHour = false))
        vm.openUsage()
        // Turning OFF during Loading is allowed; turning ON is blocked.
        vm.toggleWarmupWeekly()
        assertEquals("正在读取预热设置", withTimeout(1_000) { vm.messages.first() })
        vm.toggleWarmupFiveHour()
        assertEquals(WarmupSetRequest(weekly = false, fiveHour = false, only = "fiveHour"), relay.sent(Method.WARMUP_SET).single().decode(WarmupSetRequest.serializer()))

        // When the in-flight load finishes, it must NOT overwrite local with stale own (fiveHour=true),
        // while still updating the peer check result (MacBook Pro active).
        peerGate.complete(Unit)
        withTimeout(2_000) { vm.state.first { it.warmup.peerMachineName == "MacBook Pro" } }
        assertEquals(Warmup(weekly = false, fiveHour = false), vm.state.value.warmup.local)
    }

    @Test fun loadFailureBlocksEnablingButAllowsDisablingAndRefreshRetries() = runTest(dispatcher) {
        relay.respond(
            Method.MACHINES_LIST,
            MachinesListResponse.serializer(),
            MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "MacBook Pro"))),
        )
        var failPeerUsage = true
        var peerUsageCalls = 0
        relay.on(Method.USAGE_GET) { req ->
            if (req.machine == "m-2") {
                peerUsageCalls++
                if (failPeerUsage) throw RemoteException(ErrorCode.INTERNAL, "peer usage failed")
            }
            ProtocolJson.encodeToJsonElement(
                UsageResponse.serializer(),
                UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
            )
        }
        relay.on(Method.WARMUP_GET) { req ->
            val w = if (req.machine == "m-1") Warmup(weekly = false, fiveHour = true) else Warmup(weekly = false, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local?.fiveHour == true } }
        assertEquals(1, peerUsageCalls)

        // Peer usage.get failed -> enabling weekly is blocked, no request sent.
        vm.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("没能读到预热设置，稍后再试", withTimeout(1_000) { vm.messages.first() })

        // Disabling fiveHour is still allowed and sends warmup.set.
        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(weekly = false, fiveHour = false))
        vm.toggleWarmupFiveHour()
        assertEquals(WarmupSetRequest(weekly = false, fiveHour = false, only = "fiveHour"), relay.sent(Method.WARMUP_SET).single().decode(WarmupSetRequest.serializer()))

        // Retry the peer read on refresh; once it succeeds, enabling works.
        failPeerUsage = false
        relay.respond(Method.WARMUP_GET, Warmup.serializer(), Warmup(weekly = false, fiveHour = false))
        vm.refreshUsage()
        assertEquals("已刷新用量", withTimeout(1_000) { vm.messages.first() })
        assertEquals(2, peerUsageCalls)

        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(weekly = true, fiveHour = false))
        vm.toggleWarmupWeekly()
        assertEquals(WarmupSetRequest(weekly = true, fiveHour = false, only = "weekly"), relay.sent(Method.WARMUP_SET).last().decode(WarmupSetRequest.serializer()))
    }

    @Test fun onlineMachineChangeReloadsWhileOpenAndOfflineMachineBlocksToggle() = runTest(dispatcher) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        val peerUsageGate = CompletableDeferred<Unit>()
        relay.on(Method.USAGE_GET) { req ->
            if (req.machine == "m-2") peerUsageGate.await()
            ProtocolJson.encodeToJsonElement(
                UsageResponse.serializer(),
                UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
            )
        }
        relay.on(Method.WARMUP_GET) { req ->
            val w = if (req.machine == "m-2") Warmup(weekly = true, fiveHour = false) else Warmup(weekly = false, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local != null } }

        // While panel is open, m-2 comes online -> triggers reload (Loading state blocks enabling).
        relay.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-2", "MacBook Pro", online = true))
        vm.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("正在读取预热设置", withTimeout(1_000) { vm.messages.first() })

        peerUsageGate.complete(Unit)
        withTimeout(2_000) { vm.state.first { it.warmup.peerMachineName == "MacBook Pro" } }

        // When current machine goes offline, toggling says 「目标机不在线」 and sends nothing.
        relay.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-1", "工作室 Mac mini", online = false))
        vm.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("目标机不在线", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun peerLockWithoutLastDoesNotBorrowLocalLast() {
        val z = ZoneOffset.UTC
        val state = WarmupUiState(
            local = Warmup(weekly = false, fiveHour = false, last = lastOk),
            peerMachineName = "工作室 Mac mini",
            peerWarmup = Warmup(weekly = false, fiveHour = true, last = null),
        )
        assertNull(state.last)
        assertEquals("在 工作室 Mac mini 上开着", warmupNote(state.peerMachineName, state.last, z))
    }

    @Test fun warmupNoteFormatsEveryCase() {
        val z = ZoneOffset.UTC
        val at = Instant.parse("2026-12-08T22:41:00Z")

        assertEquals("", warmupNote(null, null, z))
        assertEquals("在 工作室 Mac mini 上开着", warmupNote("工作室 Mac mini", null, z))
        assertEquals("上次 22:41 成功", warmupNote(null, WarmupResult(at, WarmupOutcome.Sent), z))
        assertEquals("上次 22:41 没发：新窗口已有用量", warmupNote(null, WarmupResult(at, WarmupOutcome.Skipped), z))
        assertEquals("上次 22:41 失败：2 分钟没结束", warmupNote(null, WarmupResult(at, WarmupOutcome.Failed, WarmupFailure.Timeout), z))
        assertEquals("上次 22:41 失败：claude 出错", warmupNote(null, WarmupResult(at, WarmupOutcome.Failed, WarmupFailure.Error), z))
        assertEquals(
            "在 工作室 Mac mini 上开着 · 上次 22:41 成功",
            warmupNote("工作室 Mac mini", WarmupResult(at, WarmupOutcome.Sent), z),
        )
    }

    private fun panelWithPeer(
        peerUsage: () -> UsageResponse, peerWarmup: Warmup, localWarmup: Warmup = Warmup(false, true), localAccount: Account = account1,
    ): SessionsViewModel {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "mini"), machine("m-2", "pro"))))
        relay.on(Method.USAGE_GET) { req ->
            val usage = if (req.machine == "m-1") UsageResponse(available = true, account = localAccount) else peerUsage()
            ProtocolJson.encodeToJsonElement(UsageResponse.serializer(), usage)
        }
        relay.on(Method.WARMUP_GET) { req ->
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), if (req.machine == "m-1") localWarmup else peerWarmup)
        }
        return SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope)).also { it.openUsage() }
    }

    @Test fun failedWeeklyDisableRollsBackOnlyWeeklyAndReportsBeforeFiveHourSettles() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(false, false), localWarmup = Warmup(true, true))
        val weekly = CompletableDeferred<Unit>()
        val fiveHour = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_SET) { req ->
            if (req.decode(WarmupSetRequest.serializer()).only == "weekly") {
                weekly.await()
                throw RemoteException(ErrorCode.INTERNAL, "保存失败")
            }
            fiveHour.await()
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), Warmup(true, false))
        }
        vm.toggleWarmupWeekly()
        vm.toggleWarmupFiveHour()
        assertEquals(Warmup(false, false), vm.state.value.warmup.local)
        weekly.complete(Unit)
        assertEquals(Warmup(true, false), vm.state.value.warmup.local)
        assertEquals("保存失败", withTimeout(1_000) { vm.messages.first() })
        fiveHour.complete(Unit)
        assertEquals(Warmup(true, false), vm.state.value.warmup.local)
    }

    @Test fun blankPeerIdWithActiveWarmupBlocksEnable() = blankIdBlocksEnable(account1, account2.copy(id = ""))
    @Test fun blankLocalIdWithActivePeerBlocksEnable() = blankIdBlocksEnable(account1.copy(id = "  "), account2)

    private fun blankIdBlocksEnable(local: Account, peer: Account) = runTest(dispatcher) {
        var peerUsage = UsageResponse()
        val vm = panelWithPeer({ peerUsage }, Warmup(true, false), localAccount = local)
        peerUsage = UsageResponse(available = true, account = peer)
        vm.toggleWarmupWeekly()
        assertEquals(1, relay.sent(Method.WARMUP_GET).count { it.machine == "m-2" })
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("没能读到预热设置，稍后再试", withTimeout(1_000) { vm.messages.first() })
    }

    @Test fun onlyEnableChecksReadFreshUsageAndAllowLoggedOutPeer() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(true, true))
        vm.refreshUsage()
        val before = relay.sent(Method.USAGE_GET)
        assertEquals(setOf("m-1", "m-2"), before.map { it.machine }.toSet())
        assertTrue(before.all { it.body.toString() == "{}" })

        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(true, true))
        vm.toggleWarmupWeekly()
        val checks = relay.sent(Method.USAGE_GET).drop(before.size)
        assertEquals(listOf("m-1", "m-2"), checks.map { it.machine })
        assertTrue(checks.all { it.body == ProtocolJson.parseToJsonElement("""{"fresh":true}""") })
        assertTrue(relay.sent(Method.WARMUP_GET).none { it.machine == "m-2" })
        assertEquals(1, relay.sent(Method.WARMUP_SET).size)
    }

    @Test fun unidentifiedStalePeerWithWarmupBlocksEnableButNotDisable() = runTest(dispatcher) {
        var peerUsage = UsageResponse()
        val vm = panelWithPeer({ peerUsage }, Warmup(false, true))
        peerUsage = UsageResponse(stale = UsageStale.Failed)
        vm.toggleWarmupWeekly()
        assertEquals("没能读到预热设置，稍后再试", withTimeout(1_000) { vm.messages.first() })
        assertEquals(1, relay.sent(Method.WARMUP_GET).count { it.machine == "m-2" })
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(false, false))
        vm.toggleWarmupFiveHour()
        assertEquals(WarmupSetRequest(false, false, "fiveHour"), relay.sent(Method.WARMUP_SET).single().decode(WarmupSetRequest.serializer()))
    }

    @Test fun unidentifiedStalePeerWithBothSwitchesOffAllowsEnable() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse(stale = UsageStale.Failed) }, Warmup(false, false))
        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(true, true))
        vm.toggleWarmupWeekly()
        assertEquals(2, relay.sent(Method.WARMUP_GET).count { it.machine == "m-2" })
        assertEquals(1, relay.sent(Method.WARMUP_SET).size)
    }

    @Test fun peerEnabledAfterOpenBlocksSecondMachineEnable() = runTest(dispatcher) {
        relay.respond(
            Method.MACHINES_LIST,
            MachinesListResponse.serializer(),
            MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini", online = true), machine("m-2", "MacBook Pro", online = true))),
        )
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        var m1Warmup = Warmup(weekly = false, fiveHour = false)
        relay.on(Method.WARMUP_GET) { req ->
            val w = if (req.machine == "m-1") m1Warmup else Warmup(weekly = false, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm2 = SessionsViewModel("m-2", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm2.state.first { it.usage?.account == account1 } }
        vm2.openUsage()
        withTimeout(2_000) { vm2.state.first { it.warmup.local != null } }
        assertNull(vm2.state.value.warmup.peerMachineName)

        // Another phone turns on warmup on m-1 while m-2's sheet is still open.
        m1Warmup = Warmup(weekly = true, fiveHour = false)
        vm2.toggleWarmupWeekly()

        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("已在 工作室 Mac mini 开着", withTimeout(1_000) { vm2.messages.first() })
        assertEquals("工作室 Mac mini", vm2.state.value.warmup.peerMachineName)
        assertEquals(Warmup(weekly = false, fiveHour = false), vm2.state.value.warmup.local)
    }

    @Test fun accountSwitchOnHostRechecksPeersAndFailedRefreshBlocksEnable() = runTest(dispatcher) {
        relay.respond(
            Method.MACHINES_LIST,
            MachinesListResponse.serializer(),
            MachinesListResponse(
                listOf(
                    machine("m-1", "工作室 Mac mini", online = true),
                    machine("m-2", "MacBook Pro", online = true),
                    machine("m-4", "other-acc", online = true),
                ),
            ),
        )
        var m2Account = account1
        var refreshGate: CompletableDeferred<Unit>? = null
        var failM2Usage = false
        relay.on(Method.USAGE_GET) { req ->
            if (req.machine == "m-2") {
                refreshGate?.await()
                if (failM2Usage) throw RemoteException(ErrorCode.INTERNAL, "usage failed")
            }
            val acc = when (req.machine) {
                "m-2" -> m2Account
                "m-4" -> account2
                else -> account1
            }
            ProtocolJson.encodeToJsonElement(
                UsageResponse.serializer(),
                UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = acc),
            )
        }
        relay.on(Method.WARMUP_GET) { req ->
            val w = if (req.machine == "m-4") Warmup(weekly = false, fiveHour = true) else Warmup(weekly = false, fiveHour = false)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm2 = SessionsViewModel("m-2", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm2.state.first { it.usage?.account == account1 } }
        vm2.openUsage()
        withTimeout(2_000) { vm2.state.first { it.warmup.local != null } }
        assertNull(vm2.state.value.warmup.peerMachineName)

        // Close panel, host switches to account2 (where m-4 already has warmup on), then reopen.
        vm2.closeUsage()
        m2Account = account2
        vm2.openUsage()
        withTimeout(2_000) { vm2.state.first { it.usage?.account == account2 && it.warmup.peerMachineName == "other-acc" } }
        vm2.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("已在 other-acc 开着", withTimeout(1_000) { vm2.messages.first() })

        // Switch back to account1 so m-2 is Ready and unlocked, then start a failing refresh.
        m2Account = account1
        vm2.openUsage()
        withTimeout(2_000) { vm2.state.first { it.usage?.account == account1 && it.warmup.peerMachineName == null } }

        val gate = CompletableDeferred<Unit>()
        refreshGate = gate
        failM2Usage = true
        vm2.refreshUsage()

        // While refresh is still loading, enabling is blocked with loading message.
        vm2.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("正在读取预热设置", withTimeout(1_000) { vm2.messages.first() })

        // Refresh fails -> old Ready result is invalidated and enabling stays blocked.
        gate.complete(Unit)
        assertEquals("usage failed", withTimeout(1_000) { vm2.messages.first() })
        vm2.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("没能读到预热设置，稍后再试", withTimeout(1_000) { vm2.messages.first() })
    }

    @Test fun timeoutAfterPanelReopensRereadsSavedWarmupOnce() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(false, false))
        val saved = Warmup(true, true)
        relay.on(Method.WARMUP_SET) {
            relay.respond(Method.WARMUP_GET, Warmup.serializer(), saved)
            withTimeout(10) { awaitCancellation() }
        }
        vm.toggleWarmupWeekly()
        vm.closeUsage()
        vm.openUsage()
        assertEquals(2, relay.sent(Method.WARMUP_GET).size)
        val usageReads = relay.sent(Method.USAGE_GET).size
        testScheduler.advanceUntilIdle()
        assertEquals(3, relay.sent(Method.WARMUP_GET).size)
        assertEquals(usageReads, relay.sent(Method.USAGE_GET).size)
        assertEquals(saved, vm.state.value.warmup.local)
        assertEquals("目标机没有回应，预热设置可能没保存", withTimeout(1_000) { vm.messages.first() })

        relay.fail(Method.WARMUP_SET, ErrorCode.INTERNAL, "保存失败")
        vm.toggleWarmupFiveHour()
        assertEquals(saved, vm.state.value.warmup.local)
        assertEquals(3, relay.sent(Method.WARMUP_GET).size)
    }

    @Test fun interruptedWarmupReadRetriesAfterNewWriteFails() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(false, false))
        val saved = Warmup(true, true)
        relay.on(Method.WARMUP_SET) { withTimeout(10) { awaitCancellation() } }
        vm.toggleWarmupWeekly()
        relay.respond(Method.WARMUP_GET, Warmup.serializer(), saved)
        vm.openUsage()
        val read = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_GET) {
            read.await()
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), saved)
        }
        testScheduler.advanceUntilIdle()
        assertEquals(3, relay.sent(Method.WARMUP_GET).size)
        val write = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_SET) {
            write.await()
            throw RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        vm.toggleWarmupFiveHour()
        read.complete(Unit)
        assertEquals(Warmup(false, false), vm.state.value.warmup.local)
        assertEquals(3, relay.sent(Method.WARMUP_GET).size)
        write.complete(Unit)
        assertEquals(4, relay.sent(Method.WARMUP_GET).size)
        assertEquals(saved, vm.state.value.warmup.local)
    }

    @Test fun earlierWarmupSuccessKeepsRereadForLaterTimeout() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(false, false), localWarmup = Warmup(true, true))
        var target = Warmup(true, true)
        relay.on(Method.WARMUP_GET) { req ->
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), if (req.machine == "m-1") target else Warmup(false, false))
        }
        val weekly = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_SET) { req ->
            if (req.decode(WarmupSetRequest.serializer()).only == "weekly") {
                weekly.await()
                target = Warmup(false, true)
                ProtocolJson.encodeToJsonElement(Warmup.serializer(), target)
            } else {
                // Saved on the machine, but the reply never arrives.
                target = Warmup(false, false)
                withTimeout(10) { awaitCancellation() }
            }
        }
        vm.toggleWarmupWeekly()
        vm.toggleWarmupFiveHour()
        vm.closeUsage()
        vm.openUsage()
        val localReads = relay.sent(Method.WARMUP_GET).count { it.machine == "m-1" }
        weekly.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(localReads + 1, relay.sent(Method.WARMUP_GET).count { it.machine == "m-1" })
        assertEquals(Warmup(false, false), vm.state.value.warmup.local)
    }

    @Test fun timeoutWithDiscardedReadWaitsForNewerQueuedWrite() = runTest(dispatcher) {
        val vm = panelWithPeer({ UsageResponse() }, Warmup(false, false))
        val saved = Warmup(true, true)
        relay.on(Method.WARMUP_SET) {
            relay.respond(Method.WARMUP_GET, Warmup.serializer(), saved)
            withTimeout(10) { awaitCancellation() }
        }
        vm.toggleWarmupWeekly()
        vm.openUsage()
        val gate = CompletableDeferred<Unit>()
        relay.on(Method.WARMUP_SET) {
            gate.await()
            throw RemoteException(ErrorCode.INTERNAL, "保存失败")
        }
        vm.toggleWarmupFiveHour()
        testScheduler.advanceUntilIdle()
        assertEquals(2, relay.sent(Method.WARMUP_SET).size)
        assertEquals(2, relay.sent(Method.WARMUP_GET).size)
        gate.complete(Unit)
        assertEquals(3, relay.sent(Method.WARMUP_GET).size)
        assertEquals(saved, vm.state.value.warmup.local)
    }

    @Test fun inFlightWarmupSetIsNotOverwrittenByLateReload() = runTest(dispatcher) {
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(40.0), account = account1),
        )
        var getGate: CompletableDeferred<Unit>? = null
        relay.on(Method.WARMUP_GET) {
            getGate?.await()
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), Warmup(weekly = false, fiveHour = false))
        }

        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm.state.first { it.usage?.account == account1 } }
        vm.openUsage()
        withTimeout(2_000) { vm.state.first { it.warmup.local != null } }

        val setGate = CompletableDeferred<Unit>()
        var setCalls = 0
        relay.on(Method.WARMUP_SET) { req ->
            val call = ++setCalls
            val decoded = req.decode(WarmupSetRequest.serializer())
            if (call == 1) setGate.await()
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), Warmup(decoded.weekly, decoded.fiveHour))
        }

        // Start enabling weekly; warmup.set is still in flight when the sheet reopens.
        vm.toggleWarmupWeekly()
        assertEquals(Warmup(weekly = true, fiveHour = false), vm.state.value.warmup.local)

        val reloadGate = CompletableDeferred<Unit>()
        getGate = reloadGate
        vm.openUsage()

        // First write confirms weekly=true, then the stale warmup.get(false, false) finishes late.
        setGate.complete(Unit)
        reloadGate.complete(Unit)
        assertEquals(Warmup(weekly = true, fiveHour = false), vm.state.value.warmup.local)

        // Next toggle builds on confirmed weekly=true instead of sending weekly=false back to the agent.
        vm.toggleWarmupFiveHour()
        assertEquals(
            WarmupSetRequest(weekly = true, fiveHour = true, only = "fiveHour"),
            relay.sent(Method.WARMUP_SET).last().decode(WarmupSetRequest.serializer()),
        )
    }

    @Test fun warmupUiStateAndNoteHandleClashAndFallbackToPeer() {
        val z = ZoneOffset.UTC
        val peerLast = WarmupResult(Instant.parse("2026-12-08T21:00:00Z"), WarmupOutcome.Sent)
        val clashState = WarmupUiState(
            local = Warmup(weekly = false, fiveHour = true, last = lastOk),
            peerMachineName = "工作室 Mac mini",
            peerWarmup = Warmup(weekly = true, fiveHour = false, last = peerLast),
        )
        assertTrue(clashState.clash)
        assertFalse(clashState.away)
        assertFalse(clashState.weekly)
        assertTrue(clashState.fiveHour)
        assertEquals(lastOk, clashState.last)
        assertEquals(
            "在 工作室 Mac mini 上也开着，只能留一台 · 上次 22:41 成功",
            warmupNote(clashState.peerMachineName, clashState.last, z, clash = clashState.clash),
        )
        assertEquals(
            "在 工作室 Mac mini 上也开着，只能留一台",
            warmupNote(clashState.peerMachineName, null, z, clash = true),
        )

        val resolved = clashState.copy(local = Warmup(weekly = false, fiveHour = false, last = lastOk))
        assertFalse(resolved.clash)
        assertTrue(resolved.away)
        assertTrue(resolved.weekly)
        assertFalse(resolved.fiveHour)
        assertEquals(peerLast, resolved.last)
        assertEquals(
            "在 工作室 Mac mini 上开着 · 上次 21:00 成功",
            warmupNote(resolved.peerMachineName, resolved.last, z, clash = resolved.clash),
        )
    }

    @Test fun bothMachinesActiveAllowsTurningOffLocalAndBlocksTurningOnOther() = runTest(dispatcher) {
        relay.respond(
            Method.MACHINES_LIST,
            MachinesListResponse.serializer(),
            MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini", online = true), machine("m-2", "MacBook Pro", online = true))),
        )
        relay.respond(
            Method.USAGE_GET,
            UsageResponse.serializer(),
            UsageResponse(available = true, fiveHour = UsageWindow(62.0), sevenDay = UsageWindow(71.0), account = account1),
        )
        relay.on(Method.WARMUP_GET) { req ->
            val w = if (req.machine == "m-1") Warmup(weekly = true, fiveHour = false) else Warmup(weekly = false, fiveHour = true, last = lastOk)
            ProtocolJson.encodeToJsonElement(Warmup.serializer(), w)
        }

        val fleet = Fleet(relay, scope)
        val vm2 = SessionsViewModel("m-2", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(2_000) { vm2.state.first { it.usage?.account == account1 } }
        vm2.openUsage()
        withTimeout(2_000) { vm2.state.first { it.warmup.clash } }

        assertFalse(vm2.state.value.warmup.away)
        assertFalse(vm2.state.value.warmup.weekly)
        assertTrue(vm2.state.value.warmup.fiveHour)

        // Turning on the switch that is off locally is still blocked by the peer.
        vm2.toggleWarmupWeekly()
        assertTrue(relay.sent(Method.WARMUP_SET).isEmpty())
        assertEquals("已在 工作室 Mac mini 开着", withTimeout(1_000) { vm2.messages.first() })

        // Turning off the switch that is on locally succeeds and falls back to the peer's state.
        relay.respond(Method.WARMUP_SET, Warmup.serializer(), Warmup(weekly = false, fiveHour = false, last = lastOk))
        vm2.toggleWarmupFiveHour()
        assertEquals(
            WarmupSetRequest(weekly = false, fiveHour = false, only = "fiveHour"),
            relay.sent(Method.WARMUP_SET).single().decode(WarmupSetRequest.serializer()),
        )
        assertFalse(vm2.state.value.warmup.clash)
        assertTrue(vm2.state.value.warmup.away)
        assertTrue(vm2.state.value.warmup.weekly)
        assertFalse(vm2.state.value.warmup.fiveHour)

        // Once local is all off, toggling either switch is blocked again.
        vm2.toggleWarmupWeekly()
        assertEquals(1, relay.sent(Method.WARMUP_SET).size)
        assertEquals("已在 工作室 Mac mini 开着", withTimeout(1_000) { vm2.messages.first() })
    }
}
