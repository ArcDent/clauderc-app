package clauderc.app.sessions

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.HorizontalAlignmentLine
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.Motion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Kept above lazy composition: a title may leave the viewport before its fold ends. */
internal class FoldState(val key: String, var saved: Boolean, val animated: Boolean) {
    var open by mutableStateOf(!saved)
    var progress by mutableFloatStateOf(if (open) 1f else 0f)
    var running by mutableStateOf(false)
    val mounted get() = open || running
    var job: Job? = null
    var ready by mutableStateOf<(() -> Unit)?>(null)
    var cut by mutableFloatStateOf(if (open) Float.POSITIVE_INFINITY else 0f)
    var window by mutableStateOf<DirectoryWindow?>(null)
    var limit = 0f
    var gap = 0
    var head = 0
    var body = 0
    var first = 0
    var firstCard = 0
    val height get() = gap + head + minOf(cut.roundToInt(), body)

    fun finish() {
        job?.cancel()
        job = null
        ready = null
        window = null
        running = false
        progress = if (open) 1f else 0f
        cut = if (open) Float.POSITIVE_INFINITY else 0f
    }
}

/** During the first lazy measure, each directory admits the next only if there is room for it. */
internal class DirectoryWindow(initial: Int, private val available: () -> Int) {
    var count = initial
        private set

    fun measured(index: Int, bottom: Int) {
        if (index + 1 == count && bottom < available()) count++
    }
}

internal class ListFolds(
    private val list: LazyListState,
    private val scope: CoroutineScope,
    private val density: Density,
    val animated: Boolean,
) {
    private val states = mutableMapOf<String, FoldState>()
    private var following: FoldState? = null
    val running get() = states.values.any { it.running }

    fun state(key: String, collapsed: Boolean): FoldState {
        val fold = states.getOrPut(key) { FoldState(key, collapsed, animated) }
        // A store update can arrive after a second tap has already reversed the animation.
        if (fold.saved != collapsed) {
            fold.saved = collapsed
            if (!fold.running && fold.open == collapsed) {
                fold.open = !collapsed
                fold.finish()
            }
        }
        return fold
    }

    /** A title that is gone before its fold got to start would leave it running for good. */
    fun finishGone(shown: Set<FoldState>) = states.values.forEach { if (it.running && it !in shown) it.finish() }

    fun stopScroll() { following = null }
    fun finish() {
        stopScroll()
        states.values.forEach { it.finish() }
    }

    fun toggle(fold: FoldState, children: List<FoldState> = emptyList()) {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == fold.key } ?: return
        val top = item.offset - info.viewportStartOffset + fold.gap
        val room = info.viewportSize.height - top - fold.head
        children.forEach { it.finish() }
        fold.job?.cancel()
        fold.open = !fold.open
        following = fold.takeIf { it.open }
        fun scrollBy() = with(density) {
            val child = children.firstOrNull()
            val need = if (child == null) fold.first else child.head + if (child.open) child.first else 0
            // The 92dp list inset leaves 14dp above the bar; aim for 6dp when following a fold.
            val hidden = need - room + info.afterContentPadding - 8.dp.roundToPx()
            if (following != fold) 0 else minOf(top - 140.dp.roundToPx(), hidden).coerceAtLeast(0)
        }
        if (!animated) fold.finish() else {
            fold.running = true
            if (children.isNotEmpty()) {
                // A reversal can expose more directories but must not discard the ones already mounted.
                val range = (item.index + 1)..(item.index + children.size)
                val keep = fold.window?.count ?: if (fold.open) 1 else info.visibleItemsInfo.count { it.index in range }
                fold.window = DirectoryWindow(keep) { room + scrollBy() }
            }
        }
        // Even a previously unmounted stack has its natural height after this layout pass.
        if (animated || fold.open) fold.ready = { start(fold, children, room, scrollBy()) }
    }

    private fun start(fold: FoldState, children: List<FoldState>, room: Int, by: Int) = with(density) {
        fold.ready = null
        if (!animated) {
            if (by > 0) list.dispatchRawDelta(by.toFloat())
            return@with
        }
        val full = fold.window?.let { children.take(it.count).sumOf { child -> child.height } } ?: fold.body
        if (fold.open || fold.cut.isInfinite()) fold.limit = minOf(full, room + by).coerceAtLeast(1).toFloat()
        val from = fold.progress
        val start = if (fold.cut.isInfinite()) fold.limit else fold.cut
        val to = if (fold.open) 1f else 0f
        val ms = (0.55f * fold.limit / this.density).coerceIn(InkMotion.durS.toFloat(), 360f) * abs(to - from)
        fold.job = scope.launch {
            var scrolled = 0
            animate(0f, 1f, animationSpec = tween(ms.roundToInt(), easing = Motion.inkEase)) { t, _ ->
                fold.progress = from + (to - from) * t
                fold.cut = start + (fold.limit * to - start) * t
                if (by > 0 && following == fold) {
                    val delta = (by * t).roundToInt() - scrolled
                    if (delta > 0) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset + delta)
                    scrolled += delta
                }
            }
            fold.job = null
            fold.finish()
        }
    }
}

/** The gap belongs to the preceding item, so tapping this title never changes its own position. */
internal fun Modifier.foldHead(fold: FoldState, previous: FoldState?, profile: Boolean): Modifier {
    val ready = fold.ready
    return layout { child, constraints ->
        val p = previous?.progress ?: 0f
        fold.gap = when {
            previous == null -> 0
            profile -> (12.dp + 14.dp * p).roundToPx()
            else -> (4.dp + 16.dp * p).roundToPx()
        }
        val row = child.measure(constraints)
        fold.head = row.height
        layout(row.width, row.height + fold.gap) { row.place(0, fold.gap) }
    }.then(if (ready == null) Modifier else Modifier.onGloballyPositioned { if (fold.ready === ready) ready() })
}

private class CutBottom(private val height: Float = Float.POSITIVE_INFINITY) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val bottom = minOf(height, size.height)
        val corner = CornerRadius(minOf(with(density) { 16.dp.toPx() }, bottom / 2))
        return Outline.Rounded(RoundRect(0f, 0f, size.width, bottom, bottomLeftCornerRadius = corner, bottomRightCornerRadius = corner))
    }
}

/** Each lazy directory spends only the part of the profile's single cut below all preceding items. */
internal fun Modifier.profileCut(profile: FoldState, dirs: List<FoldState>, index: Int): Modifier {
    val window = profile.window ?: return this
    return graphicsLayer { shape = CutBottom(); clip = size.height < dirs[index].height }.layout { child, constraints ->
        val row = child.measure(constraints)
        var above = 0
        for (i in 0 until index) above += dirs[i].height
        if (profile.ready != null && profile.open && index < dirs.lastIndex) window.measured(index, above + row.height)
        val shown = (profile.cut - above).roundToInt().coerceIn(0, row.height)
        layout(row.width, shown) { if (shown > 0) row.place(0, 0) }
    }
}

// The actual line box can differ from rounded sp at larger font settings.
internal val DirTextBottom = HorizontalAlignmentLine(::maxOf)

@Composable
internal fun DirectoryItem(
    modifier: Modifier,
    fold: FoldState,
    previous: FoldState?,
    head: @Composable (Modifier) -> Unit,
    rows: @Composable () -> Unit,
) {
    Layout({
        head(Modifier.foldHead(fold, previous, profile = false))
        if (fold.mounted) rows()
    }, modifier.clipToBounds()) { parts, constraints ->
        val title = parts.first().measure(constraints)
        val stack = parts.getOrNull(1)?.measure(constraints)
        val start = title[DirTextBottom] + 7.dp.roundToPx()
        val overlap = title.height - start
        fold.body = if (stack == null) 0 else (stack.height - overlap).coerceAtLeast(0)
        fold.first = fold.firstCard - overlap
        val shown = minOf(fold.cut.roundToInt(), fold.body)
        layout(title.width, title.height + shown) {
            if (stack != null && shown > 0) {
                if (fold.running) stack.placeWithLayer(0, start) {
                    shape = CutBottom((shown + overlap).toFloat())
                    clip = true
                } else stack.place(0, start)
            }
            title.place(0, 0, zIndex = 1f)
        }
    }
}
