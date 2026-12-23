package clauderc.app.ui.theme

import android.animation.ValueAnimator
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import clauderc.app.data.UiStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Every animation of the app, built from the mockup's --dur-* and --ease-* (design/ui-mockup,
 * 「动效规则」). Three rules:
 * 1. Things appear in durM on easeEmph and leave in durS on easeEmphIn; scrims only fade, in durS.
 * 2. Going deeper slides the new page in from the right over the old one, which gives way by a
 *    quarter; going back is the reverse. The three top-level pages swap with a 24dp shift and a fade.
 * 3. Only two things overshoot: the nav bar when it springs back onto the top-level pages, and a
 *    small control springing back to size after a press (Press.kt).
 * Loops (spinners, the pending beacon, the scan line) keep their own fixed periods, listed here too.
 */
object Motion {
    /**
     * The timings every look started from. 浮墨 has its own ([InkMotion]), but its cache ring, forks, copy tick
     * and picture viewer were settled on these and keep them.
     */
    val base = ClaudercMotion()
    private val t = base

    fun <T> enter(): FiniteAnimationSpec<T> = tween(t.durM, easing = t.easeEmph)
    fun <T> exit(): FiniteAnimationSpec<T> = tween(t.durS, easing = t.easeEmphIn)
    fun <T> fade(): FiniteAnimationSpec<T> = tween(t.durS)

    /** 浮墨's signature curves (demo.html --goo / --ease / --ease-in / --grow-*). */
    val inkGoo: Easing = CubicBezierEasing(0.34f, 1.24f, 0.64f, 1f)
    val inkEase: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val inkEaseIn: Easing = CubicBezierEasing(0.55f, 0f, 0.85f, 0.35f)
    val inkGrowEase: Easing = CubicBezierEasing(0.35f, 0f, 0.15f, 1f)
    const val INK_MORPH_OPEN_MS = 380
    const val INK_MORPH_CLOSE_MS = 200
    const val INK_MORPH_RESIZE_MS = 240
    /** The panel's text comes in once the panel has grown a little. */
    const val INK_MORPH_BODY_DELAY_MS = 60
    const val INK_MORPH_BODY_MS = 160
    const val INK_SWAP_IN_MS = 280
    /** The ring that leaves the orb once when another session starts waiting. */
    const val INK_ORB_RING_MS = 480

    /** 浮墨's brush stroke moving to another tab, and its drawer opening or closing. */
    const val INK_BRUSH_MS = 300
    const val INK_DRAWER_MS = 340
    const val INK_GROW_MS = 440
    const val INK_GROW_FROM = 0.94f
    val INK_GROW_EDGE: Dp = 28.dp
    val INK_GROW_RIM: Dp = 110.dp
    /** The whole page growing from a tap in the drawer takes longer: it also slides back to full size meanwhile. */
    val inkGrowPageEase: Easing = CubicBezierEasing(0.4f, 0f, 0.4f, 1f)
    const val INK_GROW_PAGE_MS = 760
    const val INK_GROW_PAGE_FROM = 0.9f

    internal fun animationsEnabled(context: Context, durationScale: Float = 1f): Boolean {
        if (durationScale <= 0f) return false
        val global = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return global > 0f && ValueAnimator.areAnimatorsEnabled()
    }

    /** False when the system animator scale is turned off. */
    @Composable
    fun animationsEnabled(): Boolean {
        val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        return animationsEnabled(LocalContext.current, scale)
    }

    /** 印版's crisp letterpress easing & slip/pulse timings (demo.html --ease-press). */
    val plateEasePress: Easing = CubicBezierEasing(0.18f, 0.92f, 0.26f, 1f)
    const val PLATE_SLIP_OPEN_MS = 440
    const val PLATE_SLIP_CLOSE_MS = 220
    const val PLATE_DANGER_PULSE_MS = 1800

    /**
     * Small parts over the composer and the snackbar: fade, move [px] into place and take their room. One
     * coming up from the bottom is drawn whole from the first frame, over what is above it, while its room
     * opens under it; one coming down from the top unrolls inside its room.
     */
    fun liftIn(px: Int, edge: Alignment.Vertical = Alignment.Bottom): EnterTransition =
        fadeIn(enter()) + slideInVertically(enter()) { px } + expandVertically(enter(), expandFrom = edge, clip = edge != Alignment.Bottom)
    fun liftOut(px: Int, edge: Alignment.Vertical = Alignment.Bottom): ExitTransition =
        fadeOut(exit()) + slideOutVertically(exit()) { px } + shrinkVertically(exit(), shrinkTowards = edge, clip = edge != Alignment.Bottom)

    /**
     * A block that grows out of the row above it, clipped and without fading, and shrinks back the same way:
     * the mockup's grid-template-rows transition (demo.html .mbody and .cbody).
     */
    val growIn: EnterTransition get() = expandVertically(tween(t.durM, easing = t.easeEmph), expandFrom = Alignment.Top)
    val growOut: ExitTransition get() = shrinkVertically(tween(t.durM, easing = t.easeEmph), shrinkTowards = Alignment.Top)

    /**
     * The form's floating card slides down from under the bar, clipped by its lower edge, and back up
     * quicker; [px] is how far above its place it starts, at least its own height.
     */
    fun noteIn(px: (Int) -> Int): EnterTransition = slideInVertically(enter()) { -px(it) }
    fun noteOut(px: (Int) -> Int): ExitTransition = slideOutVertically(exit()) { -px(it) }

    /** The floating card raised again while it shows shakes sideways once: its progress runs 0 to 1 in durS. */
    fun <T> nudge(): FiniteAnimationSpec<T> = tween(t.durS)

    /** The shake's offset in dp at progress [p]: left 5, right 5, back, in equal thirds (demo.html noteShow). */
    fun nudgeDp(p: Float): Float = when {
        p < 1 / 3f -> -15f * p
        p < 2 / 3f -> -5f + 30f * (p - 1 / 3f)
        else -> 5f - 15f * (p - 2 / 3f)
    }

    /** Panels and sheets come up from the bottom edge. */
    val panelIn: EnterTransition = slideInVertically(enter()) { it }
    val panelOut: ExitTransition = slideOutVertically(exit()) { it }

    // Pages. Back keeps the leaving page on top (NavHost lowers the target on pop), so it slides off to the right.
    val pushIn: EnterTransition = slideInHorizontally(enter()) { it }
    val pushOut: ExitTransition = slideOutHorizontally(enter()) { -it / 4 }
    val popIn: EnterTransition = slideInHorizontally(enter()) { -it / 4 }
    val popOut: ExitTransition = slideOutHorizontally(enter()) { it }

    /** The back gesture's slide, on a [GestureEasing] that [dragging] drives. */
    fun gestureEasing(dragging: () -> Boolean): Easing = GestureEasing(dragging, t.easeEmph)
    fun gestureIn(easing: Easing): EnterTransition = slideInHorizontally(tween(t.durM, easing = easing)) { -it / 4 }
    fun gestureOut(easing: Easing): ExitTransition = slideOutHorizontally(tween(t.durM, easing = easing)) { it }

    /** Top-level tabs: [dir] is +1 toward the right-hand tab. */
    fun tabIn(px: Int, dir: Int): EnterTransition = slideInHorizontally(enter()) { px * dir } + fadeIn(enter())
    fun tabOut(px: Int, dir: Int): ExitTransition = slideOutHorizontally(exit()) { -px * dir / 2 } + fadeOut(exit())

    /** The tool row chevron and the group fold arrow turn like the mockup's transform transition. */
    fun <T> turn(): FiniteAnimationSpec<T> = tween(t.durS, easing = t.easeEmph)

    /**
     * Rows newly shown in a tool detail fade in from the top down, each 16ms after the one above and at
     * most 12 apart; this is row [i]'s progress [millis] after they started (demo.html fadeRows).
     */
    fun rowIn(i: Int, millis: Float): Float = t.easeEmph.transform(((millis - minOf(i, 12) * 16) / t.durM).coerceIn(0f, 1f))
    val rowsInMillis: Int get() = t.durM + 12 * 16

    /**
     * The nav bar's indicator keeps pace with the tab swap: the edge on the side of travel leads,
     * the other follows 70ms later, so it stretches a little and settles without bouncing.
     */
    fun <T> navLead(): FiniteAnimationSpec<T> = enter()
    fun <T> navTrail(): FiniteAnimationSpec<T> = tween(t.durM, delayMillis = 70, easing = t.easeEmph)

    /** 浮墨's three home pages do not slide sideways: the new one rises 12dp into place as the old one fades. */
    fun inkTabIn(px: Int): EnterTransition =
        slideInVertically(tween(InkMotion.durM, easing = inkEase)) { px } + fadeIn(tween(InkMotion.durM, easing = inkEase))
    val inkTabOut: ExitTransition = fadeOut(tween(InkMotion.durFade, easing = inkEaseIn))

    /** 浮墨's bar moves together with the page being pushed. */
    val inkBarIn: EnterTransition = slideInVertically(enter()) { it * 7 / 5 }
    val inkBarOut: ExitTransition = slideOutVertically(enter()) { it * 7 / 5 }

    /** The nav bar drops 140% of its height away on deeper pages and springs back onto the top-level ones. */
    val navBarIn: EnterTransition = slideInVertically(tween(t.durL, easing = t.easeSpring)) { it * 7 / 5 }
    val navBarOut: ExitTransition = slideOutVertically(exit()) { it * 7 / 5 }

    private val pressEase = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)
    private val clearPressEase = CubicBezierEasing(0.25f, 1f, 0.5f, 1f)
    private val clearPressSpring = CubicBezierEasing(0.34f, 1.3f, 0.64f, 1f)

    fun linkPress(pressed: Boolean): FiniteAnimationSpec<Float> = tween(if (pressed) 70 else 150, easing = pressEase)

    fun press(style: UiStyle, kind: PressKind, pressed: Boolean, transform: Boolean = false, sweep: Boolean = false): FiniteAnimationSpec<Float> {
        val row = kind == PressKind.Still
        return when {
            style == UiStyle.Plate -> tween(if (pressed) 110 else if (sweep) 260 else 150, easing = plateEasePress)
            kind == PressKind.DarkIcon -> tween(if (pressed) 70 else 150, easing = pressEase)
            style == UiStyle.Tile -> tween(if (pressed) { if (row) 60 else 70 } else 160, easing = pressEase)
            style == UiStyle.Ink -> tween(if (pressed) 80 else 180, easing = if (!pressed && transform) inkGoo else inkEase)
            else -> if (pressed) tween(if (row) 80 else 100, easing = clearPressEase)
                else if (transform) tween(280, easing = clearPressSpring)
                else tween(150, easing = clearPressEase)
        }
    }

    // Loops: one turn of the spinner and one pulse of the pending beacon, both read off [LoopClock].
    const val SPIN_MILLIS = 900
    const val BEACON_MILLIS = 2400
    /** The scan line crosses the viewfinder in 3.6s each way. */
    val scanLine: InfiniteRepeatableSpec<Float> = infiniteRepeatable(tween(3600, easing = FastOutSlowInEasing), RepeatMode.Reverse)
}

/** Loops move on at most this often, about 30 times a second; a small spinner needs no more. */
const val LOOP_FRAME_MILLIS = 33L

/**
 * One clock for every loop on screen. It moves on at most every [LOOP_FRAME_MILLIS] and only while a
 * loop is shown, and all loops read it, so two spinners never ask for frames of their own.
 */
@Stable
class LoopClock {
    var millis by mutableLongStateOf(0L)
        private set
    private var users by mutableIntStateOf(0)

    /** Keeps the clock going while the calling composable is shown. */
    @Composable
    fun Use() {
        DisposableEffect(this) {
            users++
            onDispose { users-- }
        }
    }

    suspend fun run() {
        snapshotFlow { users > 0 }.collectLatest { active ->
            while (active) {
                millis = withInfiniteAnimationFrameMillis { it }
                delay(LOOP_FRAME_MILLIS)
            }
        }
    }
}

/** Provided by [ClaudercTheme]; the default never moves, so a loop outside the theme stands still. */
val LocalLoopClock = staticCompositionLocalOf { LoopClock() }

/**
 * Draws a list into a layer of its own while it stands still. The phone sends the whole screen to the GPU
 * again for every frame, so a loop elsewhere, the status line, a spinner or a text cursor, used to redraw
 * every message with it; now it redraws only itself, a change inside the list only its own part, and a
 * page sliding in or out moves the layer as a picture. A scrolling list changes every frame anyway, so it
 * draws straight while it scrolls.
 */
fun Modifier.stillLayer(list: LazyListState): Modifier =
    graphicsLayer { compositingStrategy = if (list.isScrollInProgress) CompositingStrategy.Auto else CompositingStrategy.Offscreen }

/**
 * The back gesture scrubs the pop by finger progress, so while [dragging] the curve is a straight
 * line and the page keeps pace with the finger. Once the finger lets go, NavHost plays the rest of
 * the pop on this same curve, and from the release point on it eases out on [finish]: the remaining
 * distance takes the remaining share of durM and settles like the mockup's 「减速收尾」. A cancel runs
 * back below the release point, where the curve is still the line.
 */
private class GestureEasing(private val dragging: () -> Boolean, private val finish: Easing) : Easing {
    private var last = 0f
    private var release = -1f

    override fun transform(fraction: Float): Float {
        if (dragging()) {
            release = -1f
            last = fraction
            return fraction
        }
        if (release < 0f) release = last
        if (fraction <= release || release >= 1f) return fraction
        return release + (1f - release) * finish.transform((fraction - release) / (1f - release))
    }
}

/**
 * Shows [content] with the lift rule: it fades in rising [distance] into place, from below,
 * or from above when [fromTop], and leaves the same way, quicker.
 */
@Composable
fun Lift(
    visible: Boolean,
    modifier: Modifier = Modifier,
    fromTop: Boolean = false,
    distance: Dp = 8.dp,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val px = with(LocalDensity.current) { distance.roundToPx() } * if (fromTop) -1 else 1
    val edge = if (fromTop) Alignment.Top else Alignment.Bottom
    AnimatedVisibility(visible, modifier, enter = Motion.liftIn(px, edge), exit = Motion.liftOut(px, edge), content = content)
}
