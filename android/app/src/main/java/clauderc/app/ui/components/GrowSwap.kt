package clauderc.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import clauderc.app.data.UiStyle
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.Motion
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 浮墨's radial grow transition (demo.html `growSwap` / `@keyframes ink-grow`):
 * captures the old region into a bitmap, lets the state change render cleanly, then reveals the
 * new content out from the tapped window point while scaling it from [Motion.INK_GROW_FROM] to 1.
 * With [page] the region is the whole page, which slides back from the drawer while it grows.
 */
@Stable
class GrowSwap internal constructor(
    private val scope: CoroutineScope,
    internal val layer: GraphicsLayer,
    private val page: Boolean,
    private val capture: suspend (GraphicsLayer) -> ImageBitmap? = { runCatching { it.toImageBitmap() }.getOrNull() },
) {
    internal var snapshot by mutableStateOf<ImageBitmap?>(null)
    internal var windowOrigin by mutableStateOf(Offset.Zero)
    private val ms = if (page) Motion.INK_GROW_PAGE_MS else Motion.INK_GROW_MS
    private val ease = if (page) Motion.inkGrowPageEase else Motion.inkGrowEase
    private val from = if (page) Motion.INK_GROW_PAGE_FROM else Motion.INK_GROW_FROM

    /** How much of the time has gone, 0 to 1. */
    internal val time = Animatable(1f)
    internal val progress: Float get() = ease.transform(time.value)
    internal var nearest by mutableFloatStateOf(0f)
    internal var farthest by mutableFloatStateOf(0f)
    internal var coordinates: LayoutCoordinates? = null
    internal var area = Size.Zero
    internal var topCutPx = 0f
    internal var recorded = false
    internal val layerPaint = Paint()
    internal var canAnimate: () -> Boolean = { true }

    private var job: Job? = null
    private var runId = 0

    /** The change waiting for the old picture to be taken. */
    private var pending: (() -> Unit)? = null

    val running: Boolean get() = snapshot != null

    /** True while a change waits for the old picture. */
    val waiting: Boolean get() = pending != null

    /** Maps [windowOrigin] through the live [LayoutCoordinates] so outer transforms (drawer card) stay pinned. */
    internal fun localCenter(): Offset = local(windowOrigin)

    private fun local(at: Offset): Offset =
        coordinates?.takeIf { it.isAttached }?.windowToLocal(at) ?: Offset(area.width / 2f, area.height / 2f)

    internal fun radiusPx(edgePx: Float): Float = lerp(nearest, farthest + edgePx, progress)

    internal val contentScale: Float get() = lerp(from, 1f, progress)

    /** The shade along the circle's rim is whole for the first 55% of the time and has faded out by the end. */
    internal val rimAlpha: Float get() = ((1f - time.value) / 0.45f).coerceIn(0f, 1f)

    private fun measure(at: Offset) {
        val c = local(at)
        // Nothing shows until the circle reaches the region, so it starts there.
        nearest = hypot(maxOf(0f, -c.x, c.x - area.width), maxOf(0f, topCutPx - c.y, c.y - area.height))
        // The page fills the window by the time the circle has to cover it: the tap is then at its window point.
        val end = if (page) at else c
        farthest = hypot(maxOf(abs(end.x), abs(area.width - end.x)), maxOf(abs(end.y - topCutPx), abs(area.height - end.y)))
    }

    /** Captures the current region, applies [change], and expands the new content from [at] (window coords). */
    fun start(at: Offset, change: () -> Unit) {
        clear()
        if (!canAnimate() || !recorded || area.width < 1f || area.height < 1f) {
            change()
            return
        }
        val id = ++runId
        pending = change
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val shot = capture(layer)
            if (id != runId) return@launch
            if (shot == null) {
                runPending()
                return@launch
            }
            windowOrigin = at
            time.snapTo(0f)
            measure(at)
            snapshot = shot
            runPending()
            try {
                time.animateTo(1f, tween(ms, easing = LinearEasing))
            } finally {
                if (id == runId) snapshot = null
            }
        }
    }

    /** Ends any active transition and releases the old picture immediately; a change still waiting is made now. */
    fun clear() {
        runId++
        job?.cancel()
        job = null
        snapshot = null
        runPending()
    }

    fun cancelPending(): Boolean {
        if (pending == null) return false
        pending = null
        clear()
        return true
    }

    /** [clear] for a region that is gone: a change still waiting has nothing left to change. */
    internal fun dispose() {
        pending = null
        clear()
        coordinates = null
    }

    private fun runPending() {
        val change = pending ?: return
        pending = null
        change()
    }
}

@Composable
fun rememberGrowSwap(page: Boolean = false): GrowSwap {
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val style = Clauderc.style
    val scale = scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val state = remember(layer) { GrowSwap(scope, layer, page) }
    state.canAnimate = { style == UiStyle.Ink && Motion.animationsEnabled(context, scale) }
    if (style != UiStyle.Ink && state.running) state.clear()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(state, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) state.clear()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            state.dispose()
        }
    }
    return state
}

/**
 * Draws [state]'s radial grow swap over this region. Everything above [topCut] draws untouched
 * while the area from [topCut] to the bottom grows from the tap point over the captured old frame,
 * a faint shade of [ink] along the inside of the circle's rim so it can be followed over empty ground.
 */
fun Modifier.growSwap(
    state: GrowSwap,
    background: Color,
    ink: Color,
    topCut: () -> Float = { 0f },
): Modifier = this
    .onGloballyPositioned { state.coordinates = it }
    .blockTouches(state) { state.running && it.y >= state.topCutPx }
    .drawWithContent {
        if (size.width < 1f || size.height < 1f) {
            drawContent()
            return@drawWithContent
        }
        val cut = topCut().coerceIn(0f, size.height)
        state.area = size
        state.topCutPx = cut
        // Always record clean new content so a rapid second tap captures the settled state, not a half-masked frame.
        state.layer.record { this@drawWithContent.drawContent() }
        state.recorded = true

        val shot = state.snapshot
        if (shot == null) {
            drawLayer(state.layer)
            return@drawWithContent
        }

        if (cut > 0f) {
            clipRect(top = 0f, bottom = cut) { drawLayer(state.layer) }
        }

        val region = Rect(0f, cut, size.width, size.height)
        if (region.isEmpty) return@drawWithContent

        clipRect(left = region.left, top = region.top, right = region.right, bottom = region.bottom) {
            drawImage(shot)
            val edgePx = Motion.INK_GROW_EDGE.toPx()
            val r = state.radiusPx(edgePx)
            if (r > 0f) {
                val center = state.localCenter()
                val s = state.contentScale
                val mask = if (r <= edgePx) {
                    Brush.radialGradient(
                        0f to Color.Black.copy(alpha = (r / edgePx).coerceIn(0f, 1f)),
                        1f to Color.Transparent,
                        center = center,
                        radius = r,
                    )
                } else {
                    val inner = ((r - edgePx) / r).coerceIn(0f, 1f)
                    Brush.radialGradient(
                        0f to Color.Black,
                        inner to Color.Black,
                        1f to Color.Transparent,
                        center = center,
                        radius = r,
                    )
                }
                // Offscreen layer keeps backdrop and mask unscaled while only the inner content scales.
                drawContext.canvas.saveLayer(region, state.layerPaint)
                try {
                    drawRect(background, topLeft = region.topLeft, size = region.size)
                    scale(scaleX = s, scaleY = s, pivot = center) {
                        if (cut > 0f) {
                            clipRect(top = cut) { drawLayer(state.layer) }
                        } else {
                            drawLayer(state.layer)
                        }
                    }
                    if (r > edgePx) {
                        val rimPx = Motion.INK_GROW_RIM.toPx()
                        val shade = ink.copy(alpha = 0.11f * state.rimAlpha)
                        val clear = r - edgePx - rimPx
                        val rim = Brush.radialGradient(
                            (clear / r).coerceAtLeast(0f) to shade.copy(alpha = shade.alpha * (-clear / rimPx).coerceIn(0f, 1f)),
                            (r - edgePx) / r to shade,
                            1f to shade,
                            center = center,
                            radius = r,
                        )
                        drawRect(brush = rim, topLeft = region.topLeft, size = region.size)
                    }
                    drawRect(brush = mask, topLeft = region.topLeft, size = region.size, blendMode = BlendMode.DstIn)
                } finally {
                    drawContext.canvas.restore()
                }
            }
        }
    }

internal fun Modifier.blockTouches(key: Any, block: (Offset) -> Boolean): Modifier = pointerInput(key) {
    val blocked = mutableSetOf<PointerId>()
    awaitPointerEventScope {
        while (true) {
            for (change in awaitPointerEvent(PointerEventPass.Initial).changes) {
                // Keep consuming a blocked press through its release, even after the animation ends.
                if (change.id in blocked || block(change.position)) {
                    change.consume()
                    if (change.pressed) blocked.add(change.id) else blocked.remove(change.id)
                }
            }
        }
    }
}

/** Records the last press point in window coordinates, falling back to the target's window center. */
@Stable
internal class TapPoint {
    internal var coords: LayoutCoordinates? = null
    internal var pressed: Offset? = null

    fun take(): Offset {
        val hit = pressed
        pressed = null
        if (hit != null) return hit
        val c = coords?.takeIf { it.isAttached } ?: return Offset.Zero
        return c.boundsInWindow().center
    }
}

@Composable
internal fun rememberTapPoint(): TapPoint = remember { TapPoint() }

internal fun Modifier.captureTapPoint(point: TapPoint): Modifier = this
    .onGloballyPositioned { point.coords = it }
    .pointerInput(point) {
        awaitPointerEventScope {
            while (true) {
                val initial = awaitPointerEvent(PointerEventPass.Initial)
                if (initial.type == PointerEventType.Press) {
                    val pos = initial.changes.firstOrNull()?.position
                    val c = point.coords?.takeIf { it.isAttached }
                    if (pos != null && c != null) point.pressed = c.localToWindow(pos)
                }
                val final = awaitPointerEvent(PointerEventPass.Final)
                if (final.changes.none { it.pressed }) {
                    point.pressed = null
                }
            }
        }
    }
