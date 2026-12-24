package clauderc.app.sessions

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionState
import clauderc.app.ui.TimeText
import clauderc.app.ui.components.CacheClock
import clauderc.app.ui.components.CacheRowBadge
import clauderc.app.ui.components.cacheFace
import clauderc.app.ui.contextPercent
import clauderc.app.ui.needsYou
import clauderc.app.ui.sessionStateText
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.inkText
import clauderc.app.ui.waitWord
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A top-level row of 「活跃」; [gap] leaves room above the first one after the sessions waiting for the user. */
internal data class ActiveRow(val node: SessionNode, val gap: Boolean)

internal fun activeRows(nodes: List<SessionNode>): List<ActiveRow> = nodes.mapIndexed { i, node ->
    ActiveRow(node, gap = i > 0 && nodes[i - 1].waits && !node.waits)
}

private val SessionNode.waits get() = needsYou(session) || forks.any(::needsYou)

/** The rows as they stand, each with what [sessions] now say about it; one that is gone altogether drops out. */
internal fun holdActive(shown: List<ActiveRow>, sessions: List<Session>): List<ActiveRow> {
    val byId = sessions.associateBy { it.id }
    var gap = false
    return shown.mapNotNull { row ->
        gap = gap || row.gap
        val s = byId[row.node.session.id] ?: return@mapNotNull null
        val refreshed = row.node.copy(session = s, forks = row.node.forks.mapNotNull { byId[it.id] })
        row.copy(node = refreshed, gap = gap).also { gap = false }
    }
}

/** [next] in the order of [shown]: directories and rows keep their places, and new ones wait. */
internal fun holdDirs(shown: List<DirGroup>, next: List<DirGroup>): List<DirGroup> {
    val byDir = next.associateBy { it.cwd }
    return shown.mapNotNull { old ->
        val now = byDir[old.cwd] ?: return@mapNotNull null
        val byId = now.sessions.associateBy { it.id }
        now.copy(sessions = old.sessions.mapNotNull { byId[it.id] })
    }
}

/** How long the list has to be left alone before its rows change places. */
internal const val LIST_SETTLE_MS = 600L

/** Whether the user is busy with the list, and for [LIST_SETTLE_MS] after: a row must never move under a finger. */
@Stable
internal class ListTouch {
    var pressed by mutableStateOf(false)
    var busy by mutableStateOf(false)
        internal set
}

@Composable
internal fun rememberListTouch(list: LazyListState, rowOpen: Boolean): ListTouch {
    val touch = remember { ListTouch() }
    val now = touch.pressed || rowOpen || list.isScrollInProgress
    LaunchedEffect(now, touch.busy) {
        if (now) touch.busy = true else if (touch.busy) {
            delay(LIST_SETTLE_MS)
            touch.busy = false
        }
    }
    return touch
}

internal fun Modifier.watchTouch(touch: ListTouch, folds: ListFolds): Modifier = pointerInput(touch, folds) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        folds.stopScroll()
        touch.pressed = true
        touch.busy = true
        try {
            while (awaitPointerEvent(PointerEventPass.Final).changes.any { it.pressed }) Unit
        } finally {
            touch.pressed = false
        }
    }
}

/** [next], or while [busy] the content last shown brought up to date by [refresh]; another [identity] shows at once. */
@Composable
internal fun <T : Any> rememberHeld(identity: Any?, busy: Boolean, next: T, refresh: (T) -> T): T {
    val last = remember(identity) { Held<T>() }
    val shown = last.value
    return (if (shown != null && busy) refresh(shown) else next).also { last.value = it }
}

private class Held<T : Any>(var value: T? = null)

/**
 * A column whose children slide to their new places when [moveKey] changes: a new order, a row that starts
 * waiting, the gap after the waiting ones, all in the same 240ms. A child that got
 * taller opens downwards meanwhile and a new one fades in. Any other change of height, such as a group
 * folding, has its own animation and is followed as it is. Children carry a layoutId.
 */
@Composable
internal fun SlidingColumn(
    moveKey: Any,
    modifier: Modifier = Modifier,
    animated: Boolean = Motion.animationsEnabled(),
    fold: FoldState? = null,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val slide = remember { Slide() }
    Layout(content, modifier) { parts, constraints ->
        val rows = parts.map { it.measure(constraints.copy(minHeight = 0)) }
        fold?.firstCard = rows.firstOrNull()?.height ?: 0
        val ids = parts.map { checkNotNull(it.layoutId) { "a sliding row needs a layoutId" } }
        var y = 0
        val spots = LinkedHashMap<Any, Spot>()
        rows.forEachIndexed { i, row -> spots[ids[i]] = Spot(y, row.height); y += row.height }
        slide.place(moveKey, spots, animated)?.let { start -> scope.launch { start() } }
        layout(constraints.maxWidth, y) {
            rows.forEachIndexed { i, row ->
                val spot = spots.getValue(ids[i])
                val from = slide.from[ids[i]]
                row.placeWithLayer(0, spot.y, zIndex = if (slide.moving && from != null) abs(from.dy) else 0f) {
                    val p = slide.progress
                    if (p < 1f && slide.moving) {
                        val left = 1f - Motion.inkEase.transform(p)
                        if (from == null) alpha = (p * InkMotion.durM / InkMotion.durFade).coerceAtMost(1f)
                        else {
                            translationY = from.dy * left
                            if (from.hidden > 0) {
                                clip = true
                                shape = BottomCut(from.hidden * left)
                            }
                        }
                    }
                }
            }
        }
    }
}

private class Spot(val y: Int, val height: Int)

/** Where a row comes from: so far off its new place, and that much of its new height still to open. */
private class From(val dy: Float, val hidden: Float)

private class Slide {
    private var key: Any? = null
    private var spots: Map<Any, Spot> = emptyMap()
    private var job: Job? = null
    var from: Map<Any, From> = emptyMap()
        private set
    var moving = false
        private set
    var progress by mutableFloatStateOf(1f)
        private set

    /** Takes the new places and, when [next] is another key, returns the slide to run from where the rows are now. */
    fun place(next: Any, places: Map<Any, Spot>, animated: Boolean): (suspend () -> Unit)? {
        if (!animated && moving) {
            job?.cancel()
            progress = 1f
            moving = false
        }
        val start = key != null && key != next && animated && spots.isNotEmpty()
        if (start) {
            val left = if (moving) 1f - Motion.inkEase.transform(progress) else 0f
            from = buildMap {
                for ((id, spot) in places) {
                    val old = spots[id] ?: continue
                    val shownY = old.y + (this@Slide.from[id]?.dy ?: 0f) * left
                    val shownHeight = old.height - (this@Slide.from[id]?.hidden ?: 0f) * left
                    put(id, From(shownY - spot.y, (spot.height - shownHeight).coerceAtLeast(0f)))
                }
            }
            moving = true
            progress = 0f
        }
        key = next
        spots = places
        return if (start) ::run else null
    }

    private suspend fun run() {
        job?.cancel()
        job = kotlinx.coroutines.currentCoroutineContext()[Job]
        animate(0f, 1f, animationSpec = tween(InkMotion.durM, easing = androidx.compose.animation.core.LinearEasing)) { v, _ -> progress = v }
        moving = false
    }
}

private class BottomCut(private val hidden: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) =
        Outline.Rectangle(Rect(0f, 0f, size.width, (size.height - hidden).coerceAtLeast(0f)))
}

internal fun DrawScope.segmentPath(top: Dp, bottom: Dp): Path {
    val a = CornerRadius(top.toPx())
    val b = CornerRadius(bottom.toPx())
    return Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, a, a, b, b)) }
}

/** Read the animated insets in measure, not when composing a row. */
internal fun Modifier.rowInsets(top: () -> Dp, bottom: () -> Dp) = layout { child, constraints ->
    val y = top().roundToPx()
    val padding = y + bottom().roundToPx()
    val row = child.measure(constraints.offset(vertical = -padding))
    layout(row.width, row.height + padding) { row.place(0, y) }
}

internal class Segment(val top: () -> Float, val bottom: () -> Float, val gap: () -> Float) {
    fun before() = 14.dp - 2.dp * top()
    fun after() = 14.dp - 2.dp * bottom()
}

@Composable
internal fun segment(first: Boolean, last: Boolean, separated: Boolean, animated: Boolean): Segment {
    @Composable fun edge(value: Float): () -> Float {
        if (!animated) return { value }
        val state = animateFloatAsState(value, InkMotion.enter(), label = "segment")
        return { state.value }
    }
    val sp = Clauderc.spacing
    val gap = if (separated) sp.sp5 else if (first) 0.dp else sp.sp1
    return Segment(edge(if (first) 1f else 0f), edge(if (last) 1f else 0f), edge(gap.value))
}

/** From this much of the context window on, a row says how full it is. */
internal const val CONTEXT_SHOWN_FROM = 50

/**
 * A session's two lines (demo.html .row-text): the directory, the name and one time at the end, the minutes
 * the cache has left or else how long ago it last did something; then what it says, how full its context is
 * and its state. Each line is cut to stay one line, only the state is always whole.
 */
@Composable
internal fun InkRowText(
    s: Session,
    dir: String?,
    branch: String?,
    draft: String?,
    stopping: Boolean,
    cacheClock: CacheClock,
) {
    val c = Clauderc.colors
    val waits = needsYou(s) && !stopping
    val cache = s.cache?.takeIf { s.state != SessionState.Working && !stopping }
    val counting = cache != null && !cacheFace(cache, cacheClock, forBar = false).expired
    val line = inkText(14.sp, 22.sp, c.fg2)
    RowHeading(squeezeTo = if (counting) CacheRingWidth else 0.dp) {
        Text(dir.orEmpty(), Modifier.testTag("rowDir"), style = line, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            display(s),
            Modifier.testTag("rowName"),
            style = inkText(17.sp, 24.sp, if (s.state == SessionState.Stopped) c.fg2 else c.fg, FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (cache != null) CacheRowBadge(cache = cache, clock = cacheClock)
            if (!counting) RowTime(s)
        }
    }
    Row(Modifier.padding(top = 4.dp).testTag("rowSub:${s.id}"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            buildAnnotatedString {
                if (draft != null && !stopping) {
                    withStyle(SpanStyle(color = c.danger)) { append("草稿：") }
                    append(draft)
                    return@buildAnnotatedString
                }
                if (branch != null) {
                    if (s.worktree != null) appendInlineContent(WorktreeMark, "worktree")
                    withStyle(SpanStyle(fontFamily = MonoFamily, fontSize = 13.sp)) { append(branch) }
                }
                val said = s.detail?.trim().takeIf { !stopping && !it.isNullOrEmpty() } ?: return@buildAnnotatedString
                if (branch != null) append(" · ")
                append(said)
            },
            Modifier.weight(1f),
            style = line,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            inlineContent = worktreeMark,
        )
        contextPercent(s.context)?.takeIf { it >= CONTEXT_SHOWN_FROM }?.let { Text("$it%", style = line.copy(fontSize = 13.sp, fontFeatureSettings = "tnum"), maxLines = 1) }
        Text(
            if (stopping) "正在停止" else if (waits) waitWord(s) else sessionStateText(s),
            Modifier.testTag("rowState"),
            style = if (waits) line.copy(color = c.fg, fontWeight = FontWeight.SemiBold) else line,
            maxLines = 1,
        )
    }
}

@Composable
private fun RowTime(s: Session) {
    Text(
        TimeText.short(s.lastActiveAt),
        Modifier.padding(start = 8.dp).testTag("rowTime"),
        style = inkText(13.sp, 20.sp, Clauderc.colors.fg2).copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
    )
}

/** The 8dp before the cache ring and the ring itself. */
private val CacheRingWidth = 21.dp

/** The share of the line a directory may take from a name that needs the room. */
private const val DIR_SHARE = 0.3f

internal val SessionMid = HorizontalAlignmentLine(::maxOf)

/** A directory, a name and what stands at its end; when they do not fit the end gives way to [squeezeTo] first. */
@Composable
private fun RowHeading(squeezeTo: Dp, content: @Composable () -> Unit) {
    Layout(content) { (dir, name, end), constraints ->
        val max = constraints.maxWidth
        fun Measurable.wants() = maxIntrinsicWidth(Constraints.Infinity)
        val wantDir = dir.wants()
        val gap = if (wantDir > 0) 8.dp.roundToPx() else 0
        val least = minOf(wantDir, (max * DIR_SHARE).toInt())
        val fits = least + gap + name.wants() + end.wants() <= max
        val tail = if (fits) end.measure(Constraints(maxWidth = max)) else squeezeTo.roundToPx().takeIf { it > 0 }?.let { end.measure(Constraints(maxWidth = it)) }
        val room = (max - gap - (tail?.width ?: 0)).coerceAtLeast(0)
        // A short name leaves the rest to the directory.
        val place = dir.measure(Constraints(maxWidth = maxOf(least, room - name.wants())))
        val title = name.measure(Constraints(maxWidth = (room - place.width).coerceAtLeast(0)))
        val h = maxOf(title.height, tail?.height ?: 0)
        layout(max, h, mapOf(SessionMid to h / 2)) {
            val y = (h - title.height) / 2
            place.placeRelative(0, y + title[FirstBaseline] - place[FirstBaseline])
            title.placeRelative(place.width + gap, y)
            tail?.placeRelative(max - tail.width, (h - tail.height) / 2)
        }
    }
}
