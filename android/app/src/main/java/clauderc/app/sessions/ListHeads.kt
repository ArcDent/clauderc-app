package clauderc.app.sessions

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.ui.components.WaitDot
import clauderc.app.ui.components.captureAnchor
import clauderc.app.ui.components.rememberAnchorBox
import clauderc.app.ui.needsYou
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.PressIndication
import clauderc.app.ui.theme.SymbolPaths
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.inkText

private val MinHead = 48.dp
private val TailInset = 10.dp
private val DotGap = 6.dp

@Composable
private fun Modifier.headClick(fold: FoldState, label: String, onToggle: () -> Unit) =
    clickable(null, PressIndication(Clauderc.colors.surface2, corner = Clauderc.radii.md), role = Role.Button, onClick = onToggle)
        .semantics {
            contentDescription = label
            stateDescription = if (fold.open) "已展开" else "已收起"
        }

@Composable
private fun Arrow(fold: FoldState) {
    val target = if (fold.open) 180f else 0f
    val angle = if (fold.animated) animateFloatAsState(target, InkMotion.change(), label = "fold") else null
    Icon(Symbols.ExpandMore, null, Modifier.size(Clauderc.spacing.sp5).graphicsLayer { rotationZ = angle?.value ?: target }, tint = Clauderc.colors.faint)
}

@Composable
private fun Waiting(count: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(DotGap), verticalAlignment = Alignment.CenterVertically) {
        WaitDot()
        Text("$count 个等你", style = inkText(14.sp, 22.sp, Clauderc.colors.fg, FontWeight.SemiBold), maxLines = 1)
    }
}

@Composable
internal fun ProfileHead(
    group: SessionGroup,
    dirs: List<DirGroup>,
    fold: FoldState,
    modifier: Modifier,
    canForget: Boolean,
    onForget: () -> Unit,
    onToggle: () -> Unit,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val empty = dirs.isEmpty()
    val total = if (empty) "没有会话" else "${dirs.sumOf { it.shown.size }} 个会话"
    val wait = dirs.sumOf { it.shown.count(::needsYou) }
    val label = "${group.title}档位，$total" + if (wait > 0) "，$wait 个等你" else ""
    val name = inkText(20.sp, 28.sp, c.fg, FontWeight.Medium)
    val count = inkText(13.sp, 20.sp, c.fg2)
    val measure = rememberTextMeasurer()
    val height = with(LocalDensity.current) { maxOf(MinHead, 28.sp.toDp() + sp.sp5) }
    BoxWithConstraints(
        modifier.fillMaxWidth().then(if (empty) Modifier else Modifier.headClick(fold, label, onToggle))
            .heightIn(min = height).padding(start = sp.sp2, end = TailInset, top = sp.sp2),
        contentAlignment = Alignment.CenterStart,
    ) {
        val density = LocalDensity.current
        fun width(text: String) = with(density) { measure.measure(text, name).size.width.toDp() }
        val totalWidth = with(density) { measure.measure(total, count).size.width.toDp() } + sp.sp3
        val waitWidth = if (wait == 0) 0.dp else with(density) {
            measure.measure("$wait 个等你", inkText(14.sp, 22.sp, c.fg, FontWeight.SemiBold)).size.width.toDp() + sp.sp2 + DotGap + sp.sp3
        }
        val room = maxWidth - waitWidth - if (empty && !group.canForget) 0.dp else sp.sp5 + sp.sp2
        val showTotal = empty || width(group.title) + totalWidth <= room
        val available = room - if (showTotal) totalWidth else 0.dp
        var title = group.title
        if (group.titleIsHost && width(title) > available && title.count { it == '.' } >= 2) {
            val suffix = title.split('.').takeLast(2).joinToString(".")
            val prefix = title.dropLast(suffix.length + 1)
            val remaining = with(density) { (available - width("…$suffix")).toPx() }
            val start = measure.measure(prefix, name)
            val n = prefix.indices.lastOrNull { start.getHorizontalPosition(it + 1, true) <= remaining }
            if (n != null) title = prefix.take(n + 1) + "…" + suffix
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.widthIn(max = available.coerceAtLeast(0.dp)), style = name, maxLines = 1,
                overflow = if (group.titleIsHost) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis)
            if (empty) Text(total, Modifier.padding(start = sp.sp3), style = count, maxLines = 1)
            Spacer(Modifier.weight(1f))
            if (!empty) {
                if (!fold.open || fold.running) {
                    Row(Modifier.graphicsLayer { alpha = 1f - fold.progress }, horizontalArrangement = Arrangement.spacedBy(sp.sp3)) {
                        if (showTotal) Text(total, Modifier.alignByBaseline(), style = count, maxLines = 1)
                        if (wait > 0) Box(Modifier.alignByBaseline()) { Waiting(wait) }
                    }
                }
                Spacer(Modifier.width(sp.sp2))
                Arrow(fold)
            } else if (group.canForget) {
                Icon(Symbols.Delete, "删除档位", Modifier.size(sp.sp5).testTag("forgetProfile:${group.profile.id}")
                    .clickable(null, PressIndication(c.surface2, corner = sp.sp3), enabled = canForget, role = Role.Button, onClick = onForget), c.faint)
            }
        }
    }
}

// Use the same outer contour as the outline, without the inner cutout.
private val SolidFolder by lazy {
    ImageVector.Builder("folder_filled", 24.dp, 24.dp, 960f, 960f).apply {
        group(translationY = 960f) { addPath(addPathNodes(SymbolPaths.folder.substringBefore('Z') + "Z"), fill = SolidColor(Color.Black)) }
    }.build()
}

@Composable
internal fun DirHead(
    dir: DirGroup,
    fold: FoldState,
    previous: FoldState?,
    next: FoldState?,
    modifier: Modifier,
    onToggle: () -> Unit,
    onBranches: (Rect?) -> Unit,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val empty = dir.shown.isEmpty()
    val wait = dir.shown.count(::needsYou)
    val branchAnchor = rememberAnchorBox()
    val label = "${dir.title} 目录，" + if (wait > 0) "$wait 个等你" else "${dir.shown.size} 个"
    Row(
        modifier.fillMaxWidth().drawBehind {
            val shut = 1f - fold.progress
            fun radius(other: FoldState?) = sp.sp4 - sp.sp2 * shut * (1f - (other?.progress ?: 1f))
            drawPath(segmentPath(radius(previous), radius(next)), c.session.copy(alpha = shut))
        }.then(if (empty) Modifier else Modifier.headClick(fold, label, onToggle))
            .padding(start = 9.dp, end = TailInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(sp.sp5).testTag("folder:${dir.cwd}")) {
            Icon(Symbols.Folder, null, Modifier.matchParentSize(), c.fg2)
            Icon(SolidFolder, null, Modifier.matchParentSize().graphicsLayer { alpha = 1f - fold.progress }, c.fg2)
        }
        Spacer(Modifier.width(5.dp))
        Layout({
            Text(dir.title, style = inkText(14.sp, 22.sp, c.fg, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            dir.branch?.let { branch ->
                val filtered = dir.branchFilter != null
                Box(
                    Modifier.captureAnchor(branchAnchor).widthIn(min = MinHead)
                        .clickable(null, PressIndication(c.surface2, corner = sp.sp2), role = Role.Button, onClickLabel = "${dir.title} 的分支") { onBranches(branchAnchor.rect) }
                        .padding(horizontal = sp.sp1), contentAlignment = Alignment.CenterStart,
                ) {
                    Text(branch, Modifier.drawBehind {
                        if (filtered) {
                            val y = size.height + 2.dp.toPx()
                            drawLine(c.fg, Offset(0f, y), Offset(size.width, y), 2.dp.toPx())
                        }
                    }, style = inkText(13.sp, 20.sp, if (filtered) c.fg else c.fg2).copy(fontFamily = MonoFamily), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.testTag("dirCount:${dir.cwd}").graphicsLayer { alpha = if (wait > 0) 1f else 1f - fold.progress }) {
                if (wait > 0) Waiting(wait) else Text("${dir.shown.size} 个", style = inkText(13.sp, 20.sp, c.fg2), maxLines = 1)
            }
        }, Modifier.weight(1f)) { parts, constraints ->
            val loose = constraints.copy(minWidth = 0)
            val gap = sp.sp2.roundToPx()
            val count = parts.last().measure(loose)
            val room = constraints.maxWidth - count.width - gap
            val h = maxOf(MinHead.roundToPx(), parts.first().maxIntrinsicHeight(Constraints.Infinity) + gap)
            val branch = if (parts.size == 3) {
                val width = maxOf(MinHead.roundToPx(), room - gap - parts.first().maxIntrinsicWidth(h))
                parts[1].measure(loose.copy(minHeight = h, maxHeight = h, maxWidth = width))
            } else null
            val name = parts.first().measure(loose.copy(maxWidth = (room - if (branch == null) 0 else branch.width + gap).coerceAtLeast(0)))
            val y = (h - name.height) / 2
            layout(constraints.maxWidth, h, mapOf(DirTextBottom to y + name.height)) {
                name.placeRelative(0, y)
                branch?.placeRelative(name.width + gap, 0)
                count.placeRelative(constraints.maxWidth - count.width, (h - count.height) / 2)
            }
        }
        Spacer(Modifier.width(sp.sp2))
        if (empty) Spacer(Modifier.width(sp.sp5)) else Arrow(fold)
    }
}
