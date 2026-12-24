package clauderc.app

import clauderc.app.data.Fleet
import clauderc.app.net.Relay
import clauderc.app.protocol.Machine
import clauderc.app.protocol.Session
import clauderc.app.ui.components.AppNotice
import clauderc.app.ui.components.LocalAppNotice
import clauderc.app.ui.components.LocalPushEdge
import clauderc.app.ui.components.PushEdge
import clauderc.app.ui.components.SnackHost
import clauderc.app.ui.components.SnackTimeout
import clauderc.app.ui.components.WarmupUiState
import clauderc.app.ui.components.pushEdge
import clauderc.app.ui.theme.page
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import clauderc.app.chat.AgentHeader
import clauderc.app.chat.AgentScreen
import clauderc.app.chat.ChatActions
import clauderc.app.chat.ChatScreen
import clauderc.app.chat.ChatViewModel
import clauderc.app.chat.NextUp
import clauderc.app.chat.TermViewModel
import clauderc.app.chat.TerminalScreen
import clauderc.app.protocol.Subagent
import clauderc.app.git.CommitMorphPanel
import clauderc.app.git.CommitViewModel
import clauderc.app.git.DiffMorphPanel
import clauderc.app.git.DiffViewModel
import clauderc.app.git.GitActions
import clauderc.app.git.GitOp
import clauderc.app.git.GitScreen
import clauderc.app.git.GitUiState
import clauderc.app.git.GitViewModel
import clauderc.app.machines.InkHubSheet
import clauderc.app.machines.PendingEntry
import clauderc.app.machines.collectPendingOnline
import clauderc.app.pair.PairMorphPanel
import clauderc.app.pair.PairViewModel
import clauderc.app.protocol.GitDiffRequest
import clauderc.app.sessions.CreateSessionMorphPanel
import clauderc.app.sessions.CreateSessionViewModel
import clauderc.app.sessions.DirGroup
import clauderc.app.sessions.InkListTab
import clauderc.app.sessions.InkPushDrawerHost
import clauderc.app.sessions.SessionsScreen
import clauderc.app.sessions.SessionsUiState
import clauderc.app.sessions.SessionsViewModel
import clauderc.app.sessions.dirGroups
import clauderc.app.sessions.LocalSessionSwap
import clauderc.app.sessions.SessionTarget
import clauderc.app.ui.components.GlassNavBar
import clauderc.app.ui.components.SwapPace
import clauderc.app.ui.components.LocalSwapInEnabled
import clauderc.app.ui.components.NavTab
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.contentSwap
import clauderc.app.ui.components.rememberContentSwap
import clauderc.app.settings.SettingsScreen
import clauderc.app.settings.rememberWaitAlerts
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.LocalAppearance
import clauderc.app.ui.theme.LocalThemeReveal
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.Symbols
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute
/** [jumped]: opened from another chat's 「下一个」 bar, with that chat kept under it. */
@Serializable data class ChatRoute(val machineId: String, val sessionId: String, val jumped: Boolean = false)
/** A subagent's page; [startedAt] is epoch milliseconds, 0 when unknown. */
@Serializable data class AgentRoute(val machineId: String, val sessionId: String, val agentId: String, val description: String, val type: String, val startedAt: Long)
@Serializable data class TermRoute(val machineId: String, val sessionId: String, val notice: String? = null)

/** Root-level 浮墨 shell actions: push-aside drawer + in-place morph panels for pairing & creating sessions. */
internal data class InkShellActions(
    val openDrawer: () -> Unit,
    val openPair: (anchor: Rect?, fromTop: Boolean) -> Unit,
    val openCreate: (machineId: String, anchor: Rect?) -> Unit,
)

internal val LocalInkShell = staticCompositionLocalOf { InkShellActions({}, { _, _ -> }, { _, _ -> }) }

@Composable
fun ClaudercNav(container: AppContainer) {
    val nav = rememberNavController()
    val machines by container.fleet.machines.collectAsStateWithLifecycle()
    val sessions by container.fleet.sessions.collectAsStateWithLifecycle()
    val chosen by container.selection.machineId.collectAsStateWithLifecycle()
    val effectiveMachineId = container.selection.effectiveMachine(machines) ?: chosen
    val activeMachine = machines?.firstOrNull { it.id == effectiveMachineId }
    val machineSessions = sessions[effectiveMachineId]?.sessions.orEmpty()
    val activeDirs = remember(machineSessions) { dirGroups(machineSessions) }

    var inkDrawerOpen by remember { mutableStateOf(false) }
    val hub = remember { HubPanel() }
    var pairMorph by remember { mutableStateOf<Pair<Rect?, Boolean>?>(null) }
    var createMorph by remember { mutableStateOf<Pair<String, Rect?>?>(null) }
    // A session found in the drawer: its page takes its place off screen, and the app layer slides in with it.
    var instantPush by remember { mutableStateOf(false) }
    LaunchedEffect(instantPush) {
        if (instantPush) {
            repeat(3) { withFrameNanos {} }
            instantPush = false
        }
    }
    val shellActions = remember {
        InkShellActions(
            openDrawer = { inkDrawerOpen = true },
            openPair = { rect, fromTop -> pairMorph = rect to fromTop },
            openCreate = { mid, rect -> createMorph = mid to rect },
        )
    }

    OpenTapped(container, nav) {
        inkDrawerOpen = false
        hub.close()
        pairMorph = null
        createMorph = null
    }

    AppNoticeHost(nav, container.notices) {
        CompositionLocalProvider(LocalInkShell provides shellActions, LocalPushEdge provides remember { PushEdge() }) {
            InkDrawerPages(
                open = inkDrawerOpen,
                machine = activeMachine,
                dirs = activeDirs,
                totalSessions = machineSessions.size,
                sessions = machineSessions,
                onOpenSession = { s ->
                    effectiveMachineId?.let { id ->
                        instantPush = true
                        nav.navigate(ChatRoute(id, s.id)) { launchSingleTop = true }
                    }
                },
                selection = container.selection,
                nav = nav,
                onScanPairAt = { rect -> pairMorph = rect to false },
                onClose = { inkDrawerOpen = false },
                navBar = { HomeNavBar(container, nav, hub, Modifier.align(Alignment.BottomCenter), instantHide = instantPush) },
            ) {
                ClaudercPages(container, nav, instantPush = { instantPush })
            }

            pairMorph?.let { (anchor, fromTop) ->
                InkPairMorphHost(
                    container = container,
                    anchor = anchor,
                    fromTop = fromTop,
                    onDismiss = { pairMorph = null },
                    onPairedDone = {
                        pairMorph = null
                        inkDrawerOpen = false
                    },
                )
            }

            createMorph?.let { (machineId, anchor) ->
                InkCreateMorphHost(
                    container = container,
                    nav = nav,
                    machineId = machineId,
                    machineName = machines?.firstOrNull { it.id == machineId }?.name.orEmpty(),
                    anchor = anchor,
                    onDismiss = { createMorph = null },
                )
            }
        }
    }
}

@Composable
internal fun AppNoticeHost(nav: NavHostController, notices: Flow<String>, content: @Composable () -> Unit) {
    val notice = remember { AppNotice() }
    LaunchedEffect(notices) { notices.collect { notice.snack.show(it) } }
    SnackTimeout(notice.snack)
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalAppNotice provides notice, content = content)
        if (notice.panels.isEmpty()) {
            val camera = notice.cameraEntry != null && notice.cameraEntry == entry?.id
            val bottom = when {
                camera -> 24.dp
                route == null || route.hasRoute<HomeRoute>() -> 88.dp
                route.hasRoute<ChatRoute>() -> 84.dp
                route.hasRoute<AgentRoute>() -> 24.dp
                route.hasRoute<TermRoute>() -> 120.dp
                else -> Clauderc.spacing.sp3
            }
            SnackHost(notice.snack, Modifier.align(Alignment.BottomCenter), bottom = bottom, onCamera = camera, autoDismiss = false)
        }
    }
}

@Composable
internal fun InkDrawerPages(
    open: Boolean,
    machine: Machine?,
    dirs: List<DirGroup>,
    totalSessions: Int,
    selection: Selection,
    nav: NavHostController,
    onScanPairAt: (Rect?) -> Unit,
    onClose: () -> Unit,
    sessions: List<Session> = emptyList(),
    onOpenSession: (Session) -> Unit = {},
    navBar: @Composable BoxScope.() -> Unit = {},
    pages: @Composable () -> Unit,
) {
    val dirFilter by selection.sessionDir.collectAsStateWithLifecycle()
    val currentTab by selection.tab.collectAsStateWithLifecycle()
    val navEntry by nav.currentBackStackEntryAsState()
    val onHome = navEntry?.destination?.hasRoute<HomeRoute>() ?: true
    val here = onHome && currentTab == MainTab.Sessions
    val swap = rememberContentSwap<SessionTarget>(machine?.id)
    val picking = swap.picking
    var page by remember { mutableIntStateOf(0) }
    DisposableEffect(swap, currentTab, navEntry) {
        onDispose { if (swap.outgoing || here) swap.cancel() }
    }

    InkPushDrawerHost(
        open = open,
        machine = machine,
        dirs = dirs,
        totalSessions = totalSessions,
        selectedDir = if (picking) swap.target?.dir else dirFilter,
        onSelectDir = { dir ->
            val tab = selection.sessionTab.value
            val shown = if (here) SessionTarget(tab, selection.sessionDir.value) else null
            val next = SessionTarget(if (dir == null) tab else InkListTab.All, dir)
            swap.swapTo(shown, next, SwapPace.Drawer) {
                selection.openSessionDir(dir)
                if (!onHome) nav.popBackStack(HomeRoute, inclusive = false)
                // Even a snap transition draws the departing page for a frame. Mount only the new destination.
                if (!here) page++
                onClose()
            }
            if (next == shown) onClose()
        },
        onScanPairAt = onScanPairAt,
        onClose = if (picking) swap::finish else onClose,
        sessions = sessions,
        onOpenSession = onOpenSession,
    ) {
        Box(Modifier.fillMaxSize()) {
            val layer = if (!here && picking) Modifier.contentSwap(swap) else Modifier
            Box(Modifier.fillMaxSize().then(layer)) {
                CompositionLocalProvider(LocalSessionSwap provides swap, LocalSwapInEnabled provides !picking) {
                    key(page) { pages() }
                }
            }
            navBar()
        }
    }
    // Once the drawer is closing, back only lets it finish.
    BackHandler(enabled = picking) { if (swap.outgoing) swap.finish() }
}

@Composable
private inline fun <reified VM : ViewModel> rememberPanelViewModel(vararg keys: Any?, crossinline factory: () -> VM): VM {
    val store = remember(*keys) { ViewModelStore() }
    DisposableEffect(store) { onDispose { store.clear() } }
    return remember(store) {
        ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = factory() as T
        })[VM::class.java]
    }
}

private fun AppContainer.pairViewModel() = PairViewModel(
    pairing, deviceName(),
    onPaired = { credentials.add(it) },
    paired = { credentials.all().map { it.relay }.toSet() },
    appScope = scope, onNotice = ::notice,
)

private fun AppContainer.createSessionViewModel(machineId: String) =
    CreateSessionViewModel(machineId, fleet, connection, profileNames, scope, ::notice)

@Composable
private fun InkPairMorphHost(
    container: AppContainer,
    anchor: Rect?,
    fromTop: Boolean,
    onDismiss: () -> Unit,
    onPairedDone: () -> Unit,
) {
    val vm = rememberPanelViewModel { container.pairViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    PairMorphPanel(
        state = state,
        onScanned = vm::onScanned,
        onRescan = vm::rescan,
        onDismiss = onDismiss,
        anchor = anchor,
        fromTop = fromTop,
        onClosing = vm::leave,
        onSuccessWhileClosing = vm::reportSuccessWhileClosing,
        onDone = {
            vm.reportSuccessWhileClosing()
            onPairedDone()
        },
    )
}

@Composable
private fun InkCreateMorphHost(
    container: AppContainer,
    nav: NavHostController,
    machineId: String,
    machineName: String,
    anchor: Rect?,
    onDismiss: () -> Unit,
) {
    val vm = rememberPanelViewModel(machineId) { container.createSessionViewModel(machineId) }
    val state by vm.state.collectAsStateWithLifecycle()
    var createdId by remember(vm) { mutableStateOf<String?>(null) }
    val reportCreated: () -> Unit = {
        if (createdId != null) {
            createdId = null
            container.notice("已新建会话")
        }
    }
    DisposableEffect(vm) { onDispose(reportCreated) }
    LaunchedEffect(vm) {
        vm.created.collect { id -> createdId = id }
    }
    CreateSessionMorphPanel(
        state = state,
        anchor = anchor,
        onClose = onDismiss,
        onSubmit = vm::submit,
        onDir = vm::setDir,
        onShowAllDirs = vm::showAllDirs,
        onName = vm::setName,
        onPrompt = vm::setPrompt,
        onTrust = vm::trustAndCreate,
        onDismissTrust = vm::dismissTrust,
        onPreset = vm::pickPreset,
        onUrl = vm::setUrl,
        onKey = vm::setKey,
        onToggleKey = vm::toggleKey,
        onModel = vm::setModel,
        onDismissNote = vm::dismissNote,
        createdSessionId = createdId,
        onClosing = vm::leave,
        onCreatedWhileClosing = reportCreated,
        onCreatedDone = { id ->
            createdId = null
            nav.navigate(ChatRoute(machineId, id)) { launchSingleTop = true }
        },
    )
}

@Composable
private fun ClaudercPages(
    container: AppContainer,
    nav: NavHostController,
    instantPush: () -> Boolean = { false },
) {
    ClaudercNavHost(nav, startDestination = HomeRoute, instantPush = instantPush) {
        composable<HomeRoute> { home ->
            val top by nav.currentBackStackEntryAsState()
            CompositionLocalProvider(LocalSwapInEnabled provides (LocalSwapInEnabled.current && top == home)) {
                HomeScreen(container, nav)
            }
        }
        composable<ChatRoute> { entry ->
            val r = entry.toRoute<ChatRoute>()
            Box(Modifier.fillMaxSize().pushEdge()) { ChatRouteContent(container, r, nav, entry) }
        }
        composable<AgentRoute> { entry ->
            val r = entry.toRoute<AgentRoute>()
            AgentRouteContent(container, r, nav, entry)
        }
        composable<TermRoute> { entry ->
            val r = entry.toRoute<TermRoute>()
            val vm = viewModel { TermViewModel(r.machineId, r.sessionId, container.connection, container.fleet, container.scope, initialNotice = r.notice) }
            val state by vm.state.collectAsStateWithLifecycle()
            val snack = remember { SnackState() }
            LaunchedEffect(vm) { vm.messages.collect { snack.show(it) } }
            TerminalScreen(state, onBack = { nav.popFrom(entry) }, onKey = vm::key, snack = snack)
        }
    }
}

/**
 * The app's NavHost: a deeper page slides in from the right over the current one, and back
 * slides it off to the right again (Motion rule 2). The system back gesture scrubs a copy of
 * that slide that follows the finger and decelerates the rest of the way once it lets go.
 */
@Composable
fun ClaudercNavHost(
    nav: NavHostController,
    startDestination: Any,
    instantPush: () -> Boolean = { false },
    builder: NavGraphBuilder.() -> Unit,
) {
    val events = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val gesture = remember(events) {
        Motion.gestureEasing { events?.transitionState?.value is NavigationEventTransitionState.InProgress }
    }
    NavHost(
        navController = nav,
        startDestination = startDestination,
        modifier = Modifier.fillMaxSize().page(),
        enterTransition = { if (instantPush()) EnterTransition.None else Motion.pushIn },
        exitTransition = { if (instantPush()) fadeOut(snap()) else Motion.pushOut },
        popEnterTransition = { Motion.popIn },
        popExitTransition = { Motion.popOut },
        // Without these NavHost scales the leaving page down to 0.7 during the back gesture.
        predictivePopEnterTransition = { Motion.gestureIn(gesture) },
        predictivePopExitTransition = { Motion.gestureOut(gesture) },
        builder = builder,
    )
    // A page is resumed once its slide is over. A back swipe during the slide would scrub the
    // unfinished slide, which on the phone left the chat page stranded a quarter to the left
    // (plans.md 6), so until then the swipe is taken here, after NavHost's own handler, and goes
    // back plainly on release.
    val entry by nav.currentBackStackEntryAsState()
    val resumed = entry?.lifecycle?.currentStateAsState()?.value?.isAtLeast(Lifecycle.State.RESUMED) ?: true
    BackHandler(enabled = !resumed && nav.previousBackStackEntry != null) { entry?.let(nav::popFrom) }
}

@Composable
private fun HomeScreen(
    container: AppContainer,
    nav: NavHostController,
) {
    val links by container.connection.links.collectAsStateWithLifecycle()
    val machinesFailed by container.fleet.machinesFailed.collectAsStateWithLifecycle()
    val inkShell = LocalInkShell.current
    HomeTabsContent(
        selection = container.selection,
        fleet = container.fleet,
    ) { tab, machineId ->
        when (tab) {
            MainTab.Sessions -> if (machineId == null) {
                SessionsScreen(
                    state = SessionsUiState(),
                    onRefresh = container.fleet::retryMachines,
                    onOpenChat = {},
                    onCreate = {},
                    onRename = { _, _ -> },
                    onStop = {},
                    onRemove = {},
                    paired = links.isNotEmpty(),
                    loadFailed = machinesFailed,
                    onPair = { rect -> inkShell.openPair(rect, true) },
                    onRetry = container.fleet::retryMachines,
                    onOpenDrawer = inkShell.openDrawer,
                )
            } else {
                SessionsTab(container, machineId, nav)
            }
            MainTab.Git -> if (machineId == null) {
                GitScreen(
                    clauderc.app.git.GitUiState(),
                    GitActions(),
                    onOpenDrawer = inkShell.openDrawer,
                )
            } else {
                GitTab(container, machineId, nav)
            }
            MainTab.Settings -> SettingsTab(container)
        }
    }
}

/**
 * Pins the automatically chosen machine so it going offline does not switch the home tab to another one.
 */
@Composable
internal fun HomeTabsContent(
    selection: Selection,
    fleet: Fleet,
    content: @Composable (MainTab, String?) -> Unit,
) {
    val tab by selection.tab.collectAsStateWithLifecycle()
    val machines by fleet.machines.collectAsStateWithLifecycle()
    val chosen by selection.machineId.collectAsStateWithLifecycle()
    val onMachineTab = tab == MainTab.Sessions || tab == MainTab.Git
    LaunchedEffect(machines, chosen, onMachineTab) { selection.syncMachines(machines, onMachineTab) }
    val machineId = selection.effectiveMachine(machines, chosen)
    val shift = with(LocalDensity.current) { 12.dp.roundToPx() }

    Box(Modifier.fillMaxSize().page()) {
        AnimatedContent(
            targetState = tab,
            transitionSpec = { Motion.inkTabIn(shift) togetherWith Motion.inkTabOut },
            label = "tabs",
        ) { t ->
            val sliding = transition.currentState != transition.targetState
            val parentSwapIn = LocalSwapInEnabled.current
            CompositionLocalProvider(LocalSwapInEnabled provides (parentSwapIn && !sliding)) {
                content(t, machineId)
            }
        }
    }
}

/** Opens the chat of a tapped notification over the 会话 tab, so that back leads to the list; [onOpen] closes what covers the pages. */
@Composable
internal fun OpenTapped(container: AppContainer, nav: NavHostController, onOpen: () -> Unit) {
    val target by container.opening.collectAsStateWithLifecycle()
    LaunchedEffect(target) {
        val to = target ?: return@LaunchedEffect
        // On a cold start the pages are not there yet.
        val top = nav.currentBackStackEntryFlow.first().takeIf { it.destination.hasRoute<ChatRoute>() }?.toRoute<ChatRoute>()
        onOpen()
        container.selection.selectMachine(to.machineId)
        container.selection.tab.value = MainTab.Sessions
        if (top?.machineId == to.machineId && top.sessionId == to.sessionId) {
            // It stays as it is, with its subscription; another chat may lie under it, left there by 「下一个」.
            nav.currentBackStackEntry?.savedStateHandle?.set(TO_LIST, true)
        } else nav.navigate(ChatRoute(to.machineId, to.sessionId)) { popUpTo<HomeRoute>() }
        container.opening.value = null
    }
}

/** On a chat that a notification led to: back passes over the chats under it. */
private const val TO_LIST = "toList"

/** What back does on the chat of [entry], for its button and for the system's gesture. */
@Composable
internal fun chatBack(nav: NavHostController, entry: NavBackStackEntry): () -> Unit {
    val toList by entry.savedStateHandle.getStateFlow(TO_LIST, false).collectAsStateWithLifecycle()
    fun back() {
        if (!toList) nav.popFrom(entry) else if (nav.currentBackStackEntry?.id == entry.id) nav.popBackStack(HomeRoute, inclusive = false)
    }
    BackHandler(toList) { back() }
    return ::back
}

private fun Selection.openPending(pending: PendingEntry, nav: NavHostController, from: LifecycleOwner?) {
    selectMachine(pending.machineId)
    val route = ChatRoute(pending.machineId, pending.session.id)
    if (from != null) nav.navigateFrom(from, route) else nav.navigate(route)
}

/**
 * The glass bar is its own layer over the pages, as in the mockup: it drops away when a deeper page
 * opens and springs back once home is current again. During the back gesture home is not current
 * until the finger lifts, so the bar waits for the release.
 */
@Composable
private fun HomeNavBar(container: AppContainer, nav: NavHostController, hub: HubPanel, modifier: Modifier, instantHide: Boolean = false) {
    val entry by nav.currentBackStackEntryAsState()
    // Home is the start page, so the bar is already there before the first entry lands.
    val onHome = entry?.destination?.hasRoute<HomeRoute>() ?: true
    HomeNavBarContent(
        selection = container.selection,
        fleet = container.fleet,
        visible = onHome,
        modifier = modifier,
        hub = hub,
        instantHide = instantHide,
        onOpenPending = { container.selection.openPending(it, nav, entry) },
    )
}

/** The panel of the round button at the bottom right: open, and the button it grows from. */
@Stable
internal class HubPanel {
    var isOpen by mutableStateOf(false)
        private set
    var anchor by mutableStateOf<Rect?>(null)
        private set

    fun open(from: Rect?) {
        anchor = from
        isOpen = true
    }

    fun close() { isOpen = false }
}

@Composable
internal fun HomeNavBarContent(
    selection: Selection,
    fleet: Fleet,
    visible: Boolean,
    modifier: Modifier = Modifier,
    hub: HubPanel = remember { HubPanel() },
    instantHide: Boolean = false,
    onOpenPending: (PendingEntry) -> Unit = {},
) {
    val tab by selection.tab.collectAsStateWithLifecycle()
    val machines by fleet.machines.collectAsStateWithLifecycle()
    val sessions by fleet.sessions.collectAsStateWithLifecycle()
    val currentMachineId by selection.machineId.collectAsStateWithLifecycle()
    val effectiveMachine = selection.effectiveMachine(machines) ?: currentMachineId
    val pending = collectPendingOnline(machines, sessions, effectiveMachine)
    val inkShell = LocalInkShell.current

    AnimatedVisibility(visible, modifier, enter = Motion.inkBarIn, exit = if (instantHide) ExitTransition.None else Motion.inkBarOut) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassNavBar(
                tabs = listOf(
                    NavTab("会话", Symbols.Forum, Symbols.ForumFilled),
                    NavTab("git", Symbols.AccountTree, Symbols.AccountTreeFilled),
                    NavTab("设置", Symbols.Settings, Symbols.SettingsFilled),
                ),
                selected = tab.ordinal,
                onSelect = { selection.tab.value = MainTab.entries[it] },
                pendingCount = pending.size,
                onPendingOrbAt = hub::open,
            )
        }
    }

    if (hub.isOpen) {
        InkHubSheet(
            pending = pending,
            machines = machines.orEmpty(),
            currentMachineId = effectiveMachine,
            onDismiss = hub::close,
            onOpenPending = onOpenPending,
            // An offline machine can be looked at too: its page tells when it was last online.
            onSelectMachine = { m -> selection.selectMachine(m.id) },
            onPair = { inkShell.openPair(hub.anchor, false) },
            anchor = hub.anchor,
        )
    }
}

/** 设置: the pick is saved on this phone and the whole app retints from it. */
@Composable
private fun SettingsTab(container: AppContainer) {
    val look = LocalAppearance.current
    val store = container.theme
    val relays by container.connection.links.collectAsStateWithLifecycle()
    val machines by container.fleet.machines.collectAsStateWithLifecycle()
    val currentMachineId by container.selection.machineId.collectAsStateWithLifecycle()
    val effectiveMachine = container.selection.effectiveMachine(machines) ?: currentMachineId
    val activeMachine = machines?.firstOrNull { it.id == effectiveMachine }
    val inkShell = LocalInkShell.current
    val reveal = LocalThemeReveal.current
    // The new look spreads out from the tapped option; picking what is already set does nothing.
    fun pick(changed: Boolean, at: Offset, save: suspend () -> Unit) {
        if (!changed) return
        val change = { container.scope.launch { save() }; Unit }
        if (reveal != null) reveal.start(at, change) else change()
    }
    val updateState by container.update.state.collectAsStateWithLifecycle()
    val machineVm = activeMachine?.let { sessionsViewModel(container, it.id) }
    val machineState = machineVm?.state?.collectAsStateWithLifecycle()?.value
    val (waitAlerts, onWaitAlerts) = rememberWaitAlerts(container)
    val snack = tabSnack(container.selection, machineVm?.messages, MainTab.Settings)
    SettingsScreen(
        look = look,
        wallpaperAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
        onMode = { mode, at -> pick(mode != look.mode, at) { store.setMode(mode) } },
        onAccent = { accent, at -> pick(accent != look.accent, at) { store.setAccent(accent) } },
        relays = relays,
        onPair = { rect -> inkShell.openPair(rect, false) },
        onClearAll = { container.scope.launch { clearPairings(container.credentials::clear, container::notice) } },
        onOpenDrawer = inkShell.openDrawer,
        machine = activeMachine,
        machines = machines.orEmpty(),
        usage = machineState?.usage,
        warmup = machineState?.warmup ?: WarmupUiState(),
        groups = machineState?.groups.orEmpty(),
        onRenameProfile = { id, name -> machineVm?.rename(id, name) },
        waitAlerts = waitAlerts,
        onWaitAlerts = onWaitAlerts,
        snack = snack,
        onOpenUsage = { machineVm?.openUsage() },
        onCloseUsage = { machineVm?.closeUsage() },
        onToggleWarmupWeekly = { machineVm?.toggleWarmupWeekly() },
        onToggleWarmupFiveHour = { machineVm?.toggleWarmupFiveHour() },
        updateState = updateState,
        onCheckUpdate = container.update::check,
        onDownloadUpdate = container.update::download,
        onCancelUpdate = container.update::cancel,
        onRetryUpdate = container.update::retry,
        onUpdateBannerAction = container.update::onBannerAction,
        onDismissUpdateBanner = container.update::dismissBanner,
    )
}

/** The home page's one view model per machine; 浮墨's status panel on 设置 reads the limits from it too. */
@Composable
private fun sessionsViewModel(container: AppContainer, machineId: String): SessionsViewModel = viewModel(key = "sessions:$machineId") {
    SessionsViewModel(machineId, container.fleet, container.connection, container.profileNames, container.drafts, appScope = container.scope, onNotice = container::notice)
}

/**
 * Shows [messages] on [tab]. 会话 and 设置 share the view model and are both there while one gives way
 * to the other; only the one that stays listens, or the message would go with the page that leaves.
 */
@Composable
internal fun tabSnack(selection: Selection, messages: Flow<String>?, tab: MainTab): SnackState {
    val picked = selection.tab.collectAsStateWithLifecycle().value == tab
    val snack = remember(messages) { SnackState() }
    LaunchedEffect(messages, picked) { if (picked) messages?.collect { snack.show(it) } }
    return snack
}

@Composable
private fun SessionsTab(container: AppContainer, machineId: String, nav: NavHostController) {
    // The home page's entry: a tap that opens a page counts only while home is resumed.
    val home = LocalLifecycleOwner.current
    val vm = sessionsViewModel(container, machineId)
    DisposableEffect(vm, home) {
        vm.setPageVisibility { container.isOperationPageVisible(nav, MainTab.Sessions, machineId) }
        onDispose {
            vm.setPageVisibility { false }
            // A rotation keeps the question; another machine taking over drops it.
            if (container.selection.effectiveMachine(container.fleet.machines.value) != machineId) vm.dismissSwitch()
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val dirFilter by container.selection.sessionDir.collectAsStateWithLifecycle()
    val dirFolds by container.selection.sessionDirFolds.collectAsStateWithLifecycle()
    val inkTab by container.selection.sessionTab.collectAsStateWithLifecycle()
    val inkShell = LocalInkShell.current
    val snack = tabSnack(container.selection, vm.messages, MainTab.Sessions)
    SessionsScreen(
        state = state,
        onRefresh = vm::refresh,
        onOpenChat = { nav.navigateFrom(home, ChatRoute(machineId, it.id)) },
        onCreate = { rect -> inkShell.openCreate(machineId, rect) },
        onRename = vm::rename,
        onStop = vm::stop,
        onRemove = vm::remove,
        onForget = vm::forget,
        onToggle = vm::toggle,
        onToggleDir = vm::toggleDir,
        onOpenUsage = vm::openUsage,
        onCloseUsage = vm::closeUsage,
        onToggleWarmupWeekly = vm::toggleWarmupWeekly,
        onToggleWarmupFiveHour = vm::toggleWarmupFiveHour,
        snack = snack,
        onOpenAgent = { s, a -> nav.navigateFrom(home, agentRoute(machineId, s.id, a)) },
        onToggleForks = vm::toggleForks,
        onBranches = vm::openBranches,
        onFilterBranch = vm::filterBranch,
        onSwitchBranch = vm::switchBranch,
        onConfirmSwitch = vm::confirmSwitch,
        onDismissSwitch = vm::dismissSwitch,
        onPair = { rect -> inkShell.openPair(rect, true) },
        dirFilter = dirFilter,
        onSelectDirFilter = container.selection::pickSessionDir,
        dirFolds = dirFolds,
        onDirFold = container.selection::foldInDir,
        initialInkTab = inkTab,
        onInkTabChange = { container.selection.sessionTab.value = it },
        onOpenDrawer = inkShell.openDrawer,
        currentMachineId = machineId,
    )
}

private fun AppContainer.isOperationPageVisible(nav: NavHostController, tab: MainTab, machineId: String) =
    nav.currentBackStackEntry?.destination?.hasRoute<HomeRoute>() == true &&
        selection.tab.value == tab && selection.effectiveMachine(fleet.machines.value) == machineId

private fun agentRoute(machineId: String, sessionId: String, a: Subagent) =
    AgentRoute(machineId, sessionId, a.id.orEmpty(), a.description, a.type, a.startedAt.toEpochMilli().coerceAtLeast(0))

@Composable
private fun AgentRouteContent(container: AppContainer, r: AgentRoute, nav: NavHostController, entry: NavBackStackEntry) {
    val vm = viewModel { ChatViewModel(r.machineId, r.sessionId, container.connection, container.fleet, container.scope, cache = container.chatCache, agentId = r.agentId, saver = container.gallery) }
    val state by vm.state.collectAsStateWithLifecycle()
    val appNotice = LocalAppNotice.current
    val snack = remember { SnackState() }
    LaunchedEffect(vm) { vm.messages.collect { snack.show(it) } }
    AgentScreen(
        state = state,
        header = AgentHeader(r.description, r.type, r.startedAt.takeIf { it > 0 }),
        snack = snack,
        actions = ChatActions(
            onBack = { nav.popFrom(entry) },
            onLoadOlder = vm::loadOlder,
            onToolOutput = vm::loadToolOutput,
            onImage = vm::loadImage,
            onSaveImage = vm::saveImage,
            onViewer = { id, nearby ->
                appNotice?.setCamera(entry.id, id != null)
                vm.viewImage(id, nearby)
            },
        ),
    )
}

internal data class InkDiffTarget(
    val dir: String,
    val path: String,
    val hash: String?,
    val staged: Boolean,
    val anchor: Rect?,
    val fromTop: Boolean,
)

@Composable
private fun GitTab(container: AppContainer, machineId: String, nav: NavHostController) {
    val home = LocalLifecycleOwner.current
    val dirs by container.selection.gitDirs.collectAsStateWithLifecycle()
    val machines by container.fleet.machines.collectAsStateWithLifecycle()
    val wanted = dirs[machineId]
    val vm = viewModel(key = "git:$machineId") {
        GitViewModel(
            machineId, wanted, container.connection, container.fleet,
            onDirChosen = { container.selection.setGitDir(machineId, it) }, appScope = container.scope, onNotice = container::notice,
        )
    }
    DisposableEffect(vm, home) {
        vm.setPageVisibility { container.isOperationPageVisible(nav, MainTab.Git, machineId) }
        onDispose { vm.setPageVisibility { false } }
    }
    // The chat page may point the git tab at another directory.
    LaunchedEffect(wanted) { if (wanted != null && wanted != vm.state.value.dir) vm.setDir(wanted) }
    GitTabContent(
        vm, container.connection, machineId,
        machines = machines.orEmpty(),
    )
}

@Composable
internal fun GitTabContent(
    vm: GitViewModel,
    relay: Relay,
    machineId: String,
    machines: List<Machine> = emptyList(),
) {
    val inkShell = LocalInkShell.current
    val state by vm.state.collectAsStateWithLifecycle()
    val snack = remember { SnackState() }
    val notice = LocalAppNotice.current
    LaunchedEffect(vm, notice) {
        vm.messages.collect { text ->
            val host = if (notice != null && notice.panels.isNotEmpty()) notice.snack else snack
            host.show(text)
        }
    }

    var commitTrail by remember(machineId, state.dir) { mutableStateOf<Pair<List<String>, Rect?>?>(null) }
    var diffTarget by remember(machineId, state.dir) { mutableStateOf<InkDiffTarget?>(null) }
    GitScreen(
        state = state,
        snack = snack,
        onOpenDrawer = inkShell.openDrawer,
        machines = machines,
        currentMachineId = machineId,
        actions = GitActions(
            onRefresh = vm::refresh,
            onPickDir = vm::setDir,
            onTab = vm::setTab,
            onLoadMore = vm::loadMore,
            onOpenCommit = { hash, rect -> commitTrail = listOf(hash) to rect },
            onOpenDiff = { path, staged, rect ->
                state.dir?.let { d -> diffTarget = InkDiffTarget(d, path, null, staged, rect, fromTop = false) }
            },
            onLoadBranches = vm::loadBranches,
            onRequest = vm::request,
            onConfirm = vm::confirm,
            onDismissConfirm = vm::dismissConfirm,
            onDismissFailure = vm::dismissFailure,
            onMessage = vm::setMessage,
        ),
    )

    val activeDir = state.dir
    commitTrail?.let { (hashes, anchor) ->
        val currentHash = hashes.lastOrNull()
        if (activeDir != null && currentHash != null) {
            InkCommitMorphHost(
                relay = relay,
                machineId = machineId,
                dir = activeDir,
                hash = currentHash,
                canGoBack = hashes.size > 1,
                anchor = anchor,
                onBackParent = {
                    val popped = hashes.dropLast(1)
                    commitTrail = if (popped.isEmpty()) null else popped to anchor
                },
                onClose = { commitTrail = null },
                onOpenParent = { parentHash -> commitTrail = (hashes + parentHash) to anchor },
                onOpenFileAt = { file, fileRect ->
                    diffTarget = InkDiffTarget(activeDir, file.path, currentHash, staged = false, anchor = fileRect, fromTop = true)
                },
            )
        }
    }

    diffTarget?.let { target ->
        InkDiffMorphHost(relay, machineId, target, state, vm::request, onClose = { diffTarget = null })
    }
}

@Composable
private fun InkCommitMorphHost(
    relay: Relay,
    machineId: String,
    dir: String,
    hash: String,
    canGoBack: Boolean,
    anchor: Rect?,
    onBackParent: () -> Unit,
    onClose: () -> Unit,
    onOpenParent: (String) -> Unit,
    onOpenFileAt: (clauderc.app.protocol.CommitFile, Rect?) -> Unit,
) {
    val vm = rememberPanelViewModel(machineId, dir, hash) {
        CommitViewModel(machineId, dir, hash, relay)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    CommitMorphPanel(
        dir = dir,
        hash = hash,
        canGoBack = canGoBack,
        state = state,
        anchor = anchor,
        onBackParent = onBackParent,
        onClose = onClose,
        onOpenParent = onOpenParent,
        onOpenFileAt = onOpenFileAt,
    )
}

@Composable
internal fun InkDiffMorphHost(
    relay: Relay,
    machineId: String,
    target: InkDiffTarget,
    git: GitUiState,
    onRequest: (GitOp, String?) -> Unit,
    onClose: () -> Unit,
) {
    val workingTree = target.hash == null
    val status = git.status
    val staged = if (!workingTree) false else if (status == null) target.staged else {
        val inIndex = status.staged.any { it.path == target.path }
        val inWorktree = status.unstaged.any { it.path == target.path }
        if (!inIndex && !inWorktree) {
            LaunchedEffect(target) { onClose() }
            return
        }
        if (inIndex && inWorktree) target.staged else inIndex
    }
    val vm = rememberPanelViewModel(machineId, target.dir, target.path, target.hash, staged) {
        DiffViewModel(machineId, GitDiffRequest(target.dir, target.path, target.hash, staged), relay)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    DiffMorphPanel(
        path = target.path,
        subtitle = target.hash?.take(7) ?: if (staged) "已暂存" else "未暂存",
        state = state,
        anchor = target.anchor,
        fromTop = target.fromTop,
        staged = staged.takeIf { workingTree },
        busy = git.running,
        onToggleStage = if (workingTree) ({ onRequest(if (staged) GitOp.Unstage(target.path) else GitOp.Stage(target.path), target.dir) }) else null,
        onClose = onClose,
    )
}

private fun NavHostController.replaceChat(selection: Selection, to: PendingEntry, jumped: Boolean) {
    selection.selectMachine(to.machineId)
    val toList = currentBackStackEntry?.savedStateHandle?.get<Boolean>(TO_LIST) == true
    navigate(ChatRoute(to.machineId, to.session.id, jumped)) { popUpTo<ChatRoute> { inclusive = true } }
    if (toList) currentBackStackEntry?.savedStateHandle?.set(TO_LIST, true)
}

/**
 * Follows 「下一个」 from the chat [r]. A chat left in the middle, for a wait that just came up, stays under
 * the new one to come back to; one whose own request is dealt with, or that was itself jumped to, is replaced.
 */
internal fun NavHostController.openNext(selection: Selection, to: PendingEntry, next: NextUp, r: ChatRoute, entry: NavBackStackEntry) {
    if (!entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !next.take()) return
    val under = previousBackStackEntry?.takeIf { it.destination.hasRoute<ChatRoute>() }?.toRoute<ChatRoute>()
    when {
        r.jumped && under?.machineId == to.machineId && under.sessionId == to.session.id -> popFrom(entry)
        next.done || r.jumped -> replaceChat(selection, to, r.jumped)
        else -> {
            selection.selectMachine(to.machineId)
            navigate(ChatRoute(to.machineId, to.session.id, jumped = true))
        }
    }
}

@Composable
private fun ChatRouteContent(container: AppContainer, r: ChatRoute, nav: NavHostController, entry: NavBackStackEntry) {
    val context = LocalContext.current
    val vm = viewModel { ChatViewModel(r.machineId, r.sessionId, container.connection, container.fleet, container.scope, cache = container.chatCache, drafts = container.drafts, saver = container.gallery, onNotice = container::notice) }
    LifecycleResumeEffect(vm) {
        vm.setForeground(true)
        // Back from a session on another machine: the pages under this chat are its own machine's again.
        container.selection.selectMachine(r.machineId)
        onPauseOrDispose { vm.setForeground(false) }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val machines by container.fleet.machines.collectAsStateWithLifecycle()
    val allSessions by container.fleet.sessions.collectAsStateWithLifecycle()
    val waiting = collectPendingOnline(machines, allSessions, r.machineId).filter {
        it.machineId != r.machineId || it.session.id != r.sessionId
    }
    val rounds by container.waits.now.collectAsStateWithLifecycle()
    val next = viewModel { NextUp(container.waits, r.machineId, r.sessionId) }
    // Before the page, whose panels close first.
    val back = chatBack(nav, entry)
    val appNotice = LocalAppNotice.current
    val snack = remember { SnackState() }
    LaunchedEffect(vm) { vm.messages.collect { snack.show(it) } }
    var createdWorktree by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(vm) { vm.created.collect { createdWorktree = it } }
    // A failed rewind falls back to the terminal view on the main thread, never directly from appScope.
    LaunchedEffect(vm) { vm.rewindFailed.collect { reason -> nav.navigateWhenResumed(entry, TermRoute(r.machineId, r.sessionId, notice = reason)) } }

    fun add(uri: Uri) {
        val (name, size) = nameAndSize(context, uri)
        vm.addImage(name, size) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> uris.forEach(::add) }
    var finishPhoto: (Boolean) -> Unit = {}
    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> finishPhoto(ok) }
    val (startPhoto, onPhotoResult) = rememberPhotoCapture(onCaptured = ::add, launch = take::launch)
    finishPhoto = onPhotoResult
    fun shoot() {
        val file = File(context.cacheDir, "camera/photo-${System.currentTimeMillis()}.jpg").apply { parentFile?.mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        startPhoto(uri)
    }
    // The manifest declares CAMERA for the QR scanner, so the system camera needs it granted too.
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) shoot() else snack.show("没有相机权限，不能拍照") }

    ChatScreen(
        state = state,
        snack = snack,
        waiting = waiting,
        rounds = rounds,
        next = next,
        createdWorktree = createdWorktree,
        onWorktreeClosed = { id ->
            nav.navigateWhenResumed(entry, ChatRoute(r.machineId, id))
            createdWorktree = null
        },
        actions = ChatActions(
            onBack = back,
            onOpenGit = { cwd ->
                container.selection.openGit(r.machineId, cwd)
                nav.popBackStack(HomeRoute, inclusive = false)
            },
            onLoadOlder = vm::loadOlder,
            onSend = vm::send,
            onInterrupt = vm::interrupt,
            onAllow = vm::allow,
            onDeny = vm::deny,
            onAnswer = vm::answerQuestions,
            onLoadModels = vm::loadModels,
            onSetModel = vm::setModel,
            onSetMode = vm::setPermissionMode,
            onKeepAlive = vm::setKeepAlive,
            onStepKeepAliveLead = vm::stepKeepAliveLead,
            onPickImages = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onTakePhoto = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) shoot()
                else askCamera.launch(Manifest.permission.CAMERA)
            },
            onRemoveImage = vm::removeImage,
            onToolOutput = vm::loadToolOutput,
            onImage = vm::loadImage,
            onSaveImage = vm::saveImage,
            onViewer = { id, nearby ->
                appNotice?.setCamera(entry.id, id != null)
                vm.viewImage(id, nearby)
            },
            onOpenTerm ={ nav.navigateFrom(entry, TermRoute(r.machineId, r.sessionId)) },
            onOpenAgent = { a -> if (a.id != null) nav.navigateFrom(entry, agentRoute(r.machineId, r.sessionId, a)) },
            onDraft = vm::typed,
            onRestored = vm::restored,
            onFork = vm::fork,
            onCreateWorktree = vm::createWorktree,
            onClearWorktreeError = vm::clearWorktreeError,
            onAutoResume = vm::setAutoResume,
            onResumeText = vm::typedResume,
            onRewind = vm::rewind,
            onOpenNextPending = { to -> nav.openNext(container.selection, to, next, r, entry) },
        ),
    )
}

private fun nameAndSize(context: Context, uri: Uri): Pair<String, Long> {
    var name = uri.lastPathSegment ?: "图片"
    var size = -1L
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
        if (cur.moveToFirst()) {
            cur.getString(0)?.let { name = it }
            if (!cur.isNull(1)) size = cur.getLong(1)
        }
    }
    if (size < 0) size = context.contentResolver.openInputStream(uri)?.use { it.available().toLong() } ?: 0
    return name to size
}

/** Keeps the camera output URI across Activity recreation while the system camera app is open. */
@Composable
internal fun rememberPhotoCapture(onCaptured: (Uri) -> Unit, launch: (Uri) -> Unit): Pair<(Uri) -> Unit, (Boolean) -> Unit> {
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val start: (Uri) -> Unit = { uri ->
        pending = uri.toString()
        launch(uri)
    }
    val finish: (Boolean) -> Unit = { ok ->
        val saved = pending
        pending = null
        if (ok && saved != null) onCaptured(Uri.parse(saved))
    }
    return start to finish
}
