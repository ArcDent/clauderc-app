package clauderc.app.sessions

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.customActions
import clauderc.app.ui.components.WaitDot
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.PressKind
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import clauderc.app.ui.needsReply
import kotlin.math.roundToInt
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import clauderc.app.ui.theme.PressIndication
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import clauderc.app.machines.NavClearance
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.unit.sp
import clauderc.app.protocol.Subagent
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionState
import clauderc.app.ui.components.SpinKind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import clauderc.app.machines.InkStatusPanel
import clauderc.app.ui.needsYou
import clauderc.app.ui.TimeText
import clauderc.app.ui.components.CacheClock
import clauderc.app.ui.components.ClaudercDialog
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.Glyph
import clauderc.app.ui.components.MenuItem
import clauderc.app.ui.components.PillButton
import clauderc.app.ui.components.PillStyle
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.SnackHost
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.components.StatusGlyph
import clauderc.app.ui.components.TextAction
import clauderc.app.ui.components.TextTone
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.LocalMorphClosing
import clauderc.app.ui.components.LocalSwapInEnabled
import clauderc.app.ui.components.captureAnchor
import clauderc.app.ui.components.ContentSwap
import clauderc.app.ui.components.contentSwap
import clauderc.app.ui.components.LocalMorphConfirm
import clauderc.app.ui.components.rememberAnchorBox
import clauderc.app.ui.components.rememberCacheClock
import clauderc.app.ui.components.rememberContentSwap
import clauderc.app.ui.components.rememberLoadReveal
import clauderc.app.ui.components.rememberSwapIn
import clauderc.app.ui.components.swapIn
import java.time.Instant
import clauderc.app.git.busyText
import clauderc.app.git.BranchReadFailed
import clauderc.app.git.busyTitle
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.pressShrink
import androidx.compose.ui.graphics.lerp
import clauderc.app.ui.theme.stillLayer

fun glyphOf(state: SessionState) = when (state) {
    SessionState.Pending -> Glyph.Need
    SessionState.Working -> Glyph.Work
    SessionState.Idle -> Glyph.Idle
    SessionState.Stopped -> Glyph.Stop
}

/** Sub-view of 浮墨's Sessions page: 「活跃」 shows active families, 「全部」 shows grouped directories. */
enum class InkListTab { Active, All }

internal data class SessionTarget(val tab: InkListTab, val dir: String?)
internal val LocalSessionSwap = compositionLocalOf<ContentSwap<SessionTarget>?> { null }

private sealed interface Overlay {
    val machineId: String?
    data class ConfirmStop(val session: Session, override val machineId: String?) : Overlay
    data class ConfirmRemove(val session: Session, override val machineId: String?) : Overlay
    data class ConfirmForget(val group: SessionGroup, override val machineId: String?) : Overlay
    data class Rename(val group: SessionGroup, override val machineId: String?) : Overlay
    /** The branch sheet of one directory, looked up again on every change so it shows fresh branches. */
    data class Branches(val profileId: String, val dir: String, val anchor: Rect? = null, override val machineId: String? = null) : Overlay
    data class Status(val anchor: Rect? = null, override val machineId: String? = null) : Overlay
    data class PickProfile(val anchor: Rect? = null, override val machineId: String? = null) : Overlay
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    state: SessionsUiState,
    onRefresh: () -> Unit,
    onOpenChat: (Session) -> Unit,
    /** The bar's 「+」: a new session on this machine. */
    onCreate: (Rect?) -> Unit,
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
    onPair: (Rect?) -> Unit = {},
    onRetry: () -> Unit = {},
    dirFilter: String? = null,
    onSelectDirFilter: (String?) -> Unit = {},
    /** Keys of the titles folded by hand while [dirFilter] is set; the caller keeps them until another directory is picked. */
    dirFolds: Set<String> = emptySet(),
    onDirFold: (key: String, folded: Boolean) -> Unit = { _, _ -> },
    initialInkTab: InkListTab = InkListTab.Active,
    /** 浮墨's 「活跃 / 全部」 changed; the caller keeps it so going back or switching tabs returns to it. */
    onInkTabChange: (InkListTab) -> Unit = {},
    onOpenDrawer: (() -> Unit)? = null,
    onForget: (SessionGroup) -> Unit = {},
    currentMachineId: String? = state.machine?.id,
    onOpenUsage: () -> Unit = {},
    onCloseUsage: () -> Unit = {},
    onToggleWarmupWeekly: () -> Unit = {},
    onToggleWarmupFiveHour: () -> Unit = {},
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var inkTab by remember(initialInkTab) { mutableStateOf(initialInkTab) }
    var keptStopped by remember(currentMachineId, dirFilter, inkTab) { mutableStateOf(emptySet<String>()) }
    // The row slid open to its 「停止」 or 「移出」; one at a time.
    val swipe = remember { SwipeHub() }
    val swap = LocalSessionSwap.current ?: rememberContentSwap<SessionTarget>(currentMachineId)
    val shown = SessionTarget(inkTab, dirFilter)
    val wanted = swap.target ?: shown
    val drawer = swap.picking
    val allFocus = remember { FocusRequester() }
    LaunchedEffect(currentMachineId, dirFilter, initialInkTab) { swipe.open = null }
    fun select(next: SessionTarget, viewAll: Boolean = false) {
        swipe.open = null
        swap.swapTo(shown, next) {
            inkTab = next.tab
            if (next.tab != shown.tab) onInkTabChange(next.tab)
            if (next.dir != shown.dir) onSelectDirFilter(next.dir)
            if (viewAll) allFocus.requestFocus()
        }
    }
    val machine = state.machine?.takeIf { it.id == currentMachineId }
    val online = machine?.online == true
    val cacheExpiries = remember(state.groups) {
        state.groups.orEmpty().flatMap { it.sessions }.mapNotNull { it.cache?.expiresAt?.toEpochMilli() }
    }
    val cacheClock = rememberCacheClock(cacheExpiries)
    val list = rememberLazyListState()
    val touch = rememberListTouch(list, rowOpen = swipe.open != null)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val animated = Motion.animationsEnabled()
    val folds = remember(machine?.id, dirFilter, density, animated) { ListFolds(list, scope, density, animated) }
    DisposableEffect(folds, inkTab) { onDispose { folds.finish() } }
    val busy = touch.busy || folds.running || swap.moving
    val overlayOwnsSnack = overlay is Overlay.Status && overlay?.machineId == currentMachineId && machine != null
    val pull = rememberPullToRefreshState()
    val allDirs = remember(state.groups) {
        state.groups.orEmpty().flatMap { it.dirs }.distinctBy { it.cwd }
    }
    val filteredDirTitle = dirFilter?.let { cwd -> allDirs.firstOrNull { it.cwd == cwd }?.title ?: clauderc.app.ui.baseName(cwd) }
    val totalSessions = state.groups.orEmpty().sumOf { group ->
        if (dirFilter == null) group.sessions.size else group.dirs.filter { it.cwd == dirFilter }.sumOf { it.sessions.size }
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

    val bottomClearance = NavClearance
    val inkTopPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 74.dp
    val isLoading = state.groups == null && (paired || machine != null) && !(machine == null && loadFailed)
    val loadReveal = rememberLoadReveal(loading = isLoading, ready = state.groups != null)
    val contentIdentity = Triple(machine?.id, inkTab, dirFilter)
    val swapIdentity = machine?.id to dirFilter
    var hadGroups by remember { mutableStateOf(state.groups != null) }
    var lastSwapIdentity by remember { mutableStateOf(swapIdentity) }
    val swapKey = if (state.groups != null) {
        lastSwapIdentity = swapIdentity
        swapIdentity
    } else {
        lastSwapIdentity
    }
    val machineSwap = rememberSwapIn(key = swapKey, shift = true, enabled = hadGroups && !swap.suppressEntrance(shown))
    var lastScrollIdentity by remember { mutableStateOf(contentIdentity) }
    if (state.groups != null) {
        if (hadGroups && contentIdentity != lastScrollIdentity) list.requestScrollToItem(0)
        lastScrollIdentity = contentIdentity
    }
    if (state.groups != null && !hadGroups) hadGroups = true
    val reveal = Modifier.swapIn(loadReveal).swapIn(machineSwap)
    val listItemReveal = reveal.contentSwap(swap)
    val filterModifier = reveal.graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
        if (swap.outgoing && (drawer || wanted.dir != dirFilter)) alpha = swap.alpha
    }
    val filterIdentity: Any = contentIdentity

    Box(Modifier.fillMaxSize().watchTouch(touch, folds)) {
        Column(Modifier.fillMaxSize()) {
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = { keptStopped = emptySet(); onRefresh() },
                state = pull,
                modifier = Modifier.fillMaxSize(),
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pull,
                        isRefreshing = state.refreshing,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = inkTopPad),
                        containerColor = c.sheet,
                        color = c.fg,
                    )
                },
            ) {
                val groups = state.groups
                // Directories already come grouped. Prepare active families while the old tab is still visible.
                val active = if (groups == null || inkTab != InkListTab.Active && wanted.tab != InkListTab.Active) emptyList() else {
                    val nowEpoch = Instant.now().epochSecond
                    val filter = if (wanted.tab == InkListTab.Active) wanted.dir else dirFilter
                    val sessions = remember(groups, filter) {
                        groups.flatMap { it.sessions }.filter { filter == null || listedDir(it) == filter }
                    }
                    val next = remember(sessions, keptStopped, nowEpoch) {
                        activeRows(activeForkTree(sessions, keptStopped) {
                            it.id in keptStopped || needsYou(it) || it.state == SessionState.Working || isRecentlyActive(it, nowEpoch)
                        })
                    }
                    rememberHeld(contentIdentity to keptStopped, busy, next) { holdActive(it, sessions) }
                }
                val sections = if (inkTab != InkListTab.All) emptyList() else groups.orEmpty().mapNotNull { group ->
                    val id = "${machine?.id}:${group.profile.id}"
                    val next = if (dirFilter == null) group.dirs else group.dirs.filter { it.cwd == dirFilter }
                    val dirs = key(id) { rememberHeld(contentIdentity, busy, next) { holdDirs(it, next) } }
                    if (dirFilter != null && dirs.isEmpty()) return@mapNotNull null
                    fun fold(key: String, empty: Boolean, saved: Boolean) =
                        folds.state(key, empty || if (dirFilter == null) saved else key in dirFolds)
                    val profile = fold("profile:$id", dirs.isEmpty(), group.collapsed)
                    val items = dirs.map { dir -> fold("dir:$id:${dir.cwd}", dir.shown.isEmpty(), dir.collapsed) }
                    ListSection(group, dirs, profile, items)
                }
                SideEffect { if (folds.running) folds.finishGone(sections.flatMapTo(HashSet()) { it.items + it.profile }) }
                LazyColumn(
                    Modifier
                        .fillMaxSize()
                        .stillLayer(list)
                        .testTag("sessionList"),
                    state = list,
                    contentPadding = PaddingValues(top = inkTopPad, bottom = bottomClearance),
                ) {
                    if (machine != null && !online) {
                        item(key = "inkOffline") {
                            Text(
                                "已离线 · 最后在线 ${TimeText.clock(machine.lastSeenAt)}",
                                Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp),
                                fontSize = 13.sp,
                                color = c.fg2,
                            )
                        }
                    }
                    if (groups != null) {
                        item(key = "inkBrushTabs") {
                            InkBrushTabs(
                                labels = listOf("活跃" to null, "全部" to null),
                                selected = (if (drawer) inkTab else wanted.tab).ordinal,
                                brush = wanted.tab.ordinal,
                                allFocus = allFocus,
                                onSelect = { select(wanted.copy(tab = InkListTab.entries[it])) },
                                modifier = Modifier.swapIn(loadReveal),
                            )
                        }
                        if (dirFilter != null && filteredDirTitle != null) {
                            item(key = "inkFilterNote") {
                                Row(
                                    filterModifier
                                        .padding(start = 24.dp, end = 20.dp, bottom = 10.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(c.surface)
                                        .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp)
                                        .testTag("inkFilterNote"),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "只看 $filteredDirTitle（$totalSessions 个会话）",
                                        fontSize = 13.sp,
                                        color = c.fg2,
                                    )
                                    val clearPress = remember { MutableInteractionSource() }
                                    Icon(
                                        Symbols.Close,
                                        contentDescription = "清除目录筛选",
                                        tint = c.faint,
                                        modifier = Modifier
                                            .pressShrink(clearPress, PressKind.Icon)
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .clickable(clearPress, controlPress(PressKind.Icon), role = Role.Button) { select(wanted.copy(dir = null)) }
                                            .padding(3.dp),
                                    )
                                }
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
                                    Icon(Symbols.Computer, contentDescription = null, tint = c.faint, modifier = Modifier.size(40.dp))
                                    Text("还没有目标机", fontSize = Clauderc.fontSizes.title)
                                    Text("扫描目标机上的配对二维码后即可远程控制后台会话", fontSize = Clauderc.fontSizes.label, color = c.fg2, textAlign = TextAlign.Center)
                                    val pairBtnAnchor = rememberAnchorBox()
                                    PillButton(
                                        "配对目标机",
                                        onClick = { onPair(pairBtnAnchor.rect) },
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
                                // An offline machine that was never read has nothing to show below its note.
                                machine != null && !online -> Unit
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
                    } else if (inkTab == InkListTab.Active) {
                        val dirTitleByCwd = allDirs.associate { it.cwd to it.title }
                        if (active.isEmpty()) {
                            item(key = "inkActiveEmpty") {
                                Column(
                                    listItemReveal.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text("当前没有活跃的会话", fontSize = 16.sp, color = c.fg2)
                                    if (totalSessions > 0) {
                                        val allPress = remember { MutableInteractionSource() }
                                        Text(
                                            "查看全部 $totalSessions 个会话",
                                            modifier = Modifier
                                                .pressShrink(allPress, PressKind.SmallButton)
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable(allPress, controlPress(PressKind.SmallButton, corner = 10.dp), role = Role.Button) {
                                                    select(wanted.copy(tab = InkListTab.All), viewAll = true)
                                                }
                                                .padding(vertical = 4.dp),
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = c.fg,
                                        )
                                    }
                                }
                            }
                        } else {
                            item(key = "inkActive") {
                                StackRows(active, folds, rowActs, listItemReveal) { _, node, segment, place ->
                                    SessionNodeRows(
                                        node, segment, online, onOpenChat, rowActs, onOpenAgent, onToggleForks = {},
                                        modifier = place.testTag("activeRow:${node.session.id}"), drafts = state.drafts,
                                        dirPrefix = { s ->
                                            val cwd = listedDir(s)
                                            (dirTitleByCwd[cwd] ?: clauderc.app.ui.baseName(cwd)).takeIf { it.isNotEmpty() }
                                        },
                                        foldable = false, cacheClock = cacheClock,
                                    )
                                }
                            }
                        }
                    } else if (sections.isEmpty()) {
                        item { Text("没有会话", listItemReveal.padding(sp.page), fontSize = Clauderc.fontSizes.label, color = c.fg2) }
                    } else {
                        sections.forEachIndexed { index, (group, dirs, profile, items) ->
                            val id = group.profile.id
                            val previous = sections.getOrNull(index - 1)?.profile
                            item(key = profile.key, contentType = "profile") {
                                Leaving(id, forgets, modifier = listItemReveal) {
                                    ProfileHead(
                                        group, dirs, profile, Modifier.padding(horizontal = sp.sp4).foldHead(profile, previous, profile = true),
                                        canForget = online && id !in forgetting,
                                        onForget = { swipe.unlessOpen { overlay = Overlay.ConfirmForget(group, machine?.id) } },
                                        onToggle = {
                                            swipe.unlessOpen {
                                                folds.toggle(profile, items)
                                                // Toggle callbacks take the previous collapsed flag, even on a fast reversal.
                                                if (dirFilter == null) onToggle(group.copy(collapsed = profile.open)) else onDirFold(profile.key, !profile.open)
                                            }
                                        },
                                    )
                                }
                            }
                            val window = profile.window
                            // On opening the next lazy slot checks the preceding measurement before building its directory.
                            val measuring = profile.open && profile.ready != null
                            val mounted = if (window == null || measuring) dirs else dirs.take(window.count)
                            if (profile.mounted) mounted.forEachIndexed { i, dir ->
                                val fold = items[i]
                                val before = items.getOrNull(i - 1)
                                item(key = fold.key, contentType = "dir") {
                                    if (window != null && i >= window.count) return@item
                                    DirectoryItem(
                                        listItemReveal.padding(horizontal = sp.sp4).profileCut(profile, items, i), fold, before,
                                        head = { modifier ->
                                            DirHead(dir, fold, before, items.getOrNull(i + 1), modifier,
                                                onToggle = {
                                                    swipe.unlessOpen {
                                                        folds.toggle(fold)
                                                        if (dirFilter == null) onToggleDir(group, dir.copy(collapsed = fold.open)) else onDirFold(fold.key, !fold.open)
                                                    }
                                                },
                                                onBranches = { rect ->
                                                    swipe.unlessOpen {
                                                        overlay = Overlay.Branches(id, dir.cwd, rect, machine?.id)
                                                        onBranches(dir)
                                                    }
                                                },
                                            )
                                        },
                                    ) {
                                        val reveal = filterReveal(dir.branchFilter, filterIdentity,
                                            suppress = machineSwap.running || swap.running || !LocalSwapInEnabled.current)
                                        StackRows(dir.rows.map { ActiveRow(it, false) }, folds, rowActs, Modifier, fold) { r, node, segment, place ->
                                            SessionNodeRows(
                                                node, segment, online, onOpenChat, rowActs, onOpenAgent, { onToggleForks(node) },
                                                showBranch = dir.rowsShowBranch, drafts = state.drafts, cacheClock = cacheClock,
                                                modifier = place.graphicsLayer {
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
        InkTopBar(
            title = if (!paired) "未配对" else machine?.name ?: "会话",
            online = online,
            showDot = paired && machine != null,
            rightAction = InkTopRight.Add,
            rightEnabled = if (paired) online else true,
            rightDesc = if (paired) "新建会话" else "添加目标机",
            onOpenDrawer = { onOpenDrawer?.invoke() },
            onPillClick = { rect ->
                if (!paired || machine == null) {
                    onPair(rect)
                } else {
                    overlay = Overlay.Status(rect, machine.id)
                }
            },
            onRightClick = { rect ->
                if (!paired) onPair(rect)
                else onCreate(rect)
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
        if (!overlayOwnsSnack) {
            SnackHost(snack, Modifier.align(Alignment.BottomCenter), bottom = 88.dp)
        }
    }

    val activeOverlay = overlay?.takeIf { it.machineId == currentMachineId }
    LaunchedEffect(currentMachineId) {
        if (overlay != null && overlay?.machineId != currentMachineId) {
            overlay = null
        }
    }

    when (val o = activeOverlay) {
        is Overlay.ConfirmStop -> ClaudercDialog(
            onDismiss = { overlay = null },
            title = "停止「${display(o.session)}」？",
            text = stopWarning(o.session),
            buttons = {
                val close = LocalMorphClose.current
                val confirm = LocalMorphConfirm.current
                TextAction("取消", onClick = { close?.invoke(null) ?: run { overlay = null } })
                TextAction("停止", onClick = {
                    val stop = {
                        if (inkTab == InkListTab.Active) keptStopped += o.session.id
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
                val close = LocalMorphClose.current
                val confirm = LocalMorphConfirm.current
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
                val close = LocalMorphClose.current
                val confirm = LocalMorphConfirm.current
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
                anchor = o.anchor,
                onDismiss = { overlay = null },
                onManageProfiles = {
                    overlay = renameable.singleOrNull()?.let { Overlay.Rename(it, o.machineId) } ?: Overlay.PickProfile(o.anchor, o.machineId)
                },
                warmup = state.warmup,
                onToggleWarmupWeekly = onToggleWarmupWeekly,
                onToggleWarmupFiveHour = onToggleWarmupFiveHour,
                snack = snack,
            )
        } else {
            SideEffect { overlay = null }
        }
        is Overlay.PickProfile -> PickProfileSheet(state.groups.orEmpty(), anchor = o.anchor, onDismiss = { overlay = null }) { overlay = Overlay.Rename(it, o.machineId) }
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
                    val confirm = LocalMorphConfirm.current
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
        val close = LocalMorphClose.current
        val confirm = LocalMorphConfirm.current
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
                    TextAction("切换", onClick = { pickSwitch(name) }, modifier = Modifier.padding(end = sp.sp3).semantics { contentDescription = "切换到 $name" })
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

private data class ListSection(val group: SessionGroup, val dirs: List<DirGroup>, val profile: FoldState, val items: List<FoldState>)

@Composable
private fun StackRows(
    rows: List<ActiveRow>, folds: ListFolds, acts: RowActs, modifier: Modifier, fold: FoldState? = null,
    row: @Composable (Int, SessionNode, Segment, Modifier) -> Unit,
) {
    val visible = rows.filter { acts.removing[it.node.session.id] != true }
    val order = visible.map { (node, gap) -> Triple(node.session.id, node.forks.map { it.id }, gap) to needsYou(node.session) }
    val side = if (fold == null) Clauderc.spacing.sp4 else 0.dp
    val animate = folds.animated && !folds.running
    SlidingColumn(order, modifier.padding(horizontal = side), animate, fold) {
        visible.forEachIndexed { i, (node, gap) ->
            key(node.session.id) {
                val segment = segment(i == 0 || gap, i == visible.lastIndex || visible[i + 1].gap, i > 0 && gap, animate)
                row(i, node, segment, Modifier.layoutId(node.session.id))
            }
        }
    }
}

/** Running agents appear and disappear independently of the directory. */
@Composable
private fun AgentFold(visible: Boolean, content: @Composable () -> Unit) {
    val m = Clauderc.motion
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(m.enter()) + fadeIn(m.enter()),
        exit = shrinkVertically(m.exit()) + fadeOut(m.exit()),
    ) { content() }
}

/** The stop confirmation names the interruption when the session is working (session-lifecycle spec). */
fun stopWarning(s: Session): String =
    if (s.state == SessionState.Working) "它正在工作，停止会打断当前任务。\n对话记录会保留，之后发消息可以唤醒。"
    else "对话记录会保留，之后发消息可以唤醒。"

/** The subagents of [s] that run and can be opened; a stopped session has none. */
fun runningAgents(s: Session): List<Subagent> =
    if (s.state == SessionState.Stopped) emptyList() else s.agents.orEmpty().filter { it.running && it.id != null }

/**
 * A session's running subagents, left-aligned cleanly under the parent session's status glyph with a
 * dashed tree connector (matching demo.html .agents / .agent::before).
 */
@Composable
private fun AgentRows(
    agents: List<Subagent>,
    enabled: Boolean,
    lineX: Dp,
    bottom: () -> Dp,
    tree: TreeLine,
    shifted: Boolean = false,
    onOpen: (Subagent) -> Unit,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    // Kept while the block shrinks away, so the last rows leave with it.
    var shown by remember { mutableStateOf(agents) }
    if (agents.isNotEmpty()) shown = agents
    val spinStart = lineX + GlyphWidth / 2 + RowGap
    AgentFold(visible = agents.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().animateContentSize(Clauderc.motion.enter()).rowInsets({ 0.dp }, { bottom() - sp.sp1 }).testTag("agentRows")) {
            shown.forEachIndexed { i, a ->
                val last = i == shown.lastIndex
                key(a.id) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(null, PressIndication(c.surface2), enabled = enabled, onClickLabel = "打开子代理", role = Role.Button) { onOpen(a) }
                            .drawBehind {
                                val x = lineX.toPx()
                                val midY = size.height / 2f
                                val r = tree.corner.toPx()
                                val armEnd = (spinStart - 4.dp).toPx()
                                val dash = Stroke(tree.width.toPx(), pathEffect = treeDash())
                                drawPath(
                                    Path().apply {
                                        moveTo(x, if (i == 0 && shifted) -4.dp.toPx() else 0f)
                                        lineTo(x, midY - r)
                                        if (r > 0f) quadraticTo(x, midY, x + r, midY)
                                        lineTo(armEnd, midY)
                                    },
                                    tree.color,
                                    style = dash,
                                )
                                if (!last) {
                                    drawLine(tree.color, Offset(x, midY), Offset(x, size.height), strokeWidth = tree.width.toPx(), pathEffect = dash.pathEffect)
                                }
                            }
                            .padding(start = spinStart, end = CardPad, top = sp.sp1, bottom = sp.sp1)
                            .testTag("agentRow:${a.id}"),
                        horizontalArrangement = Arrangement.spacedBy(sp.sp2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spinner(size = 12.dp, color = c.fg3, kind = SpinKind.Ring)
                        Text(a.description.ifEmpty { a.type }, Modifier.weight(1f), fontSize = 13.sp, color = c.fg2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(a.type, fontFamily = MonoFamily, fontSize = 13.sp, color = c.fg3, maxLines = 1)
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

private val CardPad = 14.dp
private val RowGap = 10.dp
private val LineX = CardPad + GlyphWidth / 2

/** The fork tree's line: a soft line with round elbows. */
private class TreeLine(val color: Color, val width: Dp, val corner: Dp) {
    var mid by mutableStateOf(0.dp)
}

private fun DrawScope.treeDash() = PathEffect.dashPathEffect(floatArrayOf(3.5.dp.toPx(), 2.5.dp.toPx()))

@Composable
private fun treeLine(): TreeLine {
    val c = Clauderc.colors
    return remember(c.faint) { TreeLine(c.faint.copy(alpha = 0.55f), 1.5.dp, 6.dp) }
}

private fun DrawScope.drawElbow(tree: TreeLine, last: Boolean) {
    val x = LineX.toPx()
    val y = tree.mid.toPx()
    val r = tree.corner.toPx()
    val arm = Path().apply {
        moveTo(x, 0f)
        lineTo(x, y - r)
        quadraticTo(x, y, x + r, y)
        lineTo((CardPad + ForkIndent - 2.dp).toPx(), y)
    }
    drawPath(arm, tree.color, style = Stroke(tree.width.toPx()))
    if (!last) drawLine(tree.color, Offset(x, y), Offset(x, size.height), tree.width.toPx())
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
    fun unlessOpen(action: () -> Unit) {
        if (open == null) action() else open = null
    }
}

/** How far a row slides open: the width of its 「停止」 or 「移出」. */
private val SwipeWidth = 76.dp
private val SwipeButton = 42.dp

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
    segment: Segment,
    enabled: Boolean,
    onOpen: (Session) -> Unit,
    acts: RowActs,
    onOpenAgent: (Session, Subagent) -> Unit,
    onToggleForks: () -> Unit,
    showBranch: Boolean = false,
    modifier: Modifier = Modifier,
    drafts: Map<String, String> = emptyMap(),
    dirPrefix: (Session) -> String? = { null },
    foldable: Boolean = true,
    cacheClock: CacheClock,
) = Leaving(node.session, acts, modifier) {
    val c = Clauderc.colors
    val s = node.session
    val forks = node.forks.filter { acts.removing[it.id] != true }
    val sp = Clauderc.spacing
    val tree = treeLine()
    val m = Motion.base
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
    val shown by remember { derivedStateOf { grown.value > 0f } }
    val children = forks.isNotEmpty() && shown
    val after: () -> Dp = { if (children) sp.sp2 else segment.after() }
    Column(
        Modifier
            .rowInsets({ segment.gap().dp }, { 0.dp })
            .drawWithContent {
                val shape = segmentPath(sp.sp2 + sp.sp2 * segment.top(), sp.sp2 + sp.sp2 * segment.bottom())
                clipPath(shape) {
                    drawRect(c.session)
                    this@drawWithContent.drawContent()
                }
            }
            .testTag("sessionCard:${s.id}"),
    ) {
        SwipeBody(s, enabled, acts) {
            Column {
                val agents = runningAgents(s)
                SessionRow(
                    s, enabled = enabled, onOpen = { onOpen(s) }, acts = acts, tree = tree, top = segment::before, bottom = after,
                    agents = agents.isNotEmpty(), sharedLine = children, forkWait = forks.any(::needsYou),
                    forks = if (foldable) forks.size else 0, forksCollapsed = node.forksCollapsed, onToggleForks = onToggleForks,
                    showBranch = showBranch, draft = drafts[s.id], dirPrefix = dirPrefix(s), cacheClock = cacheClock,
                )
                AgentRows(agents, enabled && !acts.isRemoving(s.id), LineX + if (children) 6.dp else 0.dp, after, tree, shifted = children) {
                    acts.swipe.unlessOpen { onOpenAgent(s, it) }
                }
            }
            // The line from just under the symbol to the bottom, grown down as far as [line] says.
            if (forks.isNotEmpty()) {
                Box(Modifier.matchParentSize().rowInsets({ tree.mid + tree.corner }, { 0.dp })) {
                    Box(
                        Modifier
                            .offset(x = LineX - tree.width / 2)
                            .layout { measurable, constraints ->
                                val p = measurable.measure(Constraints.fixed(tree.width.roundToPx(), (constraints.maxHeight * line.value).roundToInt()))
                                layout(p.width, p.height) { p.place(0, 0) }
                            }
                            .drawBehind { drawLine(tree.color, Offset(center.x, 0f), Offset(center.x, size.height), tree.width.toPx()) }
                            .testTag("treeLine:${s.id}"),
                    )
                }
            }
        }
        if (children) {
            Column(
                Modifier
                    .testTag("forks:${s.id}")
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val p = measurable.measure(constraints)
                        layout(p.width, (p.height * grown.value).roundToInt()) { p.place(0, 0) }
                    },
            ) {
                forks.forEachIndexed { i, f ->
                    key(f.id) {
                        val last = i == forks.lastIndex
                        Leaving(f, acts) {
                            SwipeBody(f, enabled, acts) {
                                val forkTree = treeLine()
                                Column(Modifier.drawBehind { drawElbow(forkTree, last) }) {
                                    val agents = runningAgents(f)
                                    val end: () -> Dp = { if (last) segment.after() else sp.sp2 }
                                    SessionRow(
                                        f, enabled = enabled, onOpen = { onOpen(f) }, acts = acts, agents = agents.isNotEmpty(),
                                        tree = forkTree, top = { sp.sp2 }, bottom = end, fork = true,
                                        showBranch = showBranch, draft = drafts[f.id], dirPrefix = dirPrefix(f), cacheClock = cacheClock,
                                    )
                                    AgentRows(agents, enabled && !acts.isRemoving(f.id), LineX + ForkIndent, end, tree = forkTree) {
                                        acts.swipe.unlessOpen { onOpenAgent(f, it) }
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

/** Only the contents move. The pressed rectangle stays inside the family's clip. */
@Composable
private fun SwipeBody(s: Session, enabled: Boolean, acts: RowActs, content: @Composable BoxScope.() -> Unit) {
    val hub = acts.swipe
    val width = with(LocalDensity.current) { SwipeWidth.toPx() }
    val slide = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val enter = Motion.enter<Float>()
    var pulled by remember { mutableFloatStateOf(0f) }
    val removing = acts.isRemoving(s.id)
    val canOpen = enabled && !removing
    val canSwipe = canOpen && s.id !in acts.stopping
    // Folded away or gone while open: the list would wait for it for ever.
    DisposableEffect(hub, s.id) {
        onDispose { if (hub.open == s.id) hub.open = null }
    }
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
        Modifier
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
        Box(Modifier.fillMaxWidth().graphicsLayer { translationX = slide.value }, content = content)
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

@Composable
private fun SessionRow(
    s: Session,
    enabled: Boolean,
    onOpen: () -> Unit,
    acts: RowActs,
    tree: TreeLine,
    top: () -> Dp,
    bottom: () -> Dp,
    agents: Boolean,
    sharedLine: Boolean = false,
    fork: Boolean = false,
    forkWait: Boolean = false,
    forks: Int = 0,
    forksCollapsed: Boolean = false,
    onToggleForks: () -> Unit = {},
    showBranch: Boolean = false,
    /** Text typed into the session and not sent: it takes the second line's place. */
    draft: String? = null,
    dirPrefix: String? = null,
    cacheClock: CacheClock,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val inset = CardPad + if (fork) ForkIndent else 0.dp
    val hub = acts.swipe
    val removing = acts.isRemoving(s.id)
    val canOpen = enabled && !removing
    Row(
        Modifier.fillMaxWidth()
            .clickable(null, PressIndication(c.surface2), enabled = canOpen, role = Role.Button) {
                if (!acts.isRemoving(s.id)) hub.unlessOpen(onOpen)
            }
            .drawBehind {
                if (agents && !sharedLine) {
                    val x = (inset + GlyphWidth / 2).toPx()
                    drawLine(tree.color, Offset(x, (tree.mid + tree.corner).toPx()), Offset(x, size.height),
                        tree.width.toPx(), pathEffect = treeDash())
                }
            }
            .layout { child, constraints ->
                val row = child.measure(constraints)
                if (fork || forks > 0 || sharedLine || agents) tree.mid = row[SessionMid].toDp()
                layout(row.width, row.height) { row.place(0, 0) }
            }
            .rowInsets(top, { if (agents) sp.sp1 else bottom() })
            .padding(start = inset, end = if (forks > 0) 0.dp else CardPad),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            if (needsReply(s)) Glyph.Need else glyphOf(s.state),
            Modifier.alignBy { it.measuredHeight / 2 },
            transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null },
            label = "glyph",
        ) { StatusGlyph(it) }
        Column(Modifier.padding(start = RowGap).weight(1f).alignBy(SessionMid).clipToBounds()) {
            SessionRowText(s, showBranch, draft, dirPrefix, stopping = s.id in acts.stopping, cacheClock = cacheClock)
        }
        if (forks > 0) {
            val turn = animateFloatAsState(if (forksCollapsed) 0f else 180f, Motion.turn(), label = "forkFold")
            Row(
                Modifier.clickable(null, PressIndication(c.surface2, corner = sp.sp2), enabled = !removing, role = Role.Button) { hub.unlessOpen(onToggleForks) }
                    .padding(10.dp), horizontalArrangement = Arrangement.spacedBy(sp.sp1), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (forksCollapsed && forkWait) WaitDot(Modifier.size(sp.sp2).testTag("forkWait:${s.id}"))
                Icon(Symbols.ExpandMore, if (forksCollapsed) "展开 $forks 个 fork" else "收起 $forks 个 fork",
                    Modifier.size(sp.sp5).graphicsLayer { rotationZ = turn.value }, c.faint)
            }
        }
    }
}

/** A session row's title and time over its state line; the part of the row that slides. */
@Composable
private fun SessionRowText(s: Session, showBranch: Boolean, draft: String?, dirPrefix: String? = null, stopping: Boolean, cacheClock: CacheClock) {
    // A worktree session leads with the worktree mark and its branch; others name their branch when [showBranch].
    // A draft takes the whole line: 「草稿：」 and its first line (.draft).
    val branch = s.branch?.takeIf { s.worktree != null || showBranch }
    val drafted = draft?.trim()?.takeIf { it.isNotEmpty() }?.lineSequence()?.first()
    val m = Clauderc.motion
    AnimatedContent(
        stopping,
        transitionSpec = { fadeIn(m.enter()) togetherWith fadeOut(m.exit()) using null },
        label = "stopping",
    ) { inFlight -> Column { InkRowText(s, dirPrefix, branch, drafted, inFlight, cacheClock) } }
}

@Composable
private fun SwipeAction(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val fill by pressProgress(press, PressKind.Stage)
    Box(
        modifier
            .pressShrink(press, PressKind.Stage)
            .clickable(press, null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = text }
            .testTag("swipeAction"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(SwipeButton).testTag("swipeButton").inkSurface(lerp(c.float, c.surface2, fill), c.edge, SwipeButton / 2),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(SwipeButton / 2), c.danger) }
    }
}

internal const val WorktreeMark = "worktree"

/** .wt: the alt_route symbol, 14dp in the faint text colour, 2dp before the worktree's branch. */
internal val worktreeMark = mapOf(
    WorktreeMark to InlineTextContent(Placeholder(16.sp, 14.sp, PlaceholderVerticalAlign.TextCenter)) {
        Icon(Symbols.AltRoute, contentDescription = "worktree", tint = Clauderc.colors.faint, modifier = Modifier.padding(end = 2.dp).size(14.dp))
    },
)
