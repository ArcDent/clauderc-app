package clauderc.app.watch

import clauderc.app.ui.waitWord
import clauderc.app.protocol.Machine
import clauderc.app.data.Fleet
import clauderc.app.data.Credential
import clauderc.app.data.WaitRounds
import clauderc.app.data.waitKey
import clauderc.app.machines.PendingEntry
import clauderc.app.net.ConnectionState
import clauderc.app.net.NotConnectedException
import clauderc.app.net.RelayHub
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.Method
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.SessionsSubscribeRequest
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.decode
import clauderc.app.testing.machine
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val OTHER = "wss://other.example.com"

/** Who is told of, over which connection, and when the phone is kept awake for it. */
@OptIn(ExperimentalCoroutinesApi::class)
class WaitWatchTest {
    private val test = TestScope(UnconfinedTestDispatcher())
    private val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler) + Job())
    private val relay = FakeRelay(ConnectionState.Idle)
    private val other = FakeRelay(ConnectionState.Idle)
    private val hub = RelayHub(scope) { if (it.relay == OTHER) other else relay }
    private val waits = WaitRounds()

    private class Phone : WaitSink {
        /** Every notification ever put up, as "machine/session 名 目标机". */
        val told = mutableListOf<String>()
        val up = LinkedHashSet<String>()
        val says = HashMap<String, String>()
        var awake = 0L
        override fun shown() = up.toSet()
        override fun show(entry: PendingEntry, named: Boolean, quiet: Boolean) {
            val key = waitKey(entry.machineId, entry.session.id)
            says[key] = waitWord(entry.session) + " " + entry.session.detail
            if (!quiet) told += if (named) "$key ${entry.machineName}" else key
            up += key
        }
        override fun drop(key: String) { up -= key }
        override fun stayAwake(millis: Long) { awake = millis }
    }

    private val phone = Phone()
    private val watch = WaitWatch(scope, hub, waits, phone)
    private var rev = 0L

    private fun list(vararg waiting: String) = SessionList(
        listOf("a", "b", "c").map { session(it, it, if (it in waiting) SessionState.Pending else SessionState.Working, "default") }, sampleProfiles, ++rev,
    )

    private fun answers(machines: List<String> = listOf("m-1"), vararg waiting: String) {
        connected(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(machines.map { machine(it, "机$it") }))
        connected(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), list(*waiting))
    }

    private fun <T> connected(method: String, serializer: KSerializer<T>, value: T) = relay.on(method) {
        if (relay.state.value != ConnectionState.Connected) throw NotConnectedException()
        ProtocolJson.encodeToJsonElement(serializer, value)
    }

    private fun changed(machine: String, vararg waiting: String) = relay.event(Method.SESSIONS_CHANGED, machine, SessionList.serializer(), list(*waiting))

    private fun lock() {
        watch.setForeground(false)
        relay.state.value = ConnectionState.Connected
    }

    private fun check(block: suspend TestScope.() -> Unit) = test.runTest {
        hub.setCredentials(listOf(Credential("wss://relay.example.com", "d", "t")))
        watch.setForeground(true)
        // What is still running would keep the virtual clock going for ever.
        try { block() } finally { scope.cancel() }
    }

    @Test fun itIsConnectedOnlyWhileTheServiceRunsAndTheAppIsOffScreen() = check {
        answers()
        watch.setForeground(false)
        assertEquals("not turned on", false, relay.foreground)
        watch.setRunning(true)
        assertEquals(true, relay.foreground)
        relay.state.value = ConnectionState.Connected
        assertEquals(listOf(true), relay.sent(Method.SESSIONS_SUBSCRIBE).map { it.decode(SessionsSubscribeRequest.serializer()).background })
        watch.setForeground(true)
        assertEquals("the pages have their own", false, relay.foreground)
        watch.setForeground(false)
        assertEquals(true, relay.foreground)
        watch.setRunning(false)
        assertEquals(false, relay.foreground)
    }

    @Test fun onlyWhoStartsToWaitIsToldOfAndOnceEachTime() = check {
        waits.update(listOf(machine("m-1", "机m-1")), mapOf("m-1" to list("a")))
        watch.setRunning(true)
        answers(waiting = arrayOf("a", "b"))
        lock()
        assertEquals("a already waited when the app was left, b began right after", listOf("m-1/b"), phone.told)
        changed("m-1", "a", "b")
        assertEquals(listOf("m-1/b"), phone.told)
        changed("m-1", "a")
        assertEquals("dealt with on the computer", emptySet<String>(), phone.up)
        changed("m-1", "a", "b")
        assertEquals("it waits again", listOf("m-1/b", "m-1/b"), phone.told)
        assertEquals(setOf("m-1/b"), phone.up)

        watch.setForeground(true)
        assertEquals("the app shows it all", emptySet<String>(), phone.up)
    }

    private fun asks(state: SessionState, detail: String) = relay.event(
        Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(),
        list("a").let { l -> l.copy(sessions = l.sessions.map { if (it.id == "a") it.copy(state = state, jobState = "blocked", detail = detail) else it }) },
    )

    @Test fun anotherQuestionWithinTheSameWaitIsSaidToo() = check {
        answers()
        watch.setRunning(true)
        lock()
        asks(SessionState.Pending, "go test")
        assertEquals(listOf("m-1/a"), phone.told)
        asks(SessionState.Pending, "go vet")
        assertEquals("the text changes without a sound", "待确认 go vet", phone.says["m-1/a"])
        assertEquals(listOf("m-1/a"), phone.told)
        phone.up.clear()
        asks(SessionState.Pending, "go build")
        assertEquals("swiped away stays away", "待确认 go vet", phone.says["m-1/a"])
        asks(SessionState.Idle, "要不要合并")
        assertEquals("answered, and now it asks for something else", listOf("m-1/a", "m-1/a"), phone.told)
        assertEquals("等你回复 要不要合并", phone.says["m-1/a"])
    }

    /** The pages' own connection may live on for some seconds while a request is on its way. */
    @Test fun whatThePagesStillHearOffScreenIsLeftToTheWatch() = check {
        val pages = FakeRelay()
        pages.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "机m-1"))))
        pages.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), list())
        waits.follow(scope, Fleet(pages, scope), watch.visible)
        answers(waiting = arrayOf("a"))
        watch.setRunning(true)
        watch.setForeground(false)
        pages.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), list("a"))
        relay.state.value = ConnectionState.Connected
        assertEquals(listOf("m-1/a"), phone.told)

        // Back on screen the pages show their old list first; that starts nothing anew.
        assertEquals(1, waits.round("m-1/a"))
        watch.setForeground(true)
        pages.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-1", "改了名"))
        pages.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), list("a"))
        assertEquals(1, waits.round("m-1/a"))
        pages.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), list("a", "b"))
        assertEquals("on screen they count again", 1, waits.round("m-1/b"))
    }

    @Test fun aMachineListThatFailedIsReadAgain() = check {
        answers(waiting = arrayOf("a"))
        relay.fail(Method.MACHINES_LIST, "timeout")
        watch.setRunning(true)
        lock()
        assertEquals(0, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        answers()
        advanceTimeBy(30_001)
        assertEquals(1, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        changed("m-1", "b")
        assertEquals(listOf("m-1/b"), phone.told)
    }

    /** The list of an earlier watch is still there and says nothing of the failure. */
    @Test fun aFailedListIsReadAgainEvenWithAnOldOneAtHand() = check {
        connected(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "机m-1", online = false))))
        watch.setRunning(true)
        lock()
        watch.setForeground(true)
        relay.state.value = ConnectionState.Idle
        relay.fail(Method.MACHINES_LIST, "timeout")
        lock()
        answers()
        assertEquals(0, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        advanceTimeBy(30_001)
        assertEquals(1, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        advanceTimeBy(60_001)
        assertEquals("read, so left alone", 1, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
    }

    private fun pairOther(machine: String) {
        hub.setCredentials(listOf(Credential("wss://relay.example.com", "d", "t"), Credential(OTHER, "d", "t")))
        other.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine(machine, "机$machine"))))
        other.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), list())
    }

    @Test fun aRelayThatKeepsDroppingDoesNotCutOffTheOthersAnswer() = check {
        waits.update(listOf(machine("m-1", "机m-1")), mapOf("m-1" to list()))
        pairOther("m-2")
        answers()
        relay.on(Method.SESSIONS_SUBSCRIBE) {
            delay(5_000)
            ProtocolJson.encodeToJsonElement(SessionList.serializer(), list("a"))
        }
        watch.setRunning(true)
        lock()
        repeat(4) {
            advanceTimeBy(2_000)
            other.state.value = ConnectionState.Waiting(1, 0)
            other.state.value = ConnectionState.Connected
        }
        assertEquals(listOf("m-1/a 机m-1"), phone.told)
        assertEquals("asked once more for what came in between", 2, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
    }

    @Test fun aPairingThatIsGoneIsClearedUpWhileAnotherRelayIsDown() = check {
        pairOther("m-2")
        answers()
        watch.setRunning(true)
        lock()
        other.state.value = ConnectionState.Connected
        changed("m-1", "a")
        assertEquals(setOf("m-1/a"), phone.up)
        assertEquals(listOf("m-1"), hub.machinesOf("wss://relay.example.com").map { it.id })
        other.on(Method.MACHINES_LIST) { throw NotConnectedException() }
        other.state.value = ConnectionState.Waiting(1, 0)
        hub.setCredentials(listOf(Credential(OTHER, "d", "t")))
        assertEquals(emptySet<String>(), phone.up)
    }

    /** Between the last list of the pages and the first of the watch the user answered on the computer. */
    @Test fun anotherQuestionByTheTimeOfTheFirstLookIsSaid() = check {
        val l = list("a")
        val replied = l.copy(sessions = l.sessions.map { if (it.id == "a") it.copy(state = SessionState.Idle, jobState = "blocked") else it })
        waits.update(listOf(machine("m-1", "机m-1")), mapOf("m-1" to replied))
        answers(waiting = arrayOf("a"))
        watch.setRunning(true)
        lock()
        assertEquals(listOf("m-1/a"), phone.told)
    }

    /** Back before the watch had its first list: what the pages heard meanwhile counts then, and is no news later. */
    @Test fun whatThePagesHeardOffScreenCountsOnceTheAppIsBack() = check {
        val pages = FakeRelay()
        pages.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "机m-1"))))
        pages.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), list())
        waits.follow(scope, Fleet(pages, scope), watch.visible)
        watch.setRunning(true)
        watch.setForeground(false)
        pages.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), list("b"))
        assertEquals(0, waits.round("m-1/b"))
        watch.setForeground(true)
        assertEquals(1, waits.round("m-1/b"))
        answers(waiting = arrayOf("b"))
        lock()
        assertEquals("seen on screen", emptyList<String>(), phone.told)
    }

    /** The pages' connection lags behind the watch's: what it says is older. */
    @Test fun anOlderListThanTheWatchSawChangesNothing() = check {
        val m = machine("m-1", "机m-1").copy(connId = "c-1")
        val old = list()
        waits.update(listOf(m), mapOf("m-1" to old))
        waits.update(listOf(m), mapOf("m-1" to list("a")))
        waits.update(listOf(m), mapOf("m-1" to old))
        waits.update(listOf(m), mapOf("m-1" to list("a")))
        assertEquals(1, waits.round("m-1/a"))
        // The agent started anew and counts from the beginning.
        waits.update(listOf(m.copy(connId = "c-2")), mapOf("m-1" to old))
        waits.update(listOf(m.copy(connId = "c-2")), mapOf("m-1" to list("a")))
        assertEquals(2, waits.round("m-1/a"))
    }

    @Test fun reconnectingLeavesOneTryPerMachine() = check {
        answers()
        relay.fail(Method.SESSIONS_SUBSCRIBE, "timeout")
        watch.setRunning(true)
        lock()
        repeat(4) {
            relay.state.value = ConnectionState.Waiting(1, 0)
            relay.state.value = ConnectionState.Connected
        }
        val before = relay.sent(Method.SESSIONS_SUBSCRIBE).size
        advanceTimeBy(30_001)
        assertEquals(before + 1, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
    }

    @Test fun aMachineNoLongerPairedTakesItsNotificationsAlong() = check {
        answers(listOf("m-1", "m-2"))
        watch.setRunning(true)
        lock()
        changed("m-1", "a")
        changed("m-2", "b")
        assertEquals(setOf("m-1/a", "m-2/b"), phone.up)
        answers(listOf("m-1"), "a")
        watch.check()
        assertEquals(setOf("m-1/a"), phone.up)
    }

    @Test fun whatWaitedBeforeTheFirstLookIsNoNews() = check {
        watch.setRunning(true)
        answers(waiting = arrayOf("a"))
        lock()
        assertEquals(emptyList<String>(), phone.told)
    }

    @Test fun whatBeganWhileTheLineWasDownIsToldOfOnceItIsBack() = check {
        answers()
        watch.setRunning(true)
        lock()
        relay.state.value = ConnectionState.Waiting(1, 0)
        answers(waiting = arrayOf("c"))
        assertEquals(emptyList<String>(), phone.told)
        relay.state.value = ConnectionState.Connected
        assertEquals(listOf("m-1/c"), phone.told)
        // A machine that goes away leaves what it said last.
        relay.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-1", "机m-1", online = false))
        assertEquals(setOf("m-1/c"), phone.up)
    }

    @Test fun withSeveralMachinesTheNameIsTold() = check {
        answers(listOf("m-1", "m-2"))
        watch.setRunning(true)
        lock()
        changed("m-2", "a")
        assertEquals(listOf("m-2/a 机m-2"), phone.told)
        changed("m-1")
        assertEquals("the other machine says nothing about it", setOf("m-2/a"), phone.up)
    }

    @Test fun aMachineThatDidNotAnswerIsAskedAgain() = check {
        answers()
        relay.fail(Method.SESSIONS_SUBSCRIBE, "timeout")
        watch.setRunning(true)
        lock()
        assertEquals(1, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        answers()
        advanceTimeBy(30_001)
        assertEquals(2, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        advanceTimeBy(120_000)
        assertEquals("it answered", 2, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
    }

    @Test fun thePhoneStaysAwakeToDialButNotForEver() = check {
        answers()
        watch.setRunning(true)
        lock()
        assertEquals(5_000L, phone.awake)
        relay.state.value = ConnectionState.Waiting(1, 0)
        assertEquals(60_000L, phone.awake)
        relay.state.value = ConnectionState.Connecting
        assertEquals(60_000L, phone.awake)
        relay.state.value = ConnectionState.Waiting(5, 0)
        assertEquals("there is no network, let it sleep", 5_000L, phone.awake)
        relay.state.value = ConnectionState.Connecting
        assertEquals(5_000L, phone.awake)
        relay.state.value = ConnectionState.Connected
        relay.state.value = ConnectionState.Waiting(1, 0)
        assertEquals(60_000L, phone.awake)
    }

    @Test fun aLineThatDiedWithoutAWordIsDialledAgain() = check {
        answers()
        watch.setRunning(true)
        lock()
        watch.check()
        assertEquals("it answers", 0, relay.redials)
        relay.on(Method.MACHINES_LIST) { awaitCancellation() }
        watch.check()
        assertEquals(1, relay.redials)
        relay.state.value = ConnectionState.Waiting(6, 0)
        watch.check()
        assertEquals(2, relay.redials)
        watch.onNetworkChanged()
        assertEquals(3, relay.redials)

        phone.awake = 0
        watch.setForeground(true)
        watch.check()
        watch.onNetworkChanged()
        assertEquals("the pages look after their own", 3, relay.redials)
        assertEquals(0L, phone.awake)
        assertTrue(watch.visible.value)
        assertFalse(relay.closed)
    }
}
