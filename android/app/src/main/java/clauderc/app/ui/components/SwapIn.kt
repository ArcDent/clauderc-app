package clauderc.app.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import clauderc.app.data.UiStyle
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.Motion

/** False while a top-level tab slide or grow swap is running so inner content does not double-animate. */
internal val LocalSwapInEnabled = compositionLocalOf { true }

@Stable
class SwapIn internal constructor(initialKey: Any?, shift: Boolean) {
    internal val progressState = mutableFloatStateOf(1f)
    internal var lastKey: Any? = initialKey
    internal var shift: Boolean = shift
    internal var running: Boolean = false
    internal var runId: Int = 0

    /** 0 at the start of an entrance, 1 when settled. Read in draw/layer phase only. */
    val progress: Float get() = progressState.floatValue
}

/** 浮墨's entrance of content that replaced what was there (demo.html .swap-in). */
@Composable
fun rememberSwapIn(key: Any?, shift: Boolean = true, enabled: Boolean = true): SwapIn {
    val state = remember { SwapIn(key, shift) }
    state.shift = shift
    val active = enabled && LocalSwapInEnabled.current && Clauderc.style == UiStyle.Ink && Motion.animationsEnabled()
    if (!active) {
        state.lastKey = key
        if (state.running) {
            state.running = false
            state.progressState.floatValue = 1f
        }
    } else if (key != state.lastKey) {
        state.lastKey = key
        if (!state.running) {
            state.running = true
            state.progressState.floatValue = 0f
            state.runId++
        }
    }
    LaunchedEffect(state, state.runId, active) {
        if (!active || !state.running) return@LaunchedEffect
        try {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = tween(Motion.INK_SWAP_IN_MS, easing = Motion.inkEase),
            ) { v, _ ->
                state.progressState.floatValue = v
            }
        } finally {
            state.progressState.floatValue = 1f
            state.running = false
        }
    }
    return state
}

private class LoadGate {
    var sawLoading = false
    var revealed = false
}

/** Fade-only entrance when a page leaves its loading spinner for the first time. */
@Composable
internal fun rememberLoadReveal(loading: Boolean, ready: Boolean, enabled: Boolean = true): SwapIn {
    val gate = remember { LoadGate() }
    if (!gate.revealed) {
        if (loading) {
            gate.sawLoading = true
        } else if (ready) {
            gate.revealed = true
        }
    }
    return rememberSwapIn(
        key = gate.revealed,
        shift = false,
        enabled = enabled && gate.sawLoading,
    )
}

fun Modifier.swapIn(state: SwapIn): Modifier = graphicsLayer {
    val p = state.progress
    if (p < 1f) {
        alpha = p
        if (state.shift) translationY = 12.dp.toPx() * (1f - p)
    }
}
