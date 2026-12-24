package clauderc.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.LocalLoopClock
import clauderc.app.ui.theme.Motion

/** The mockup's status symbols: dot, spinning ring, hollow ring, dash. */
enum class Glyph { Need, Work, Idle, Stop, On }

/** A session's or relay's status: the accent dot, a spinning ring, a hollow ring, a dash, or the green online dot. */
@Composable
fun StatusGlyph(glyph: Glyph, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    val label = when (glyph) {
        Glyph.Need -> "待确认"
        Glyph.Work -> "工作中"
        Glyph.Idle -> "空闲"
        Glyph.Stop -> "已停止"
        Glyph.On -> "在线"
    }
    val base = modifier.size(10.dp).semantics { contentDescription = label }
    when (glyph) {
        // Waiting is the one orange thing on 浮墨's pages, so it needs no pulse to be found.
        Glyph.Need -> WaitDot(base)
        Glyph.Work -> {
            Box(base) {
                Canvas(Modifier.matchParentSize()) {
                    val w = 1.5.dp.toPx()
                    drawCircle(c.surface2, radius = (size.minDimension - w) / 2, style = Stroke(w))
                }
                SpinningRing(Modifier.matchParentSize(), c.fg, sweep = 90f)
            }
        }
        Glyph.Idle -> Canvas(base) {
            val w = 1.5.dp.toPx()
            drawCircle(c.faint, radius = 4.dp.toPx() - w / 2, style = Stroke(w))
        }
        Glyph.Stop -> Canvas(base) {
            val sz = Size(9.dp.toPx(), 1.5.dp.toPx())
            drawRoundRect(c.faint, Offset((size.width - sz.width) / 2, (size.height - sz.height) / 2), sz, CornerRadius(1.dp.toPx()))
        }
        Glyph.On -> Canvas(base) {
            val onlineColor = if (c.ok.alpha > 0f) c.ok else c.fg
            drawCircle(onlineColor, radius = 3.5.dp.toPx())
        }
    }
}

/**
 * 浮墨's dot of a session waiting for the user, 8dp and still. Where the picked accent is too close to the
 * page it gets a thin ring in the main colour (demo.html [data-accring]).
 */
@Composable
fun WaitDot(modifier: Modifier = Modifier.size(8.dp)) {
    val c = Clauderc.colors
    Canvas(modifier) {
        drawCircle(c.accent, radius = 4.dp.toPx())
        if (c.ringedAccent) drawCircle(c.fg, radius = 4.625.dp.toPx(), style = Stroke(1.25.dp.toPx()))
    }
}

/** The dot of an online machine; an offline one is an empty circle on 浮墨. */
@Composable
internal fun OnlineDot(online: Boolean) {
    val c = Clauderc.colors
    if (!online) Box(Modifier.size(7.dp).border(1.5.dp, c.faint, CircleShape))
    else Box(Modifier.size(7.dp).clip(CircleShape).background(if (online) c.ok else c.fg3))
}

/** Small loading indicator. Only the ink style selects a hand-drawn shape. */
@Composable
fun Spinner(
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    color: Color = LocalContentColor.current,
    kind: SpinKind = SpinKind.Dots,
) {
    val label = modifier.semantics { contentDescription = "加载中" }
    if (kind != SpinKind.Ring) HandSpinner(label, size, color, kind) else SpinningRing(label.size(size), color)
}

@Composable
internal fun SpinningRing(modifier: Modifier, color: Color, stroke: Dp = 1.5.dp, sweep: Float = 270f) {
    val clock = LocalLoopClock.current
    clock.Use()
    Canvas(modifier.graphicsLayer { rotationZ = (clock.millis % Motion.SPIN_MILLIS) * 360f / Motion.SPIN_MILLIS }) {
        val w = stroke.toPx()
        val box = Size(size.width - w, size.height - w)
        drawArc(
            color = color,
            startAngle = 45f,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = Offset(w / 2, w / 2),
            size = box,
            style = Stroke(w),
        )
    }
}

/**
 * A ring that grows in after a name while that name is being changed, and shrinks away once it is
 * (demo.html `.mode-spin`).
 */
@Composable
fun BusyRing(on: Boolean, size: Dp, gap: Dp, color: Color) {
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val ease = m.easeEmph
    val grow by animateFloatAsState(if (on) 1f else 0f, if (animated) tween(m.durM, easing = ease) else snap(), label = "busyGrow")
    val fade by animateFloatAsState(if (on) 1f else 0f, if (animated) tween(m.durS, easing = ease) else snap(), label = "busyFade")
    if (grow <= 0.01f && !on) return
    val shown = grow.coerceIn(0f, 1f)
    Box(
        Modifier
            .padding(start = gap * shown)
            .width(size * shown)
            .height(size)
            .graphicsLayer {
                alpha = fade
                scaleX = 0.5f + 0.5f * shown
                scaleY = scaleX
            }
            .then(if (on) Modifier.semantics { contentDescription = "正在切换" }.testTag("busyRing") else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val clock = LocalLoopClock.current
        clock.Use()
        val path = remember { Path() }
        val thick = 0.875f * 24f / size.value / 1.17f
        Canvas(Modifier.requiredSize(size)) {
            path.brushStroke(clock.millis, size.toPx() / 24f, thick)
            drawPath(path, color)
        }
    }
}
