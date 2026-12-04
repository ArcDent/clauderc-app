package clauderc.app.sessions

import androidx.lifecycle.viewModelScope
import clauderc.app.data.Fleet
import clauderc.app.git.busyTitle
import clauderc.app.machines.MachinesViewModel
import clauderc.app.net.ConnectionState
import clauderc.app.net.RelayLink
import clauderc.app.protocol.DirBusyResponse
import clauderc.app.protocol.DirRequest
import clauderc.app.protocol.DirsRecentResponse
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.GitBranchesResponse
import clauderc.app.protocol.GitSwitchRequest
import clauderc.app.protocol.Machine
import clauderc.app.protocol.MachinesListResponse
import clauderc.app.protocol.ModelTier
import clauderc.app.protocol.Method
import clauderc.app.protocol.Profile
import clauderc.app.protocol.ProfileKind
import clauderc.app.protocol.ProtocolJson
import clauderc.app.protocol.SessionCreateRequest
import clauderc.app.protocol.SessionCreateResponse
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.UsageWindow
import clauderc.app.testing.FakeRelay
import clauderc.app.testing.branchSessions
import clauderc.app.testing.decode
import clauderc.app.testing.eventually
import clauderc.app.testing.machine
import clauderc.app.testing.profileNames
import clauderc.app.testing.sampleProfiles
import clauderc.app.testing.sampleSessions
import clauderc.app.testing.session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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

/** Tasks 12.1 to 12.4: view model and grouping logic. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionsLogicTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(dispatcher + Job())
    private val relay = FakeRelay()

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        relay.respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "dev-linux", online = false))))
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
    }

    @After fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun groupsByProfileWithPendingFirstAndEmptyGroupsKept() {
        val groups = groupSessions(sampleSessions, emptyMap())
        assertEquals(listOf("默认", "api.anthropic.com", "anyrouter.top", "其他"), groups.map { it.title })
        assertEquals(listOf("s-need", "s-work", "s-idle"), groups[0].sessions.map { it.id })
        assertEquals(listOf("s-q", "s-stop"), groups[1].sessions.map { it.id })
        assertTrue("an empty profile still shows", groups[2].sessions.isEmpty())
        assertTrue(groups[1].titleIsHost)
        assertFalse(groups[3].canCreate)
        assertEquals("读不到启动参数", groups[3].note)
    }

    @Test fun sessionsWithAnUnknownProfileLandInOther() {
        val list = SessionList(listOf(session("x", "x", SessionState.Idle, "gone.example.com")), sampleSessions.profiles.filter { it.kind != ProfileKind.Other })
        val groups = groupSessions(list, emptyMap())
        assertEquals("其他", groups.last().title)
        assertEquals(listOf("x"), groups.last().sessions.map { it.id })
    }

    @Test fun machineListShowsCountsAndFollowsStatusEvents() = runTest(dispatcher) {
        val fleet = Fleet(relay, scope)
        val vm = MachinesViewModel(fleet, flowOf(listOf(RelayLink("wss://relay.example.com", "relay.example.com", ConnectionState.Connected))))
        val rows = vm.state.value.rows!!
        assertEquals(listOf("m-1", "m-2"), rows.map { it.machine.id })
        assertEquals(6, rows[0].sessions)
        assertEquals(2, rows[0].pending)
        assertNull("offline machines are not subscribed", rows[1].sessions)
        assertEquals(listOf("m-1"), relay.sent(Method.SESSIONS_SUBSCRIBE).map { it.machine })

        relay.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-1", "工作室 Mac mini", online = false))
        assertFalse(vm.state.value.rows!!.first { it.machine.id == "m-1" }.machine.online)
    }

    @Test fun stopAndRemoveShowAtOnceAndUndoWhenRefused() = runTest(dispatcher) {
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        fun session(id: String) = vm.state.value.groups!!.flatMap { it.sessions }.firstOrNull { it.id == id }
        val work = session("s-work")!!

        val stopGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        relay.on(Method.SESSION_STOP) { stopGate.await(); throw clauderc.app.net.RemoteException("internal", "停不下来") }
        vm.stop(work)
        assertEquals(SessionState.Stopped, session("s-work")!!.state)
        stopGate.complete(Unit)
        assertEquals("refused: as it was", work.state, session("s-work")!!.state)

        val removeGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        relay.on(Method.SESSION_REMOVE) { removeGate.await(); kotlinx.serialization.json.JsonObject(emptyMap()) }
        vm.remove(work)
        assertNull("the row goes at once", session("s-work"))
        removeGate.complete(Unit)
    }

    // The agent answers a removal before a list read earlier reaches the phone; that list must not bring the row back.
    @Test fun aRemovedRowStaysHiddenUntilAListWithoutItArrives() = runTest(dispatcher) {
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        fun shown(id: String) = vm.state.value.groups!!.flatMap { it.sessions }.any { it.id == id }
        val stopped = vm.state.value.groups!!.flatMap { it.sessions }.first { it.id == "s-stop" }

        // The refresh after the removal still lists it, as a poll begun before the removal would.
        vm.remove(stopped)
        assertFalse("the row goes at once", shown("s-stop"))
        relay.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), sampleSessions)
        assertFalse("an old list does not bring it back", shown("s-stop"))
        val without = sampleSessions.copy(sessions = sampleSessions.sessions.filter { it.id != "s-stop" })
        relay.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), without)
        assertFalse(shown("s-stop"))
        // Once a list without it came, the row is no longer held back.
        relay.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), sampleSessions)
        assertTrue(shown("s-stop"))
    }

    @Test fun aRemovedRowStillListedAfterTheHoldShowsAgain() = runTest(dispatcher) {
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        fun shown(id: String) = vm.state.value.groups!!.flatMap { it.sessions }.any { it.id == id }
        vm.remove(vm.state.value.groups!!.flatMap { it.sessions }.first { it.id == "s-stop" })
        testScheduler.advanceTimeBy(REMOVED_HOLD_MILLIS - 1)
        assertFalse("hidden for 30 seconds", shown("s-stop"))
        testScheduler.advanceTimeBy(2)
        assertTrue("still listed after 30 seconds: shown again", shown("s-stop"))
    }

    @Test fun aRefusedRemovalBringsTheRowBackWithTheReason() = runTest(dispatcher) {
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        val said = mutableListOf<String>()
        val collecting = launch { vm.messages.collect { said += it } }
        relay.fail(Method.SESSION_REMOVE, ErrorCode.INTERNAL, "没有移出：worktree 里还有没保存的工作。")
        vm.remove(vm.state.value.groups!!.flatMap { it.sessions }.first { it.id == "s-stop" })
        assertTrue(vm.state.value.groups!!.flatMap { it.sessions }.any { it.id == "s-stop" })
        assertEquals(listOf("没有移出：worktree 里还有没保存的工作。"), said)
        collecting.cancel()
    }

    @Test fun sessionsChangedUpdatesTheListAndRefreshResubscribes() = runTest(dispatcher) {
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        assertEquals(3, vm.state.value.groups!![0].sessions.size)

        val changed = sampleSessions.copy(sessions = sampleSessions.sessions.map { if (it.id == "s-work") it.copy(state = SessionState.Idle) else it })
        relay.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), changed)
        assertEquals(SessionState.Idle, vm.state.value.groups!![0].sessions.first { it.id == "s-work" }.state)

        val before = relay.sent(Method.SESSIONS_SUBSCRIBE).size
        vm.refresh()
        assertEquals(before + 1, relay.sent(Method.SESSIONS_SUBSCRIBE).size)
        assertFalse(vm.state.value.refreshing)
    }

    @Test fun renamedProfileSurvivesRecreatingTheViewModelAndStaysPerMachine() = runTest(dispatcher) {
        val storeScope = CoroutineScope(Dispatchers.IO + Job())
        val names = profileNames(tmp.root, storeScope)
        val fleet = Fleet(relay, scope)
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        fleet.refresh("m-2")

        SessionsViewModel("m-1", fleet, relay, names).rename("anyrouter.top", "any")
        val again = SessionsViewModel("m-1", fleet, relay, names)
        val titles = eventually { again.state.first { s -> s.groups?.any { it.title == "any" } == true } }.groups!!.map { it.title }
        assertEquals(listOf("默认", "api.anthropic.com", "any", "其他"), titles)
        assertEquals("anyrouter.top", again.state.value.groups!![2].note)

        val other = SessionsViewModel("m-2", fleet, relay, names)
        assertEquals("anyrouter.top", eventually { other.state.first { it.groups != null } }.groups!![2].title)

        // A new store on the same file, as after an app restart. DataStore frees the file only once
        // the old store's scope has finished, so wait for that rather than just asking it to stop.
        eventually { storeScope.coroutineContext.job.cancelAndJoin() }
        val restarted = profileNames(tmp.root, CoroutineScope(Dispatchers.IO + Job()))
        assertEquals("any", eventually { restarted.names("m-1").first { it.isNotEmpty() } }["anyrouter.top"])
    }

    private val officialModels = mapOf(ModelTier.Main to "claude-opus-5-5")
    private val anyModels = sampleProfiles.first { it.id == "anyrouter.top" }.models!!

    /** A form on m-1; the fleet answers on the test dispatcher, so the profiles are there at once. */
    private fun createForm(): CreateSessionViewModel {
        val vm = CreateSessionViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        assertTrue(vm.state.value.presets.any { it.id == "anyrouter.top" })
        return vm
    }

    private fun lastCreate() = relay.sent(Method.SESSION_CREATE).last().decode(SessionCreateRequest.serializer())

    @Test fun officialSendsNoEndpointButItsModels() = runTest(dispatcher) {
        relay.respond(Method.DIRS_RECENT, DirsRecentResponse.serializer(), DirsRecentResponse(listOf("/Users/me/github/infra", "/Users/me/notes")))
        relay.respond(Method.SESSION_CREATE, SessionCreateResponse.serializer(), SessionCreateResponse("b2"))
        val vm = createForm()
        assertEquals(ACCOUNT_PRESET, vm.state.value.preset)
        assertEquals(officialModels, vm.state.value.models)
        assertEquals("沿用档位的 1 项", vm.state.value.modelsSummary)
        assertEquals(listOf("/Users/me/github/infra", "/Users/me/notes"), vm.state.value.recent)

        vm.pickDir("/Users/me/notes")
        vm.setPrompt("检查测试是否通过")
        vm.submit()
        val req = relay.sent(Method.SESSION_CREATE).single()
        assertEquals("m-1", req.machine)
        // The account login: no preset, address or key, and the profile's models as they stand.
        val body1 = req.decode(SessionCreateRequest.serializer())
        assertTrue("session.create carries clientReqId", !body1.clientReqId.isNullOrEmpty())
        assertEquals(SessionCreateRequest("/Users/me/notes", models = officialModels, prompt = "检查测试是否通过"), body1.copy(clientReqId = null))
        assertEquals("b2", withTimeout(5_000) { vm.created.first() })

        vm.setDir("  /tmp/typed  ")
        vm.setName("check")
        vm.setPrompt("")
        vm.submit()
        assertEquals(SessionCreateRequest("/tmp/typed", name = "check", models = officialModels), lastCreate().copy(clientReqId = null))
    }

    @Test fun aProfileSendsItsIdAndTheModelsAsEdited() = runTest(dispatcher) {
        relay.respond(Method.SESSION_CREATE, SessionCreateResponse.serializer(), SessionCreateResponse("b3"))
        val vm = createForm()
        vm.setDir("/Users/me/notes")
        vm.pickPreset("anyrouter.top")
        assertEquals(anyModels, vm.state.value.models)
        assertEquals("沿用档位的 5 项", vm.state.value.modelsSummary)

        vm.setModel(ModelTier.Haiku, "hy-4-flash[1M]")
        vm.setModel(ModelTier.Sonnet, "")
        assertEquals("改了 2 项", vm.state.value.modelsSummary)
        vm.submit()
        val want = anyModels - ModelTier.Sonnet + (ModelTier.Haiku to "hy-4-flash[1M]")
        assertEquals(SessionCreateRequest("/Users/me/notes", preset = "anyrouter.top", models = want), lastCreate().copy(clientReqId = null))
        assertEquals("hy-4-flash[1M]", lastCreate().models!![ModelTier.Haiku])
        assertFalse("a cleared tier is left out", ModelTier.Sonnet in lastCreate().models!!)

        // Another profile drops what was typed and takes its own models.
        vm.pickPreset("default")
        assertEquals(sampleProfiles.first { it.id == "default" }.models, vm.state.value.models)
    }

    @Test fun customNeedsBothAddressAndKey() = runTest(dispatcher) {
        relay.respond(Method.SESSION_CREATE, SessionCreateResponse.serializer(), SessionCreateResponse("b4"))
        val vm = createForm()
        vm.setDir("/Users/me/notes")
        vm.pickPreset(CUSTOM_PRESET)
        assertEquals("「自己填」 keeps the fields as they were", officialModels, vm.state.value.models)
        assertEquals("已填 1 项", vm.state.value.modelsSummary)

        vm.setUrl("https://anyrouter.example")
        vm.submit()
        assertTrue("nothing is sent with one of the two", relay.sent(Method.SESSION_CREATE).isEmpty())
        assertEquals("地址和 key 都要填", vm.state.value.note?.text)
        assertEquals(setOf(CreateField.Key), vm.state.value.badFields)

        vm.setKey("sk-1")
        assertNull("fixing the red field takes the card away", vm.state.value.note)
        assertTrue(vm.state.value.badFields.isEmpty())

        vm.setUrl("ftp://anyrouter.example")
        vm.submit()
        assertEquals("地址要以 http:// 或 https:// 开头", vm.state.value.note?.text)
        assertTrue(relay.sent(Method.SESSION_CREATE).isEmpty())

        vm.setUrl(" https://anyrouter.example ")
        vm.submit()
        assertEquals(SessionCreateRequest("/Users/me/notes", baseUrl = "https://anyrouter.example", apiKey = "sk-1", models = officialModels), lastCreate().copy(clientReqId = null))
    }

    @Test fun aModelWithASpaceIsRefusedAndOpensTheModels() = runTest(dispatcher) {
        val vm = createForm()
        vm.setDir("/Users/me/notes")
        vm.setModel(ModelTier.Opus, "claude opus")
        vm.submit()
        assertTrue(relay.sent(Method.SESSION_CREATE).isEmpty())
        val s = vm.state.value
        assertEquals("模型名不能有空格", s.note?.text)
        assertTrue(s.modelsOpen)
        assertEquals(setOf(ModelTier.Opus), s.badModels)

        // Raised again while it shows: a new serial, so the card shakes.
        val first = s.note!!.serial
        vm.submit()
        assertTrue(vm.state.value.note!!.serial > first)
        vm.dismissNote()
        assertNull(vm.state.value.note)
    }

    @Test fun missingDirectoryMarksTheFieldAndRaisesTheCard() = runTest(dispatcher) {
        relay.fail(Method.SESSION_CREATE, ErrorCode.DIR_NOT_FOUND, "no such directory")
        val vm = createForm()
        vm.setDir("/Users/me/github/clauderc-ap")
        vm.submit()
        assertEquals("目标机上没有这个目录", vm.state.value.note?.text)
        assertEquals(setOf(CreateField.Dir), vm.state.value.badFields)
        assertFalse(vm.state.value.submitting)
        vm.setDir("/Users/me/github/clauderc-app")
        assertNull(vm.state.value.note)
    }

    @Test fun presetsFollowTheGroupsWithoutOtherAndEndWithCustom() {
        val options = presetOptions(sampleSessions, mapOf("anyrouter.top" to "any"))
        assertEquals(listOf("default", ACCOUNT_PRESET, "anyrouter.top", CUSTOM_PRESET), options.map { it.id })
        assertEquals(listOf("默认", "api.anthropic.com", "any", "自己填"), options.map { it.title })
        assertEquals(listOf("跟目标机的全局设置", "账户登录", "沿用这个档位的地址和 key", "新的接口地址和 API key"), options.map { it.sub })
        assertEquals(anyModels, options[2].models)

        // The account login is offered before any session used it.
        val bare = presetOptions(SessionList(profiles = listOf(Profile("default", ProfileKind.Default))), emptyMap())
        assertEquals(listOf("default", ACCOUNT_PRESET, CUSTOM_PRESET), bare.map { it.id })
        assertEquals("账户登录", bare[1].sub)
    }

    @Test fun eachGroupSplitsByDirectoryWithPendingDirectoriesFirst() {
        val list = SessionList(
            listOf(
                session("n1", "周报", SessionState.Idle, "default", minutesAgo = 1, cwd = "/p/notes"),
                session("a1", "协议", SessionState.Pending, "default", minutesAgo = 10, cwd = "/p/app"),
                session("r1", "重连", SessionState.Idle, "default", minutesAgo = 20, cwd = "/p/relay"),
                session("a2", "截图", SessionState.Idle, "default", minutesAgo = 5, cwd = "/p/app"),
                session("o1", "scratch", SessionState.Idle, "other", minutesAgo = 30, cwd = "/tmp/a"),
                session("o2", "scratch 2", SessionState.Idle, "other", minutesAgo = 40, cwd = "/tmp/b"),
            ),
            sampleSessions.profiles,
        )
        val groups = groupSessions(list, emptyMap())
        val dirs = groups[0].dirs
        // /p/app waits for an answer; then /p/notes, active 1 minute ago, before /p/relay.
        assertEquals(listOf("/p/app", "/p/notes", "/p/relay"), dirs.map { it.cwd })
        assertEquals("the group's own order stays inside a directory", listOf("a1", "a2"), dirs[0].sessions.map { it.id })
        assertEquals(1, dirs[0].pending)
        assertEquals(listOf("app", "notes", "relay"), dirs.map { it.title })
        assertEquals("「其他」 splits too", listOf("/tmp/a", "/tmp/b"), groups.last().dirs.map { it.cwd })
        assertTrue(groups[2].dirs.isEmpty())
    }

    @Test fun directoriesWithTheSameNameShowTheirParent() {
        val dirs = dirGroups(
            listOf(
                session("x", "x", SessionState.Idle, "default", minutesAgo = 1, cwd = "/work/app"),
                session("y", "y", SessionState.Idle, "default", minutesAgo = 2, cwd = "/home/app/"),
                session("z", "z", SessionState.Idle, "default", minutesAgo = 3, cwd = "/home/notes"),
            ),
            folded = setOf("/home/notes"),
        )
        assertEquals(listOf("work/app", "home/app", "notes"), dirs.map { it.title })
        assertEquals(listOf(false, false, true), dirs.map { it.collapsed })
    }

    @Test fun foldedDirectoriesAreKeptPerMachineAndProfile() = runTest(dispatcher) {
        val store = profileNames(tmp.root, scope)
        store.setDirCollapsed("m-1", "default", "/p/app", true)
        store.setDirCollapsed("m-1", "api.anthropic.com", "/p/infra", true)
        eventually { store.collapsedDirs("m-1").first { it.size == 2 } }
        assertEquals(mapOf("default" to setOf("/p/app"), "api.anthropic.com" to setOf("/p/infra")), store.collapsedDirs("m-1").first())
        assertTrue(store.collapsedDirs("m-2").first().isEmpty())
        store.setDirCollapsed("m-1", "default", "/p/app", false)
        eventually { store.collapsedDirs("m-1").first { it.size == 1 } }
    }

    @Test fun worktreeSessionsAreListedUnderTheirOriginalDirectory() {
        val dirs = groupSessions(branchSessions, emptyMap())[0].dirs
        assertEquals(listOf("/Users/me/github/clauderc-app", "/Users/me/github/relay-svc"), dirs.map { it.cwd })
        assertEquals(listOf("s1", "s12", "s9", "s13"), dirs[0].sessions.map { it.id })
        assertEquals("clauderc-app", dirs[0].title)
        // An older agent sends no dir: the session stays under its own working directory.
        assertEquals(listOf("/w/a"), dirGroups(listOf(session("x", "x", SessionState.Idle, "default", cwd = "/w/a"))).map { it.cwd })
    }

    @Test fun forksFollowTheirSourceAndStandAloneWithoutIt() {
        val (app, relay) = groupSessions(branchSessions, emptyMap())[0].dirs
        assertEquals("the fork leaves its own place", listOf("s1", "s12", "s9"), app.rows.map { it.session.id })
        assertEquals(listOf("s13"), app.rows[0].forks.map { it.id })
        assertEquals("the source of s14 is not listed", listOf("s10", "s2", "s14"), relay.rows.map { it.session.id })
        assertTrue(relay.rows.all { it.forks.isEmpty() })
        // The title is Claude Code's own name, with nothing added.
        assertEquals("clauderc 协议 ⑂ 补错误码测试", display(app.rows[0].forks[0]))
        assertEquals("排查日志 ⑂ 只看 relay 部分", display(relay.rows[2].session))
    }

    @Test fun aForkOfAForkHangsUnderTheFirstSessionOfTheChain() {
        val rows = forkTree(
            listOf(
                session("c", "c", SessionState.Idle, "default").copy(forkOf = "b"),
                session("a", "a", SessionState.Idle, "default"),
                session("b", "b", SessionState.Idle, "default").copy(forkOf = "a"),
                session("x", "x", SessionState.Idle, "default").copy(forkOf = "y"),
                session("y", "y", SessionState.Idle, "default").copy(forkOf = "x"),
            ),
            folded = setOf("a", "x"),
        )
        assertEquals(listOf("a", "x", "y"), rows.map { it.session.id })
        assertEquals(listOf("c", "b"), rows[0].forks.map { it.id })
        assertTrue(rows[0].forksCollapsed)
        assertFalse("a session without forks has nothing to fold", rows[1].forksCollapsed)
    }

    @Test fun activeForksBringTheirRootButNotInactiveSiblingsOrIntermediateForks() {
        val a = session("a", "a", SessionState.Idle, "default")
        val b = session("b", "b", SessionState.Idle, "default").copy(forkOf = "a")
        val c = session("c", "c", SessionState.Pending, "default").copy(forkOf = "b")
        val sibling = session("sibling", "sibling", SessionState.Idle, "default").copy(forkOf = "a")
        val work = session("work", "work", SessionState.Working, "default", minutesAgo = 0)

        val rows = activeForkTree(listOf(work, b, sibling, c, a)) {
            it.state == SessionState.Pending || it.state == SessionState.Working
        }

        assertEquals(listOf(a, work), rows.map { it.session })
        assertEquals(listOf(c), rows.first().forks)
        assertFalse(rows.first().forksCollapsed)
    }

    @Test fun foldedForksAreKeptPerMachine() = runTest(dispatcher) {
        val store = profileNames(tmp.root, scope)
        store.setForksCollapsed("m-1", "s1", true)
        eventually { store.collapsedForks("m-1").first { it.isNotEmpty() } }
        assertEquals(setOf("s1"), store.collapsedForks("m-1").first())
        assertTrue(store.collapsedForks("m-2").first().isEmpty())
        val group = groupSessions(branchSessions, emptyMap())[0].copy(foldedForks = store.collapsedForks("m-1").first())
        assertTrue(group.dirs.first { it.title == "clauderc-app" }.rows[0].forksCollapsed)
        store.setForksCollapsed("m-1", "s1", false)
        eventually { store.collapsedForks("m-1").first { it.isEmpty() } }
    }

    /** The checkout is on main; one older session last wrote on dev, and a worktree session works on dev. */
    private val twoBranches = SessionList(
        listOf(
            session("m1", "改标题", SessionState.Idle, "default", minutesAgo = 1, cwd = "/p/app").copy(branch = "main"),
            session("d1", "旧分支上的", SessionState.Idle, "default", minutesAgo = 30, cwd = "/p/app").copy(branch = "dev"),
            session("w1", "worktree 里的", SessionState.Working, "default", minutesAgo = 3, cwd = "/p/app/.claude/worktrees/wt")
                .copy(dir = "/p/app", branch = "dev", worktree = clauderc.app.protocol.SessionWorktree("wt", "/p/app/.claude/worktrees/wt")),
            session("f1", "改标题 ⑂ 再改一版", SessionState.Idle, "default", minutesAgo = 5, cwd = "/p/app").copy(branch = "main", forkOf = "m1"),
        ),
        sampleSessions.profiles,
    )

    private fun appDir(vm: SessionsViewModel) = vm.state.value.groups!![0].dirs.single()

    @Test fun firstBranchFailureRetriesOnceAfterThreeSeconds() = runTest(dispatcher) {
        val worktrees = twoBranches.copy(sessions = twoBranches.sessions.filter { it.worktree != null })
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), worktrees)
        val fleet = Fleet(relay, scope)
        val store = profileNames(tmp.root, scope)
        val answer = ProtocolJson.encodeToJsonElement(GitBranchesResponse.serializer(), GitBranchesResponse("main", listOf("main", "dev")))

        for (failedReads in 0..2) {
            var calls = 0
            relay.on(Method.GIT_BRANCHES) {
                if (++calls <= failedReads) withTimeout<Unit>(10) { awaitCancellation() }
                answer
            }
            val vm = SessionsViewModel("m-1", fleet, relay, store)
            try {
                // The fake relay times out after 10 ms, so the retry is due at 3,010 ms.
                advanceTimeBy(3_009)
                assertEquals(1, calls)
                advanceTimeBy(1)
                testScheduler.runCurrent()
                val expectedCalls = if (failedReads == 0) 1 else 2
                assertEquals(expectedCalls, calls)
                advanceTimeBy(4_000)
                assertEquals(expectedCalls, calls)
                withTimeout(5_000) { vm.state.first { it.groups != null } }
                assertEquals(if (failedReads == 2) null else "main", appDir(vm).branch)
            } finally {
                vm.viewModelScope.cancel()
            }
        }
    }

    @Test fun choosingABranchKeepsItsSessionsWorktreesIncludedUntilAllBranches() = runTest(dispatcher) {
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), twoBranches)
        relay.respond(Method.GIT_BRANCHES, GitBranchesResponse.serializer(), GitBranchesResponse("main", listOf("main", "dev")))
        val fleet = Fleet(relay, scope)
        val store = profileNames(tmp.root, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, store)
        withTimeout(5_000) { vm.state.first { it.groups != null && appDir(vm).branches != null } }
        assertEquals("the directory reads its branches once", listOf("/p/app"), relay.sent(Method.GIT_BRANCHES).map { it.decode(DirRequest.serializer()).dir })
        assertEquals("main", appDir(vm).branch)

        vm.filterBranch(vm.state.value.groups!![0], appDir(vm), "dev")
        assertEquals(listOf("w1", "d1"), appDir(vm).rows.map { it.session.id })
        assertEquals("the title shows the chosen branch", "dev", appDir(vm).branch)
        assertEquals("main", appDir(vm).currentBranch)

        vm.filterBranch(vm.state.value.groups!![0], appDir(vm), null)
        assertEquals(listOf("m1", "w1", "d1"), appDir(vm).rows.map { it.session.id })
        assertEquals(listOf("f1"), appDir(vm).rows[0].forks.map { it.id })

        // The filter lives in the view model only: a new one, as after a restart, shows every branch.
        vm.filterBranch(vm.state.value.groups!![0], appDir(vm), "dev")
        val again = SessionsViewModel("m-1", fleet, relay, store)
        withTimeout(5_000) { again.state.first { it.groups != null } }
        assertNull(appDir(again).branchFilter)
        assertEquals(4, appDir(again).shown.size)
    }

    @Test fun theBusyQuestionNamesASessionInTheCheckoutNotOneInAWorktree() = runTest(dispatcher) {
        val working = twoBranches.copy(sessions = twoBranches.sessions.map { if (it.id == "d1") it.copy(state = SessionState.Working) else it })
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), working)
        relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(true))
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        vm.switchBranch(appDir(vm), "main")
        assertEquals("旧分支上的", vm.state.value.switchAsk?.sessionName)
    }

    @Test fun branchesGitNoLongerListsAreDeleted() {
        val dir = groupSessions(twoBranches, emptyMap())[0].dirs.single()
        assertEquals("nothing is deleted before git answers", emptyList<String>(), dir.goneBranches)
        assertEquals("nor when the read failed", emptyList<String>(), dir.copy(branches = GitBranchesResponse()).goneBranches)
        assertEquals(listOf("dev"), dir.copy(branches = GitBranchesResponse("main", listOf("main"))).goneBranches)
        val detached = dir.copy(sessions = dir.sessions + session("h", "h", SessionState.Idle, "default", cwd = "/p/app").copy(branch = "HEAD"))
        assertEquals(emptyList<String>(), detached.copy(branches = GitBranchesResponse("main", listOf("main", "dev"))).goneBranches)
    }

    @Test fun rowsNameTheirBranchOnlyWhenTheCheckoutSpansBranches() {
        val (app, relay) = groupSessions(branchSessions, emptyMap())[0].dirs
        assertFalse("clauderc-app's own sessions are all on dev; the worktree does not count", app.rowsShowBranch)
        assertTrue("relay-svc has fix-reconnect and main", relay.rowsShowBranch)
        assertEquals("before git answers, the latest session in the checkout gives the branch", "fix-reconnect", relay.currentBranch)
        assertNull(dirGroups(listOf(session("x", "x", SessionState.Idle, "default", cwd = "/tmp/x"))).single().branch)
    }

    @Test fun switchingRunsGitSwitchAndAsksFirstWhileASessionWorks() = runTest(dispatcher) {
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), twoBranches)
        relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        val messages = mutableListOf<String>()
        val collect = scope.launch { vm.messages.collect { messages += it } }

        vm.switchBranch(appDir(vm), "dev")
        assertEquals(listOf(GitSwitchRequest("/p/app", "dev")), relay.sent(Method.GIT_SWITCH).map { it.decode(GitSwitchRequest.serializer()) })
        assertEquals(listOf("已切换到 dev"), messages)
        assertNull(vm.state.value.switchAsk)

        relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(true))
        vm.switchBranch(appDir(vm), "dev")
        assertEquals("not switched yet", 1, relay.sent(Method.GIT_SWITCH).size)
        // Only the worktree session works: the agent's busy came from elsewhere, so the question names no session.
        assertEquals(BranchSwitch("/p/app", "app", "dev", null), vm.state.value.switchAsk)
        vm.dismissSwitch()
        assertNull(vm.state.value.switchAsk)
        assertEquals(1, relay.sent(Method.GIT_SWITCH).size)

        vm.switchBranch(appDir(vm), "dev")
        vm.confirmSwitch()
        assertEquals(2, relay.sent(Method.GIT_SWITCH).size)
        assertNull(vm.state.value.switchAsk)
        collect.cancel()
    }

    @Test fun switchingAsksWhenTheBusyCheckFails() = runTest(dispatcher) {
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), twoBranches)
        relay.fail(Method.DIR_BUSY, ErrorCode.TIMEOUT, "读取会话列表超过 30 秒未完成")
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }

        vm.switchBranch(appDir(vm), "dev")
        assertTrue("not switched before the user says so", relay.sent(Method.GIT_SWITCH).isEmpty())
        assertEquals(BranchSwitch("/p/app", "app", "dev", null, unsure = true), vm.state.value.switchAsk)
        assertEquals("不确定 claude 是否在这个目录工作", busyTitle(vm.state.value.switchAsk!!.unsure))
        vm.confirmSwitch()
        assertEquals(listOf(GitSwitchRequest("/p/app", "dev")), relay.sent(Method.GIT_SWITCH).map { it.decode(GitSwitchRequest.serializer()) })

        // The phone gives up waiting on its own: that asks too.
        relay.on(Method.DIR_BUSY) { withTimeout(10) { awaitCancellation() } }
        vm.switchBranch(appDir(vm), "dev")
        advanceTimeBy(100)
        assertEquals(true, vm.state.value.switchAsk?.unsure)
        assertEquals(1, relay.sent(Method.GIT_SWITCH).size)
    }

    @Test fun usageIsReadWhenThePageOpensAndOnRefresh() = runTest(dispatcher) {
        relay.respond(Method.USAGE_GET, UsageResponse.serializer(), UsageResponse(available = true, fiveHour = UsageWindow(60.0), sevenDay = UsageWindow(70.0)))
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.usage != null } }
        assertEquals(listOf("m-1"), relay.sent(Method.USAGE_GET).map { it.machine })
        vm.refresh()
        withTimeout(5_000) { vm.state.first { !it.refreshing } }
        assertEquals(2, relay.sent(Method.USAGE_GET).size)
        assertEquals(70.0, vm.state.value.usage!!.sevenDay!!.utilization, 0.0)
    }

    @Test fun switchingBranchIgnoresSecondTapWhileInFlight() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), twoBranches)
        relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
        relay.on(Method.GIT_SWITCH) {
            gate.await()
            kotlinx.serialization.json.JsonObject(emptyMap())
        }
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }

        val dir = appDir(vm)
        vm.switchBranch(dir, "dev")
        vm.switchBranch(dir, "feat")
        assertEquals("only the first switch request goes out", listOf(GitSwitchRequest("/p/app", "dev")), relay.sent(Method.GIT_SWITCH).map { it.decode(GitSwitchRequest.serializer()) })
        assertEquals(1, relay.sent(Method.DIR_BUSY).size)

        gate.complete(Unit)
        vm.switchBranch(dir, "feat")
        assertEquals(2, relay.sent(Method.GIT_SWITCH).size)
    }

    @Test fun lostSwitchResultIsOnlyReportedAsRereadAfterTheBranchListArrives() = runTest(dispatcher) {
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), twoBranches)
        relay.respond(Method.DIR_BUSY, DirBusyResponse.serializer(), DirBusyResponse(false))
        relay.respond(Method.GIT_BRANCHES, GitBranchesResponse.serializer(), GitBranchesResponse("main", listOf("main", "dev")))
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }

        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        relay.on(Method.GIT_BRANCHES) {
            answer.await()
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(GitBranchesResponse.serializer(), GitBranchesResponse("dev", listOf("main", "dev")))
        }
        relay.on(Method.GIT_SWITCH) { throw java.io.IOException("socket closed") }
        vm.switchBranch(appDir(vm), "dev")
        assertEquals("结果未知", vm.messages.first())
        assertNull(kotlinx.coroutines.withTimeoutOrNull(1) { vm.messages.first() })
        answer.complete(Unit)
        assertEquals("已重新读取", vm.messages.first())
        withTimeout(5_000) { vm.state.first { it.groups?.firstOrNull()?.dirs?.singleOrNull()?.branches?.current == "dev" } }
        assertEquals(1, relay.sent(Method.GIT_SWITCH).size)
    }

    @Test fun staleBranchesResponseDoesNotOverwriteNewerOne() = runTest(dispatcher) {
        val firstGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), twoBranches)
        relay.on(Method.GIT_BRANCHES) {
            val n = ++calls
            if (n == 2) firstGate.await()
            val out = when (n) {
                2 -> GitBranchesResponse(current = "stale", local = listOf("main", "stale"))
                3 -> GitBranchesResponse(current = "fresh", local = listOf("main", "fresh"))
                else -> GitBranchesResponse(current = "main", local = listOf("main"))
            }
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(GitBranchesResponse.serializer(), out)
        }
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }

        val dir = appDir(vm)
        // Call #2 blocks, call #3 returns immediately with "fresh".
        vm.openBranches(dir)
        vm.openBranches(dir)
        assertEquals("fresh", appDir(vm).branches?.current)
        // Call #2 arrives late: must not overwrite "fresh".
        firstGate.complete(Unit)
        assertEquals("fresh", appDir(vm).branches?.current)
    }

    @Test fun pendingDotAndFleetSessionsDropOfflineMachinesAndUnpairedRelays() = runTest(dispatcher) {
        val work = clauderc.app.data.Credential("wss://relay.example.com", "d-1", "t-1")
        val home = clauderc.app.data.Credential("wss://home.example.net", "d-2", "t-2")
        val a = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-1", "工作室 Mac mini"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), sampleSessions)
        }
        val b = FakeRelay().apply {
            respond(Method.MACHINES_LIST, MachinesListResponse.serializer(), MachinesListResponse(listOf(machine("m-9", "家里的 iMac"))))
            respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), SessionList(listOf(session("s-ok", "已完成", SessionState.Idle, "default")), sampleProfiles))
        }
        val hub = clauderc.app.net.RelayHub(scope) { if (it.relay == work.relay) a else b }
        val fleet = Fleet(hub, scope)
        hub.setCredentials(listOf(work, home))
        assertTrue(clauderc.app.hasPendingOnline(fleet.machines.value, fleet.sessions.value))

        a.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-1", "工作室 Mac mini", online = false))
        assertFalse("offline machine does not light the dot", clauderc.app.hasPendingOnline(fleet.machines.value, fleet.sessions.value))

        a.event(Method.MACHINE_STATUS, null, Machine.serializer(), machine("m-1", "工作室 Mac mini", online = true))
        assertTrue(clauderc.app.hasPendingOnline(fleet.machines.value, fleet.sessions.value))

        hub.setCredentials(listOf(home))
        assertFalse("unpaired relay's sessions are pruned from fleet", "m-1" in fleet.sessions.value)
        assertFalse(clauderc.app.hasPendingOnline(fleet.machines.value, fleet.sessions.value))
    }

    @Test fun automaticMachineSwitchClearsTheDirectoryFilter() {
        val selection = clauderc.app.Selection()
        selection.openSessions("old")
        selection.openSessionDir("/old/repo")

        selection.syncMachines(listOf(machine("new", "new Mac")), onMachineTab = true)

        assertEquals("new", selection.machineId.value)
        assertEquals(null, selection.sessionDir.value)
    }

    @Test fun firstAutomaticPickKeepsTheDirectoryChosenInTheDrawer() {
        val selection = clauderc.app.Selection()
        selection.openSessionDir("/new/repo")

        selection.syncMachines(listOf(machine("new", "new Mac")), onMachineTab = true)

        assertEquals("new", selection.machineId.value)
        assertEquals("/new/repo", selection.sessionDir.value)
    }

    @Test fun defaultPickedMachineStaysFixedWhenItGoesOffline() {
        val selection = clauderc.app.Selection()
        val bothOnline = listOf(machine("m-1", "工作室 Mac mini"), machine("m-2", "家里的 iMac"))
        selection.syncMachines(bothOnline, onMachineTab = true)
        assertEquals("m-1", selection.machineId.value)
        assertEquals("m-1", selection.effectiveMachine(bothOnline))

        val firstOffline = listOf(machine("m-1", "工作室 Mac mini", online = false), machine("m-2", "家里的 iMac"))
        selection.syncMachines(firstOffline, onMachineTab = true)
        assertEquals("m-1 stays fixed after going offline", "m-1", selection.machineId.value)
        assertEquals("m-1", selection.effectiveMachine(firstOffline))

        val firstRemoved = listOf(machine("m-2", "家里的 iMac"))
        selection.syncMachines(firstRemoved, onMachineTab = true)
        assertEquals("unpaired machine falls back to an online one", "m-2", selection.machineId.value)
    }

    @Test fun staleSubscribeResponseDoesNotOverwriteNewerSessionsPush() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var subCalls = 0
        relay.on(Method.SESSIONS_SUBSCRIBE) {
            val n = ++subCalls
            val list = if (n == 1) {
                sampleSessions.copy(rev = 1)
            } else {
                gate.await()
                sampleSessions.copy(rev = 2)
            }
            clauderc.app.protocol.ProtocolJson.encodeToJsonElement(SessionList.serializer(), list)
        }
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        assertEquals(SessionState.Working, vm.state.value.groups!![0].sessions.first { it.id == "s-work" }.state)

        // Start a refresh (sessions.subscribe) that will return stale rev=2.
        vm.refresh()
        assertEquals(2, subCalls)

        // Meanwhile a newer push with rev=5 arrives marking s-work Idle.
        val newer = sampleSessions.copy(
            sessions = sampleSessions.sessions.map { if (it.id == "s-work") it.copy(state = SessionState.Idle) else it },
            rev = 5,
        )
        relay.event(Method.SESSIONS_CHANGED, "m-1", SessionList.serializer(), newer)
        assertEquals(SessionState.Idle, vm.state.value.groups!![0].sessions.first { it.id == "s-work" }.state)

        // Now the stale rev=2 subscribe response lands: must not overwrite rev=5.
        gate.complete(Unit)
        assertEquals(SessionState.Idle, vm.state.value.groups!![0].sessions.first { it.id == "s-work" }.state)
    }

    @Test fun uncertainSessionCreateSucceedsWhenNamedSessionAppearsAfterResubscribe() = runTest(dispatcher) {
        val sendGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        relay.on(Method.SESSION_CREATE) {
            sendGate.await()
            throw clauderc.app.net.NotConnectedException()
        }
        val vm = createForm()
        vm.setDir("/Users/me/notes")
        vm.setName("断线新建")
        vm.submit()
        assertEquals(CREATE_SESSION_TIMEOUT_MILLIS, relay.sent(Method.SESSION_CREATE).single().timeoutMillis)
        assertEquals(120_000L, relay.sent(Method.SESSION_CREATE).single().timeoutMillis)

        // Connection drops while session.create is in flight: stays submitting while outcome is unknown.
        relay.state.value = ConnectionState.Waiting(1, 0)
        sendGate.complete(Unit)
        assertTrue(vm.state.value.submitting)
        assertNull(vm.state.value.note)

        // Reconnect: resubscribed session list now contains the new named session -> treated as success.
        val withCreated = sampleSessions.copy(
            sessions = sampleSessions.sessions + session("s-created", "断线新建", SessionState.Working, "api.anthropic.com", cwd = "/Users/me/notes"),
        )
        relay.respond(Method.SESSIONS_SUBSCRIBE, SessionList.serializer(), withCreated)
        relay.state.value = ConnectionState.Connected
        assertEquals("s-created", withTimeout(5_000) { vm.created.first() })
        assertFalse(vm.state.value.submitting)
        assertNull(vm.state.value.note)
    }

    @Test fun duplicateRemoveWhileInFlightSendsOnlyOnceAndAllowsRetryAfterFailure() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var fail = true
        relay.on(Method.SESSION_REMOVE) {
            gate.await()
            if (fail) throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "移出失败")
            kotlinx.serialization.json.JsonObject(emptyMap())
        }
        val fleet = Fleet(relay, scope)
        val vm = SessionsViewModel("m-1", fleet, relay, profileNames(tmp.root, scope))
        withTimeout(5_000) { vm.state.first { it.groups != null } }
        val stopped = vm.state.value.groups!!.flatMap { it.sessions }.first { it.id == "s-stop" }

        vm.remove(stopped)
        vm.remove(stopped)
        assertEquals("duplicate remove while in flight must not send twice", 1, relay.sent(Method.SESSION_REMOVE).size)

        gate.complete(Unit)
        assertEquals(1, vm.state.value.removeFailed)

        fail = false
        vm.remove(stopped)
        assertEquals("can remove again after failure", 2, relay.sent(Method.SESSION_REMOVE).size)
    }

    @Test fun removalFailureAfterLeavingReportsTheOriginalSession() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        relay.on(Method.SESSION_REMOVE) {
            gate.await()
            throw clauderc.app.net.RemoteException(ErrorCode.INTERNAL, "移出被拒")
        }
        val notices = mutableListOf<String>()
        val vm = SessionsViewModel("m-1", Fleet(relay, scope), relay, profileNames(tmp.root, scope), appScope = scope, onNotice = { notices += it })
        val stopped = withTimeout(5_000) { vm.state.first { it.groups != null } }.groups!!.flatMap { it.sessions }.single { it.id == "s-stop" }
        vm.remove(stopped)
        vm.setPageVisibility { false }
        vm.viewModelScope.cancel()
        gate.complete(Unit)

        assertEquals("m-1", relay.sent(Method.SESSION_REMOVE).single().machine)
        assertEquals(listOf("移出失败：landing 页，移出被拒"), notices)
    }
}
