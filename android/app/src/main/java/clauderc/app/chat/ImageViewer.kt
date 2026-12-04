package clauderc.app.chat

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import clauderc.app.data.UiStyle
import clauderc.app.protocol.ChatItem
import clauderc.app.protocol.Image
import clauderc.app.protocol.ItemKind
import clauderc.app.protocol.ToolImage
import clauderc.app.ui.components.SpinKind
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.components.SymbolButton
import clauderc.app.ui.components.SymbolButtonFrame
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.styled
import java.util.Base64
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Gesture constants matching design/ui-mockup/demo.html A.LB_CFG (px treated as dp). */
internal object ViewerConfig {
    const val DUR_M = 280
    const val SLOP_DP = 6f
    const val EDGE_ZONE_DP = 24f
    const val EDGE_COMMIT_RATIO = 0.35f
    const val EDGE_COMMIT_VEL = 0.55f
    const val EDGE_COMMIT_MIN_DP = 16f
    const val SLIDE_GAP_DP = 16f
    const val SWIPE_COMMIT_RATIO = 0.30f
    const val SWIPE_COMMIT_VEL = 0.45f
    const val SWIPE_COMMIT_MIN_DP = 12f
    const val BOUNDARY_DAMP = 0.32f
    const val MIN_SCALE = 1f
    const val MAX_SCALE = 4f
    const val PINCH_OVER_DAMP = 0.35f
    const val PAN_VERT_DAMP = 0.25f
    const val OFFSCREEN_CLOSE_SCALE = 0.92f
    const val OFFSCREEN_SHIFT_DP = 44f
    const val CLOSE_MIN_DUR_MS = 110
    const val CLOSE_MIN_SHARE = 0.35f
    const val THUMB_VISIBLE_MARGIN_DP = 8f
}

/** Rubber-band damping (demo.html rubberBand): (d * c * dim) / (dim + c * d). */
internal fun rubberBand(d: Float, dim: Float, c: Float): Float =
    if (d <= 0f || dim <= 0f) 0f else (d * c * dim) / (dim + c * d)

/** Damped scale during a pinch when [raw] goes past [ViewerConfig.MIN_SCALE]..[ViewerConfig.MAX_SCALE]. */
internal fun dampPinchScale(raw: Float): Float = when {
    raw < ViewerConfig.MIN_SCALE -> ViewerConfig.MIN_SCALE - rubberBand(ViewerConfig.MIN_SCALE - raw, 1f, ViewerConfig.PINCH_OVER_DAMP)
    raw > ViewerConfig.MAX_SCALE -> ViewerConfig.MAX_SCALE + rubberBand(raw - ViewerConfig.MAX_SCALE, ViewerConfig.MAX_SCALE, ViewerConfig.PINCH_OVER_DAMP)
    else -> raw
}

/** Max horizontal and vertical pan for a frame of [baseW] x [baseH] at [scale] inside [stageW] x [stageH]. */
internal fun panBounds(scale: Float, baseW: Float, baseH: Float, stageW: Float, stageH: Float): Offset =
    Offset(maxOf(0f, (baseW * scale - stageW) / 2f), maxOf(0f, (baseH * scale - stageH) / 2f))

/** Whether an edge drag of [distPx] at velocity [velDpPerMs] commits closing on a stage of width [stageW]. */
internal fun shouldCommitEdgeClose(distPx: Float, stageW: Float, velDpPerMs: Float, density: Float): Boolean =
    stageW > 0f && (distPx / stageW >= ViewerConfig.EDGE_COMMIT_RATIO ||
        (velDpPerMs >= ViewerConfig.EDGE_COMMIT_VEL && distPx > ViewerConfig.EDGE_COMMIT_MIN_DP * density))

/** Target slide index after releasing a horizontal swipe or pan overflow of [dxPx] at velocity [vxDpPerMs]. */
internal fun swipeTargetIndex(index: Int, count: Int, dxPx: Float, stageW: Float, vxDpPerMs: Float, density: Float): Int {
    if (stageW <= 0f || count <= 1) return index
    val minDist = ViewerConfig.SWIPE_COMMIT_MIN_DP * density
    return when {
        dxPx < 0f && index < count - 1 && (-dxPx >= stageW * ViewerConfig.SWIPE_COMMIT_RATIO || (-vxDpPerMs >= ViewerConfig.SWIPE_COMMIT_VEL && -dxPx > minDist)) -> index + 1
        dxPx > 0f && index > 0 && (dxPx >= stageW * ViewerConfig.SWIPE_COMMIT_RATIO || (vxDpPerMs >= ViewerConfig.SWIPE_COMMIT_VEL && dxPx > minDist)) -> index - 1
        else -> index
    }
}

/** Closing animation duration in ms from morph progress [startP] (demo.html close). */
internal fun closeDurationMs(startP: Float): Int =
    maxOf(ViewerConfig.CLOSE_MIN_DUR_MS, (ViewerConfig.DUR_M * maxOf(ViewerConfig.CLOSE_MIN_SHARE, startP)).roundToInt())

/** Fitted pixel size for aspect [ratio] inside [stageW] x [stageH]. */
internal fun fittedSize(stageW: Float, stageH: Float, ratio: Float?): Size {
    if (ratio == null || ratio <= 0f || stageW <= 0f || stageH <= 0f) return Size(stageW, stageH)
    val w = minOf(stageW, stageH * ratio)
    return Size(w, w / ratio)
}

/** A thumbnail's screen bounds in root coordinates and its corner radius in px. */
data class ThumbSpot(val rect: Rect, val radiusPx: Float)

/** Live screen positions of thumbnails currently composed in a chat page, bounded by its visible list viewport. */
@Stable
class ThumbSpots {
    internal class Slot(var coords: LayoutCoordinates? = null, var radiusPx: Float = 0f)

    private val slots = HashMap<String, Slot>()
    var viewportTop: Float = 0f
    var viewportBottom: Float = Float.POSITIVE_INFINITY

    internal fun put(id: String, slot: Slot) { slots[id] = slot }
    internal fun remove(id: String, slot: Slot) { if (slots[id] === slot) slots.remove(id) }

    /** Returns the live thumbnail spot for [id] if attached and visible inside the message list band; null otherwise. */
    fun find(id: String, marginPx: Float = 0f): ThumbSpot? {
        val slot = slots[id] ?: return null
        val rect = slot.coords?.takeIf { it.isAttached }?.boundsInRoot() ?: return null
        if (rect.width <= 0f || rect.height <= 0f) return null
        if (rect.bottom <= viewportTop + marginPx || rect.top >= viewportBottom - marginPx) return null
        return ThumbSpot(rect, slot.radiusPx)
    }
}

/** Live thumbnail registry provided by [ChatScreen] and [AgentScreen] so the viewer shrinks back to the current picture's thumbnail. */
val LocalThumbSpots = staticCompositionLocalOf<ThumbSpots?> { null }

/** The viewable pictures snapshotted when the viewer opens, with [startIndex] on the tapped picture. */
class ViewerImages(val items: List<Viewing>, val startIndex: Int = 0) {
    init {
        require(items.isNotEmpty() && startIndex in items.indices)
    }

    internal fun nearbyIds(index: Int): Set<String> =
        (maxOf(0, index - 1)..minOf(items.lastIndex, index + 1)).mapTo(mutableSetOf()) { items[it].image.id }
}

internal fun userImageId(item: ChatItem, index: Int, image: Image): String =
    image.id ?: "msg:${item.uuid ?: item.seq}.$index"

internal fun imagePlace(row: Any, index: Int): String = "$row#$index"

internal fun userViewing(
    item: ChatItem,
    index: Int,
    image: Image,
    from: Rect? = null,
    bitmap: ImageBitmap? = null,
    radiusPx: Float? = null,
): Viewing {
    val shown = ToolImage(userImageId(item, index, image), image.mediaType,
        width = image.width, height = image.height, size = image.size ?: 0L,
        thumb = if (image.id != null) image.data.ifEmpty { null } else null)
    return Viewing(shown, from, imagePlace(item.uuid ?: item.seq, index),
        local = image.data.takeIf { image.id == null }, fromRadiusPx = radiusPx, bitmap = bitmap)
}

/** All viewable pictures in [items] in message order: user messages, tool results (including folded), and `clauderc show`. */
internal fun collectChatImages(items: List<ChatItem>): List<Viewing> = buildList {
    for (item in items) {
        when (item.kind) {
            ItemKind.USER -> item.images?.forEachIndexed { i, img -> add(userViewing(item, i, img)) }
            ItemKind.TOOL -> {
                val tool = item.tool?.takeIf { !isSendMessage(it) && it.agent == null && !isCommand(it) } ?: continue
                val file = tool.input.stringField("file_path")?.substringAfterLast('/')
                tool.result?.images?.forEachIndexed { i, img ->
                    add(Viewing(if (img.name == null && file != null) img.copy(name = file) else img, from = null, place = imagePlace(item.uuid ?: item.seq, i)))
                }
            }
        }
    }
}

/** Snapshots the viewable pictures of [items] on open, anchored on the clicked occurrence. */
internal fun viewerImages(items: List<ChatItem>, clicked: Viewing): ViewerImages {
    val list = collectChatImages(items).toMutableList()
    val idx = list.indexOfFirst { it.place == clicked.place }
    return if (idx >= 0) {
        list[idx] = clicked
        ViewerImages(list, idx)
    } else {
        ViewerImages(listOf(clicked), 0)
    }
}

internal class ViewerSelection(private val saved: MutableState<LongArray?>) {
    var images by mutableStateOf<ViewerImages?>(null)
        private set
    private var seqByRow = emptyMap<String, Long>()

    fun open(items: List<ChatItem>, clicked: Viewing) {
        seqByRow = items.associate { (it.uuid ?: it.seq).toString() to it.seq }
        select(clicked)
        images = viewerImages(items, clicked)
    }

    fun select(current: Viewing) {
        val seq = seqByRow[current.place.substringBeforeLast('#')]
        val position = current.place.substringAfterLast('#').toLongOrNull()
        saved.value = if (seq != null && position != null) longArrayOf(seq, position) else null
    }

    fun restore(state: ChatUiState) {
        if (images != null) return
        val (seq, position) = saved.value ?: return
        val item = state.items.firstOrNull { it.seq == seq }
        if (item != null) {
            val place = imagePlace(item.uuid ?: item.seq, position.toInt())
            val entries = collectChatImages(state.items)
            val index = entries.indexOfFirst { it.place == place }
            if (index >= 0) {
                seqByRow = state.items.associate { (it.uuid ?: it.seq).toString() to it.seq }
                images = ViewerImages(entries, index)
                return
            }
        }
        if (state.opened && !state.loading && !state.loadingOlder) close()
    }

    fun close() {
        saved.value = null
        images = null
        seqByRow = emptyMap()
    }
}

@Composable
internal fun rememberViewerSelection(state: ChatUiState): ViewerSelection {
    val saved = rememberSaveable { mutableStateOf<LongArray?>(null) }
    val selection = remember { ViewerSelection(saved) }
    LaunchedEffect(state.items, state.opened, state.loading, state.loadingOlder) { selection.restore(state) }
    return selection
}

enum class ViewerMode { Idle, Pending, Edge, Swipe, Pan, Pinch, PinchCooldown }
enum class EdgeSide { Left, Right }

/** Animation the viewer host runs (or snaps immediately when system animations are disabled). */
internal sealed interface ViewerAnim {
    data class Close(val fromSide: EdgeSide?) : ViewerAnim
    data object BounceMorph : ViewerAnim
    data class SettleTrack(val fromTrackOff: Float, val zoomPan: BounceZoomPan?) : ViewerAnim
    data class BounceZoomPan(val toScale: Float, val toPanX: Float, val toPanY: Float) : ViewerAnim
}

/**
 * Pure gesture and transform state for [ImageViewer], decoupled from Compose layout so every transition
 * can be driven and asserted directly in unit tests.
 */
@Stable
class ViewerState(val count: Int, startIndex: Int = 0) {
    private data class VelSample(val x: Float, val t: Long)

    var index by mutableIntStateOf(startIndex); internal set
    var scale by mutableFloatStateOf(1f); internal set
    var panX by mutableFloatStateOf(0f); internal set
    var panY by mutableFloatStateOf(0f); internal set
    var morph by mutableFloatStateOf(0f); internal set
    var trackOff by mutableFloatStateOf(0f); internal set
    var mode by mutableStateOf(ViewerMode.Idle); internal set
    var morphThumb by mutableStateOf<ThumbSpot?>(null); internal set
    var morphDragSide by mutableStateOf<EdgeSide?>(null); internal set
    var closing by mutableStateOf(false); internal set
    var predictiveBack by mutableStateOf(false); internal set
    // Keeps the departing slide's zoom/pan while it slides offscreen on a pan-overflow switch.
    var leavingIndex by mutableIntStateOf(-1); internal set
    var leavingScale by mutableFloatStateOf(1f); internal set
    var leavingPanX by mutableFloatStateOf(0f); internal set
    var leavingPanY by mutableFloatStateOf(0f); internal set

    var stageW: Float = 0f
    var stageH: Float = 0f
    var density: Float = 1f
    var baseW: Float = 0f
    var baseH: Float = 0f
    internal var geometryVersion = 0; private set
    val stride: Float get() = stageW + ViewerConfig.SLIDE_GAP_DP * density

    private val pointers = LinkedHashMap<Long, Offset>()
    private val velSamples = ArrayDeque<VelSample>()
    private var inLeftEdge = false
    private var inRightEdge = false
    private var edgeSide: EdgeSide? = null
    private var startX = 0f
    private var startY = 0f
    private var dragAnchorX = 0f
    private var dragAnchorY = 0f
    private var panStartX = 0f
    private var panStartY = 0f
    private var swipeStartTrackOff = 0f
    private var swipeOverflow = 0f
    private var pinchDist0 = 1f
    private var pinchScale0 = 1f
    private var pinchAnchorX = 0f
    private var pinchAnchorY = 0f
    private var pinchFirst = 0L
    private var pinchSecond = 0L

    internal fun currentPanBounds(s: Float = scale): Offset =
        panBounds(s, if (baseW > 0f) baseW else stageW, if (baseH > 0f) baseH else stageH, stageW, stageH)

    internal fun updateGeometry(stageW: Float, stageH: Float, base: Size, density: Float) {
        this.density = density
        if (this.stageW == stageW && this.stageH == stageH && baseW == base.width && baseH == base.height) return
        this.stageW = stageW; this.stageH = stageH; baseW = base.width; baseH = base.height
        geometryVersion++
        clampPan()
        if (mode == ViewerMode.Pan) {
            val point = pointers.values.first()
            dragAnchorX = point.x; dragAnchorY = point.y
            panStartX = panX + swipeOverflow; panStartY = panY
        } else if (mode == ViewerMode.Pinch) {
            anchorPinch(pointers.getValue(pinchFirst), pointers.getValue(pinchSecond))
        }
    }

    internal fun clampPan() {
        val b = currentPanBounds()
        panX = panX.coerceIn(-b.x, b.x); panY = panY.coerceIn(-b.y, b.y)
    }

    private fun dampTrack(raw: Float): Float =
        if ((index == 0 && raw > 0f) || (index == count - 1 && raw < 0f)) sign(raw) * rubberBand(abs(raw), stageW, ViewerConfig.BOUNDARY_DAMP) else raw

    private fun clearMorph() { morph = 1f; morphThumb = null; morphDragSide = null }
    internal fun resetZoom() { scale = 1f; panX = 0f; panY = 0f }

    private fun recordVel(x: Float, timeMs: Long) {
        velSamples.addLast(VelSample(x, timeMs))
        while (velSamples.size > 2 && timeMs - velSamples.first().t > 100L) velSamples.removeFirst()
    }

    private fun readVelX(nowMs: Long): Float {
        if (velSamples.size < 2 || nowMs - velSamples.last().t > 80L) return 0f
        return (velSamples.last().x - velSamples.first().x) / maxOf(16L, velSamples.last().t - velSamples.first().t)
    }

    private fun startPinch() {
        if (morph < 1f) clearMorph()
        trackOff = 0f
        leavingIndex = -1
        mode = ViewerMode.Pinch
        val it = pointers.keys.iterator()
        pinchFirst = it.next(); pinchSecond = it.next()
        val p1 = pointers.getValue(pinchFirst); val p2 = pointers.getValue(pinchSecond)
        pinchDist0 = maxOf(10f * density, hypot(p2.x - p1.x, p2.y - p1.y))
        pinchScale0 = scale
        anchorPinch(p1, p2)
    }

    private fun anchorPinch(p1: Offset, p2: Offset) {
        pinchAnchorX = ((p1.x + p2.x) / 2f - stageW / 2f - panX) / scale
        pinchAnchorY = ((p1.y + p2.y) / 2f - stageH / 2f - panY) / scale
    }

    /** Records a pointer down; returns true when any running viewer animation should be cancelled. */
    internal fun onPointerDown(id: Long, x: Float, y: Float, timeMs: Long): Boolean {
        if (closing || predictiveBack) return false
        pointers[id] = Offset(x, y)
        if (mode == ViewerMode.PinchCooldown && pointers.size != 2) return false
        if (pointers.size == 1) {
            startX = x; startY = y
            val edgePx = ViewerConfig.EDGE_ZONE_DP * density
            inLeftEdge = x <= edgePx
            inRightEdge = (stageW - x) <= edgePx
            edgeSide = null
            swipeOverflow = 0f
            swipeStartTrackOff = trackOff
            leavingIndex = -1
            velSamples.clear()
            velSamples.addLast(VelSample(x, timeMs))
            mode = ViewerMode.Pending
            return true
        }
        if (pointers.size == 2) { startPinch(); return true }
        return false
    }

    internal fun onPointerMove(id: Long, x: Float, y: Float, timeMs: Long, findThumb: () -> ThumbSpot?) {
        if (closing || predictiveBack || id !in pointers) return
        pointers[id] = Offset(x, y)
        if (mode == ViewerMode.PinchCooldown) return
        if (mode == ViewerMode.Pinch) {
            if (id != pinchFirst && id != pinchSecond) return
            val p1 = pointers.getValue(pinchFirst); val p2 = pointers.getValue(pinchSecond)
            val dist = maxOf(6f * density, hypot(p2.x - p1.x, p2.y - p1.y))
            scale = dampPinchScale(pinchScale0 * (dist / pinchDist0))
            panX = ((p1.x + p2.x) / 2f - stageW / 2f) - pinchAnchorX * scale
            panY = ((p1.y + p2.y) / 2f - stageH / 2f) - pinchAnchorY * scale
            return
        }
        if (pointers.size != 1) return
        recordVel(x, timeMs)
        val dx = x - startX; val dy = y - startY
        if (mode == ViewerMode.Pending) {
            if (hypot(dx, dy) < ViewerConfig.SLOP_DP * density) return
            when {
                scale > 1.01f -> {
                    if (morph < 1f) clearMorph()
                    mode = ViewerMode.Pan
                    panStartX = panX; panStartY = panY; dragAnchorX = x; dragAnchorY = y; swipeOverflow = 0f
                }
                inRightEdge && dx < 0f && abs(dx) >= abs(dy) * 0.7f -> {
                    mode = ViewerMode.Edge; edgeSide = EdgeSide.Right; morphThumb = findThumb(); morphDragSide = EdgeSide.Right; trackOff = 0f
                }
                inLeftEdge && dx > 0f && abs(dx) >= abs(dy) * 0.7f -> {
                    mode = ViewerMode.Edge; edgeSide = EdgeSide.Left; morphThumb = findThumb(); morphDragSide = EdgeSide.Left; trackOff = 0f
                }
                abs(dx) >= abs(dy) -> {
                    if (morph < 1f) clearMorph()
                    mode = ViewerMode.Swipe
                }
                else -> { mode = ViewerMode.Idle; return }
            }
        }
        when (mode) {
            ViewerMode.Edge -> {
                val distEdge = if (edgeSide == EdgeSide.Right) maxOf(0f, -dx) else maxOf(0f, dx)
                morph = 1f - if (stageW > 0f) (distEdge / stageW).coerceIn(0f, 1f) else 0f
            }
            ViewerMode.Swipe -> trackOff = swipeStartTrackOff + dampTrack(dx)
            ViewerMode.Pan -> {
                val b = currentPanBounds(scale)
                val wx = panStartX + (x - dragAnchorX); val wy = panStartY + (y - dragAnchorY)
                panY = when {
                    wy > b.y -> b.y + rubberBand(wy - b.y, stageH, ViewerConfig.PAN_VERT_DAMP)
                    wy < -b.y -> -b.y - rubberBand(-b.y - wy, stageH, ViewerConfig.PAN_VERT_DAMP)
                    else -> wy
                }
                when {
                    wx > b.x -> { panX = b.x; swipeOverflow = wx - b.x }
                    wx < -b.x -> { panX = -b.x; swipeOverflow = wx + b.x }
                    else -> { panX = wx; swipeOverflow = 0f }
                }
                trackOff = if (swipeOverflow != 0f) dampTrack(swipeOverflow) else 0f
            }
            else -> Unit
        }
    }

    internal fun onPointerUp(id: Long, x: Float, timeMs: Long, cancelled: Boolean = false): ViewerAnim? {
        if (id !in pointers) return null
        pointers.remove(id)
        if (closing || predictiveBack) return null
        if (mode == ViewerMode.Pinch) {
            if (id != pinchFirst && id != pinchSecond) return null
            mode = ViewerMode.PinchCooldown
            return bounceZoomPanAnim()
        }
        if (mode == ViewerMode.PinchCooldown) {
            return if (pointers.isEmpty()) { mode = ViewerMode.Idle; bounceZoomPanAnim() } else null
        }
        if (pointers.isNotEmpty()) return null
        val prev = mode
        mode = ViewerMode.Idle
        if (cancelled) { swipeOverflow = 0f; return settleInterrupted() }
        val vxDp = readVelX(timeMs) / density
        return when (prev) {
            ViewerMode.Edge -> {
                val dx = x - startX
                val distEdge = if (edgeSide == EdgeSide.Right) maxOf(0f, -dx) else maxOf(0f, dx)
                val vExit = if (edgeSide == EdgeSide.Right) -vxDp else vxDp
                if (shouldCommitEdgeClose(distEdge, stageW, vExit, density)) ViewerAnim.Close(edgeSide) else ViewerAnim.BounceMorph
            }
            ViewerMode.Swipe -> commitTrackTo(swipeTargetIndex(index, count, x - startX, stageW, vxDp, density))
            ViewerMode.Pan -> {
                if (swipeOverflow != 0f) {
                    val ov = swipeOverflow; swipeOverflow = 0f
                    commitTrackTo(swipeTargetIndex(index, count, ov, stageW, vxDp, density))
                } else settleInterrupted()
            }
            ViewerMode.Pending, ViewerMode.Idle -> settleInterrupted()
            else -> null
        }
    }

    private fun settleInterrupted(): ViewerAnim? = when {
        morph < 0.999f -> ViewerAnim.BounceMorph
        trackOff != 0f -> ViewerAnim.SettleTrack(trackOff, bounceZoomPanAnim())
        else -> bounceZoomPanAnim()
    }

    internal fun turnPage(offset: Int): ViewerAnim? {
        val next = index + offset
        if (next !in 0 until count || closing || predictiveBack || mode != ViewerMode.Idle) return null
        if (morph < 1f) clearMorph()
        return commitTrackTo(next)
    }

    private fun commitTrackTo(nextIdx: Int): ViewerAnim.SettleTrack {
        val oldIdx = index
        if (nextIdx != oldIdx) {
            leavingIndex = oldIdx; leavingScale = scale; leavingPanX = panX; leavingPanY = panY
            resetZoom()
            index = nextIdx
            trackOff = (nextIdx - oldIdx) * stride + trackOff
        }
        return ViewerAnim.SettleTrack(trackOff, bounceZoomPanAnim())
    }

    internal fun bounceZoomPanAnim(): ViewerAnim.BounceZoomPan? {
        val s1 = scale.coerceIn(ViewerConfig.MIN_SCALE, ViewerConfig.MAX_SCALE)
        val b = currentPanBounds(s1)
        val px1 = if (s1 <= 1.001f) 0f else panX.coerceIn(-b.x, b.x)
        val py1 = if (s1 <= 1.001f) 0f else panY.coerceIn(-b.y, b.y)
        if (abs(s1 - scale) < 0.001f && abs(px1 - panX) < 0.5f && abs(py1 - panY) < 0.5f) {
            scale = s1; panX = px1; panY = py1
            return null
        }
        return ViewerAnim.BounceZoomPan(s1, px1, py1)
    }

    private fun resetForMorph(side: EdgeSide?, thumb: ThumbSpot?) {
        pointers.clear(); mode = ViewerMode.Idle; swipeOverflow = 0f; leavingIndex = -1
        trackOff = 0f; morphThumb = thumb; morphDragSide = side
    }

    internal fun onPredictiveBackStart(edge: EdgeSide, thumb: ThumbSpot?) {
        if (closing) return
        predictiveBack = true
        resetForMorph(edge, thumb)
    }

    internal fun onPredictiveBackProgress(progress: Float) {
        if (!closing && predictiveBack) morph = (1f - progress).coerceIn(0f, 1f)
    }

    internal fun onPredictiveBackCancel(): Boolean {
        if (!predictiveBack) return false
        predictiveBack = false
        return !closing
    }

    internal fun prepareClose(fromSide: EdgeSide?, thumb: ThumbSpot?): Boolean {
        if (closing) return false
        closing = true; predictiveBack = false
        resetForMorph(fromSide, thumb)
        return true
    }
}

private class AnimSlot {
    var job: Job? = null
    fun cancel() { job?.cancel(); job = null }
}

private class DecodedPicture(val bytes: ByteArray?, val bitmap: ImageBitmap?)

/**
 * [images] in the full-screen viewer over a chat or subagent page, with what [state] has of each picture
 * (whole bytes, fetch/failure/save states). [actions] hears which picture is shown (`onViewer`), fetches
 * missing originals on demand (`onImage`), and saves the current picture (`onSaveImage`).
 */
@Composable
internal fun ChatImageViewer(images: ViewerImages, state: ChatUiState, actions: ChatActions, onSelected: OpenImage = {}, onClosed: () -> Unit) {
    val viewerState = remember(images) { ViewerState(images.items.size, images.startIndex) }
    val index = viewerState.index
    val current = images.items[index]
    val currentId = current.image.id
    val nearby = remember(images, index) { images.nearbyIds(index) }
    val latestActions by rememberUpdatedState(actions)
    val latestState by rememberUpdatedState(state)
    // Only clear onViewer(null) when the whole viewer leaves composition so switching pictures keeps savedImages.
    DisposableEffect(Unit) { onDispose { latestActions.onViewer(null, emptySet()) } }
    DisposableEffect(images, index) {
        onSelected(current)
        latestActions.onViewer(currentId, nearby)
        onDispose {}
    }
    LaunchedEffect(images, index) {
        if (current.local != null) return@LaunchedEffect
        delay(250)
        if (viewerState.index == index && !viewerState.closing && currentId !in latestState.wholeImages && currentId !in latestState.fetchingImages) {
            latestActions.onImage(currentId)
        }
    }
    ImageViewer(
        images = images,
        wholeOf = { id -> state.wholeImages[id]?.bytes },
        failedOf = { id -> id in state.failedImages },
        savingOf = { id -> id in state.savingImages },
        savedOf = { id -> id in state.savedImages },
        onSave = { entry, bytes -> actions.onSaveImage(entry.image, bytes) },
        onClosed = onClosed,
        state = viewerState,
    )
}

/**
 * Full-screen picture viewer on black with pinch zoom (1x-4x), single-finger pan when zoomed, horizontal
 * swipe between pictures in [images], edge-swipe exit, and predictive system back. Tapping the picture or
 * backdrop does not close it or hide its bar; closing is via the close button, an edge swipe, or system back.
 * Until a picture's bytes arrive from [wholeOf] (or its [Viewing.local]), the thumbnail stands in with
 * 「正在取原图」 (or 「图片取不到」 on failure) for the current picture.
 */
@Composable
fun ImageViewer(
    images: ViewerImages,
    wholeOf: (String) -> ByteArray?,
    failedOf: (String) -> Boolean,
    savingOf: (String) -> Boolean = { false },
    savedOf: (String) -> Boolean = { false },
    onSave: (Viewing, ByteArray?) -> Unit = { _, _ -> },
    onClosed: () -> Unit,
    state: ViewerState = remember(images) { ViewerState(images.items.size, images.startIndex) },
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val m = Clauderc.motion
    val density = LocalDensity.current
    val animOn = Motion.animationsEnabled()
    val latestAnimOn by rememberUpdatedState(animOn)
    val scope = rememberCoroutineScope()
    val animSlot = remember(images) { AnimSlot() }
    val focus = remember { FocusRequester() }
    val thumbSpots = LocalThumbSpots.current
    val defaultRadiusPx = with(density) { (if (Clauderc.style == UiStyle.Plate) 0.dp else 12.dp).toPx() }
    val thumbMarginPx = with(density) { ViewerConfig.THUMB_VISIBLE_MARGIN_DP.dp.toPx() }
    val offscreenShiftPx = with(density) { ViewerConfig.OFFSCREEN_SHIFT_DP.dp.toPx() }
    val latestOnClosed by rememberUpdatedState(onClosed)

    val findCurrentThumb: () -> ThumbSpot? = {
        val entry = images.items[state.index]
        if (thumbSpots != null) thumbSpots.find(entry.place, thumbMarginPx)
        else entry.from?.let { ThumbSpot(it, entry.fromRadiusPx ?: defaultRadiusPx) }
    }

    fun animate(ms: Int, step: (Float) -> Unit, done: () -> Unit = {}) {
        animSlot.cancel()
        if (!latestAnimOn) { step(1f); done(); return }
        animSlot.job = scope.launch {
            Animatable(0f).animateTo(1f, tween(ms, easing = m.easeEmph)) { step(value) }
            step(1f); done()
        }
    }

    fun close(fromSide: EdgeSide?) {
        if (!state.prepareClose(fromSide, findCurrentThumb())) return
        val startP = state.morph
        animate(closeDurationMs(startP), { state.morph = startP * (1f - it) }) { state.resetZoom(); latestOnClosed() }
    }

    fun zoomStep(anim: ViewerAnim.BounceZoomPan?): (Float) -> Unit {
        val s0 = state.scale; val px0 = state.panX; val py0 = state.panY
        val geometry = state.geometryVersion
        return { p ->
            if (anim != null) {
                state.scale = s0 + (anim.toScale - s0) * p
                state.panX = px0 + (anim.toPanX - px0) * p
                state.panY = py0 + (anim.toPanY - py0) * p
                if (geometry != state.geometryVersion) state.clampPan()
            }
        }
    }

    fun bounceMorph(zoom: ViewerAnim.BounceZoomPan?) {
        val p0 = state.morph
        val zoomAt = zoomStep(zoom)
        animate(ViewerConfig.DUR_M, { state.morph = p0 + (1f - p0) * it; zoomAt(it) }) {
            state.morphThumb = null; state.morphDragSide = null
        }
    }

    fun runAnim(anim: ViewerAnim) = when (anim) {
        is ViewerAnim.Close -> close(anim.fromSide)
        ViewerAnim.BounceMorph -> bounceMorph(state.bounceZoomPanAnim())
        is ViewerAnim.SettleTrack -> {
            val zoomAt = zoomStep(anim.zoomPan)
            animate(ViewerConfig.DUR_M, {
                state.trackOff = anim.fromTrackOff * (1f - it)
                zoomAt(it)
            }) { state.leavingIndex = -1 }
        }
        is ViewerAnim.BounceZoomPan -> animate(ViewerConfig.DUR_M, zoomStep(anim))
    }

    fun turnPage(offset: Int): Boolean {
        val anim = state.turnPage(offset) ?: return false
        runAnim(anim)
        return true
    }

    LaunchedEffect(Unit) { focus.requestFocus() }

    LaunchedEffect(images) {
        val startEntry = images.items[images.startIndex]
        state.morphThumb = startEntry.from?.let { ThumbSpot(it, startEntry.fromRadiusPx ?: defaultRadiusPx) }
            ?: thumbSpots?.find(startEntry.place, thumbMarginPx)
        state.morphDragSide = null
        animate(ViewerConfig.DUR_M, { state.morph = it }) { state.morphThumb = null }
    }

    PredictiveBackHandler { progress ->
        var started = false
        var edge: EdgeSide? = null
        try {
            progress.collect { event ->
                if (state.closing) return@collect
                if (!started) {
                    started = true
                    animSlot.cancel()
                    edge = if (event.swipeEdge == BackEventCompat.EDGE_LEFT) EdgeSide.Left else EdgeSide.Right
                    state.onPredictiveBackStart(edge!!, findCurrentThumb())
                }
                state.onPredictiveBackProgress(event.progress)
            }
            if (!state.closing) close(edge)
        } catch (e: CancellationException) {
            if (state.onPredictiveBackCancel()) bounceMorph(state.bounceZoomPanAnim())
            throw e
        }
    }

    val current = images.items[state.index]
    val nearby = remember(images, state.index) { images.nearbyIds(state.index) }
    val pictures = remember(images) { mutableStateMapOf<String, DecodedPicture>() }
    val remoteBytes = if (current.local == null) wholeOf(current.image.id) else null
    LaunchedEffect(images, state.index, remoteBytes) {
        pictures.keys.retainAll(nearby)
        val id = current.image.id
        val data = current.local
        if (id in pictures || data == null && remoteBytes == null) return@LaunchedEffect
        val picture = withContext(Dispatchers.Default) {
            val bytes = if (data == null) remoteBytes else try { Base64.getDecoder().decode(data) } catch (_: IllegalArgumentException) { null }
            DecodedPicture(bytes, bytes?.let { decodeFitting(it, 4096) })
        }
        if (id in images.nearbyIds(state.index)) pictures[id] = picture
    }
    val picture = pictures[current.image.id]
    val local = picture.takeIf { current.local != null }
    val error = when {
        picture != null && picture.bitmap == null -> "图片打不开"
        current.local == null && remoteBytes == null && failedOf(current.image.id) -> "图片取不到"
        else -> null
    }
    val currentThumb = key(current.place) {
        current.bitmap ?: (if (current.local == null) rememberThumb(current.image) else ImageCache.shared.peek(LegacyImageThumb(current.local)))
    }
    val title = if (local?.bitmap != null && local.bytes != null) {
        current.image.copy(width = local.bitmap.width, height = local.bitmap.height, size = local.bytes.size.toLong())
    } else current.image

    // Consumes any unhandled touch so nothing beneath the viewer (e.g. permission panel buttons) receives it.
    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent {
                val offset = when (it.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown) turnPage(offset)
                true
            }
            .focusRequester(focus)
            .focusable()
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .testTag("imageViewer"),
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = state.morph }.background(c.camera))
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().zIndex(2f).graphicsLayer { alpha = state.morph }.statusBarsPadding().height(56.dp).padding(start = sp.sp1, end = sp.sp4),
                horizontalArrangement = Arrangement.spacedBy(sp.sp2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SymbolButton(Symbols.Close, "关闭", onClick = { close(null) }, tint = c.onCamera, darkPressAlpha = 0.24f)
                AnimatedContent(
                    targetState = current.place to title,
                    modifier = Modifier.weight(1f),
                    contentKey = { it.first },
                    transitionSpec = {
                        val enter = if (animOn) fadeIn(tween(m.durM, easing = m.easeEmph)) else EnterTransition.None
                        val exit = if (animOn) fadeOut(tween(m.durS, easing = m.easeEmph)) else ExitTransition.None
                        (enter togetherWith exit).using(null)
                    },
                    label = "viewerTitle",
                ) { (place, img) ->
                    val a11y = if (place == current.place) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                    Column(a11y, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(img.name ?: imageType(img.mediaType), fontFamily = MonoFamily, fontSize = Clauderc.fontSizes.mono, color = c.onCamera, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(imageLabel(img), fontSize = Clauderc.fontSizes.caption, color = c.onCamera.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                key(current.image.id) {
                    SaveButton(ready = picture?.bitmap != null, saving = savingOf(current.image.id), saved = savedOf(current.image.id), onSave = { onSave(current, local?.bytes) })
                }
            }
            val stagePlaced = remember { Placed() }
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .zIndex(1f)
                    .navigationBarsPadding()
                    .onPlaced { stagePlaced.coords = it }
                    .graphicsLayer { clip = state.morph >= 0.999f }
                    .semantics {
                        contentDescription = current.image.name ?: "图片"
                        stateDescription = "${state.index + 1} / ${images.items.size}"
                        liveRegion = LiveRegionMode.Polite
                        customActions = buildList {
                            if (state.index > 0) add(CustomAccessibilityAction("上一张") { turnPage(-1) })
                            if (state.index < images.items.lastIndex) add(CustomAccessibilityAction("下一张") { turnPage(1) })
                        }
                    }
                    .pointerInput(state) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (state.closing || state.predictiveBack) {
                                    event.changes.forEach { it.consume() }
                                    continue
                                }
                                for (change in event.changes) {
                                    val pid = change.id.value
                                    when {
                                        change.changedToDownIgnoreConsumed() ->
                                            if (state.onPointerDown(pid, change.position.x, change.position.y, change.uptimeMillis)) animSlot.cancel()
                                        change.changedToUpIgnoreConsumed() ->
                                            state.onPointerUp(pid, change.position.x, change.uptimeMillis, cancelled = change.isConsumed)?.let(::runAnim)
                                        change.pressed && change.position != change.previousPosition ->
                                            state.onPointerMove(pid, change.position.x, change.position.y, change.uptimeMillis, findCurrentThumb)
                                    }
                                    change.consume()
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                val stageW = constraints.maxWidth.toFloat()
                val stageH = constraints.maxHeight.toFloat()
                val stride = stageW + with(density) { ViewerConfig.SLIDE_GAP_DP.dp.toPx() }
                val trailing by remember(stride, state) {
                    derivedStateOf {
                        (ceil(abs(state.trackOff) / stride).toInt() - 1).coerceAtLeast(0) * if (state.trackOff < 0f) -1 else 1
                    }
                }
                // The pictures beside the current one are only decoded once a slide brings them in.
                val sliding by remember(state) { derivedStateOf { state.trackOff != 0f } }
                val first = maxOf(0, state.index - 1 - trailing.coerceAtLeast(0))
                val last = minOf(images.items.lastIndex, state.index + 1 - trailing.coerceAtMost(0))
                for (i in first..last) {
                    key(i) {
                        val entry = images.items[i]
                        val active = i == state.index
                        val thumb = when {
                            active -> currentThumb
                            entry.local == null && sliding -> rememberThumb(entry.image)
                            else -> entry.bitmap ?: ImageCache.shared.peek(entry.local?.let(::LegacyImageThumb) ?: "thumb:${entry.image.id}")
                        }
                        val full = if (entry.image.id in nearby) pictures[entry.image.id]?.bitmap else null
                        ViewerSlide(i, entry, thumb, full, state, stageW, stageH, stagePlaced, offscreenShiftPx, animOn)
                    }
                }
                val inMiddle = currentThumb == null
                val waiting = picture == null && (current.local == null || currentThumb == null)
                ViewerNote(waiting || error != null, error, inMiddle, { state.morph }, Modifier.align(if (inMiddle) Alignment.Center else Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun ViewerSlide(
    slideIndex: Int,
    entry: Viewing,
    thumb: ImageBitmap?,
    full: ImageBitmap?,
    state: ViewerState,
    stageW: Float,
    stageH: Float,
    stagePlaced: Placed,
    offscreenShiftPx: Float,
    animOn: Boolean,
) {
    val img = entry.image
    val isCurrent = slideIndex == state.index
    val fullIn = if (animOn) animateFloatAsState(if (full != null) 1f else 0f, Motion.enter(), label = "whole").value else if (full != null) 1f else 0f
    val ratio = thumbPixels(img)?.let { (w, h) -> w.toFloat() / h } ?: (full ?: thumb)?.let { it.width.toFloat() / it.height }
    val base = fittedSize(stageW, stageH, ratio)
    val density = LocalDensity.current
    if (isCurrent) SideEffect { state.updateGeometry(stageW, stageH, base, density.density) }
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            translationX = (slideIndex - state.index) * state.stride + state.trackOff
            alpha = if (isCurrent || state.morph >= 0.999f) 1f else 0f
        },
        contentAlignment = Alignment.Center,
    ) {
        if (ratio != null && (thumb != null || full != null)) {
            Box(
                Modifier
                    .size(with(density) { base.width.toDp() }, with(density) { base.height.toDp() })
                    .then(if (isCurrent) Modifier.testTag("viewerFrame") else Modifier)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f
                        shape = RectangleShape; clip = false; alpha = 1f
                        val p = state.morph.coerceIn(0f, 1f)
                        when {
                            isCurrent && p < 0.999f -> {
                                val spot = state.morphThumb
                                val stageCoords = stagePlaced.coords?.takeIf { it.isAttached }
                                if (spot != null && stageCoords != null && size.width > 0f && size.height > 0f) {
                                    val origin = stageCoords.positionInRoot()
                                    val sx = spot.rect.width / size.width; val sy = spot.rect.height / size.height
                                    val curSx = sx + (state.scale - sx) * p; val curSy = sy + (state.scale - sy) * p
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = curSx; scaleY = curSy
                                    translationX = (spot.rect.left - (origin.x + (stageW - size.width) / 2f)) * (1f - p) + (state.panX + (1f - state.scale) * size.width / 2f) * p
                                    translationY = (spot.rect.top - (origin.y + (stageH - size.height) / 2f)) * (1f - p) + (state.panY + (1f - state.scale) * size.height / 2f) * p
                                    if (spot.radiusPx > 0f) {
                                        shape = RoundedCornerShape((spot.radiusPx / maxOf(curSx, 0.01f)) * (1f - p))
                                        clip = true
                                    }
                                } else {
                                    val sc = ViewerConfig.OFFSCREEN_CLOSE_SCALE + (state.scale - ViewerConfig.OFFSCREEN_CLOSE_SCALE) * p
                                    translationX = when (state.morphDragSide) {
                                        EdgeSide.Right -> -(1f - p) * offscreenShiftPx
                                        EdgeSide.Left -> (1f - p) * offscreenShiftPx
                                        null -> 0f
                                    }
                                    translationX += state.panX * p; translationY = state.panY * p
                                    scaleX = sc; scaleY = sc; alpha = p
                                }
                            }
                            isCurrent -> { translationX = state.panX; translationY = state.panY; scaleX = state.scale; scaleY = state.scale }
                            slideIndex == state.leavingIndex -> { translationX = state.leavingPanX; translationY = state.leavingPanY; scaleX = state.leavingScale; scaleY = state.leavingScale }
                        }
                    },
            ) {
                if (thumb != null) Image(thumb, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                if (full != null) {
                    Image(full, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (thumb != null) fullIn else 1f })
                }
            }
        }
    }
}

/**
 * The viewer's save button (.v-save), shaped as its close button. Until the picture's bytes are [ready] it is
 * dimmed to 38% of onCamera and does nothing, then brightens (durS). A tap shrinks the download icon away for an
 * 18dp spinner while [saving]; once [saved] the spinner fades, a tick draws itself and springs to size, and the
 * button stays so, done with, until the viewer closes. A failed save fades the spinner and grows the download
 * icon back. The tick is the code block copy button's (TickSwap).
 */
@Composable
private fun SaveButton(ready: Boolean, saving: Boolean, saved: Boolean, onSave: () -> Unit) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val tint by animateColorAsState(if (ready || saved) c.onCamera else c.onCamera.copy(alpha = 0.38f), tween(m.durS, easing = m.easeEmph), label = "save")
    val swap = remember { TickSwap(iconShown = !saving && !saved, ticked = saved) }
    val late = (m.durS * 0.5f).toInt()
    val phase = if (saved) 2 else if (saving) 1 else 0
    var last by remember { mutableIntStateOf(phase) }
    LaunchedEffect(phase) {
        val from = last
        last = phase
        if (from == phase) return@LaunchedEffect
        when {
            phase == 2 -> coroutineScope { launch { swap.iconOut(m) }; swap.tickIn(m, late) }
            phase == 1 -> swap.iconOut(m)
            from != 0 -> swap.back(m, iconFrom = 0.6f)
        }
    }
    SymbolButtonFrame(
        onClick = onSave,
        modifier = Modifier.semantics {
            contentDescription = "保存到相册"
            if (saved) stateDescription = "已保存"
        },
        enabled = ready && !saving && !saved,
        darkPressAlpha = 0.24f,
    ) { hit ->
        val iconTint = if (Clauderc.style == UiStyle.Plate) lerp(tint, Color.Black, hit.value) else tint
        swap.Icons(Symbols.Download.styled, iconTint, iconSize = 24.dp, tickSize = 24.dp)
        AnimatedVisibility(saving, enter = fadeIn(tween(m.durS, late, m.easeEmph)), exit = fadeOut(tween(m.durS, easing = m.easeEmphIn))) {
            Spinner(size = 18.dp, color = tint, kind = SpinKind.Burst)
        }
    }
}

/**
 * 「正在取原图」 under the stand-in thumbnail, or spinning in the middle without one, or
 * a fetch or decode error; it fades out once the picture is in (durS, leaving curve).
 */
@Composable
private fun ViewerNote(visible: Boolean, error: String?, inMiddle: Boolean, shown: () -> Float, modifier: Modifier) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    AnimatedVisibility(visible, modifier, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
        Row(
            Modifier.padding(bottom = if (inMiddle) 0.dp else sp.sp4).graphicsLayer { alpha = 0.7f * shown() }.testTag("viewerNote"),
            horizontalArrangement = Arrangement.spacedBy(sp.sp2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (error != null) {
                Icon(Symbols.Error, contentDescription = null, tint = c.onCamera, modifier = Modifier.size(16.dp))
                Text(error, fontSize = Clauderc.fontSizes.caption, color = c.onCamera)
            } else {
                Spinner(size = if (inMiddle) 24.dp else 12.dp, color = c.onCamera, kind = SpinKind.Burst)
                Text("正在取原图", fontSize = Clauderc.fontSizes.caption, color = c.onCamera)
            }
        }
    }
}
