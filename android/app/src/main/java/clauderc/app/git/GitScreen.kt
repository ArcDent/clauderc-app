package clauderc.app.git

import clauderc.app.ui.components.smallPressButton
import clauderc.app.ui.components.smallButtonTint
import clauderc.app.ui.components.FieldLabel
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.LocalMorphClosing
import clauderc.app.ui.components.UnderlineField
import clauderc.app.ui.components.LocalMorphConfirm
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.components.contentSwap
import clauderc.app.ui.components.LocalSwapInEnabled
import clauderc.app.ui.components.rememberContentSwap
import clauderc.app.ui.components.rememberLoadReveal
import clauderc.app.ui.components.rememberSwapIn
import clauderc.app.ui.components.swapIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import clauderc.app.machines.NavClearance
import clauderc.app.protocol.Commit
import clauderc.app.protocol.FileChange
import clauderc.app.protocol.FileStatus
import clauderc.app.protocol.Machine
import clauderc.app.protocol.RefKind
import clauderc.app.sessions.InkBrushTabs
import clauderc.app.sessions.InkTopBar
import clauderc.app.sessions.InkTopRight
import clauderc.app.sessions.shortPath
import clauderc.app.ui.TimeText
import clauderc.app.ui.baseName
import clauderc.app.ui.components.ClaudercDialog
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.Glyph
import clauderc.app.ui.components.MenuItem
import clauderc.app.ui.components.PageSpinner
import clauderc.app.ui.components.PillButton
import clauderc.app.ui.components.PillStyle
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.SheetSection
import clauderc.app.ui.components.SnackHost
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.SpinKind
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.components.StatusGlyph
import clauderc.app.ui.components.TextAction
import clauderc.app.ui.components.captureAnchor
import clauderc.app.ui.components.rememberAnchorBox
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.pressShrink
import kotlinx.coroutines.launch

class GitActions(
    val onRefresh: () -> Unit = {},
    val onPickDir: (String) -> Unit = {},
    val onTab: (GitTab) -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onOpenCommit: (hash: String, anchor: Rect?) -> Unit = { _, _ -> },
    val onOpenDiff: (path: String, staged: Boolean, anchor: Rect?) -> Unit = { _, _, _ -> },
    val onLoadBranches: () -> Unit = {},
    /** The operation and the directory it was asked for. */
    val onRequest: (GitOp, String?) -> Unit = { _, _ -> },
    val onConfirm: (GitConfirm) -> Unit = {},
    val onDismissConfirm: () -> Unit = {},
    val onDismissFailure: () -> Unit = {},
    val onMessage: (String) -> Unit = {},
)

private sealed interface GitSheet {
    data class Repo(val anchor: Rect? = null, val fromTop: Boolean = false) : GitSheet
    data class Branches(val anchor: Rect? = null) : GitSheet
    data class Commit(val anchor: Rect? = null) : GitSheet
}

@Composable
fun GitScreen(
    state: GitUiState,
    actions: GitActions,
    snack: SnackState = remember { SnackState() },
    onOpenDrawer: (() -> Unit)? = null,
    machines: List<Machine> = emptyList(),
    currentMachineId: String? = null,
) {
    val c = Clauderc.colors
    // An open sheet belongs to the machine it was opened on.
    var sheet by remember(currentMachineId) { mutableStateOf<GitSheet?>(null) }
    val dir = state.dir
    val currentMachine = machines.firstOrNull { it.id == currentMachineId }
    val inkTopPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 74.dp
    val timelineList = rememberLazyListState()
    val changesList = rememberLazyListState()
    val gitLoading = dir != null && !state.notRepo && state.loading && state.status == null && state.commits.isEmpty()
    val loadReveal = rememberLoadReveal(loading = gitLoading, ready = !gitLoading && dir != null)
    var hadMachine by remember { mutableStateOf(currentMachineId != null) }
    val machineSwap = rememberSwapIn(key = currentMachineId, shift = true, enabled = hadMachine)
    if (currentMachineId != null && !hadMachine) hadMachine = true
    val swap = rememberContentSwap<GitTab>(currentMachineId to dir)
    val settled = LocalSwapInEnabled.current
    if (!settled) SideEffect { swap.cancel() }
    val tabSwap = key(swap) { rememberSwapIn(state.tab, enabled = !gitLoading && !swap.suppressEntrance(state.tab)) }
    val hasChanges = state.status?.let { it.staged.isNotEmpty() || it.unstaged.isNotEmpty() } == true

    val needStage = { snack.show("先点右侧 + 暂存要提交的文件") }
    val openCommit: (Rect?) -> Unit = { sheet = GitSheet.Commit(it) }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .imePadding()
                .padding(top = inkTopPad),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth().swapIn(machineSwap)) {
                when {
                    dir == null -> Empty("还没有目录", null, "选择目录", Modifier.swapIn(loadReveal)) { sheet = GitSheet.Repo() }
                    state.notRepo -> Empty("不是 git 仓库", shortPath(dir), "换一个目录", Modifier.swapIn(loadReveal)) { sheet = GitSheet.Repo() }
                    else -> Column(Modifier.fillMaxSize()) {
                        Tabs(state, swap.target ?: state.tab) { next ->
                            val change = {
                                (if (next == GitTab.Log) timelineList else changesList).requestScrollToItem(0)
                                actions.onTab(next)
                            }
                            // The page itself is still sliding in: no second animation inside it.
                            if (settled) swap.swapTo(state.tab, next, commit = change) else if (next != state.tab) change()
                        }
                        BranchBar(state) { rect -> actions.onLoadBranches(); sheet = GitSheet.Branches(rect) }
                        if (gitLoading) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { PageSpinner() }
                        } else {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .swapIn(loadReveal)
                                        .swapIn(tabSwap)
                                        .contentSwap(swap),
                                ) {
                                    if (state.tab == GitTab.Log) Timeline(state, actions, timelineList)
                                    else StatusPage(state, actions, changesList)
                                }
                                GitCommitBarOverlay(
                                    visible = (swap.target ?: state.tab) == GitTab.Status && hasChanges,
                                    state = state,
                                    onNeedStage = needStage,
                                    onOpenCommit = openCommit,
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                )
                            }
                        }
                    }
                }
            }
        }
        InkTopBar(
            title = dir?.let(::baseName) ?: "git",
            online = currentMachine?.online ?: true,
            showDot = currentMachine != null || dir != null,
            rightAction = InkTopRight.Refresh,
            rightEnabled = dir != null,
            onOpenDrawer = { onOpenDrawer?.invoke() },
            onPillClick = { rect -> sheet = GitSheet.Repo(rect, fromTop = true) },
            onRightClick = { actions.onRefresh() },
            modifier = Modifier.align(Alignment.TopCenter),
        )
        val snackBottom = if (state.tab == GitTab.Status && hasChanges) 154.dp else 88.dp
        SnackHost(snack, Modifier.align(Alignment.BottomCenter), bottom = snackBottom)
    }

    when (val s = sheet) {
        is GitSheet.Repo -> ClaudercSheet(onDismiss = { sheet = null }, anchor = s.anchor, fromTop = s.fromTop) {
            val confirm = LocalMorphConfirm.current
            SheetHead("最近的目录")
            if (state.dirs.isEmpty()) {
                Text("目标机上还没有最近用过的目录", Modifier.padding(horizontal = Clauderc.spacing.page), color = c.fg3, fontSize = Clauderc.fontSizes.label)
            }
            state.dirs.forEach { d ->
                MenuItem(
                    baseName(d),
                    onClick = {
                        if (confirm != null) confirm { actions.onPickDir(d) }
                        else { sheet = null; actions.onPickDir(d) }
                    },
                    icon = Symbols.Folder,
                    supporting = shortPath(d),
                    supportingMono = true,
                    checked = d == dir,
                )
            }
        }
        is GitSheet.Branches -> ClaudercSheet(onDismiss = { sheet = null }, anchor = s.anchor, fromTop = true) {
            val close = LocalMorphClose.current
            val confirm = LocalMorphConfirm.current
            SheetHead("切换分支")
            val b = state.branches
            if (b == null) {
                if (state.branchesFailed) {
                    SnackHost(remember { SnackState().apply { show(BranchReadFailed) } })
                } else Row(Modifier.padding(horizontal = Clauderc.spacing.page, vertical = Clauderc.spacing.sp4)) { Spinner(size = 16.dp, color = c.fg3, kind = SpinKind.Burst) }
            } else {
                SheetSection("本地")
                b.local.forEach { name ->
                    MenuItem(
                        name,
                        onClick = {
                            if (name == b.current) {
                                close?.invoke(null) ?: run { sheet = null }
                            } else {
                                val go = { actions.onRequest(GitOp.Switch(name), dir) }
                                if (confirm != null) confirm(go) else { sheet = null; go() }
                            }
                        },
                        mono = true,
                        checked = name == b.current,
                        enabled = name !in b.worktreeBranches,
                    )
                }
                val remoteOnly = b.remote.filter { r -> r.name !in b.local && r.name != "HEAD" }
                if (remoteOnly.isNotEmpty()) {
                    SheetSection("只在远端")
                    remoteOnly.forEach { r ->
                        MenuItem(
                            "${r.remote}/${r.name}",
                            onClick = {
                                val go = { actions.onRequest(GitOp.Switch(r.name), dir) }
                                if (confirm != null) confirm(go) else { sheet = null; go() }
                            },
                            mono = true,
                            supporting = "在本地创建 ${r.name} 并跟踪",
                        )
                    }
                }
            }
        }
        is GitSheet.Commit -> ClaudercSheet(onDismiss = { sheet = null }, anchor = s.anchor, fromTop = false) {
            CommitSheetBody(
                state = state,
                onMessage = actions.onMessage,
                onClose = { sheet = null },
                onCommit = { msg -> actions.onRequest(GitOp.Commit(msg), dir) },
            )
        }
        null -> Unit
    }

    // Keep the closing picture, not the pending confirmation, until the animation ends.
    var closingConfirm by remember { mutableStateOf<GitConfirm?>(null) }
    fun dismissAfterClose(confirm: GitConfirm, confirming: Boolean) {
        if (closingConfirm === confirm) closingConfirm = null
        else if (!confirming) actions.onDismissConfirm()
    }
    fun closeUnansweredConfirm(confirm: GitConfirm, confirming: Boolean) {
        if (!confirming) {
            closingConfirm = confirm
            actions.onDismissConfirm()
        }
    }
    when (val confirm = state.confirm ?: closingConfirm) {
        is GitConfirm.Busy -> GitConfirmDialog(
            confirm, actions, ::dismissAfterClose, ::closeUnansweredConfirm,
            title = busyTitle(confirm.unsure),
            text = busyText(confirm.sessionName, confirm.unsure, baseName(confirm.dir), confirm.op.verb),
            button = "仍然${confirm.op.verb}",
        )
        is GitConfirm.Upstream -> GitConfirmDialog(
            confirm, actions, ::dismissAfterClose, ::closeUnansweredConfirm,
            title = "${confirm.branch} 还没有上游", button = "推送",
            body = {
                Text(
                    buildAnnotatedString {
                        append("推送到 ")
                        withStyle(SpanStyle(fontFamily = MonoFamily, fontSize = Clauderc.fontSizes.monoSm, color = c.fg)) { append("origin/${confirm.branch}") }
                        append(" 并设为上游。")
                    },
                    fontSize = Clauderc.fontSizes.label,
                    color = c.fg2,
                    lineHeight = 1.65.em,
                )
            },
        )
        null -> Unit
    }

    state.failure?.let { f ->
        ClaudercSheet(onDismiss = actions.onDismissFailure) {
            val close = LocalMorphClose.current
            SheetHead(f.title, f.text)
            Text(
                buildAnnotatedString {
                    f.command?.let { append("$ $it\n") }
                    withStyle(SpanStyle(color = c.danger)) { append(f.output.trimEnd()) }
                },
                modifier = Modifier
                    .padding(start = Clauderc.spacing.page, end = Clauderc.spacing.page, top = Clauderc.spacing.sp2)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Clauderc.radii.sm))
                    .background(c.surface)
                    .padding(horizontal = Clauderc.spacing.sp4, vertical = Clauderc.spacing.sp3)
                    .testTag("gitOutput"),
                fontFamily = MonoFamily,
                fontSize = 11.5.sp,
                lineHeight = 1.65.em,
                color = c.fg2,
            )
            Text("时间线和改动已刷新", Modifier.padding(start = Clauderc.spacing.page, top = Clauderc.spacing.sp3), fontSize = Clauderc.fontSizes.caption, color = c.fg3)
            Row(Modifier.fillMaxWidth().padding(start = Clauderc.spacing.sp3, end = Clauderc.spacing.sp3, top = Clauderc.spacing.sp3), horizontalArrangement = Arrangement.End) {
                TextAction("好", onClick = { close?.invoke(null) ?: actions.onDismissFailure() })
            }
        }
    }
}

@Composable
private fun GitConfirmDialog(
    confirm: GitConfirm, actions: GitActions,
    onDismiss: (GitConfirm, Boolean) -> Unit, onClosing: (GitConfirm, Boolean) -> Unit,
    title: String, button: String, text: String? = null, body: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var confirming by remember(confirm) { mutableStateOf(false) }
    ClaudercDialog(
        onDismiss = { onDismiss(confirm, confirming) }, onClosing = { onClosing(confirm, confirming) },
        title = title, text = text, body = body,
        buttons = {
            val close = LocalMorphClose.current
            val submit = LocalMorphConfirm.current
            val isClosing = LocalMorphClosing.current
            TextAction("取消", onClick = {
                if (!isClosing()) {
                    close?.invoke(null) ?: actions.onDismissConfirm()
                }
            })
            TextAction(button, onClick = {
                if (!isClosing()) {
                    if (submit != null) {
                        confirming = true
                        submit { actions.onConfirm(confirm) }
                    } else actions.onConfirm(confirm)
                }
            })
        },
    )
}

@Composable
private fun Empty(title: String, path: String?, button: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Clauderc.colors
    Column(
        modifier.fillMaxSize().padding(Clauderc.spacing.sp8),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp3, Alignment.CenterVertically),
    ) {
        Icon(Symbols.Folder, contentDescription = null, tint = c.faint, modifier = Modifier.size(40.dp))
        Text(title, fontSize = Clauderc.fontSizes.title)
        if (path != null) Text(path, fontFamily = MonoFamily, fontSize = Clauderc.fontSizes.monoSm, color = c.fg3, textAlign = TextAlign.Center)
        PillButton(button, onClick = onClick, style = PillStyle.Tonal, modifier = Modifier.padding(top = Clauderc.spacing.sp3))
    }
}

@Composable
private fun Tabs(state: GitUiState, selected: GitTab, onTab: (GitTab) -> Unit) {
    val count = state.status?.let { it.staged.size + it.unstaged.size }
    InkBrushTabs(
        labels = listOf("时间线" to null, "改动" to count?.takeIf { it > 0 }?.toString()),
        selected = if (selected == GitTab.Log) 0 else 1,
        onSelect = { onTab(if (it == 0) GitTab.Log else GitTab.Status) },
    )
}

@Composable
private fun BranchBar(state: GitUiState, onBranches: (Rect?) -> Unit) {
    val c = Clauderc.colors
    val st = state.status
    val branchAnchor = rememberAnchorBox()
    Row(
        Modifier.fillMaxWidth().padding(
            start = 24.dp,
            end = Clauderc.spacing.page,
            top = 0.dp,
            bottom = Clauderc.spacing.sp3,
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val press = remember { MutableInteractionSource() }
        Row(
            Modifier
                .captureAnchor(branchAnchor)
                .pressShrink(press, PressKind.Branch)
                .inkSurface(c.float, c.edge, 999.dp)
                .clickable(press, controlPress(PressKind.Branch), role = Role.Button, onClickLabel = "切换分支") { onBranches(branchAnchor.rect) }
                .padding(start = 12.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Symbols.AltRoute, contentDescription = null, tint = c.fg2, modifier = Modifier.size(15.dp))
            Text(st?.branch?.ifEmpty { "分离的 HEAD" } ?: "…", fontFamily = MonoFamily, fontSize = 13.sp, color = c.fg)
            Icon(Symbols.ExpandMore, contentDescription = null, tint = c.fg2, modifier = Modifier.size(16.dp))
        }
        if (st != null) {
            Text(
                if (st.upstream.isNullOrEmpty()) "没有上游" else "↑${st.ahead} ↓${st.behind} ${st.upstream}",
                fontFamily = MonoFamily,
                fontSize = Clauderc.fontSizes.monoSm,
                color = c.fg3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Timeline(state: GitUiState, actions: GitActions, list: LazyListState = rememberLazyListState()) {
    val c = Clauderc.colors
    val geometry = remember(state.commits, state.status?.branch) { timelineGeometry(state.commits, state.status?.branch) }
    val textStart = remember(state.commits) { graphWidth(state.commits) }
    val autoLoad by rememberUpdatedState(state.hasMore && !state.loadingMore && !state.moreFailed)
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index to list.layoutInfo.totalItemsCount }
            .collect { (last, total) -> if (autoLoad && last != null && total > 0 && last >= total - 2) actions.onLoadMore() }
    }
    val navBottom = NavClearance
    LazyColumn(Modifier.fillMaxSize().testTag("timeline"), state = list, contentPadding = PaddingValues(bottom = navBottom)) {
        itemsIndexed(state.commits, key = { _, it -> it.hash }) { i, commit ->
            // One card for the whole graph in the card style; dividers would cut its lanes.
            Box {
                geometry.getOrNull(i)?.let {
                    CommitRow(commit, it, textStart, state.status?.branch) { rect ->
                        actions.onOpenCommit(commit.hash, rect)
                    }
                }
            }
        }
        if (state.hasMore || state.loadingMore) {
            item(key = "more") {
                if (state.moreFailed && !state.loadingMore) {
                    val morePress = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .smallPressButton(morePress, onClick = actions.onLoadMore)
                            .padding(top = Clauderc.spacing.sp4, bottom = Clauderc.spacing.sp6),
                        horizontalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp2, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("加载失败，点此重试", fontSize = Clauderc.fontSizes.caption, color = smallButtonTint(c.fg3))
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(top = Clauderc.spacing.sp4, bottom = Clauderc.spacing.sp6),
                        horizontalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp2, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spinner(size = 14.dp, color = c.fg3)
                        Text("继续加载更早的提交", fontSize = Clauderc.fontSizes.caption, color = c.fg3)
                    }
                }
            }
        }
    }
}

/** 浮墨's commit (demo.html .cmt): the subject has a line of its own, its branches and tags lead the one with the hash. */
@Composable
private fun InkCommitText(commit: Commit, head: String?) {
    val c = Clauderc.colors
    Text(commit.subject, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    BoxWithConstraints {
        // The hash and who wrote it stay whole; the names give way.
        val text = if (commit.refs.isNullOrEmpty()) maxWidth else maxWidth * 0.8f
        Row(Modifier.testTag("commitMeta:${commit.hash}"), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val refs = commit.refs.orEmpty()
            if (refs.isNotEmpty()) {
                Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    refs.sortedByDescending { it.kind == RefKind.Branch && it.name == head }.forEach { r ->
                        val current = r.kind == RefKind.Branch && r.name == head
                        Text(
                            r.name,
                            Modifier.weight(1f, fill = false).clip(RoundedCornerShape(8.dp)).background(c.surface2).padding(horizontal = 7.dp),
                            fontFamily = MonoFamily,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (current) c.fg else c.fg2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Text(
                "${commit.hash.take(7)} · ${commit.author} · ${TimeText.relative(commit.time)}",
                Modifier.widthIn(max = text),
                fontFamily = MonoFamily,
                fontSize = 13.sp,
                color = c.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CommitRow(commit: Commit, g: RowGeometry, textStart: Float, head: String?, onClick: (Rect?) -> Unit) {
    val c = Clauderc.colors
    val density = LocalDensity.current
    val anchor = rememberAnchorBox()
    Box(Modifier.fillMaxWidth().height(64.dp).captureAnchor(anchor).listRowPress(PressRow.Timeline) { onClick(anchor.rect) }) {
        Canvas(Modifier.width(textStart.dp).fillMaxHeight()) {
            val k = density.density
            fun o(p: Pt) = Offset(p.x * k, p.y * k)
            g.segments.forEach { s ->
                val path = Path().apply {
                    moveTo(s.p0.x * k, s.p0.y * k)
                    cubicTo(s.p1.x * k, s.p1.y * k, s.p2.x * k, s.p2.y * k, s.p3.x * k, s.p3.y * k)
                }
                drawPath(path, c.lane(s.lane), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
            }
            val color = c.lane(g.lane)
            if (g.hollow) {
                drawCircle(c.bg, radius = 4.5.dp.toPx(), center = o(g.node))
                drawCircle(color, radius = 4.5.dp.toPx(), center = o(g.node), style = Stroke(1.5.dp.toPx()))
            } else {
                drawCircle(color, radius = 3.5.dp.toPx(), center = o(g.node))
            }
        }
        Column(
            Modifier.fillMaxSize().padding(start = textStart.dp, end = Clauderc.spacing.page),
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        ) {
            InkCommitText(commit, head)
        }
    }
}

@Composable
private fun StatusPage(
    state: GitUiState,
    actions: GitActions,
    changesList: LazyListState = rememberLazyListState(),
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val st = state.status
    val staged = st?.staged.orEmpty()
    val unstaged = st?.unstaged.orEmpty()
    val hasFiles = st != null && (staged.isNotEmpty() || unstaged.isNotEmpty())
    val opsPad = 16.dp
    val listBottomPad = NavClearance + if (hasFiles) 80.dp else 0.dp
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            state.busySession?.let { name ->
                Row(Modifier.padding(start = sp.page, end = sp.page, bottom = sp.sp3), horizontalArrangement = Arrangement.spacedBy(sp.sp3), verticalAlignment = Alignment.CenterVertically) {
                    StatusGlyph(Glyph.Work)
                    Text("「$name」正在这个目录工作", fontSize = Clauderc.fontSizes.caption, color = c.fg2)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = opsPad, end = opsPad, bottom = 10.dp)
                    .testTag("gitOpsBar"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val behind = st?.behind ?: 0
                val ahead = st?.ahead ?: 0
                GitOpButton(
                    label = if (behind > 0) "拉取 $behind" else "拉取",
                    icon = Symbols.Download,
                    enabled = !state.running,
                    modifier = Modifier.weight(1f),
                    onClick = { actions.onRequest(GitOp.Pull, state.dir) },
                )
                GitOpButton(
                    label = if (ahead > 0) "推送 $ahead" else "推送",
                    icon = Symbols.Upload,
                    enabled = !state.running,
                    modifier = Modifier.weight(1f),
                    onClick = { actions.onRequest(GitOp.Push(), state.dir) },
                )
            }
            LazyColumn(
                Modifier.weight(1f).testTag("changes"),
                state = changesList,
                contentPadding = PaddingValues(bottom = listBottomPad),
            ) {
                if (st != null && !hasFiles) {
                    item(key = "clean") { CleanWorkspaceEmpty() }
                }
                if (staged.isNotEmpty()) {
                    item(key = "staged-head") {
                        FileSectionHeader(
                            title = "已暂存 · ${staged.size}",
                            actionLabel = "全部取消",
                            enabled = !state.running,
                            onAction = { actions.onRequest(GitOp.UnstageAll(staged.map { it.path }), state.dir) },
                        )
                    }
                    staged.forEachIndexed { i, f ->
                        item(key = "s:" + f.path) {
                            FileRow(
                                f = f,
                                staged = true,
                                onOpen = { rect -> actions.onOpenDiff(f.path, true, rect) },
                                enabled = !state.running,
                                onAction = { actions.onRequest(GitOp.Unstage(f.path), state.dir) },
                            )
                        }
                    }
                }
                if (unstaged.isNotEmpty()) {
                    item(key = "unstaged-head") {
                        FileSectionHeader(
                            title = "未暂存 · ${unstaged.size}",
                            actionLabel = "全部暂存",
                            enabled = !state.running,
                            onAction = { actions.onRequest(GitOp.StageAll(unstaged.map { it.path }), state.dir) },
                        )
                    }
                    unstaged.forEachIndexed { i, f ->
                        item(key = "u:" + f.path) {
                            FileRow(
                                f = f,
                                staged = false,
                                onOpen = { rect -> actions.onOpenDiff(f.path, false, rect) },
                                enabled = !state.running,
                                onAction = { actions.onRequest(GitOp.Stage(f.path), state.dir) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GitCommitBarOverlay(
    visible: Boolean,
    state: GitUiState,
    onNeedStage: () -> Unit,
    onOpenCommit: (Rect?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val staged = state.status?.staged.orEmpty()
    val barBottom by animateDpAsState(
        targetValue = 92.dp,
        animationSpec = Motion.enter(),
        label = "gitCommitBarBottom",
    )
    AnimatedVisibility(
        visible = visible,
        modifier = modifier.navigationBarsPadding().padding(bottom = barBottom),
        enter = fadeIn(Clauderc.motion.enter()) + slideInVertically(Clauderc.motion.enter()) { it / 3 },
        exit = fadeOut(Clauderc.motion.exit()) + slideOutVertically(Clauderc.motion.exit()) { it / 3 },
    ) {
        CommitCapsuleBar(
            draft = state.message,
            ready = staged.isNotEmpty() && !state.running,
            hasStaged = staged.isNotEmpty(),
            onNeedStage = onNeedStage,
            onOpenCommit = onOpenCommit,
        )
    }
}

/**
 * Compact floating commit bar above the bottom nav (demo.html `.git-cbar`):
 * single-line draft preview or prompt + circular checkmark button.
 * Tapping with staged files opens the commit panel from this bar's anchor.
 */
@Composable
private fun CommitCapsuleBar(
    draft: String,
    ready: Boolean,
    hasStaged: Boolean,
    onNeedStage: () -> Unit,
    onOpenCommit: (Rect?) -> Unit,
) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val barAnchor = rememberAnchorBox()
    val shake = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val trimmed = draft.trim()
    val hasDraft = trimmed.isNotEmpty()

    val btnFill by animateColorAsState(
        targetValue = if (!ready) c.surface2 else c.inverse,
        animationSpec = Motion.enter(),
        label = "commitBarBtnBg",
    )
    val btnFg by animateColorAsState(
        targetValue = if (!ready) c.fg3 else c.onInverse,
        animationSpec = Motion.enter(),
        label = "commitBarBtnFg",
    )
    val shape = RoundedCornerShape(28.dp)
    val sidePad = 16.dp
    val surface = Modifier
        .shadow(if (c.isDark) 0.dp else 10.dp, shape, ambientColor = c.scrim, spotColor = c.scrim)
        .inkSurface(c.float, c.edge, 28.dp)

    val label = when {
        hasDraft -> trimmed
        hasStaged -> "写提交说明…"
        else -> "先暂存要提交的文件"
    }
    val labelColor = when {
        hasDraft -> c.fg
        hasStaged -> c.fg2
        else -> c.fg3
    }
    val iconColor = if (hasDraft || hasStaged) c.fg2 else c.fg3

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = sidePad)
            .offset(x = Motion.nudgeDp(shake.value).dp)
            .captureAnchor(barAnchor)
            .pressShrink(press, PressKind.Capsule)
            .heightIn(min = 52.dp)
            .then(surface)
            .clickable(press, controlPress(PressKind.Capsule, corner = 26.dp), role = Role.Button, onClickLabel = "填写提交说明") {
                if (!hasStaged) {
                    scope.launch {
                        shake.snapTo(0f)
                        shake.animateTo(1f, Motion.nudge())
                        shake.snapTo(0f)
                    }
                    onNeedStage()
                } else {
                    onOpenCommit(barAnchor.rect)
                }
            }
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
            .testTag("gitCommitBar"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Edit, contentDescription = null, tint = iconColor, modifier = Modifier.size(18.dp))
        Text(
            label,
            modifier = Modifier.weight(1f),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier
                .pressShrink(press, PressKind.Icon)
                .size(40.dp)
                .clip(CircleShape).background(btnFill)
                .semantics { contentDescription = "提交" }
                .testTag("gitCommitBarCheck"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Symbols.Check,
                contentDescription = null,
                tint = btnFg,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Modal commit form opened from [CommitCapsuleBar] through [ClaudercSheet] (demo.html `A.openCommitDialog`). */
@Composable
private fun CommitSheetBody(
    state: GitUiState,
    onMessage: (String) -> Unit,
    onClose: () -> Unit,
    onCommit: (String) -> Unit,
) {
    val c = Clauderc.colors
    val close = LocalMorphClose.current
    val confirm = LocalMorphConfirm.current
    val stagedCount = state.status?.staged?.size ?: 0
    val branch = state.status?.branch?.ifEmpty { "分离的 HEAD" } ?: "当前分支"
    val side = 20.dp
    SheetHead("提交改动")
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = side, end = side, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            buildAnnotatedString {
                append("将提交已暂存的 $stagedCount 个文件到分支 ")
                withStyle(SpanStyle(fontFamily = MonoFamily, fontWeight = FontWeight.SemiBold, color = c.fg)) { append(branch) }
            },
            fontSize = 13.sp,
            color = c.fg2,
            lineHeight = 1.6.em,
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FieldLabel("提交说明")
            UnderlineField(
                value = state.message,
                onValueChange = onMessage,
                modifier = Modifier.testTag("commitMessageInput"),
                placeholder = "输入提交说明…",
                enabled = !state.running,
                singleLine = false,
                minLines = 2,
                maxLines = 5,
                fontSize = 14.5.sp,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PillButton(
                "取消",
                onClick = { close?.invoke(null) ?: onClose() },
                style = PillStyle.Tonal,
                enabled = !state.running,
                height = 44.dp,
                modifier = Modifier.weight(1f),
            )
            PillButton(
                if (state.running) "处理中" else "提交",
                onClick = {
                    val msg = state.message
                    val go = { onCommit(msg) }
                    if (confirm != null) confirm(go) else { onClose(); go() }
                },
                style = PillStyle.Accent,
                enabled = state.canCommit,
                height = 44.dp,
                modifier = Modifier.weight(1f).testTag("commitSubmitButton"),
            )
        }
    }
}

/** .git-op: the Pull and Push buttons (demo.html). */
@Composable
private fun GitOpButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val contentFg = if (!enabled) c.fg3 else c.fg
    val surface = Modifier
        .shadow(if (c.isDark) 0.dp else 4.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
        .inkSurface(c.float, c.edge, 999.dp)
    Row(
        modifier
            .pressShrink(press, PressKind.Button)
            .height(38.dp)
            .then(surface)
            .clickable(press, controlPress(PressKind.Button, corner = 100.dp), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = contentFg, modifier = Modifier.size(17.dp))
        Text(
            label,
            color = contentFg,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** .fsec: file group heading with count on the left and bulk stage/unstage button on the right (demo.html). */
@Composable
private fun FileSectionHeader(
    title: String,
    actionLabel: String,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    val c = Clauderc.colors
    val side = 24.dp
    val press = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = side, end = 16.dp, top = 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 13.sp,
            fontWeight = null,
            color = c.fg3,
        )
        val actionColor = if (!enabled) c.fg3 else c.fg
        Box(
            Modifier
                .pressShrink(press, PressKind.Plain)
                .clip(RoundedCornerShape(16.dp))
                .clickable(press, controlPress(PressKind.SmallButton, fill = Color.Unspecified), enabled = enabled, role = Role.Button, onClick = onAction)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Text(
                actionLabel,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = actionColor,
            )
        }
    }
}

/** .empty-box for a clean working tree (demo.html). */
@Composable
private fun CleanWorkspaceEmpty() {
    val c = Clauderc.colors
    val boxMod = Modifier
        .fillMaxWidth()
        .padding(horizontal = 28.dp, vertical = 48.dp)
    Column(
        boxMod.testTag("gitCleanEmpty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Symbols.CheckCircle, contentDescription = null, tint = c.faint, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(4.dp))
        Text(
            "工作区干净",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.fg,
        )
        Text(
            "当前分支没有未提交的改动",
            fontSize = 13.sp,
            color = c.fg2,
        )
    }
}

fun changeLetter(change: FileChange) = when (change) {
    FileChange.Added -> "A"
    FileChange.Modified -> "M"
    FileChange.Deleted -> "D"
    FileChange.Renamed -> "R"
    FileChange.Untracked -> "?"
}

@Composable
private fun FileRow(
    f: FileStatus,
    staged: Boolean,
    onOpen: (Rect?) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onAction: () -> Unit,
) {
    val c = Clauderc.colors
    val rowAnchor = rememberAnchorBox()
    val startPad = 24.dp
    val endPad = 20.dp
    Row(
        modifier
            .fillMaxWidth()
            .captureAnchor(rowAnchor)
            .listRowPress { onOpen(rowAnchor.rect) }
            .padding(start = startPad, end = endPad, top = 11.dp, bottom = 11.dp)
            .semantics { isTraversalGroup = true },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val letterColor = when (f.change) {
            FileChange.Added -> c.addFg
            FileChange.Modified -> c.fg
            FileChange.Deleted -> c.delFg
            FileChange.Renamed, FileChange.Untracked -> c.fg3
        }
        Text(
            changeLetter(f.change),
            Modifier.width(18.dp),
            fontFamily = MonoFamily,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = letterColor,
            textAlign = TextAlign.Center,
        )
        FilePath(f.path, Modifier.weight(1f))
        if (f.change == FileChange.Untracked) {
            Text("未跟踪", fontSize = 13.sp, color = c.fg3)
        }
        FileStageButton(staged = staged, enabled = enabled, onClick = onAction)
    }
}

/** .file-act: compact circular/square icon button to stage (+) or unstage (−) one file (demo.html). */
@Composable
private fun FileStageButton(staged: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val label = if (staged) "取消暂存" else "暂存"
    val icon = if (staged) Symbols.Remove else Symbols.Add
    val tint = if (!enabled) c.fg3 else c.fg2
    val boxMod = Modifier
        .size(32.dp)
        .shadow(if (c.isDark) 0.dp else 3.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
        .inkSurface(c.float, c.edge, 16.dp)
    Box(
        Modifier
            .pressShrink(press, PressKind.Icon)
            .then(boxMod)
            .clickable(press, controlPress(PressKind.Icon, fill = c.surface2), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
    }
}

/** .fpath: file name above its directory (showing "根目录" for repo-root files). */
@Composable
fun FilePath(path: String, modifier: Modifier = Modifier, mono: Boolean = false) {
    val c = Clauderc.colors
    val dir = path.substringBeforeLast('/', "").ifEmpty { "根目录" }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            baseName(path),
            fontSize = if (mono) Clauderc.fontSizes.mono else 16.sp,
            fontFamily = if (mono) MonoFamily else null,
            fontWeight = if (mono) null else FontWeight.Medium,
            color = c.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            dir,
            fontFamily = MonoFamily,
            fontSize = 13.sp,
            color = c.fg3,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
