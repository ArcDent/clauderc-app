package clauderc.app.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import clauderc.app.data.DraftStore
import clauderc.app.data.Fleet
import clauderc.app.data.ProfileNameStore
import clauderc.app.git.GitOp
import clauderc.app.git.GitReread
import clauderc.app.git.UnknownGitResult
import clauderc.app.git.busyTitle
import clauderc.app.git.failureOf
import clauderc.app.git.gitMachineOnline
import clauderc.app.git.gitResultUnknown
import clauderc.app.net.ConnectionState
import clauderc.app.net.Relay
import clauderc.app.net.RemoteException
import clauderc.app.net.call
import clauderc.app.protocol.DirBusyResponse
import clauderc.app.protocol.DirRequest
import clauderc.app.protocol.Empty
import clauderc.app.protocol.ErrorCode
import clauderc.app.protocol.GitBranchesResponse
import clauderc.app.protocol.GitSwitchRequest
import clauderc.app.protocol.Machine
import clauderc.app.protocol.Method
import clauderc.app.protocol.Profile
import clauderc.app.protocol.ProfileForgetRequest
import clauderc.app.protocol.ProfileKind
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionIdRequest
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.SessionState
import clauderc.app.protocol.UsageGetRequest
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.Warmup
import clauderc.app.protocol.WarmupSetRequest
import clauderc.app.ui.baseName
import clauderc.app.ui.components.WarmupUiState
import clauderc.app.ui.needsReply
import clauderc.app.ui.profileTitle
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class SessionGroup(
    val profile: Profile,
    val title: String,
    /** True when the title is the raw API host, shown in mono. */
    val titleIsHost: Boolean,
    /** The host shown after a custom name, or the reason for the 「其他」 group. */
    val note: String?,
    val sessions: List<Session>,
    /** Folded on the session page: only the header shows, with the counts. */
    val collapsed: Boolean = false,
    /** Working directories folded inside the group. */
    val foldedDirs: Set<String> = emptySet(),
    /** Ids of the sessions whose forks are folded under them. */
    val foldedForks: Set<String> = emptySet(),
    /** Directory to the branch its rows are narrowed to; kept in memory only. */
    val branchFilters: Map<String, String> = emptyMap(),
    /** Directory to its branches as git.branches last answered. */
    val branches: Map<String, GitBranchesResponse> = emptyMap(),
) {
    /** The second level of the session page: the sessions by working directory. */
    val dirs: List<DirGroup> = dirGroups(sessions, foldedDirs, foldedForks, branchFilters, branches)

    val canCreate get() = profile.kind != ProfileKind.Other
    val canRename get() = profile.kind != ProfileKind.Other
    val canForget get() = sessions.isEmpty() && profile.kind == ProfileKind.Endpoint
    val pending get() = sessions.count { it.state == SessionState.Pending }
}

/** One working directory inside a profile group. */
data class DirGroup(
    /** The directory the sessions are listed under: for a session in a git worktree, the checkout it came from. */
    val cwd: String,
    /** The folder name, with its parent when another folder in the group has the same name. */
    val title: String,
    val sessions: List<Session>,
    val collapsed: Boolean = false,
    /** Ids of the sessions whose forks are folded under them. */
    val foldedForks: Set<String> = emptySet(),
    /** The branch the rows are narrowed to; null shows every branch. */
    val branchFilter: String? = null,
    /** The directory's branches as git.branches last answered; null before the first answer. */
    val branches: GitBranchesResponse? = null,
) {
    /** The sessions on [branchFilter], worktree sessions included; all of them without a filter. */
    val shown: List<Session> = if (branchFilter == null) sessions else sessions.filter { it.branch == branchFilter }

    val pending get() = shown.count { it.state == SessionState.Pending }

    /** The rows in order: each fork right under the session it came from. */
    val rows: List<SessionNode> = forkTree(shown, foldedForks)

    /**
     * The branch checked out in the directory: git's answer, else the branch of the latest session
     * working in the checkout itself. Null outside a git repository.
     */
    val currentBranch: String? = branches?.current?.takeIf { it.isNotEmpty() }
        ?: sessions.filter { it.worktree == null && it.branch != null }.maxByOrNull { it.lastActiveAt }?.branch

    /** What the title shows: the branch the rows are narrowed to, else the current one. */
    val branch: String? get() = branchFilter ?: currentBranch

    /** The sessions in the checkout itself are on more than one branch, so each row names its own. */
    val rowsShowBranch: Boolean = sessions.filter { it.worktree == null }.mapNotNull { it.branch }.toSet().size > 1

    /**
     * Branches sessions are on that git no longer lists, deleted since, in the order of the sessions. Empty
     * until git answered, and when it could not: then every branch would look deleted. A detached HEAD is no branch.
     */
    val goneBranches: List<String> = branches?.takeIf { it.current.isNotEmpty() || it.local.isNotEmpty() }
        ?.let { b -> sessions.mapNotNull { it.branch }.distinct().filter { it != "HEAD" && it !in b.local } }
        .orEmpty()
}

/** A row of a directory: a session and the forks hung under it, which fold away when [forksCollapsed]. */
data class SessionNode(val session: Session, val forks: List<Session> = emptyList(), val forksCollapsed: Boolean = false)

/** The directory a session is listed under: a worktree session's original checkout. */
fun listedDir(s: Session): String = s.dir ?: s.cwd

/**
 * Hangs each fork under the session it came from, keeping the order of [sessions] at both levels. A
 * fork of a fork goes under the first session of the chain; a fork whose source is not in [sessions]
 * is a row of its own.
 */
fun forkTree(sessions: List<Session>, folded: Set<String> = emptySet()): List<SessionNode> {
    val byId = sessions.associateBy { it.id }
    val roots = sessions.associate { it.id to root(it, byId).id }
    val forks = sessions.filter { roots[it.id] != it.id }.groupBy { roots.getValue(it.id) }
    return sessions.filter { roots[it.id] == it.id }.map { s ->
        val kids = forks[s.id].orEmpty()
        SessionNode(s, kids, kids.isNotEmpty() && s.id in folded)
    }
}

/** Finds the first available ancestor; a cycle leaves the session as its own root. */
private fun root(s: Session, byId: Map<String, Session>): Session {
    var r = s
    val seen = mutableSetOf(s.id)
    while (true) {
        val p = r.forkOf?.let(byId::get) ?: return r
        if (!seen.add(p.id)) return s
        r = p
    }
}

internal fun isRecentlyActive(s: Session, nowEpochSec: Long): Boolean {
    if (s.state == SessionState.Stopped) return false
    val delta = nowEpochSec - s.lastActiveAt.epochSecond
    return delta in -60L..900L
}

internal fun activeOrder(s: Session): Int = when {
    s.state == SessionState.Pending -> 0
    needsReply(s) -> 1
    s.state == SessionState.Working -> 2
    else -> 3
}

/** Keeps the root of each active family, with only active forks beneath it. */
internal fun activeForkTree(
    sessions: List<Session>,
    keptStopped: Set<String> = emptySet(),
    isActive: (Session) -> Boolean,
): List<SessionNode> {
    val byId = sessions.associateBy { it.id }
    fun kept(s: Session) = s.state == SessionState.Stopped && s.id in keptStopped
    val forkOrder = compareBy<Session>(::activeOrder)
        .thenByDescending(::kept)
        .thenByDescending { it.lastActiveAt }
    return sessions.filter(isActive).groupBy { root(it, byId) }.entries
        .sortedWith(
            compareBy<Map.Entry<Session, List<Session>>> { it.value.minOf(::activeOrder) }
                .thenByDescending { (_, active) -> active.all { activeOrder(it) == 3 } && active.any(::kept) }
                .thenByDescending { (_, active) -> active.maxOf { it.lastActiveAt } },
        )
        .map { (root, active) -> SessionNode(root, active.filter { it.id != root.id }.sortedWith(forkOrder)) }
}

/**
 * Splits a group's [sessions] by the directory they are listed under, keeping their order inside
 * each. Directories with a session waiting for the user come first, then the most recently active.
 */
fun dirGroups(
    sessions: List<Session>,
    folded: Set<String> = emptySet(),
    foldedForks: Set<String> = emptySet(),
    branchFilters: Map<String, String> = emptyMap(),
    branches: Map<String, GitBranchesResponse> = emptyMap(),
): List<DirGroup> {
    val byDir = sessions.groupBy(::listedDir)
    val sameName = byDir.keys.groupingBy { baseName(it) }.eachCount()
    return byDir.entries
        .sortedWith(
            compareByDescending<Map.Entry<String, List<Session>>> { (_, list) -> list.any { it.state == SessionState.Pending } }
                .thenByDescending { (_, list) -> list.maxOf { it.lastActiveAt } },
        )
        .map { (cwd, list) ->
            val name = baseName(cwd)
            val parent = baseName(cwd.trimEnd('/').substringBeforeLast('/', ""))
            val title = if ((sameName[name] ?: 0) > 1 && parent.isNotEmpty()) "$parent/$name" else name
            DirGroup(cwd, title, list, cwd in folded, foldedForks, branchFilters[cwd], branches[cwd])
        }
}

/** Groups sessions by profile in the agent's order, pending first, then most recent first. */
fun groupSessions(
    list: SessionList, names: Map<String, String>, folded: Set<String> = emptySet(),
    foldedDirs: Map<String, Set<String>> = emptyMap(), foldedForks: Set<String> = emptySet(),
    branchFilters: Map<String, Map<String, String>> = emptyMap(), branches: Map<String, GitBranchesResponse> = emptyMap(),
): List<SessionGroup> {
    val profiles = list.profiles.toMutableList()
    val known = profiles.map { it.id }.toSet()
    // Sessions that point at an unknown profile still need a home: the 「其他」 group.
    val other = profiles.firstOrNull { it.kind == ProfileKind.Other } ?: Profile("other", ProfileKind.Other)
    if (list.sessions.any { it.profileId !in known } && other !in profiles) profiles += other
    val ordered = profiles.filter { it.kind != ProfileKind.Other } + profiles.filter { it.kind == ProfileKind.Other }
    return ordered.map { p ->
        val members = list.sessions.filter { s -> s.profileId == p.id || (p == other && s.profileId !in known) }
        val custom = names[p.id]
        SessionGroup(
            profile = p,
            title = profileTitle(p, custom),
            titleIsHost = custom == null && p.kind == ProfileKind.Endpoint,
            note = when {
                p.kind == ProfileKind.Other -> "读不到启动参数"
                custom != null && p.kind == ProfileKind.Endpoint -> p.id
                else -> null
            },
            sessions = members.sortedWith(
                compareByDescending<Session> { it.state == SessionState.Pending }.thenByDescending { it.lastActiveAt },
            ),
            collapsed = p.id in folded,
            foldedDirs = foldedDirs[p.id].orEmpty(),
            foldedForks = foldedForks,
            branchFilters = branchFilters[p.id].orEmpty(),
            branches = branches,
        )
    }
}

data class SessionsUiState(
    val machine: Machine? = null,
    /** Null until the machine's first session list arrives. */
    val groups: List<SessionGroup>? = null,
    val refreshing: Boolean = false,
    /** The plan usage of the machine's Claude login; shown only when available. */
    val usage: UsageResponse? = null,
    /** Account warmup switches and peer lock state. */
    val warmup: WarmupUiState = WarmupUiState(),
    /** A branch switch waiting for the user, because a session is working in the directory. */
    val switchAsk: BranchSwitch? = null,
    /** Session id to the text typed into its composer and not sent yet. */
    val drafts: Map<String, String> = emptyMap(),
    /** Session ids whose session.stop has not returned yet. */
    val stopping: Set<String> = emptySet(),
    /** Session ids whose session.remove is still in flight or waiting for the list to drop them. */
    val removing: Set<String> = emptySet(),
    /** Increments whenever a session.remove fails, so a row folded away in the UI opens back up. */
    val removeFailed: Int = 0,
    val forgetFailed: Int = 0,
    val branchReadFailures: Set<String> = emptySet(),
)

/** A switch of [dir] to [branch]; [sessionName] is a session working there, named in the question; [unsure] when dir.busy failed. */
data class BranchSwitch(val dir: String, val title: String, val branch: String, val sessionName: String?, val unsure: Boolean = false)

/** What the user set on this phone for the machine's groups. */
private data class GroupSettings(
    val names: Map<String, String>,
    val folded: Set<String>,
    val foldedDirs: Map<String, Set<String>>,
    val foldedForks: Set<String>,
    val drafts: Map<String, String>,
)

class SessionsViewModel(
    private val machineId: String,
    private val fleet: Fleet,
    private val relay: Relay,
    private val names: ProfileNameStore,
    /** The drafts the rows show in place of their second line; null shows none. */
    drafts: DraftStore? = null,
    private val appScope: CoroutineScope? = null,
    private val onNotice: (String) -> Unit = {},
) : ViewModel() {
    private var cleared = false
    private var pageVisible: () -> Boolean = { true }
    private val onPage get() = !cleared && pageVisible()

    internal fun setPageVisibility(visible: () -> Boolean) { pageVisible = visible }

    override fun onCleared() { cleared = true }

    private val refreshing = MutableStateFlow(false)
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    /** Stops and removals already shown while the agent is still on them; null means removed. */
    private val pendingActs = MutableStateFlow<Map<String, SessionState?>>(emptyMap())

    /** Counts refused removals so the UI restores a row that folded away before session.remove failed. */
    private val removeFailed = MutableStateFlow(0)

    private data class ForgetState(val ids: Set<String> = emptySet(), val failed: Int = 0)
    private val forgetting = MutableStateFlow(ForgetState())

    private val usage = MutableStateFlow<UsageResponse?>(null)
    private val warmup = MutableStateFlow(WarmupUiState())

    private enum class WarmupLoadState { Idle, Loading, Ready, Failed }

    private sealed interface PeerWarmupCheck {
        data object NotActive : PeerWarmupCheck
        data class Active(val name: String, val warmup: Warmup) : PeerWarmupCheck
        data object Failed : PeerWarmupCheck
    }

    private data class WarmupOp(val seq: Long, val weekly: Boolean, val fiveHour: Boolean, val only: String)
    private val warmupOps = Channel<WarmupOp>(Channel.UNLIMITED)
    private val latestWarmupSeqBySwitch = mutableMapOf<String, Long>()
    private var warmupSeq = 0L
    private var warmupSettled = 0L
    /** Last local Warmup confirmed by the agent (from warmup.get or any succeeded warmup.set). */
    private var confirmedWarmup: Warmup? = null
    private var warmupReadDiscarded = false
    private var warmupWriteUnknown = false
    private var warmupLoadState = WarmupLoadState.Idle
    private var warmupLoadGen = 0L
    private var warmupLoadJob: Job? = null
    private var warmupCheckJob: Job? = null
    private var usageGen = 0L
    private val usageOpen = MutableStateFlow(false)
    private var relayOnline = true

    private val groupSettings = combine(
        names.names(machineId),
        names.collapsed(machineId),
        names.collapsedDirs(machineId),
        names.collapsedForks(machineId),
        drafts?.drafts(machineId) ?: flowOf(emptyMap()),
        ::GroupSettings,
    )
    private data class ActivityState(
        val refreshing: Boolean,
        val acts: Map<String, SessionState?>,
        val usage: UsageResponse?,
        val removeFailed: Int,
        val stopping: Set<String>,
    )
    private val activity = combine(
        combine(refreshing, pendingActs, usage, removeFailed, fleet.stopping.map { it[machineId].orEmpty() }.distinctUntilChanged(), ::ActivityState),
        forgetting,
        warmup,
        ::Triple,
    )

    /** Profile id to directory to the branch its rows are narrowed to; only in memory, so a restart shows every branch. */
    private val branchFilters = MutableStateFlow<Map<String, Map<String, String>>>(emptyMap())

    /** Directory to its last branch answer; a null entry means the first read failed. */
    private val branches = MutableStateFlow<Map<String, GitBranchesResponse?>>(emptyMap())
    private val branchRereads = mutableSetOf<String>()

    private val switchAsk = MutableStateFlow<BranchSwitch?>(null)
    private val git = combine(branchFilters, branches, switchAsk, ::Triple)

    val state: StateFlow<SessionsUiState> = combine(fleet.machines, fleet.sessions, groupSettings, activity, git) { machines, sessions, settings, (act, forget, warm), (filters, known, ask) ->
        val cached = known.mapNotNull { (dir, response) -> response?.let { dir to it } }.toMap()
        SessionsUiState(
            machine = machines?.firstOrNull { it.id == machineId },
            groups = sessions[machineId]?.let { list ->
                groupSessions(
                    list.withActs(act.acts), settings.names, settings.folded, settings.foldedDirs, settings.foldedForks, filters, cached,
                ).filterNot { it.profile.id in forget.ids }
            },
            refreshing = act.refreshing,
            usage = act.usage,
            warmup = warm,
            switchAsk = ask,
            drafts = settings.drafts,
            stopping = act.stopping,
            removing = act.acts.filterValues { it == null }.keys,
            removeFailed = act.removeFailed,
            forgetFailed = forget.failed,
            branchReadFailures = known.filterValues { it == null }.keys,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SessionsUiState())

    /** Directories whose branches have been asked for since the page opened or was last refreshed. */
    private val asked = mutableSetOf<String>()
    private val retriedBranches = mutableSetOf<String>()

    /** Per-directory generation counter so an older git.branches answer never overwrites a newer one. */
    private val branchGen = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()

    /** True while a branch switch (dir.busy through git.switch) is in flight; ignores a second tap. */
    private val switching = MutableStateFlow(false)

    init {
        loadUsage()
        viewModelScope.launch {
            for (op in warmupOps) {
                // A newer edit to the other switch no longer replaces this write.
                if (op.seq != latestWarmupSeqBySwitch[op.only]) continue
                try {
                    val res = relay.call(
                        Method.WARMUP_SET, machineId, WarmupSetRequest(op.weekly, op.fiveHour, only = op.only),
                        WarmupSetRequest.serializer(), Warmup.serializer(),
                    )
                    warmupWriteUnknown = false
                    confirmedWarmup = res
                    if (op.seq == warmupSeq) {
                        // A queued write may still time out, so only the last one ends the reread.
                        warmupReadDiscarded = false
                        warmupSettled = op.seq
                        warmup.update { it.copy(local = res) }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (e is TimeoutCancellationException) warmupWriteUnknown = true
                    if (op.seq == warmupSeq) warmupSettled = op.seq
                    if (op.seq == latestWarmupSeqBySwitch[op.only]) {
                        val rollback = confirmedWarmup
                        warmup.update { cur ->
                            val local = when {
                                op.seq == warmupSeq || rollback == null -> rollback
                                op.only == "weekly" -> cur.local?.copy(weekly = rollback.weekly)
                                else -> cur.local?.copy(fiveHour = rollback.fiveHour)
                            }
                            cur.copy(local = local)
                        }
                        _messages.send(
                            when {
                                e is TimeoutCancellationException -> "目标机没有回应，预热设置可能没保存"
                                e is RemoteException && e.code == ErrorCode.UNKNOWN_METHOD -> "这台目标机的程序还不支持预热"
                                e is RemoteException -> e.message?.ifEmpty { null } ?: "设置预热失败"
                                else -> "设置预热失败：${e.message}"
                            },
                        )
                    }
                }
                reconcileDiscardedWarmup()
            }
        }
        viewModelScope.launch {
            relay.stateOf(machineId).collect {
                val wasOnline = relayOnline
                relayOnline = it == ConnectionState.Connected
                if (!wasOnline && relayOnline && usageOpen.value) reloadWarmup()
            }
        }
        // Re-check warmup across online peers whenever the set of online machines changes while the usage panel is open.
        viewModelScope.launch {
            var prevOnline: Map<String, String?>? = null
            fleet.machines
                .map { list -> list.orEmpty().filter { it.online }.associate { it.id to it.connId } }
                .distinctUntilChanged()
                .collect { online ->
                    val changed = prevOnline != null && prevOnline != online
                    prevOnline = online
                    if (changed && usageOpen.value) {
                        reloadWarmup()
                    }
                }
        }
        // Each directory in a git repository reads its branches once, when it first shows up.
        viewModelScope.launch {
            fleet.sessions.map { gitDirs(it[machineId]) }.distinctUntilChanged().collect { dirs ->
                dirs.filter { asked.add(it) }.forEach(::loadBranches)
            }
        }
    }

    private fun gitDirs(list: SessionList?): Set<String> =
        list?.sessions.orEmpty().filter { it.branch != null }.map(::listedDir).toSet()

    private fun loadBranches(dir: String) {
        val gen = branchGen.computeIfAbsent(dir) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet()
        branches.update { if (it[dir] == null) it - dir else it }
        viewModelScope.launch {
            val b = try {
                relay.call(Method.GIT_BRANCHES, machineId, DirRequest(dir), DirRequest.serializer(), GitBranchesResponse.serializer())
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                if (branchGen[dir]?.get() != gen || branches.value[dir] != null) return@launch
                branches.update { it + (dir to null) }
                if (dir !in retriedBranches) {
                    // Let a newer read take over if one starts during the delay.
                    delay(3_000)
                    if (branchGen[dir]?.get() == gen && retriedBranches.add(dir)) loadBranches(dir)
                }
                return@launch
            }
            if (branchGen[dir]?.get() != gen) return@launch
            retriedBranches.remove(dir)
            branches.update { it + (dir to b) }
            if (branchRereads.remove(dir) && onPage) _messages.trySend(GitReread)
        }
    }

    /** The branch sheet opens: read the branches again, as they may have changed on the machine. */
    fun openBranches(dir: DirGroup) = loadBranches(dir.cwd)

    /** Narrows a directory's rows to [branch]; null shows every branch again. */
    fun filterBranch(group: SessionGroup, dir: DirGroup, branch: String?) {
        branchFilters.update { all ->
            val mine = all[group.profile.id].orEmpty().let { if (branch == null) it - dir.cwd else it + (dir.cwd to branch) }
            all + (group.profile.id to mine)
        }
    }

    /** Switches the directory to [branch] with git.switch, asking first when a session is working there or dir.busy fails, as the git page does. */
    fun switchBranch(dir: DirGroup, branch: String) {
        if (!switching.compareAndSet(false, true)) return
        (appScope ?: viewModelScope).launch(Dispatchers.Main.immediate) {
            // Null when the check failed, the phone's own request timeout included.
            val busy = try {
                relay.call(Method.DIR_BUSY, machineId, DirRequest(dir.cwd), DirRequest.serializer(), DirBusyResponse.serializer()).busy
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    null
                } else {
                    switching.value = false
                    throw e
                }
            } catch (_: Exception) {
                null
            }
            if (busy == false) {
                runSwitch(dir.cwd, branch)
            } else {
                switching.value = false
                // The agent counts only the sessions in the checkout itself; one in a worktree is not in the way.
                val name = dir.sessions.firstOrNull { it.state == SessionState.Working && it.worktree == null }?.let(::display)
                switchAsk.value = BranchSwitch(dir.cwd, dir.title, branch, name, unsure = busy == null)
                if (!onPage) onNotice("还没切换分支：${dir.title}，${busyTitle(busy == null)}")
            }
        }
    }

    fun confirmSwitch(ask: BranchSwitch? = switchAsk.value) {
        if (ask == null || switchAsk.value !== ask) return
        if (!switching.compareAndSet(false, true)) return
        switchAsk.value = null
        runSwitch(ask.dir, ask.branch)
    }

    fun dismissSwitch() {
        switchAsk.value = null
    }

    private fun runSwitch(dir: String, branch: String) {
        (appScope ?: viewModelScope).launch(Dispatchers.Main.immediate) {
            var unknown = false
            var reportReread = false
            try {
                relay.call(Method.GIT_SWITCH, machineId, GitSwitchRequest(dir, branch), GitSwitchRequest.serializer(), Empty.serializer())
                report("已切换到 $branch", "已切换到 $branch：${baseName(dir)}")
            } catch (e: Exception) {
                val name = baseName(dir)
                if (gitResultUnknown(e)) {
                    unknown = true
                    if (onPage) {
                        reportReread = true
                        _messages.trySend(UnknownGitResult)
                    } else onNotice("切换分支：$name，$UnknownGitResult")
                } else {
                    if (e is CancellationException) throw e
                    val failure = failureOf(GitOp.Switch(branch), (e as? RemoteException)?.code.orEmpty(), e.message.orEmpty())
                    val reason = failure.output.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
                    report(reason?.let { "${failure.title}：$it" } ?: failure.title, "${failure.title}：$name${reason?.let { "，$it" }.orEmpty()}")
                }
            } finally {
                switching.value = false
            }
            if (!cleared) viewModelScope.launch {
                if (unknown) {
                    gitMachineOnline(relay, fleet, machineId).first { it }
                    if (reportReread) branchRereads += dir
                }
                loadBranches(dir)
            }
        }
    }

    /** Reads the plan usage; when the read fails, what is shown stays. */
    private fun loadUsage() {
        val gen = ++usageGen
        viewModelScope.launch {
            try {
                val res = relay.call(Method.USAGE_GET, machineId, Empty(), Empty.serializer(), UsageResponse.serializer())
                if (gen != usageGen) return@launch
                val prevAccount = usage.value?.account?.id
                usage.value = res
                if (res.account?.id != prevAccount && usageOpen.value && warmupLoadState != WarmupLoadState.Loading) {
                    reloadWarmup(preloadedUsage = res)
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
            }
        }
    }

    private fun isMachineOnline(): Boolean =
        relayOnline && fleet.machine(machineId)?.online == true

    /**
     * Marks the usage panel open and reads warmup state for this machine and every other online machine,
     * using usage.get to identify same-account peers.
     */
    fun openUsage() {
        usageOpen.value = true
        reloadWarmup()
    }

    /** Marks the usage panel closed and cancels any in-flight warmup check. */
    fun closeUsage() {
        usageOpen.value = false
        warmupLoadGen++
        warmupLoadJob?.cancel()
        warmupLoadJob = null
        warmupCheckJob?.cancel()
        warmupCheckJob = null
        if (warmupLoadState == WarmupLoadState.Loading) warmupLoadState = WarmupLoadState.Idle
    }

    private suspend fun checkPeerWarmups(accountId: String, request: UsageGetRequest = UsageGetRequest()): List<PeerWarmupCheck> = coroutineScope {
        val localId = accountId.takeIf { it.isNotBlank() }
        val peers = fleet.machines.value.orEmpty().filter { it.online && it.id != machineId }
        peers.map { peer ->
            async {
                val peerUsage = try {
                    relay.call(Method.USAGE_GET, peer.id, request, UsageGetRequest.serializer(), UsageResponse.serializer())
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    return@async PeerWarmupCheck.Failed
                }
                val peerId = peerUsage.account?.id?.takeIf { it.isNotBlank() }
                if (peerId != null && localId != null && peerId != localId) return@async PeerWarmupCheck.NotActive
                if (peerUsage.account == null && !peerUsage.available && peerUsage.stale == null) return@async PeerWarmupCheck.NotActive
                val w = try {
                    relay.call(Method.WARMUP_GET, peer.id, Empty(), Empty.serializer(), Warmup.serializer())
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    return@async PeerWarmupCheck.Failed
                }
                when {
                    !w.weekly && !w.fiveHour -> PeerWarmupCheck.NotActive
                    peerId == null || localId == null -> PeerWarmupCheck.Failed
                    else -> PeerWarmupCheck.Active(peer.name, w)
                }
            }
        }.awaitAll()
    }

    private suspend fun readWarmupAccount(
        gen: Long, preloaded: UsageResponse? = null, request: UsageGetRequest = UsageGetRequest(), onFailure: () -> Unit = {},
    ): String? {
        val freshUsage = preloaded ?: try {
            relay.call(Method.USAGE_GET, machineId, request, UsageGetRequest.serializer(), UsageResponse.serializer())
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            if (gen == warmupLoadGen) {
                warmupLoadState = WarmupLoadState.Failed
                onFailure()
            }
            return null
        }
        if (gen != warmupLoadGen) return null
        usageGen++
        usage.value = freshUsage
        val accountId = freshUsage.account?.id
        if (accountId == null) {
            warmupLoadState = WarmupLoadState.Idle
            confirmedWarmup = null
            warmup.value = WarmupUiState()
        }
        return accountId
    }

    private fun summarizePeers(results: List<PeerWarmupCheck>) =
        results.filterIsInstance<PeerWarmupCheck.Active>().firstOrNull() to results.any { it is PeerWarmupCheck.Failed }

    private fun reloadWarmup(preloadedUsage: UsageResponse? = null) {
        warmupLoadJob?.cancel()
        warmupCheckJob?.cancel()
        warmupCheckJob = null
        val gen = ++warmupLoadGen
        if (!isMachineOnline()) {
            warmupLoadJob = null
            warmupLoadState = WarmupLoadState.Failed
            return
        }
        val seqAtStart = warmupSeq
        val writeInFlightAtStart = warmupSeq != warmupSettled
        warmupLoadState = WarmupLoadState.Loading
        warmupLoadJob = viewModelScope.launch {
            // Re-read this machine's account on every check so an account switch on the host cannot reuse a stale id.
            val accountId = readWarmupAccount(gen, preloadedUsage) ?: return@launch
            val ownJob = async { readLocalWarmup() }
            val peerJob = async { checkPeerWarmups(accountId) }
            val own = ownJob.await()
            val peerResults = peerJob.await()
            if (gen != warmupLoadGen) return@launch
            val (activePeer, anyPeerFailed) = summarizePeers(peerResults)
            warmupLoadState = if (own == null || anyPeerFailed) WarmupLoadState.Failed else WarmupLoadState.Ready
            // A write already in flight when this load began can still race with warmup.get.
            val overlappedWrite = writeInFlightAtStart || warmupSeq != seqAtStart
            if (!overlappedWrite && own != null) {
                confirmedWarmup = own
                warmupReadDiscarded = false
                warmupWriteUnknown = false
            }
            warmup.update { cur ->
                val nextLocal = if (overlappedWrite) cur.local else (own ?: cur.local)
                WarmupUiState(
                    local = nextLocal,
                    peerMachineName = activePeer?.name,
                    peerWarmup = activePeer?.warmup,
                )
            }
            if (overlappedWrite && own != null) {
                warmupReadDiscarded = true
                reconcileDiscardedWarmup()
            }
        }
    }

    private suspend fun readLocalWarmup(): Warmup? = try {
        relay.call(Method.WARMUP_GET, machineId, Empty(), Empty.serializer(), Warmup.serializer())
    } catch (e: Exception) {
        if (e is CancellationException && e !is TimeoutCancellationException) throw e
        null
    }

    private fun reconcileDiscardedWarmup() {
        if (warmupSeq != warmupSettled || !warmupReadDiscarded) return
        if (!warmupWriteUnknown) {
            warmupReadDiscarded = false
            return
        }
        // Another write can invalidate this read, so keep the flags until the result is applied.
        val seq = warmupSeq
        val gen = warmupLoadGen
        viewModelScope.launch {
            val own = readLocalWarmup() ?: return@launch
            if (seq != warmupSeq || gen != warmupLoadGen) return@launch
            warmupReadDiscarded = false
            warmupWriteUnknown = false
            confirmedWarmup = own
            warmup.update { it.copy(local = own) }
        }
    }

    /** Toggles the weekly warmup switch against the latest pending state. */
    fun toggleWarmupWeekly() = toggleWarmup(weeklySwitch = true)

    /** Toggles the 5-hour warmup switch against the latest pending state. */
    fun toggleWarmupFiveHour() = toggleWarmup(weeklySwitch = false)

    private fun toggleWarmup(weeklySwitch: Boolean) {
        if (usage.value?.account == null) return
        if (!isMachineOnline()) {
            _messages.trySend("目标机不在线")
            return
        }
        val cur = warmup.value
        val local = cur.local
        val peer = cur.peerMachineName
        val turningOff = local != null && (if (weeklySwitch) local.weekly else local.fiveHour)
        if (turningOff) {
            enqueueWarmup(local, weeklySwitch, enable = false)
            return
        }
        if (warmupCheckJob?.isActive == true) {
            _messages.trySend("正在读取预热设置")
            return
        }
        when (warmupLoadState) {
            WarmupLoadState.Idle, WarmupLoadState.Loading -> {
                _messages.trySend("正在读取预热设置")
                return
            }
            WarmupLoadState.Failed -> {
                _messages.trySend(if (peer != null) "已在 $peer 开着" else "没能读到预热设置，稍后再试")
                return
            }
            WarmupLoadState.Ready -> {
                if (peer != null) {
                    _messages.trySend("已在 $peer 开着")
                    return
                }
            }
        }
        if (local == null) {
            _messages.trySend("没能读到预热设置，稍后再试")
            return
        }
        // Re-check same-account online peers right before enabling so sequential enables from two phones cannot both pass.
        val gen = warmupLoadGen
        warmupCheckJob = viewModelScope.launch {
            val request = UsageGetRequest(fresh = true)
            val accountId = readWarmupAccount(gen, request = request) { _messages.trySend("没能读到预热设置，稍后再试") } ?: return@launch
            val peerResults = checkPeerWarmups(accountId, request)
            if (gen != warmupLoadGen) return@launch
            if (!isMachineOnline()) {
                _messages.trySend("目标机不在线")
                return@launch
            }
            val (activePeer, anyPeerFailed) = summarizePeers(peerResults)
            warmup.update { it.copy(peerMachineName = activePeer?.name, peerWarmup = activePeer?.warmup) }
            if (activePeer != null) {
                warmupLoadState = if (anyPeerFailed) WarmupLoadState.Failed else WarmupLoadState.Ready
                _messages.trySend("已在 ${activePeer.name} 开着")
                return@launch
            }
            if (anyPeerFailed) {
                warmupLoadState = WarmupLoadState.Failed
                _messages.trySend("没能读到预热设置，稍后再试")
                return@launch
            }
            warmupLoadState = WarmupLoadState.Ready
            val latest = warmup.value.local
            if (latest == null) {
                _messages.trySend("没能读到预热设置，稍后再试")
                return@launch
            }
            enqueueWarmup(latest, weeklySwitch, enable = true)
        }
    }

    private fun enqueueWarmup(base: Warmup, weeklySwitch: Boolean, enable: Boolean) {
        val nextWeekly = if (weeklySwitch) enable else base.weekly
        val nextFiveHour = if (weeklySwitch) base.fiveHour else enable
        val seq = ++warmupSeq
        val next = base.copy(weekly = nextWeekly, fiveHour = nextFiveHour)
        warmup.update { it.copy(local = next) }
        val only = if (weeklySwitch) "weekly" else "fiveHour"
        latestWarmupSeqBySwitch[only] = seq
        warmupOps.trySend(WarmupOp(seq, nextWeekly, nextFiveHour, only))
    }

    /** Refreshes plan usage and warmup state from inside the usage sheet. */
    fun refreshUsage() {
        warmupLoadJob?.cancel()
        warmupLoadJob = null
        warmupCheckJob?.cancel()
        warmupCheckJob = null
        val gen = ++warmupLoadGen
        val uGen = ++usageGen
        warmupLoadState = WarmupLoadState.Loading
        viewModelScope.launch {
            try {
                val res = relay.call(Method.USAGE_GET, machineId, Empty(), Empty.serializer(), UsageResponse.serializer())
                if (uGen == usageGen) usage.value = res
                if (gen == warmupLoadGen) reloadWarmup(preloadedUsage = res)
                _messages.send("已刷新用量")
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                if (gen == warmupLoadGen) warmupLoadState = WarmupLoadState.Failed
                val reason = if (e is RemoteException) e.message?.ifEmpty { null } ?: "刷新用量失败" else "刷新用量失败"
                _messages.send(reason)
            }
        }
    }

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        loadUsage()
        asked.clear()
        retriedBranches.clear()
        gitDirs(fleet.sessions.value[machineId]).forEach { asked += it; loadBranches(it) }
        viewModelScope.launch {
            if (!fleet.refresh(machineId)) _messages.send("刷新失败，检查目标机是否在线")
            refreshing.value = false
        }
    }

    /** Folds or unfolds a group; the choice is kept on the phone. */
    fun toggle(group: SessionGroup) {
        viewModelScope.launch { names.setCollapsed(machineId, group.profile.id, !group.collapsed) }
    }

    /** Folds or unfolds one working directory of a group; kept on the phone like the group's own fold. */
    fun toggleDir(group: SessionGroup, dir: DirGroup) {
        viewModelScope.launch { names.setDirCollapsed(machineId, group.profile.id, dir.cwd, !dir.collapsed) }
    }

    /** Folds or unfolds the forks under a session; kept on the phone like the directory folds. */
    fun toggleForks(node: SessionNode) {
        viewModelScope.launch { names.setForksCollapsed(machineId, node.session.id, !node.forksCollapsed) }
    }

    fun rename(profileId: String, name: String?) {
        (appScope ?: viewModelScope).launch(Dispatchers.Main.immediate) {
            try {
                names.rename(machineId, profileId, name)
                if (!onPage) onNotice("已修改档位名：${name?.trim()?.takeIf { it.isNotEmpty() } ?: profileId}")
            } catch (e: java.io.IOException) {
                report("修改档位名失败", "修改档位名失败：$profileId")
            }
        }
    }

    private fun report(message: String, afterLeaving: String) {
        if (onPage) _messages.trySend(message) else onNotice(afterLeaving)
    }

    fun stop(session: Session) = act(Method.SESSION_STOP, session, SessionState.Stopped, "已停止「${display(session)}」")

    fun remove(session: Session) = act(Method.SESSION_REMOVE, session, null, null)

    /** Hides the group until the refreshed list drops it, or restores it when the request fails. */
    fun forget(group: SessionGroup) {
        val id = group.profile.id
        forgetting.update { it.copy(ids = it.ids + id) }
        viewModelScope.launch {
            var failed = false
            try {
                relay.call(Method.PROFILE_FORGET, machineId, ProfileForgetRequest(id), ProfileForgetRequest.serializer(), Empty.serializer())
                fleet.refresh(machineId)
                withTimeoutOrNull(REMOVED_HOLD_MILLIS) {
                    fleet.sessions.first { lists -> lists[machineId]?.profiles?.none { it.id == id } ?: true }
                }
            } catch (e: CancellationException) {
                failed = true
                throw e
            } catch (e: Exception) {
                failed = true
                _messages.send(
                    when {
                        e is RemoteException && e.code == ErrorCode.UNKNOWN_METHOD -> "这台目标机的程序还不支持删除档位"
                        e is RemoteException -> e.message ?: "删除档位失败"
                        else -> "删除档位失败：${e.message}"
                    },
                )
            } finally {
                forgetting.update { it.copy(ids = it.ids - id, failed = it.failed + if (failed) 1 else 0) }
            }
        }
    }

    /**
     * Shows the result at once ([shown] null hides the row) and takes it back if the agent refuses. A removed
     * row stays hidden until a list without it arrives, at most [REMOVED_HOLD_MILLIS]: a list read before the
     * removal may still bring it back meanwhile.
     */
    private fun act(method: String, session: Session, shown: SessionState?, done: String?) {
        val isStop = method == Method.SESSION_STOP
        val id = session.id
        val name = display(session)
        if (isStop) fleet.markStopping(machineId, id)
        val before = pendingActs.getAndUpdate { if (!isStop && id in it && it[id] == null) it else it + (id to shown) }
        if (!isStop && id in before && before[id] == null) return
        (if (isStop) viewModelScope else appScope ?: viewModelScope).launch(Dispatchers.Main.immediate) {
            val ok = try {
                try {
                    relay.call(method, machineId, SessionIdRequest(id), SessionIdRequest.serializer(), Empty.serializer())
                } finally {
                    if (isStop) fleet.clearStopping(machineId, id)
                }
                fleet.refresh(machineId)
                done?.let { _messages.send(it) }
                if (!isStop && !onPage) onNotice("已移出「$name」")
                true
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val reason = if (e is RemoteException) e.message ?: "操作失败" else "操作失败：${e.message}"
                if (isStop) _messages.send(reason) else report(reason, "移出失败：$name，$reason")
                false
            }
            if (cleared) return@launch
            if (ok && shown == null) {
                withTimeoutOrNull(REMOVED_HOLD_MILLIS) {
                    fleet.sessions.first { lists -> lists[machineId]?.sessions?.none { it.id == session.id } ?: true }
                }
            }
            pendingActs.update { it - id }
            if (!ok && shown == null) removeFailed.update { it + 1 }
        }
    }
}

/** How long a removed row stays hidden while the lists that arrive still hold it. */
const val REMOVED_HOLD_MILLIS = 30_000L

/** The list as it will be once the pending stops and removals are done. */
private fun SessionList.withActs(acts: Map<String, SessionState?>): SessionList =
    if (acts.isEmpty()) this
    else copy(sessions = sessions.mapNotNull { s -> if (s.id in acts) acts[s.id]?.let { s.copy(state = it) } else s })

fun display(s: Session): String = s.name.ifBlank { clauderc.app.ui.baseName(s.cwd).ifBlank { s.id } }
