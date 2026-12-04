package clauderc.app.ui.components

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.data.UiStyle
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.Motion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The spinner of a page or panel that has nothing else to show yet: 浮墨 draws one brush stroke anew every
 * frame, the others their own [Spinner] enlarged (demo.html `.ink-load` / `.pg-ring` / `.pg-cli`).
 */
@Composable
fun PageSpinner(modifier: Modifier = Modifier, inPanel: Boolean = false) {
    val c = Clauderc.colors
    val label = modifier.semantics { contentDescription = "加载中" }.testTag("pageSpinner")
    when (Clauderc.style) {
        UiStyle.Ink -> BrushSpinner(label.size(if (inPanel) 36.dp else 44.dp), c.fg)
        UiStyle.Plate -> CliSpinner(label, c.fg3, 24.sp)
        else -> SpinningRing(label.size(26.dp), c.fg3, 2.25.dp)
    }
}

/** What [BrushSpinner] shows when the system's animations are off. */
private const val BRUSH_STILL_MILLIS = 1000L

@Composable
private fun BrushSpinner(modifier: Modifier, color: Color) {
    var millis by remember { mutableLongStateOf(BRUSH_STILL_MILLIS) }
    if (Motion.animationsEnabled()) {
        LaunchedEffect(Unit) {
            val start = withInfiniteAnimationFrameMillis { it }
            while (true) withInfiniteAnimationFrameMillis { millis = it - start }
        }
    }
    val path = remember { Path() }
    Canvas(modifier) {
        path.brushStroke(millis, size.minDimension / 24f)
        drawPath(path, color)
    }
}

/**
 * One closed stroke in a 24-unit box: head and tail move at their own pace, and the paper's grain stays put
 * while it turns.
 */
internal fun Path.brushStroke(millis: Long, unit: Float, thick: Float = 1f) {
    val t = millis.toDouble()
    val sweep = Math.toRadians(190 - 115 * cos(t / 2000 * 2 * PI))
    val start = t / 1300 * 2 * PI - sweep / 2
    fun point(k: Int, side: Int, then: (Float, Float) -> Unit) {
        val u = k / BRUSH_STEPS.toDouble()
        val a = start + sweep * u
        val r = 9 + 0.3 * sin(2 * a + t * 0.0009) + 0.12 * sin(3 * a - t * 0.0013) + 0.7 * (u - 0.5)
        var w = thick * (0.32 + 0.85 * sin(PI * min(1.0, u * 0.66 + 0.02))) * (1 + 0.06 * sin(6 * a))
        if (u > 0.92) w *= sqrt(max(0.0, (1 - u) / 0.08)) * 0.8 + 0.2
        then(((12 + (r + side * w) * cos(a)) * unit).toFloat(), ((12 + (r + side * w) * sin(a)) * unit).toFloat())
    }
    rewind()
    point(0, 1) { x, y -> moveTo(x, y) }
    for (k in 1..BRUSH_STEPS) point(k, 1) { x, y -> lineTo(x, y) }
    for (k in BRUSH_STEPS downTo 0) point(k, -1) { x, y -> lineTo(x, y) }
    close()
}

private const val BRUSH_STEPS = 48
