package clauderc.app.sessions

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.customActions
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.pressClickable
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.styled
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.UsageStale
import clauderc.app.ui.contextPercent
import clauderc.app.ui.needsReply
import clauderc.app.ui.sessionStateText
import kotlin.math.roundToInt
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import clauderc.app.ui.components.LocalOverlayActions
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import clauderc.app.machines.NavClearance
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.unit.sp
import clauderc.app.protocol.Subagent
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionState
import clauderc.app.ui.components.SpinKind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import clauderc.app.machines.InkStatusPanel
import clauderc.app.machines.MachineSwitcherSheet
import clauderc.app.machines.PendingEntry
import clauderc.app.machines.RelayStatusSheet
import clauderc.app.net.RelayLink
import clauderc.app.protocol.Machine
import clauderc.app.protocol.SessionList
import clauderc.app.ui.needsYou
import clauderc.app.ui.TimeText
import clauderc.app.ui.components.AppBar
import clauderc.app.ui.components.CacheClock
import clauderc.app.ui.components.CacheRowBadge
import clauderc.app.ui.components.GroupBlock
import clauderc.app.ui.components.LocalInGroup
import clauderc.app.ui.components.ClaudercDialog
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.FieldLabel
import clauderc.app.ui.components.Glyph
import clauderc.app.ui.components.Hero
import clauderc.app.ui.components.MenuItem
import clauderc.app.ui.components.PillButton
import clauderc.app.ui.components.PillStyle
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.SnackHost
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.components.StatusGlyph
import clauderc.app.ui.components.SymbolButton
import clauderc.app.ui.components.TextAction
import clauderc.app.ui.components.TextTone
import clauderc.app.ui.components.UnderlineField
import clauderc.app.ui.components.UsageSheet
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.LocalMorphClosing
import clauderc.app.ui.components.LocalSwapInEnabled
import clauderc.app.ui.components.captureAnchor
import clauderc.app.ui.components.captureTapPoint
import clauderc.app.ui.components.groupDivider
import clauderc.app.ui.components.growSwap
import clauderc.app.ui.components.inkMorphClose
import clauderc.app.ui.components.inkMorphConfirm
import clauderc.app.ui.components.panelConfirm
import clauderc.app.ui.components.rememberAnchorBox
import clauderc.app.ui.components.rememberCacheClock
import clauderc.app.ui.components.rememberGrowSwap
import clauderc.app.ui.components.rememberLoadReveal
import clauderc.app.ui.components.rememberSwapIn
import clauderc.app.ui.components.rememberTapPoint
import clauderc.app.ui.components.swapIn
import java.time.Instant
import clauderc.app.data.UiStyle
import clauderc.app.git.busyText
import clauderc.app.git.BranchReadFailed
import clauderc.app.git.busyTitle
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.components.plateHatchedBar
import clauderc.app.ui.components.tileSurface
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.pressShrink
import clauderc.app.ui.components.plateHardShadow
import clauderc.app.ui.components.PlateSweep
import clauderc.app.ui.components.plateSweepFill
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.border
import clauderc.app.ui.theme.stillLayer

/** Sessions sit 32dp in under their directory's folder icon. */
private val DirIndent = 32.dp

fun glyphOf(state: SessionState) = when (state) {
    SessionState.Pending -> Glyph.Need
    SessionState.Working -> Glyph.Work
    SessionState.Idle -> Glyph.Idle
    SessionState.Stopped -> Glyph.Stop
}

/** Sub-view of 浮墨's Sessions page: 「活跃」 shows active families, 「全部」 shows grouped directories. */
enum class InkListTab { Active, All }

private sealed interface Overlay {
    val machineId: String?
    data class ConfirmStop(val session: Session, override val machineId: String?) : Overlay
    data class ConfirmRemove(val session: Session, override val machineId: String?) : Overlay
    data class ConfirmForget(val group: SessionGroup, override val machineId: String?) : Overlay
    data class Rename(val group: SessionGroup, override val machineId: String?) : Overlay
    /** The branch sheet of one directory, looked up again on every change so it shows fresh branches. */
    data class Branches(val profileId: String, val dir: String, val anchor: Rect? = null, override val machineId: String? = null) : Overlay
    data class Status(val anchor: Rect? = null, override val machineId: String? = null) : Overlay
    data class Usage(override val machineId: String? = null) : Overlay
    data class PickProfile(val anchor: Rect? = null, override val machineId: String? = null) : Overlay
    data class Relay(val anchor: Rect? = null) : Overlay { override val machineId: String? = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    state: SessionsUiState,
    onRefresh: () -> Unit,
    onOpenChat: (Session) -> Unit,
    /** The bar's 「+」: a new session on this machine. */
    onCreate: () -> Unit,
    onRename: (profileId: String, name: String?) -> Unit,
    onStop: (Session) -> Unit,
    onRemove: (Session) -> Unit,
    onToggle: (SessionGroup) -> Unit = {},
    onToggleDir: (SessionGroup, DirGroup) -> Unit = { _, _ -> },
    snack: SnackState = remember { SnackState() },
    /** Opens a running subagent's page from its row under its session. */
    onOpenAgent: (Session, Subagent) -> Unit = { _, _ -> },
    /** Folds or unfolds the forks hung under a session. */
    onToggleForks: (SessionNode) -> Unit = {},
    /** The branch sheet of a directory opens. */
    onBranches: (DirGroup) -> Unit = {},
    /** Narrows a directory's rows to a branch; null shows every branch. */
    onFilterBranch: (SessionGroup, DirGroup, String?) -> Unit = { _, _, _ -> },
    onSwitchBranch: (DirGroup, String) -> Unit = { _, _ -> },
    onConfirmSwitch: (BranchSwitch) -> Unit = {},
    onDismissSwitch: () -> Unit = {},
    paired: Boolean = true,
    loadFailed: Boolean = false,
    onPair: () -> Unit = {},
    onRetry: () -> Unit = {},
    machines: List<Machine> = emptyList(),
    allSessions: Map<String, SessionList> = emptyMap(),
    pendingEntries: List<PendingEntry> = emptyList(),
    dirFilter: String? = null,
    onSelectDirFilter: (String?) -> Unit = {},
    onSelectMachine: (Machine) -> Unit = {},
    onOpenPending: (PendingEntry) -> Unit = {},
    initialInkTab: InkListTab = InkListTab.Active,
    /** 浮墨's 「活跃 / 全部」 changed; the caller keeps it so going back or switching tabs returns to it. */
    onInkTabChange: (InkListTab) -> Unit = {},
    onOpenDrawer: (() -> Unit)? = null,
    onCreateAt: ((Rect?) -> Unit)? = null,
    onPairAt: ((Rect?) -> Unit)? = null,
    relays: List<RelayLink> = emptyList(),
    onForget: (SessionGroup) -> Unit = {},
    currentMachineId: String? = state.machine?.id,
    onOpenUsage: () -> Unit = {},
    onCloseUsage: () -> Unit = {},
    onToggleWarmupWeekly: () -> Unit = {},
    onToggleWarmupFiveHour: () -> Unit = {},
    onRefreshUsage: () -> Unit = {},
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val ui = Clauderc.style
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var drawerOpen by remember { mutableStateOf(false) }
    var machineSheetOpen by remember { mutableStateOf(false) }
    var inkTab by remember(initialInkTab) { mutableStateOf(initialInkTab) }
    var keptStopped by remember { mutableStateOf(emptySet<String>()) }
    // The row slid open to its 「停止」 or 「移出」; one at a time.
    val swipe = remember { SwipeHub() }
    val tabGrow = rememberGrowSwap()
    LaunchedEffect(state.machine?.id, dirFilter) { tabGrow.clear() }
    LaunchedEffect(state.machine?.id, dirFilter, initialInkTab) { swipe.open = null }
    val drawerGrow = if (ui == UiStyle.Ink && onOpenDrawer == null) rememberGrowSwap(page = true) else null
    val selectInkTab: (InkListTab) -> Unit = {
        if (inkTab != it) {
            keptStopped = emptySet()
            swipe.open = null
        }
        inkTab = it
        onInkTabChange(it)
    }
    val selectInkTabAt: (InkListTab, Offset) -> Unit = { next, at ->
        if (inkTab != next) {
            tabGrow.start(at) { selectInkTab(next) }
        } else {
            tabGrow.cancelPending()
        }
    }
    val machine = state.machine?.takeIf { it.id == currentMachineId }
    val online = machine?.online == true
    val cacheExpiries = remember(state.groups) {
        state.groups.orEmpty().flatMap { it.sessions }.mapNotNull { it.cache?.expiresAt?.toEpochMilli() }
    }
    val cacheClock = rememberCacheClock(cacheExpiries)
    val overlayOwnsSnack = (overlay is Overlay.Usage || overlay is Overlay.Status) && overlay?.machineId == currentMachineId && machine != null
    val pull = rememberPullToRefreshState()
    val allDirs = remember(state.groups) {
        state.groups.orEmpty().flatMap { it.dirs }.distinctBy { it.cwd }
    }
    val effectiveDirFilter = dirFilter?.takeIf { cwd -> ui == UiStyle.Ink && allDirs.any { it.cwd == cwd } }
    val filteredDirTitle = effectiveDirFilter?.let { cwd -> allDirs.firstOrNull { it.cwd == cwd }?.title }
    val totalSessions = remember(state.groups) { state.groups.orEmpty().sumOf { it.sessions.size } }
    val workingCount = remember(state.groups) {
        state.groups.orEmpty().sumOf { g -> g.sessions.count { it.state == SessionState.Working } }
    }
    // Fall back to current machine's pending sessions when rendered standalone in unit tests.
    val resolvedPending = remember(pendingEntries, state.groups, machine) {
        if (pendingEntries.isNotEmpty() || machine == null) pendingEntries
        else state.groups.orEmpty().flatMap { it.sessions }.filter(::needsYou).map { PendingEntry(machine.id, machine.name, it) }
    }
    val openPendingEntry: (PendingEntry) -> Unit = { entry ->
        if (machine != null && entry.machineId == machine.id && pendingEntries.isEmpty()) onOpenChat(entry.session)
        else onOpenPending(entry)
    }
    // Rows confirmed for removal: false while the row folds away, true once session.remove went out. An id
    // goes when the list no longer holds the session, or when the removal fails so the row comes back whole.
    val removals = remember(machine?.id) { RowExits() }
    val forgets = remember(machine?.id) { RowExits() }
    DisposableEffect(removals, forgets) { onDispose { removals.finishAll(); forgets.finishAll() } }
    val removing = removals.states
    val listed = state.groups?.flatMapTo(HashSet()) { g -> g.sessions.map { it.id } }
    LaunchedEffect(listed) {
        if (listed != null) removing.keys.filter { removing[it] == true && it !in listed }.forEach { removing.remove(it) }
    }
    LaunchedEffect(state.removeFailed) {
        if (state.removeFailed > 0) {
            removing.keys.filter { removing[it] == true && it !in state.removing }.forEach { removing.remove(it) }
        }
    }
    val forgetting = forgets.states
    val profiles = state.groups?.map { it.profile.id }?.toSet()
    LaunchedEffect(forgetting, profiles) {
        if (profiles != null) {
            forgetting.keys.filter { forgetting[it] == true && it !in profiles }.forEach { forgetting.remove(it) }
        }
    }
    LaunchedEffect(forgetting, state.forgetFailed) {
        if (state.forgetFailed > 0 && profiles != null) {
            forgetting.keys.filter { forgetting[it] == true && it in profiles }.forEach { forgetting.remove(it) }
        }
    }
    val rowActs = RowActs(
        swipe = swipe,
        removals = removals,
        stopping = state.stopping,
        inFlightRemovals = state.removing,
        onAct = { s ->
            if (!removals.isLeaving(s.id) && s.id !in state.removing) {
                overlay = if (s.state == SessionState.Stopped) Overlay.ConfirmRemove(s, machine?.id) else Overlay.ConfirmStop(s, machine?.id)
            }
        },
    )

    val bottomClearance = if (ui == UiStyle.Clear) 144.dp else NavClearance
    val inkTopPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 74.dp
    val list = rememberLazyListState()
    // Dragged, the tabs move off the old picture, which still shows them where they were.
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) tabGrow.clear() } }
    val isLoading = state.groups == null && (paired || machine != null) && !(machine == null && loadFailed)
    val loadReveal = rememberLoadReveal(loading = isLoading, ready = state.groups != null)
    val styleDirFilter = dirFilter.takeIf { ui == UiStyle.Ink }
    val contentIdentity = Triple(machine?.id, inkTab, styleDirFilter)
    // 浮墨 活跃/全部 uses GrowSwap; only machine and dir-filter changes without a tap use SwapIn.
    val swapIdentity = machine?.id to styleDirFilter
    var hadGroups by remember { mutableStateOf(state.groups != null) }
    var lastSwapIdentity by remember { mutableStateOf(swapIdentity) }
    val swapKey = if (state.groups != null) {
        lastSwapIdentity = swapIdentity
        swapIdentity
    } else {
        lastSwapIdentity
    }
    val contentSwap = rememberSwapIn(key = swapKey, shift = true, enabled = hadGroups && drawerGrow?.running != true)
    var lastScrollIdentity by remember { mutableStateOf(contentIdentity) }
    if (ui == UiStyle.Ink && state.groups != null) {
        if (hadGroups && contentIdentity != lastScrollIdentity) list.requestScrollToItem(0)
        lastScrollIdentity = contentIdentity
    } else if (state.groups != null) {
        lastScrollIdentity = contentIdentity
    }
    if (state.groups != null && !hadGroups) hadGroups = true
    val listItemReveal = Modifier.swapIn(loadReveal).swapIn(contentSwap)
    val filterIdentity: Any = if (ui == UiStyle.Ink) contentIdentity else Unit
    val tabsBottomPx: () -> Float = {
        val info = list.layoutInfo
        val tabs = info.visibleItemsInfo.firstOrNull { it.key == "inkBrushTabs" }
        if (tabs != null) (tabs.offset + tabs.size - info.viewportStartOffset).toFloat().coerceAtLeast(0f) else 0f
    }
    val clearHaze = if (ui == UiStyle.Clear) rememberHazeState() else null
    val clearScrollPx = with(LocalDensity.current) { 90.dp.toPx() }
    val tileScrollPx = with(LocalDensity.current) { 70.dp.toPx() }
    val clearScrolled by remember(list, clearScrollPx) {
        derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > clearScrollPx }
    }
    val tileScrolled by remember(list, tileScrollPx) {
        derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > tileScrollPx }
    }

    val screenBody: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().then(if (clearHaze != null) Modifier.hazeSource(clearHaze) else Modifier)) {
                when (ui) {
                    UiStyle.Ink -> Unit // Floating InkTopBar overlays the scroll container below.
                    UiStyle.Clear -> Unit // Top action row scrolls inside list; ClearGlassTopBar fades in > 90dp.
                    UiStyle.Plate -> if (machine == null) {
                        AppBar(actions = { if (!paired) SymbolButton(Symbols.Add, "添加目标机", onClick = onPair) })
                    }
                    UiStyle.Tile -> if (machine == null) {
                        AppBar(actions = { if (!paired) SymbolButton(Symbols.Add, "添加目标机", onClick = onPair) })
                    }
                }
                if (ui != UiStyle.Ink && ui != UiStyle.Clear && machine != null && !online) {
                    Row(
                        Modifier.fillMaxWidth().background(c.surface).padding(horizontal = sp.page, vertical = sp.sp3),
                        horizontalArrangement = Arrangement.spacedBy(sp.sp3),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Symbols.CloudOff, contentDescription = null, tint = c.fg3, modifier = Modifier.size(20.dp))
                        Text("已离线 · 最后在线 ${TimeText.clock(machine.lastSeenAt)}", fontSize = Clauderc.fontSizes.label, color = c.fg2)
                    }
                }
                PullToRefreshBox(
                    isRefreshing = state.refreshing,
                    onRefresh = { keptStopped = emptySet(); onRefresh() },
                    state = pull,
                    modifier = Modifier.fillMaxSize(),
                    indicator = {
                        PullToRefreshDefaults.Indicator(
                            state = pull,
                            isRefreshing = state.refreshing,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = if (ui == UiStyle.Ink) inkTopPad else 0.dp),
                            containerColor = c.sheet,
                            color = c.fg,
                        )
                    },
                ) {
                    val groups = state.groups
                    LazyColumn(
                        Modifier
                            .fillMaxSize()
                            .then(if (ui == UiStyle.Ink) Modifier.growSwap(tabGrow, c.bg, c.fg, topCut = tabsBottomPx) else Modifier)
                            .stillLayer(list)
                            .testTag("sessionList"),
                        state = list,
                        contentPadding = PaddingValues(top = if (ui == UiStyle.Ink) inkTopPad else 0.dp, bottom = bottomClearance),
                    ) {
                        when {
                            ui == UiStyle.Plate && machine != null -> item(key = "plateMast") {
                                PlateMasthead(
                                    machine = machine,
                                    pendingEntries = resolvedPending,
                                    workingCount = workingCount,
                                    usage = state.usage,
                                    onOpenMachines = { if (machines.isNotEmpty()) machineSheetOpen = true },
                                    onOpenPending = openPendingEntry,
                                    onRefresh = onRefresh,
                                    onCreate = onCreate,
                                    onOpenUsage = { overlay = Overlay.Usage(machine.id) },
                                )
                            }
                            ui == UiStyle.Ink -> {
                                if (machine != null && !online) {
                                    item(key = "inkOffline") {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = sp.page, vertical = sp.sp2)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(c.surface)
                                                .padding(horizontal = sp.sp4, vertical = sp.sp3),
                                            horizontalArrangement = Arrangement.spacedBy(sp.sp3),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Symbols.CloudOff, contentDescription = null, tint = c.fg3, modifier = Modifier.size(18.dp))
                                            Text("已离线 · 最后在线 ${TimeText.clock(machine.lastSeenAt)}", fontSize = Clauderc.fontSizes.label, color = c.fg2)
                                        }
                                    }
                                }
                                if (groups != null) {
                                    item(key = "inkBrushTabs") {
                                        InkBrushTabs(
                                            labels = listOf("活跃" to null, "全部" to null),
                                            selected = if (inkTab == InkListTab.Active) 0 else 1,
                                            onSelect = { idx, at -> selectInkTabAt(if (idx == 0) InkListTab.Active else InkListTab.All, at) },
                                            modifier = Modifier.swapIn(loadReveal),
                                        )
                                    }
                                    if (effectiveDirFilter != null && filteredDirTitle != null) {
                                        val dirCount = groups.flatMap { it.dirs }.filter { it.cwd == effectiveDirFilter }.sumOf { it.sessions.size }
                                        item(key = "inkFilterNote") {
                                            Row(
                                                listItemReveal
                                                    .padding(start = 24.dp, end = 20.dp, bottom = 10.dp)
                                                    .clip(RoundedCornerShape(16.dp))
                                                    .background(c.surface)
                                                    .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
                                                    .testTag("inkFilterNote"),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    "只看 $filteredDirTitle（$dirCount 个会话）",
                                                    fontSize = 12.5.sp,
                                                    color = c.fg2,
                                                )
                                                val clearPress = remember { MutableInteractionSource() }
                                                Icon(
                                                    Symbols.Close,
                                                    contentDescription = "清除目录筛选",
                                                    tint = c.fg3,
                                                    modifier = Modifier
                                                        .pressShrink(clearPress, PressKind.Icon)
                                                        .size(22.dp)
                                                        .clip(CircleShape)
                                                        .clickable(clearPress, controlPress(PressKind.Icon), role = Role.Button) { onSelectDirFilter(null) }
                                                        .padding(3.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            ui == UiStyle.Tile && machine != null -> {
                                // 素卡 hero (demo.html .hero): right-aligned grouped white pill (refresh + scan) + circular +, then 30sp bold machine title.
                                item(key = "tileHero") {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .statusBarsPadding()
                                            .padding(start = 20.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(
                                                Modifier
                                                    .tileSurface(c.card, 999.dp)
                                                    .padding(horizontal = 4.dp)
                                                    .testTag("tileToolPill"),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                SymbolButton(Symbols.Refresh, "刷新", onClick = onRefresh, small = true)
                                                SymbolButton(Symbols.QrCodeScanner, "配对目标机", onClick = onPair, small = true)
                                            }
                                            Box(
                                                Modifier
                                                    .size(40.dp)
                                                    .tileSurface(c.card, 20.dp)
                                                    .testTag("tileAddCircle"),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                SymbolButton(Symbols.Add, "新建会话", onClick = onCreate, enabled = online, small = true)
                                            }
                                        }
                                        Column(
                                            Modifier
                                                .fillMaxWidth()
                                                .then(if (machines.isNotEmpty()) Modifier.pressClickable(PressKind.Title) { machineSheetOpen = true } else Modifier),
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Text(
                                                machine.name,
                                                fontSize = 30.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = c.fg,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Box(Modifier.size(7.dp).clip(CircleShape).background(if (online) c.ok else c.fg3))
                                                Text(
                                                    if (machine.claudeVersion.isNotEmpty()) "${if (online) "在线" else "离线"} · Claude Code ${machine.claudeVersion}"
                                                    else if (online) "在线" else "离线",
                                                    fontSize = 13.sp,
                                                    color = c.fg2,
                                                )
                                                if (machines.isNotEmpty()) Icon(Symbols.ExpandMore, contentDescription = null, tint = c.fg3, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                                item(key = "tileBento") {
                                    TileSessionsBento(
                                        machine = machine,
                                        machines = machines,
                                        allSessions = allSessions,
                                        pendingEntries = resolvedPending,
                                        workingCount = workingCount,
                                        totalSessions = totalSessions,
                                        usage = state.usage,
                                        onSelectMachine = onSelectMachine,
                                        onOpenPending = openPendingEntry,
                                        onCreate = onCreate,
                                        onPair = onPair,
                                        onOpenUsage = { overlay = Overlay.Usage(machine.id) },
                                    )
                                }
                            }
                            else -> {
                                // 清玻: scrolling top action row + 34sp .titlebtn with 180°-rotating chevron + 2-column 3dp hairline usage bars.
                                item(key = "clearTopAndHero") {
                                    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp),
                                            horizontalArrangement = Arrangement.End,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (machine != null) {
                                                SymbolButton(Symbols.Refresh, "刷新", onClick = onRefresh)
                                                SymbolButton(Symbols.Add, "新建会话", onClick = onCreate, enabled = online)
                                            } else if (!paired) {
                                                SymbolButton(Symbols.Add, "添加目标机", onClick = onPair)
                                            }
                                        }
                                        val canSwitch = machine != null && machines.isNotEmpty()
                                        val chevTurn by animateFloatAsState(
                                            targetValue = if (machineSheetOpen) 180f else 0f,
                                            animationSpec = Motion.enter(),
                                            label = "clearMachineChev",
                                        )
                                        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 6.dp)) {
                                            val triggerPress = remember { MutableInteractionSource() }
                                            Row(
                                                Modifier
                                                    .then(
                                                        if (canSwitch) {
                                                            Modifier
                                                                .pressShrink(triggerPress, PressKind.Title)
                                                                .clip(RoundedCornerShape(12.dp))
                                                                .clickable(triggerPress, controlPress(PressKind.Title), role = Role.Button) { machineSheetOpen = true }
                                                                .testTag("clearMachineTrigger")
                                                        } else {
                                                            Modifier
                                                        },
                                                    ),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    machine?.name ?: "会话",
                                                    fontSize = 34.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = c.fg,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (canSwitch) {
                                                    Icon(
                                                        Symbols.ExpandMore,
                                                        contentDescription = null,
                                                        tint = c.fg3,
                                                        modifier = Modifier.size(26.dp).rotate(chevTurn),
                                                    )
                                                }
                                            }
                                            if (machine != null) {
                                                val sub = buildString {
                                                    if (machine.claudeVersion.isNotEmpty()) append("Claude Code ${machine.claudeVersion} · ")
                                                    append(if (online) "在线" else "已离线 · 最后在线 ${TimeText.clock(machine.lastSeenAt)}")
                                                }
                                                Text(sub, modifier = Modifier.padding(top = 4.dp), fontSize = 14.sp, color = c.fg2)
                                            }
                                        }
                                    }
                                }
                                state.usage?.takeIf { it.available }?.let { usage ->
                                    item(key = "usage") { ClearUsageGrid(usage, onOpenUsage = { machine?.let { overlay = Overlay.Usage(it.id) } }) }
                                }
                            }
                        }
                        if (groups == null) {
                            item {
                                when {
                                    !paired && machine == null -> Column(
                                        Modifier.fillMaxWidth().padding(sp.sp8),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(sp.sp3),
                                    ) {
                                        Icon(Symbols.Computer, contentDescription = null, tint = c.fg3, modifier = Modifier.size(40.dp))
                                        Text("还没有目标机", fontSize = Clauderc.fontSizes.title)
                                        Text("扫描目标机上的配对二维码后即可远程控制后台会话", fontSize = Clauderc.fontSizes.label, color = c.fg2, textAlign = TextAlign.Center)
                                        val pairBtnAnchor = rememberAnchorBox()
                                        PillButton(
                                            "配对目标机",
                                            onClick = { if (ui == UiStyle.Ink && onPairAt != null) onPairAt(pairBtnAnchor.rect) else onPair() },
                                            style = PillStyle.Ink,
                                            modifier = Modifier.captureAnchor(pairBtnAnchor),
                                        )
                                    }
                                    machine == null && loadFailed -> Column(
                                        Modifier.fillMaxWidth().padding(sp.sp8),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(sp.sp3),
                                    ) {
                                        Text("读不到目标机列表", fontSize = Clauderc.fontSizes.title)
                                        PillButton("重试", onClick = onRetry, style = PillStyle.Tonal)
                                    }
                                    else -> Row(
                                        Modifier.padding(sp.page),
                                        horizontalArrangement = Arrangement.spacedBy(sp.sp3),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Spinner(size = 16.dp, color = c.fg3)
                                        Text(
                                            if (machine == null) "正在连接目标机" else "正在读取会话",
                                            fontSize = Clauderc.fontSizes.label,
                                            color = c.fg3,
                                        )
                                    }
                                }
                            }
                        } else if (ui == UiStyle.Ink && inkTab == InkListTab.Active) {
                            val nowEpoch = Instant.now().epochSecond
                            val dirTitleByCwd = allDirs.associate { it.cwd to it.title }
                            val sessions = groups.flatMap { it.sessions }
                                .filter { effectiveDirFilter == null || listedDir(it) == effectiveDirFilter }
                            val activeRows = activeForkTree(sessions, keptStopped) {
                                it.id in keptStopped || needsYou(it) || it.state == SessionState.Working || isRecentlyActive(it, nowEpoch)
                            }
                            if (activeRows.isEmpty()) {
                                item(key = "inkActiveEmpty") {
                                    Column(
                                        listItemReveal.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text("当前没有活跃的会话", fontSize = 15.sp, color = c.fg2)
                                        if (totalSessions > 0) {
                                            val allPress = remember { MutableInteractionSource() }
                                            val allTap = rememberTapPoint()
                                            Text(
                                                "查看全部 $totalSessions 个会话",
                                                modifier = Modifier
                                                    .pressShrink(allPress, PressKind.SmallButton)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .captureTapPoint(allTap)
                                                    .clickable(allPress, controlPress(PressKind.SmallButton, corner = 10.dp), role = Role.Button) {
                                                        selectInkTabAt(InkListTab.All, allTap.take())
                                                    }
                                                    .padding(vertical = 4.dp),
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = c.accent,
                                            )
                                        }
                                    }
                                }
                            } else {
                                activeRows.forEach { node ->
                                    item(key = "act:${node.session.id}") {
                                        SessionNodeRows(
                                            node,
                                            enabled = online,
                                            onOpen = onOpenChat,
                                            acts = rowActs,
                                            onOpenAgent = onOpenAgent,
                                            onToggleForks = {},
                                            modifier = listItemReveal,
                                            drafts = state.drafts,
                                            indent = 0.dp,
                                            dirPrefix = { s ->
                                                val cwd = listedDir(s)
                                                (dirTitleByCwd[cwd] ?: clauderc.app.ui.baseName(cwd)).takeIf { it.isNotEmpty() }
                                            },
                                            foldable = false,
                                            cacheClock = cacheClock,
                                        )
                                    }
                                }
                            }
                        } else {
                            groups.forEach { group ->
                                val dirsToShow = if (effectiveDirFilter == null) group.dirs else group.dirs.filter { it.cwd == effectiveDirFilter }
                                if (effectiveDirFilter != null && dirsToShow.isEmpty()) return@forEach
                                val header: @Composable () -> Unit = {
                                    GroupHeader(group, onRename = { overlay = Overlay.Rename(group, machine?.id) }, onToggle = { onToggle(group) })
                                }
                                val id = group.profile.id
                                if (group.canForget) {
                                    item(key = "h:$id") {
                                        Leaving(id, forgets, modifier = listItemReveal) {
                                            header()
                                            Fold(visible = !group.collapsed) {
                                                val row: @Composable (Modifier) -> Unit = { modifier ->
                                                    Row(
                                                        modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text("没有会话", fontSize = Clauderc.fontSizes.label, color = c.fg3)
                                                        SwipeAction(
                                                            "删除档位", Symbols.Delete,
                                                            onClick = { overlay = Overlay.ConfirmForget(group, machine?.id) },
                                                            modifier = Modifier.size(32.dp),
                                                            size = 32.dp,
                                                            enabled = online && id !in forgetting,
                                                            testTag = "forgetProfile:$id",
                                                            // Inside 素卡's white card a card-coloured circle would vanish; use the tonal fill.
                                                            base = if (LocalInGroup.current) c.surface else null,
                                                        )
                                                    }
                                                }
                                                if (Clauderc.look.cards) {
                                                    GroupBlock { row(Modifier.padding(start = 18.dp, end = sp.sp4, top = sp.sp2, bottom = sp.sp2)) }
                                                } else {
                                                    val start = when (ui) {
                                                        UiStyle.Clear -> 27.dp
                                                        UiStyle.Plate -> 22.dp
                                                        else -> sp.page
                                                    }
                                                    val end = if (ui == UiStyle.Plate) 22.dp else sp.page
                                                    row(Modifier.padding(start = start, end = end, top = sp.sp2, bottom = sp.sp2))
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    item(key = "h:$id") { Box(listItemReveal) { header() } }
                                }
                                if (group.sessions.isEmpty() && !group.canForget) {
                                    item(key = "e:" + group.profile.id) {
                                        Box(listItemReveal) {
                                            Fold(visible = !group.collapsed) {
                                                if (Clauderc.look.cards) {
                                                    GroupBlock(padding = sp.sp4) { Text("没有会话", fontSize = Clauderc.fontSizes.label, color = c.fg3) }
                                                } else {
                                                    Text(
                                                        "没有会话",
                                                        modifier = Modifier.padding(start = sp.page, end = sp.page, top = sp.sp2, bottom = sp.sp3),
                                                        fontSize = Clauderc.fontSizes.label,
                                                        color = c.fg3,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                // One item per group, so folding can shrink the rows together like the mockup.
                                if (dirsToShow.isNotEmpty()) {
                                    item(key = "g:" + group.profile.id) {
                                        Box(listItemReveal) {
                                            Fold(visible = !group.collapsed) {
                                                GroupBlock(ruled = true) {
                                                    dirsToShow.forEachIndexed { i, dir ->
                                                        key(dir.cwd) {
                                                            DirRow(
                                                                dir,
                                                                onToggle = { onToggleDir(group, dir) },
                                                                modifier = Modifier.groupDivider(i > 0),
                                                                onBranches = { rect -> overlay = Overlay.Branches(group.profile.id, dir.cwd, rect, machine?.id); onBranches(dir) },
                                                            )
                                                            Fold(visible = !dir.collapsed) {
                                                                val reveal = filterReveal(
                                                                    dir.branchFilter,
                                                                    filterIdentity,
                                                                    suppress = contentSwap.running || tabGrow.running || drawerGrow?.running == true || !LocalSwapInEnabled.current,
                                                                )
                                                                Column {
                                                                    dir.rows.forEachIndexed { r, node ->
                                                                        key(node.session.id) {
                                                                            SessionNodeRows(
                                                                                node,
                                                                                enabled = online,
                                                                                onOpen = onOpenChat,
                                                                                acts = rowActs,
                                                                                onOpenAgent = onOpenAgent,
                                                                                onToggleForks = { onToggleForks(node) },
                                                                                showBranch = dir.rowsShowBranch,
                                                                                drafts = state.drafts,
                                                                                cacheClock = cacheClock,
                                                                                modifier = Modifier.graphicsLayer {
                                                                                    val p = Motion.rowIn(r, reveal.floatValue)
                                                                                    alpha = p
                                                                                    translationY = -4.dp.toPx() * (1 - p)
                                                                                },
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (ui == UiStyle.Tile && machine != null) {
                TileMiniBar(
                    visible = tileScrolled,
                    title = machine.name,
                    modifier = Modifier.align(Alignment.TopCenter),
                    trailing = { SymbolButton(Symbols.Add, "新建会话", onClick = onCreate, enabled = online, small = true) },
                )
            }
            if (ui == UiStyle.Clear && machine != null) {
                ClearGlassTopBar(
                    visible = clearScrolled,
                    title = machine.name,
                    haze = clearHaze,
                    modifier = Modifier.align(Alignment.TopCenter),
                    trailing = { SymbolButton(Symbols.Add, "新建会话", onClick = onCreate, enabled = online) },
                )
            }
            if (ui == UiStyle.Ink) {
                InkTopBar(
                    title = if (!paired) "未配对" else machine?.name ?: "会话",
                    online = online,
                    showDot = paired && machine != null,
                    rightAction = InkTopRight.Add,
                    rightEnabled = if (paired) online else true,
                    rightDesc = if (paired) "新建会话" else "添加目标机",
                    onOpenDrawer = { onOpenDrawer?.invoke() ?: run { drawerOpen = true } },
                    onPillClick = { rect ->
                        if (!paired || machine == null) {
                            onPairAt?.invoke(rect) ?: onPair()
                        } else {
                            overlay = Overlay.Status(rect, machine.id)
                        }
                    },
                    onRightClick = { rect ->
                        if (!paired) onPairAt?.invoke(rect) ?: onPair()
                        else onCreateAt?.invoke(rect) ?: onCreate()
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            if (!overlayOwnsSnack) {
                SnackHost(snack, Modifier.align(Alignment.BottomCenter), bottom = 88.dp)
            }
        }
    }

    if (drawerGrow != null) {
        InkPushDrawerHost(
            open = drawerOpen,
            machine = machine,
            dirs = allDirs,
            totalSessions = totalSessions,
            selectedDir = effectiveDirFilter,
            onSelectDir = { dir, at ->
                val nextTab = if (dir != null) InkListTab.All else inkTab
                val unchanged = dir == effectiveDirFilter && nextTab == inkTab
                if (unchanged) {
                    drawerGrow.cancelPending()
                    if (dir != dirFilter) onSelectDirFilter(dir)
                } else {
                    drawerGrow.start(at) {
                        onSelectDirFilter(dir)
                        if (dir != null) selectInkTab(InkListTab.All)
                    }
                }
            },
            onScanPairAt = { rect ->
                drawerOpen = false
                onPairAt?.invoke(rect) ?: onPair()
            },
            onClose = { drawerOpen = false },
        ) {
            Box(Modifier.fillMaxSize().growSwap(drawerGrow, c.bg, c.fg)) {
                screenBody()
            }
        }
    } else {
        screenBody()
    }

    if (machineSheetOpen) {
        MachineSwitcherSheet(
            machines = machines,
            sessions = allSessions,
            currentMachineId = machine?.id,
            onDismiss = { machineSheetOpen = false },
            onSelectMachine = onSelectMachine,
            onPair = onPair,
        )
    }

    val activeOverlay = overlay?.takeIf { it is Overlay.Relay || it.machineId == currentMachineId }
    LaunchedEffect(currentMachineId) {
        if (overlay != null && overlay !is Overlay.Relay && overlay?.machineId != currentMachineId) {
            overlay = null
        }
    }

    when (val o = activeOverlay) {
        is Overlay.ConfirmStop -> ClaudercDialog(
            onDismiss = { overlay = null },
            title = "停止「${display(o.session)}」？",
            text = stopWarning(o.session),
            buttons = {
                val close = inkMorphClose()
                val confirm = inkMorphConfirm()
                TextAction("取消", onClick = { close?.invoke(null) ?: run { overlay = null } })
                TextAction("停止", onClick = {
                    val stop = {
                        if (ui == UiStyle.Ink && inkTab == InkListTab.Active) keptStopped += o.session.id
                        onStop(o.session)
                    }
                    if (confirm != null) confirm(stop) else { overlay = null; stop() }
                }, tone = TextTone.Danger)
            },
        )
        is Overlay.ConfirmRemove -> ClaudercDialog(
            onDismiss = { overlay = null },
            title = "移出「${display(o.session)}」？",
            text = "不再显示在列表里，对话记录仍留在目标机上。",
            buttons = {
                val close = inkMorphClose()
                val confirm = inkMorphConfirm()
                TextAction("取消", onClick = { close?.invoke(null) ?: run { overlay = null } })
                val isClosing = LocalMorphClosing.current
                TextAction("移出", onClick = {
                    val id = o.session.id
                    if (!isClosing() && !rowActs.isRemoving(id)) {
                        removals.reserve(id)
                        val remove = { removals.start(id) { onRemove(o.session) } }
                        if (confirm != null) confirm(remove) else { overlay = null; remove() }
                    }
                }, tone = TextTone.Danger)
            },
        )
        is Overlay.ConfirmForget -> ClaudercDialog(
            onDismiss = { overlay = null },
            title = "删除档位「${o.group.title}」？",
            text = "目标机会忘掉这个档位的启动参数，新建会话时不再列出。之后用这个地址启动会话，它会自动回来。",
            buttons = {
                val close = inkMorphClose()
                val confirm = inkMorphConfirm()
                TextAction("取消", onClick = { close?.invoke(null) ?: run { overlay = null } })
                TextAction("删除", onClick = {
                    val forget = { forgets.start(o.group.profile.id) { onForget(o.group) } }
                    if (confirm != null) confirm(forget) else { overlay = null; forget() }
                }, tone = TextTone.Danger)
            },
        )
        is Overlay.Rename -> RenameDialog(
            group = o.group,
            machineName = machine?.name.orEmpty(),
            onDismiss = { overlay = null },
            onSave = { name -> onRename(o.group.profile.id, name) },
        )
        is Overlay.Branches -> {
            val group = state.groups?.firstOrNull { it.profile.id == o.profileId }
            val dir = group?.dirs?.firstOrNull { it.cwd == o.dir }
            if (group == null || dir == null) {
                SideEffect { overlay = null }
            } else {
                BranchSheet(
                    dir,
                    anchor = o.anchor,
                    readFailed = dir.cwd in state.branchReadFailures,
                    onDismiss = { overlay = null },
                    onFilter = { b -> overlay = null; onFilterBranch(group, dir, b) },
                    onSwitch = { b -> overlay = null; onSwitchBranch(dir, b) },
                )
            }
        }
        is Overlay.Status -> if (machine != null) {
            DisposableEffect(machine.id) {
                onOpenUsage()
                onDispose { onCloseUsage() }
            }
            val renameable = state.groups.orEmpty().filter { it.canRename }
            InkStatusPanel(
                machine = machine,
                usage = state.usage,
                profileCount = renameable.size,
                relays = relays,
                anchor = o.anchor,
                onDismiss = { overlay = null },
                onManageProfiles = if (renameable.isNotEmpty()) ({
                    overlay = if (renameable.size == 1) Overlay.Rename(renameable.first(), o.machineId) else Overlay.PickProfile(o.anchor, o.machineId)
                }) else null,
                onOpenRelay = { overlay = Overlay.Relay(o.anchor) },
                warmup = state.warmup,
                onToggleWarmupWeekly = onToggleWarmupWeekly,
                onToggleWarmupFiveHour = onToggleWarmupFiveHour,
                snack = snack,
            )
        } else {
            SideEffect { overlay = null }
        }
        is Overlay.Usage -> if (machine != null && state.usage != null && state.usage.available) {
            DisposableEffect(machine.id) {
                onOpenUsage()
                onDispose { onCloseUsage() }
            }
            UsageSheet(
                machine = machine,
                usage = state.usage,
                warmup = state.warmup,
                onDismiss = { overlay = null },
                onRefreshUsage = onRefreshUsage,
                onToggleWarmupWeekly = onToggleWarmupWeekly,
                onToggleWarmupFiveHour = onToggleWarmupFiveHour,
                snack = snack,
            )
        } else {
            SideEffect { overlay = null }
        }
        is Overlay.PickProfile -> {
            val renameable = state.groups.orEmpty().filter { it.canRename }
            ClaudercSheet(onDismiss = { overlay = null }, anchor = o.anchor, fromTop = true) {
                val close = inkMorphClose()
                SheetHead("管理启动档位名", "给启动档位起个好认的名字，只保存在这台手机上")
                renameable.forEach { g ->
                    MenuItem(
                        text = g.title,
                        onClick = {
                            val openRename = { overlay = Overlay.Rename(g, o.machineId) }
                            if (close != null) close(openRename) else openRename()
                        },
                        mono = g.titleIsHost,
                        supporting = g.note ?: "${g.sessions.size} 个会话",
                    )
                }
                Spacer(Modifier.height(sp.sp2))
            }
        }
        is Overlay.Relay -> RelayStatusSheet(
            relays = relays,
            onDismiss = { overlay = null },
            anchor = o.anchor,
            fromTop = true,
        )
        null -> Unit
    }

    state.switchAsk?.let { ask ->
        val askMachineId = remember(ask) { currentMachineId }
        val stillHere = askMachineId == currentMachineId && machine != null
        LaunchedEffect(ask, stillHere) { if (!stillHere) onDismissSwitch() }
        if (stillHere) {
            var answered by remember(ask) { mutableStateOf(false) }
            ClaudercDialog(
                onDismiss = { if (!answered) onDismissSwitch() },
                title = busyTitle(ask.unsure),
                text = busyText(ask.sessionName, ask.unsure, ask.title, "切换"),
                buttons = {
                    val confirm = inkMorphConfirm()
                    val isClosing = LocalMorphClosing.current
                    // Either answer still counts when a rotation tears the closing panel down.
                    fun answer(action: () -> Unit) {
                        if (confirm == null) action()
                        else if (!isClosing()) {
                            answered = true
                            confirm(action)
                        }
                    }
                    TextAction("取消", onClick = { answer(onDismissSwitch) })
                    TextAction("仍然切换", onClick = { answer { onConfirmSwitch(ask) } })
                },
            )
        }
    }
}

/**
 * Time since the rows were last narrowed to another branch, for [Motion.rowIn]: the new rows fade in
 * from 4dp above, top down (demo.html fadeRows). Settled at [Motion.rowsInMillis].
 */
@Composable
private fun filterReveal(filter: String?, identity: Any, suppress: Boolean = false): MutableFloatState {
    val done = Motion.rowsInMillis.toFloat()
    val clock = remember { mutableFloatStateOf(done) }
    var last by remember { mutableStateOf(filter) }
    var lastIdentity by remember { mutableStateOf(identity) }
    if (identity != lastIdentity || suppress) {
        lastIdentity = identity
        last = filter
        clock.floatValue = done
    } else if (filter != last) {
        last = filter
        clock.floatValue = 0f
    }
    LaunchedEffect(filter, identity, suppress) {
        if (clock.floatValue < done) animate(clock.floatValue, done, animationSpec = tween(Motion.rowsInMillis, easing = LinearEasing)) { v, _ -> clock.floatValue = v }
    }
    return clock
}

/**
 * A directory's branches: 「全部分支」, each local branch with its session count, then the deleted branches
 * sessions are still on. A row narrows the list to its branch; 「切换」 at the end switches the directory,
 * except for the current branch, one a worktree holds and a deleted one.
 */
@Composable
private fun BranchSheet(
    dir: DirGroup,
    anchor: Rect?,
    readFailed: Boolean,
    onDismiss: () -> Unit,
    onFilter: (String?) -> Unit,
    onSwitch: (String) -> Unit,
) {
    val sp = Clauderc.spacing
    fun count(n: Int) = if (n > 0) "$n 个会话" else "没有会话"
    ClaudercSheet(onDismiss = onDismiss, anchor = anchor) {
        val close = inkMorphClose()
        val confirm = inkMorphConfirm()
        fun pickFilter(branch: String?) {
            if (close != null) close { onFilter(branch) } else onFilter(branch)
        }
        fun pickSwitch(branch: String) {
            if (confirm != null) confirm { onSwitch(branch) } else onSwitch(branch)
        }
        SheetHead("${dir.title} 的分支", "点分支只看它上面的会话")
        MenuItem("全部分支", onClick = { pickFilter(null) }, supporting = count(dir.sessions.size), checked = dir.branchFilter == null)
        val b = dir.branches
        if (b == null) {
            if (readFailed) {
                SnackHost(remember { SnackState().apply { show(BranchReadFailed) } })
            } else {
                Row(Modifier.padding(horizontal = sp.page, vertical = sp.sp4)) { Spinner(size = 16.dp, color = Clauderc.colors.fg3, kind = SpinKind.Burst) }
            }
            return@ClaudercSheet
        }
        b.local.forEach { name ->
            val on = dir.sessions.filter { it.branch == name }
            val worktree = on.firstNotNullOfOrNull { it.worktree }
            val where = when {
                name == dir.currentBranch -> "当前分支 · "
                worktree != null -> "在 worktree ${worktree.name} 里 · "
                else -> ""
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MenuItem(name, onClick = { pickFilter(name) }, mono = true, supporting = where + count(on.size), checked = dir.branchFilter == name, modifier = Modifier.weight(1f))
                if (name != dir.currentBranch && worktree == null && name !in b.worktreeBranches) {
                    // A plain text button here, also in 贴纸, which draws only a sheet's bottom actions as stickers.
                    CompositionLocalProvider(LocalOverlayActions provides false) {
                        TextAction("切换", onClick = { pickSwitch(name) }, modifier = Modifier.padding(end = sp.sp3).semantics { contentDescription = "切换到 $name" })
                    }
                }
            }
        }
        // Sessions still on a branch deleted since: a row of its own that narrows the list, with nothing to switch to.
        dir.goneBranches.forEach { name ->
            val on = dir.sessions.count { it.branch == name }
            MenuItem(name, onClick = { pickFilter(name) }, mono = true, muted = true, supporting = "已删除 · " + count(on), checked = dir.branchFilter == name)
        }
    }
}

/** Grows a folded group's rows in and shrinks them out, like the tool rows of the chat. */
@Composable
private fun Fold(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(Motion.enter()) + fadeIn(Motion.enter()),
        exit = shrinkVertically(Motion.exit()) + fadeOut(Motion.exit()),
    ) { content() }
}

/** The stop confirmation names the interruption when the session is working (session-lifecycle spec). */
fun stopWarning(s: Session): String =
    if (s.state == SessionState.Working) "它正在工作，停止会打断当前任务。\n对话记录会保留，之后发消息可以唤醒。"
    else "对话记录会保留，之后发消息可以唤醒。"

@Composable
private fun GroupHeader(group: SessionGroup, onRename: () -> Unit, onToggle: () -> Unit) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    Row(
        // .gh: 贴纸 sits it closer to its card, 格栅 lines it up with the rule 16dp in.
        Modifier.fillMaxWidth().padding(
            start = if (Clauderc.style == UiStyle.Plate) sp.sp4 else sp.page,
            end = if (Clauderc.style == UiStyle.Plate) sp.sp1 else sp.sp2,
            top = if (Clauderc.look.cards) sp.sp5 else sp.sp6,
            bottom = if (Clauderc.look.cards) sp.sp2 else sp.sp1,
        ),
        horizontalArrangement = Arrangement.spacedBy(sp.sp2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.then(
                if (group.canRename) {
                    Modifier.listRowPress(PressRow.Title, onClickLabel = "改档位名", onClick = onRename)
                } else {
                    Modifier
                },
            ),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val plate = Clauderc.style == UiStyle.Plate
            Text(
                group.title,
                fontSize = if (plate) 12.sp else if (group.titleIsHost) Clauderc.fontSizes.mono else Clauderc.fontSizes.label,
                fontFamily = if (group.titleIsHost || plate) MonoFamily else null,
                fontWeight = if (Clauderc.look.cards) FontWeight.SemiBold else FontWeight.Medium,
            )
            if (group.canRename) Icon(Symbols.Edit, contentDescription = null, tint = c.fg3, modifier = Modifier.size(16.dp))
        }
        if (group.collapsed) {
            // Folded: the counts take the note's place, so a session waiting for an answer is not missed.
            Text(
                buildAnnotatedString {
                    append("${group.sessions.size} 个会话")
                    if (group.pending > 0) {
                        append(" · ")
                        withStyle(SpanStyle(color = c.accent)) { append("${group.pending} 个等你") }
                    }
                },
                modifier = Modifier.weight(1f),
                fontSize = Clauderc.fontSizes.caption,
                color = c.fg3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Text(
                group.note.orEmpty(),
                modifier = Modifier.weight(1f),
                fontSize = if (group.profile.kind == clauderc.app.protocol.ProfileKind.Other) Clauderc.fontSizes.caption else Clauderc.fontSizes.monoSm,
                fontFamily = if (group.profile.kind == clauderc.app.protocol.ProfileKind.Other) null else MonoFamily,
                color = c.fg3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val turn by animateFloatAsState(if (group.collapsed) 0f else 180f, Motion.turn(), label = "fold")
        SymbolButton(
            Symbols.ExpandMore,
            if (group.collapsed) "展开${group.title}档位" else "折叠${group.title}档位",
            onClick = onToggle,
            small = true,
            modifier = Modifier.rotate(turn),
        )
    }
}

/**
 * A working directory inside a group: its name, its branch and counts; tapping folds its sessions. The
 * branch (.dbr) is a button of its own that opens the branch sheet; it turns accent while the rows are
 * narrowed to it.
 */
@Composable
private fun DirRow(dir: DirGroup, onToggle: () -> Unit, modifier: Modifier = Modifier, onBranches: (Rect?) -> Unit = {}) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val turn by animateFloatAsState(if (dir.collapsed) 0f else 180f, Motion.turn(), label = "dirFold")
    val branchAnchor = rememberAnchorBox()
    Row(
        modifier
            .fillMaxWidth()
            .listRowPress(onClickLabel = if (dir.collapsed) "展开目录" else "折叠目录", onClick = onToggle)
            .padding(start = Clauderc.look.rowStart, end = sp.sp4, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(sp.sp3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Folder, contentDescription = null, tint = c.fg3, modifier = Modifier.size(20.dp))
        DirTitleLayout(Modifier.weight(1f)) {
            Text(dir.title, fontFamily = MonoFamily, fontSize = Clauderc.fontSizes.mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val branch = dir.branch
            if (branch != null) {
                // The button's touch area reaches 8dp left and 4dp right of its 8dp and 4dp padding, so the text sits 16dp after the name.
                val on = dir.branchFilter != null
                val plate = Clauderc.style == UiStyle.Plate
                val press = remember { MutableInteractionSource() }
                val sweep = if (plate) pressProgress(press, PressKind.Branch, sweep = true).value else 0f
                val flip = if (plate) pressProgress(press, PressKind.Branch).value else 0f
                Row(
                    Modifier
                        .captureAnchor(branchAnchor)
                        .padding(start = sp.sp2, end = sp.sp1)
                        .pressShrink(press, PressKind.Branch)
                        .clip(RoundedCornerShape(Clauderc.radii.sm))
                        .then(if (plate) Modifier.plateSweepFill(sweep, c.fg, PlateSweep.LeftToRight) else Modifier)
                        .clickable(press, if (plate) null else controlPress(PressKind.Branch), role = Role.Button, onClickLabel = "${dir.title} 的分支") { onBranches(branchAnchor.rect) }
                        .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(branch, fontFamily = MonoFamily, fontSize = Clauderc.fontSizes.monoSm, color = lerp(if (on) c.accent else c.fg2, c.bg, flip), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Symbols.ExpandMore, contentDescription = null, tint = lerp(if (on) c.accent else c.fg3, c.bg, flip), modifier = Modifier.size(16.dp))
                }
            }
            Text(
                buildAnnotatedString {
                    append("${dir.shown.size} 个")
                    if (dir.pending > 0) {
                        append(" · ")
                        withStyle(SpanStyle(color = c.accent)) { append("${dir.pending} 个等你") }
                    }
                },
                modifier = Modifier.padding(start = if (branch == null) sp.sp3 else 0.dp),
                fontSize = Clauderc.fontSizes.caption,
                color = c.fg3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Symbols.ExpandMore, contentDescription = null, tint = c.fg3, modifier = Modifier.size(20.dp).rotate(turn))
    }
}

/**
 * A directory title's name, branch button (when there is one) and counts in a row. As in the mockup the
 * name and branch keep their width and the counts give way first. When the name and branch alone do not
 * fit, the branch keeps at least half the row and the name shortens.
 */
@Composable
private fun DirTitleLayout(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { parts, c ->
        val loose = c.copy(minWidth = 0)
        val branch = if (parts.size == 3) {
            // Both whole when they fit; else the branch keeps half the row, or what the whole name leaves if more.
            val room = c.maxWidth - parts[0].maxIntrinsicWidth(c.maxHeight)
            val want = parts[1].maxIntrinsicWidth(c.maxHeight)
            parts[1].measure(loose.copy(maxWidth = if (want <= room) want else maxOf(c.maxWidth / 2, room).coerceAtMost(c.maxWidth)))
        } else {
            null
        }
        val bw = branch?.width ?: 0
        val name = parts[0].measure(loose.copy(maxWidth = (c.maxWidth - bw).coerceAtLeast(0)))
        val count = parts.last().measure(loose.copy(maxWidth = (c.maxWidth - bw - name.width).coerceAtLeast(0)))
        val h = maxOf(name.height, branch?.height ?: 0, count.height)
        layout(c.maxWidth, h) {
            var x = 0
            for (p in listOfNotNull(name, branch, count)) {
                p.placeRelative(x, (h - p.height) / 2)
                x += p.width
            }
        }
    }
}

/**
 * The plan usage under the machine's name: a thin bar per limit with its share and when it starts
 * over. Old numbers, kept while the login is expired or the read failed, turn grey under a note.
 */
@Composable
private fun UsageBlock(usage: UsageResponse) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val stale = usage.stale != null
    val rows = listOfNotNull(usage.fiveHour?.let { "5 小时" to it }, usage.sevenDay?.let { "每周" to it })
    val note = when (usage.stale) {
        null -> null
        UsageStale.Expired -> usage.fetchedAt?.let { "登录凭证已过期，显示的是 ${TimeText.clock(it)} 的数据" } ?: "登录凭证已过期"
        UsageStale.Failed -> usage.fetchedAt?.let { "用量读取失败，显示的是 ${TimeText.clock(it)} 的数据" } ?: "用量读取失败"
    }
    val resets = rows.map { (_, w) -> w.resetsAt?.let { TimeText.resets(it) }.orEmpty() }
    val caption = TextStyle(fontSize = Clauderc.fontSizes.caption)
    val measurer = rememberTextMeasurer()
    // Every row gives its reset time the room of the widest, so the bars line up.
    val resetWidth = with(LocalDensity.current) { (resets.maxOfOrNull { measurer.measure(it, caption).size.width } ?: 0).toDp() }
    val ui = Clauderc.style
    val fill = when {
        stale -> c.fg3
        ui == UiStyle.Tile -> c.accent
        ui == UiStyle.Plate -> c.fg
        ui == UiStyle.Ink -> c.fg
        else -> c.fg2
    }
    // 印版 sets the whole block in monospace.
    val mono = if (ui == UiStyle.Plate) MonoFamily else null
    val labelSize = if (ui == UiStyle.Plate) 12.sp else Clauderc.fontSizes.label
    GroupBlock(Modifier.padding(bottom = sp.sp2), padding = sp.sp4) {
        Column(
            Modifier.padding(horizontal = Clauderc.look.blockGutter),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            rows.forEachIndexed { i, (label, w) ->
                val pct = w.utilization.roundToInt().coerceIn(0, 100)
                Row(horizontalArrangement = Arrangement.spacedBy(sp.sp3), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.width(44.dp), fontSize = labelSize, fontFamily = mono, color = if (stale) c.fg3 else c.fg2, maxLines = 1)
                    UsageBar(pct / 100f, fill, Modifier.weight(1f))
                    Text(
                        "$pct%",
                        modifier = Modifier.width(40.dp),
                        fontSize = labelSize,
                        fontFamily = mono,
                        fontWeight = if (ui == UiStyle.Tile || ui == UiStyle.Plate) FontWeight.Bold else FontWeight.Medium,
                        color = if (stale) c.fg3 else c.fg,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                    )
                    Text(resets[i], modifier = Modifier.width(resetWidth), style = caption, fontFamily = mono, color = c.fg3, maxLines = 1)
                }
            }
            if (note != null) Text(note, fontSize = Clauderc.fontSizes.caption, fontFamily = mono, color = c.fg3)
        }
    }
}

/**
 * One limit's bar (.u-bar). 清玻: a 3dp hairline track. 印版: framed 12dp bar with solid ink fill
 * and diagonal hatch background. 素卡: 8dp rounded track filled in accent. 浮墨: 6dp rounded bar.
 */
@Composable
private fun UsageBar(share: Float, fill: Color, modifier: Modifier) {
    val c = Clauderc.colors
    when (Clauderc.style) {
        UiStyle.Clear -> Box(modifier.height(3.dp).clip(RoundedCornerShape(2.dp)).background(c.line)) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(fill))
        }
        UiStyle.Plate -> Box(modifier.height(12.dp).plateHatchedBar(share, fill, c.bg))
        UiStyle.Tile -> Box(modifier.height(8.dp).clip(RoundedCornerShape(4.dp)).background(c.surface2)) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(fill))
        }
        UiStyle.Ink -> Box(modifier.height(6.dp).clip(RoundedCornerShape(3.dp)).background(c.surface2)) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(fill))
        }
    }
}

/** The subagents of [s] that run and can be opened; a stopped session has none. */
fun runningAgents(s: Session): List<Subagent> =
    if (s.state == SessionState.Stopped) emptyList() else s.agents.orEmpty().filter { it.running && it.id != null }

/**
 * A session's running subagents, left-aligned cleanly under the parent session's status glyph with a
 * dashed tree connector (matching demo.html .agents / .agent::before across all four styles).
 */
@Composable
private fun AgentRows(
    agents: List<Subagent>,
    enabled: Boolean,
    spot: GlyphSpot,
    tree: TreeLine,
    onOpen: (Subagent) -> Unit,
    indent: Dp = DirIndent,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val plate = Clauderc.style == UiStyle.Plate
    // Kept while the block shrinks away, so the last rows leave with it.
    var shown by remember { mutableStateOf(agents) }
    if (agents.isNotEmpty()) shown = agents
    val dashColor = if (plate) c.fg2 else c.fg3.copy(alpha = 0.55f)
    val spinStart = Clauderc.look.rowStart + indent + GlyphWidth + sp.sp4
    Fold(visible = agents.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().animateContentSize(Motion.enter()).padding(bottom = 8.dp).testTag("agentRows")) {
            shown.forEachIndexed { i, a ->
                val last = i == shown.lastIndex
                key(a.id) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .listRowPress(PressRow.Agent, enabled = enabled, onClickLabel = "打开子代理") { onOpen(a) }
                            .drawBehind {
                                val x = spot.x.toPx()
                                val midY = size.height / 2f
                                val r = if (plate) 0f else tree.corner.toPx()
                                val armEnd = (spinStart - 4.dp).toPx()
                                val dash = Stroke(
                                    width = 1.5.dp.toPx(),
                                    cap = StrokeCap.Butt,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.5.dp.toPx(), 2.5.dp.toPx()), 0f),
                                )
                                drawPath(
                                    Path().apply {
                                        moveTo(x, if (i == 0) -4.dp.toPx() else 0f)
                                        lineTo(x, midY - r)
                                        if (r > 0f) quadraticTo(x, midY, x + r, midY)
                                        lineTo(armEnd, midY)
                                    },
                                    dashColor,
                                    style = dash,
                                )
                                if (!last) {
                                    drawLine(dashColor, Offset(x, midY), Offset(x, size.height), strokeWidth = 1.5.dp.toPx(), pathEffect = dash.pathEffect)
                                }
                            }
                            .padding(start = spinStart, end = sp.sp4, top = 7.dp, bottom = 7.dp)
                            .testTag("agentRow:${a.id}"),
                        horizontalArrangement = Arrangement.spacedBy(sp.sp2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spinner(size = 12.dp, color = c.fg3, kind = SpinKind.Ring)
                        Text(a.description.ifEmpty { a.type }, Modifier.weight(1f), fontSize = Clauderc.fontSizes.label, color = c.fg2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.type, fontFamily = MonoFamily, fontSize = 11.sp, color = c.fg3, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** The width of a session row's status symbol. */
private val GlyphWidth = 10.dp

/** Forks sit 22dp further in than the session they came from (.fkids). */
private val ForkIndent = 22.dp

/** A session with forks moves its status symbol 6dp left, so the tree line runs clear of the forks' symbols. */
private val ForkShift = 6.dp

/** Where a session row's status symbol sits: its centre from the row's top left, and its half width. */
private data class GlyphSpot(val x: Dp, val y: Dp, val half: Dp)

@Composable
private fun glyphSpot(indent: Dp = DirIndent): GlyphSpot {
    // 印版 sets a 14 x 16dp terminal character; the others a 10dp symbol. Both sit 6dp under the row's 14dp top gap.
    val (w, h) = if (Clauderc.style == UiStyle.Plate) 14.dp to 16.dp else GlyphWidth to GlyphWidth
    return GlyphSpot(Clauderc.look.rowStart + indent + w / 2, 14.dp + 6.dp + h / 2, w / 2)
}

/**
 * The fork tree's line: 清玻/素卡/浮墨 a soft line with round elbows, 印版 a solid ink line with square elbows.
 */
private data class TreeLine(val color: Color, val width: Dp, val corner: Dp)

@Composable
private fun treeLine(): TreeLine {
    val c = Clauderc.colors
    return when (Clauderc.style) {
        UiStyle.Clear -> TreeLine(c.fg.copy(alpha = 0.26f), 1.5.dp, 6.dp)
        UiStyle.Plate -> TreeLine(c.fg, 1.5.dp, 0.dp)
        UiStyle.Tile -> TreeLine(c.fg3.copy(alpha = 0.55f), 1.5.dp, 6.dp)
        UiStyle.Ink -> TreeLine(c.fg3.copy(alpha = 0.55f), 1.5.dp, 6.dp)
    }
}

/**
 * What a session row can do besides opening: slide open to 「停止」 or 「移出」, and fold away once its
 * removal is confirmed. [removing] is the screen's: false while a row folds away, true once its removal went out.
 */
private class RowActs(
    val swipe: SwipeHub,
    val removals: RowExits,
    /** Session ids whose session.stop is still in flight; they offer no swipe action until it finishes. */
    val stopping: Set<String>,
    /** Session ids whose session.remove is still in flight in the view model. */
    val inFlightRemovals: Set<String>,
    /** The slid-open button was tapped: ask before stopping or removing. */
    val onAct: (Session) -> Unit,
) {
    val removing get() = removals.states
    fun isRemoving(id: String) = removals.isLeaving(id) || id in inFlightRemovals
}

/** The row slid open, by session id; sliding another closes it, as does a tap on any row. */
@Stable
private class SwipeHub {
    var open by mutableStateOf<String?>(null)
}

/** How far a row slides open: the width of its 「停止」 or 「移出」. */
private val SwipeWidth = 76.dp

/**
 * A session and the forks hung under it. No rule between them: a line runs down from the session's
 * symbol and turns into each fork just short of the fork's symbol. Unfolding first draws the line down
 * from the symbol in 30% of durM, then the forks grow in along it on the enter rule, cut off at their
 * bottom edge and not fading, so the line never breaks; folding shrinks the forks on the leaving rule,
 * then takes the line back up into the symbol.
 */
@Composable
private fun SessionNodeRows(
    node: SessionNode,
    enabled: Boolean,
    onOpen: (Session) -> Unit,
    acts: RowActs,
    onOpenAgent: (Session, Subagent) -> Unit,
    onToggleForks: () -> Unit,
    showBranch: Boolean = false,
    modifier: Modifier = Modifier,
    drafts: Map<String, String> = emptyMap(),
    indent: Dp = DirIndent,
    dirPrefix: (Session) -> String? = { null },
    foldable: Boolean = true,
    cacheClock: CacheClock,
) = Leaving(node.session, acts, modifier) {
    val s = node.session
    val forks = node.forks
    val spot = glyphSpot(indent)
    val tree = treeLine()
    val m = Clauderc.motion
    val stub = (m.durM * 0.3f).roundToInt()
    val line = remember { Animatable(if (node.forksCollapsed) 0f else 1f) }
    val grown = remember { Animatable(if (node.forksCollapsed) 0f else 1f) }
    LaunchedEffect(node.forksCollapsed) {
        if (node.forksCollapsed) {
            grown.animateTo(0f, tween(m.durS, easing = m.easeEmphIn))
            line.animateTo(0f, tween(stub, easing = LinearEasing))
        } else {
            line.animateTo(1f, tween(stub, easing = LinearEasing))
            grown.animateTo(1f, tween(m.durM, easing = m.easeEmph))
        }
    }
    val lineX = spot.x - if (foldable) ForkShift else 0.dp
    val lineTop = spot.y + spot.half + if (foldable) 4.dp else 0.dp
    Box(Modifier.groupDivider()) {
        Column {
            val agents = runningAgents(s)
            SessionRow(
                s, enabled = enabled, onOpen = { onOpen(s) }, acts = acts, tight = agents.isNotEmpty(),
                forks = if (foldable) forks.size else 0, forksCollapsed = node.forksCollapsed, onToggleForks = onToggleForks,
                showBranch = showBranch, draft = drafts[s.id], indent = indent, dirPrefix = dirPrefix(s), cacheClock = cacheClock,
            )
            AgentRows(agents, enabled = enabled && !acts.isRemoving(s.id), spot = spot, tree = tree, onOpen = { onOpenAgent(s, it) }, indent = indent)
        }
        // The line from just under the symbol to the bottom, grown down as far as [line] says.
        if (forks.isNotEmpty()) {
            Box(Modifier.matchParentSize().padding(top = lineTop)) {
                Box(
                    Modifier
                        .offset(x = lineX - tree.width / 2)
                        .layout { measurable, constraints ->
                            val p = measurable.measure(Constraints.fixed(tree.width.roundToPx(), (constraints.maxHeight * line.value).roundToInt()))
                            layout(p.width, p.height) { p.place(0, 0) }
                        }
                        .background(tree.color)
                        .testTag("treeLine:${s.id}"),
                )
            }
        }
    }
    val shown by remember { derivedStateOf { grown.value > 0f } }
    if (forks.isNotEmpty() && shown) {
        Column(
            Modifier
                .testTag("forks:${s.id}")
                .clipToBounds()
                .layout { measurable, constraints ->
                    val p = measurable.measure(constraints)
                    layout(p.width, (p.height * grown.value).roundToInt()) { p.place(0, 0) }
                }
                .padding(start = ForkIndent),
        ) {
            forks.forEachIndexed { i, f ->
                key(f.id) {
                    val last = i == forks.lastIndex
                    Leaving(
                        f, acts,
                        Modifier.drawBehind {
                            val x = (lineX - ForkIndent).toPx()
                            val y = spot.y.toPx()
                            val r = tree.corner.toPx()
                            val end = (spot.x - spot.half - 2.dp).toPx()
                            val stroke = Stroke(tree.width.toPx())
                            drawPath(
                                Path().apply {
                                    moveTo(x, 0f)
                                    lineTo(x, y - r)
                                    if (r > 0f) quadraticTo(x, y, x + r, y)
                                    lineTo(end, y)
                                },
                                tree.color,
                                style = stroke,
                            )
                            if (!last) drawLine(tree.color, Offset(x, y), Offset(x, size.height), tree.width.toPx())
                        },
                    ) {
                        val agents = runningAgents(f)
                        SessionRow(
                            f, enabled = enabled, onOpen = { onOpen(f) }, acts = acts, tight = agents.isNotEmpty(),
                            showBranch = showBranch, draft = drafts[f.id], indent = indent, dirPrefix = dirPrefix(f), cacheClock = cacheClock,
                        )
                        AgentRows(agents, enabled = enabled && !acts.isRemoving(f.id), spot = spot, tree = tree, onOpen = { onOpenAgent(f, it) }, indent = indent)
                    }
                }
            }
        }
    }
}

private class RowExits {
    val states = mutableStateMapOf<String, Boolean>()
    private val reserved = mutableStateMapOf<String, Unit>()
    private val visible = mutableSetOf<String>()
    private val pending = mutableMapOf<String, () -> Unit>()

    fun isLeaving(id: String) = id in reserved || id in states

    fun reserve(id: String) { reserved[id] = Unit }

    fun start(id: String, action: () -> Unit) {
        reserved.remove(id)
        pending[id] = action
        states[id] = false
        if (id !in visible) finish(id)
    }

    fun setVisible(id: String, shown: Boolean) {
        if (shown) visible += id else {
            visible -= id
            finish(id)
        }
    }

    fun finish(id: String) {
        val action = pending.remove(id) ?: return
        states[id] = true
        action()
    }

    fun finishAll() {
        visible.clear()
        pending.keys.toList().forEach(::finish)
    }
}

@Composable
private fun Leaving(s: Session, acts: RowActs, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val state = acts.removing[s.id]
    Leaving(s.id, acts.removals, modifier.then(if (state != null) Modifier.testTag("leaving:${s.id}") else Modifier), content)
}

/** Shares the same exit for a session row or an empty profile header and row. */
@Composable
private fun Leaving(id: String, exits: RowExits, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DisposableEffect(id, exits) {
        onDispose { exits.setVisible(id, false) }
    }
    val state = exits.states[id]
    val left = remember { Animatable(1f) }
    val leaving = state != null
    LaunchedEffect(id, exits, leaving) {
        when {
            !leaving -> left.snapTo(1f)
            state == false -> {
                left.animateTo(0f, Motion.enter())
                exits.finish(id)
            }
            else -> left.snapTo(0f)
        }
    }
    Column(
        modifier.onGloballyPositioned { if (it.size.height > 0) exits.setVisible(id, !it.boundsInWindow().isEmpty) }.then(
            if (leaving) {
                Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val p = measurable.measure(constraints)
                        layout(p.width, (p.height * left.value).roundToInt()) { p.place(0, 0) }
                    }
                    .graphicsLayer { alpha = left.value }
            } else {
                Modifier
            },
        ),
        content = content,
    )
}

/**
 * [tight] leaves out most of the bottom gap, for the subagent rows that follow. A session with
 * [forks] moves its symbol left for the tree line and gets a button that folds them.
 *
 * Sliding the row left brings in 「停止」 for a running session or 「移出」 for a stopped one, a small
 * round button over a word; the status symbol stays where it is and only what is right of it moves, cut
 * off just after the symbol. Let go past half the button's width it stays open; else it slides back.
 * Pulled past the button it drags with a third of the finger's travel. A tap on any row while one is
 * open only closes it.
 */
@Composable
private fun SessionRow(
    s: Session,
    enabled: Boolean,
    onOpen: () -> Unit,
    acts: RowActs,
    modifier: Modifier = Modifier,
    tight: Boolean = false,
    forks: Int = 0,
    forksCollapsed: Boolean = false,
    onToggleForks: () -> Unit = {},
    showBranch: Boolean = false,
    /** Text typed into the session and not sent: it takes the second line's place. */
    draft: String? = null,
    indent: Dp = DirIndent,
    dirPrefix: String? = null,
    cacheClock: CacheClock,
) {
    val sp = Clauderc.spacing
    val hub = acts.swipe
    val width = with(LocalDensity.current) { SwipeWidth.toPx() }
    val slide = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val enter = Motion.enter<Float>()
    var pulled by remember { mutableFloatStateOf(0f) }
    val removing = acts.isRemoving(s.id)
    val canOpen = enabled && !removing
    val canSwipe = canOpen && s.id !in acts.stopping
    // Another row slid open, a tap closed this one, or a stop is now in flight: back it goes.
    LaunchedEffect(hub.open, canSwipe) {
        if (!canSwipe && hub.open == s.id) hub.open = null
        if (hub.open != s.id && slide.value != 0f) slide.animateTo(0f, enter)
    }
    val drag = rememberDraggableState { d ->
        pulled = (pulled + d).coerceAtMost(0f)
        // Past the button's width the row drags with a third of the finger's travel.
        val x = if (pulled < -width) -width + (pulled + width) / 3 else pulled
        scope.launch { slide.snapTo(x) }
    }
    val act = if (s.state == SessionState.Stopped) "移出" else "停止"
    Box(
        modifier
            .fillMaxWidth()
            .clipToBounds()
            .draggable(
                drag,
                Orientation.Horizontal,
                enabled = canSwipe,
                onDragStarted = {
                    pulled = slide.value
                    hub.open = s.id
                },
                onDragStopped = { v ->
                    val open = slide.value < -width / 2 || v < -1000f
                    if (!open && hub.open == s.id) hub.open = null
                    slide.animateTo(if (open) -width else 0f, enter)
                },
            )
            .testTag("sessionRow:${s.id}")
            .then(if (removing) Modifier.clearAndSetSemantics {} else Modifier.semantics {
                isTraversalGroup = true
                if (canSwipe) customActions = listOf(CustomAccessibilityAction(act) {
                    if (acts.isRemoving(s.id)) false else { acts.onAct(s); true }
                })
            }),
    ) {
        Row(Modifier.fillMaxWidth().padding(end = sp.sp2), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .listRowPress(enabled = canOpen) {
                        if (!acts.isRemoving(s.id)) {
                            if (hub.open != null) hub.open = null else onOpen()
                        }
                    }
                    // Without the fold button the time keeps the page margin from the right edge.
                    .padding(start = Clauderc.look.rowStart + indent, end = if (forks > 0) 0.dp else sp.page - sp.sp2, top = 14.dp, bottom = if (tight) 4.dp else 14.dp),
                horizontalArrangement = Arrangement.spacedBy(sp.sp4),
            ) {
                // A change of state crossfades: the old symbol leaves in durS while the new one comes in over durM.
                AnimatedContent(
                    if (needsReply(s)) Glyph.Need else glyphOf(s.state),
                    Modifier.padding(top = 6.dp).offset(x = if (forks > 0) -ForkShift else 0.dp),
                    transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null },
                    label = "glyph",
                ) { StatusGlyph(it) }
                Column(Modifier.weight(1f).clipToBounds()) {
                    Column(Modifier.graphicsLayer { translationX = slide.value }, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        SessionRowText(s, showBranch, draft, dirPrefix, stopping = s.id in acts.stopping, cacheClock = cacheClock)
                    }
                }
            }
            if (forks > 0) {
                val turn by animateFloatAsState(if (forksCollapsed) 0f else 180f, Motion.turn(), label = "forkFold")
                SymbolButton(
                    Symbols.ExpandMore,
                    if (forksCollapsed) "展开 $forks 个 fork" else "收起 $forks 个 fork",
                    onClick = onToggleForks,
                    small = true,
                    enabled = !removing,
                    modifier = Modifier.graphicsLayer { translationX = slide.value }.rotate(turn),
                )
            }
        }
        val sliding by remember { derivedStateOf { slide.value < 0f } }
        if (sliding && canSwipe) {
            Box(Modifier.matchParentSize()) {
                SwipeAction(
                    act,
                    if (s.state == SessionState.Stopped) Symbols.Delete else Symbols.PowerSettingsNew,
                    onClick = {
                        hub.open = null
                        acts.onAct(s)
                    },
                    modifier = Modifier.align(Alignment.CenterEnd).width(SwipeWidth).fillMaxHeight().graphicsLayer { translationX = width + slide.value },
                )
            }
        }
    }
}

/** A session row's title and time over its state line; the part of the row that slides. */
@Composable
private fun SessionRowText(s: Session, showBranch: Boolean, draft: String?, dirPrefix: String? = null, stopping: Boolean, cacheClock: CacheClock) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val plate = Clauderc.style == UiStyle.Plate
    val rowCache = s.cache?.takeIf { s.state != SessionState.Working && !stopping }
    val since = TimeText.relative(s.lastActiveAt)
    val metaText = contextPercent(s.context)?.let { "上下文 $it% · $since" } ?: since
    Row(
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            display(s),
            modifier = Modifier.weight(1f),
            fontSize = Clauderc.fontSizes.body,
            color = if (s.state == SessionState.Stopped) c.fg2 else c.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (rowCache != null) {
            CacheRowBadge(cache = rowCache, clock = cacheClock)
        }
    }
    // The directory is the row above, so the second line is the state and Claude Code's one-line progress, as in its agent view.
    // A worktree session leads with the worktree mark and its branch; others name their branch when [showBranch].
    // A draft takes the whole line: 「草稿：」 and its first line (.draft).
    val branch = s.branch?.takeIf { s.worktree != null || showBranch }
    val drafted = draft?.trim()?.takeIf { it.isNotEmpty() }?.lineSequence()?.first()
    Row(horizontalArrangement = Arrangement.spacedBy(sp.sp2), verticalAlignment = Alignment.CenterVertically) {
        AnimatedContent(
            stopping,
            modifier = Modifier.weight(1f),
            transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null },
            label = "stopping",
        ) { inFlight ->
            Text(
                buildAnnotatedString {
                    if (!dirPrefix.isNullOrEmpty()) {
                        append(dirPrefix)
                        append(" · ")
                    }
                    if (drafted != null && !inFlight) {
                        withStyle(SpanStyle(color = c.danger)) { append("草稿：") }
                        append(drafted)
                        return@buildAnnotatedString
                    }
                    if (branch != null) {
                        if (s.worktree != null) appendInlineContent(WorktreeMark, "worktree")
                        withStyle(SpanStyle(fontFamily = MonoFamily, fontSize = if (plate) 11.5.sp else Clauderc.fontSizes.monoSm)) { append(branch) }
                        append(" · ")
                    }
                    val word = if (inFlight) "正在停止" else sessionStateText(s)
                    if (!inFlight && (s.state == SessionState.Pending || needsReply(s))) withStyle(SpanStyle(color = c.accent)) { append(word) } else append(word)
                    // The detail still tells what the session was doing, which a stop in flight is ending.
                    if (!inFlight) s.detail?.takeIf { it.isNotBlank() }?.let { append(" · ${it.trim()}") }
                },
                fontSize = if (plate) 11.5.sp else Clauderc.fontSizes.label,
                fontFamily = if (plate) MonoFamily else null,
                color = c.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                inlineContent = worktreeMark,
            )
        }
        // 印版 sets the time and the second line in small monospace.
        Text(metaText, fontSize = if (plate) 11.5.sp else Clauderc.fontSizes.caption, fontFamily = if (plate) MonoFamily else null, color = c.fg3, maxLines = 1)
    }
}

@Composable
private fun SwipeAction(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    enabled: Boolean = true,
    testTag: String = "swipeAction",
    /** The 素卡 and 浮墨 fill at rest; null keeps the card or float colour. */
    base: Color? = null,
) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val fill by pressProgress(press, PressKind.Stage)
    val ui = Clauderc.style
    val symbol = @Composable { size: Dp, tint: Color -> Icon(icon.styled, contentDescription = null, tint = tint, modifier = Modifier.size(size)) }
    Box(
        modifier
            .pressShrink(press, PressKind.Stage)
            .clickable(press, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text }
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        when (ui) {
            UiStyle.Clear -> Box(Modifier.background(lerp(c.lens, c.fg, 0.08f).let { it.copy(alpha = it.alpha * fill) }, CircleShape)) { symbol(size / 2 + 4.dp, c.danger) }
            UiStyle.Plate -> Box(
                Modifier.size(size).plateHardShadow(c.danger, 1.5.dp, fill).background(lerp(c.bg, c.danger, fill)).border(1.5.dp, c.danger),
                contentAlignment = Alignment.Center,
            ) { symbol(size / 2, lerp(c.danger, Color.White, fill)) }
            UiStyle.Tile -> Box(
                Modifier.size(size).tileSurface(lerp(base ?: c.card, c.line, fill), size / 2),
                contentAlignment = Alignment.Center,
            ) { symbol(size / 2, c.danger) }
            UiStyle.Ink -> Box(
                Modifier.size(size).inkSurface(lerp(base ?: c.float, c.surface2, fill), c.edge, size / 2),
                contentAlignment = Alignment.Center,
            ) { symbol(size / 2, c.danger) }
        }
    }
}

private const val WorktreeMark = "worktree"

/** .wt: the alt_route symbol, 14dp in the faint text colour, 2dp before the worktree's branch. */
private val worktreeMark = mapOf(
    WorktreeMark to InlineTextContent(Placeholder(16.sp, 14.sp, PlaceholderVerticalAlign.TextCenter)) {
        Icon(Symbols.AltRoute, contentDescription = "worktree", tint = Clauderc.colors.fg3, modifier = Modifier.padding(end = 2.dp).size(14.dp))
    },
)

@Composable
private fun RenameDialog(group: SessionGroup, machineName: String, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var text by remember { mutableStateOf(group.title) }
    ClaudercDialog(
        onDismiss = onDismiss,
        title = "档位名",
        body = {
            Column(verticalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp2)) {
                FieldLabel(if (group.profile.kind == clauderc.app.protocol.ProfileKind.Default) "不传 --settings 的档位" else group.profile.id, mono = group.profile.kind != clauderc.app.protocol.ProfileKind.Default)
                UnderlineField(text, { text = it }, placeholder = group.profile.id)
            }
            Text(
                "只保存在这台手机上，只对$machineName 生效。",
                fontSize = Clauderc.fontSizes.label,
                color = Clauderc.colors.fg2,
            )
        },
        buttons = {
            val close = LocalMorphClose.current
            val confirm = panelConfirm()
            fun save(name: String?) {
                val apply = { onSave(name) }
                if (confirm != null) confirm(apply) else { onDismiss(); apply() }
            }
            TextAction("恢复默认", onClick = { save(null) }, tone = TextTone.Quiet)
            Spacer(Modifier.weight(1f))
            TextAction("取消", onClick = { close?.invoke(null) ?: onDismiss() })
            TextAction("保存", onClick = { save(text) })
        },
    )
}
