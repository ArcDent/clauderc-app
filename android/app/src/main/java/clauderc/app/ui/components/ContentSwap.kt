package clauderc.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import clauderc.app.ui.theme.Motion
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class SwapPace(val shift: Float, val lag: Int, val duration: Int, val touch: Int) {
    Quick(8f, 0, Motion.INK_SWAP_QUICK_MS, Motion.INK_SWAP_QUICK_TOUCH_MS),
    Drawer(12f, Motion.INK_SWAP_DRAWER_LAG_MS, Motion.INK_SWAP_DRAWER_MS, Motion.INK_DRAWER_MS),
}

/** Only the target changes on a tap. The owner replaces the displayed content at zero opacity. */
@Stable
internal class ContentSwap<T : Any>(private val scope: CoroutineScope, private val scale: () -> Float) {
    var target by mutableStateOf<T?>(null); private set
    private var pace by mutableStateOf(SwapPace.Quick)
    var outgoing by mutableStateOf(false); private set
    var blocked by mutableStateOf(false); private set
    val running get() = target != null
    val picking get() = running && pace == SwapPace.Drawer
    var alpha by mutableFloatStateOf(1f); private set
    var shift by mutableFloatStateOf(0f); private set
    val moving by derivedStateOf { outgoing || shift > 0f }
    private var job: Job? = null
    private var pending: (() -> Unit)? = null
    private var instant: T? = null
    private var from = 1f
    private var elapsed = 0f
    private var duration = 0f

    fun swapTo(shown: T?, next: T, timing: SwapPace = SwapPace.Quick, commit: () -> Unit) {
        val back = shown == next
        if (next == target || back && !outgoing) return
        val reversing = outgoing && pending == null
        target = next
        pace = timing
        pending = if (back) null else commit
        val speed = scale()
        if (speed == 0f) return finish()
        if (outgoing && back == reversing) return
        if (!outgoing) {
            from = alpha
            duration = Motion.INK_SWAP_OUT_MS * from
            elapsed = 0f
        }
        outgoing = true
        blocked = true
        job?.cancel()
        val start = elapsed
        val initial = from
        val left = if (back) start else duration - start
        val y = shift
        job = scope.launch(start = UNDISPATCHED) {
            // Deadlines start at the tap, not at the first animation frame. A frame clock may have its own epoch.
            var origin = System.nanoTime()
            val frames = launch(start = UNDISPATCHED) {
                while (true) withFrameNanos { now ->
                    origin = minOf(origin, now)
                    val ms = (now - origin) / (1_000_000f * speed)
                    if (outgoing) {
                        elapsed = (if (back) start - ms else start + ms).coerceIn(0f, duration)
                        if (back) {
                            from = 1f - (1f - initial) * (elapsed / start)
                            shift = y * (elapsed / start)
                        }
                        alpha = from * (1f - Motion.inkEaseIn.transform(elapsed / duration))
                    } else enter(ms - left)
                }
            }
            delay((left * speed).roundToLong())
            if (!back) {
                outgoing = false
                enter(0f)
                pending?.invoke()
                pending = null
                delay((pace.touch * speed).roundToLong())
                blocked = false
                if (pace == SwapPace.Quick) delay(((pace.duration - pace.touch) * speed).roundToLong())
            }
            frames.cancel()
            cancel()
        }
    }

    private fun enter(ms: Float) {
        alpha = Motion.inkEase.transform(((ms - pace.lag) / pace.duration).coerceIn(0f, 1f))
        shift = pace.shift * (1f - alpha)
    }

    fun finish() {
        val change = pending
        if (change != null) instant = target
        cancel()
        change?.invoke()
    }

    // A selection made on stop may only reach the page when its lifecycle starts collecting again.
    @Composable
    fun suppressEntrance(shown: T): Boolean {
        if (instant != shown) return running
        SideEffect { instant = null }
        return true
    }

    fun cancel() {
        job?.cancel()
        pending = null
        target = null
        outgoing = false
        blocked = false
        alpha = 1f
        shift = 0f
    }
}

@Composable
internal fun <T : Any> rememberContentSwap(key: Any? = Unit): ContentSwap<T> {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val state = remember(key) {
        ContentSwap<T>(scope) {
            val scale = scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (Motion.animationsEnabled(context, scale)) scale else 0f
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { state.finish() }
    DisposableEffect(state) { onDispose(state::cancel) }
    return state
}

internal fun Modifier.contentSwap(swap: ContentSwap<*>): Modifier = blockTouches(swap) { swap.blocked }
    .then(if (swap.blocked) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
    .graphicsLayer {
        alpha = swap.alpha
        translationY = swap.shift.dp.toPx()
    }
