package clauderc.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.LocalLoopClock
import clauderc.app.ui.theme.Motion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

enum class SpinKind { Dots, Burst, Ring }

internal sealed interface HandSpinShape {
    val accent: Boolean
    val opacity: Float

    data class Blob(val points: List<Offset>, override val accent: Boolean) : HandSpinShape {
        override val opacity = 1f
    }

    data class Ribbon(
        val points: List<Offset>,
        val widths: List<Float>,
        override val accent: Boolean,
        override val opacity: Float = 1f,
    ) : HandSpinShape
}

/** Small drawC and drawD from design/ui-mockup/sketch-load/index.html, in its 24-unit view box. */
internal object HandSpin {
    const val BOIL_MILLIS = 1000.0 / 12.0
    private const val TAU = 2 * PI
    private const val HAS_ACCENT = true

    // Motion and noise both use the start of the same 1/12-second frame.
    fun frame(millis: Long): Int = floor(millis / BOIL_MILLIS).toInt()

    fun hash(i: Int, seed: Int): Float {
        var x = ((i xor 0x9e3779b9.toInt()) * 0x85ebca6b.toInt()) xor ((seed + 0x632be5ab) * 0xc2b2ae35.toInt())
        x = (x xor (x ushr 15)) * 0x2c1b3c6d.toInt()
        x = (x xor (x ushr 12)) * 0x297a2d39.toInt()
        x = x xor (x ushr 15)
        return (x.toUInt().toDouble() / 4294967295.0 * 2 - 1).toFloat()
    }

    fun noise(x: Float, period: Int, seed: Int): Float {
        val i = floor(x).toInt()
        val fr = x - i
        val k = fr * fr * (3 - 2 * fr)
        val a = hash(i.mod(period), seed)
        val b = hash((i + 1).mod(period), seed)
        return a + (b - a) * k
    }

    fun shapes(kind: SpinKind, sizeDp: Int, frame: Int): List<HandSpinShape> {
        val t = frame * BOIL_MILLIS
        return when (kind) {
            SpinKind.Dots -> dots(t, frame, bySize(sizeDp, 3.1, 2.9, 2.9, 2.7))
            SpinKind.Burst -> burst(frame, bySize(sizeDp, 1.55, 1.4, 1.35, 1.2))
            SpinKind.Ring -> emptyList()
        }
    }

    private fun bySize(dp: Int, at12: Double, at16: Double, at18: Double, at24: Double) = when {
        dp <= 12 -> at12
        dp <= 16 -> at12 + (at16 - at12) * (dp - 12) / 4
        dp <= 18 -> at16 + (at18 - at16) * (dp - 16) / 2
        dp < 24 -> at18 + (at24 - at18) * (dp - 18) / 6
        else -> at24
    }

    private fun dots(t: Double, seed: Int, r: Double) = List(3) { i ->
        val cx = 12 + (i - 1) * 7
        val phase = ((t / 1050 - i * 0.12) % 1 + 1) % 1
        val jump = 0.44
        var lift = 0.0
        var sx = 1.0
        var sy = 1.0
        when {
            phase < jump -> {
                val q = phase / jump
                val v = abs(1 - 2 * q)
                lift = 4 * q * (1 - q)
                sx -= 0.12 * v
                sy += 0.26 * v
            }
            phase < jump + 0.12 -> {
                val s = sin(PI * (phase - jump) / 0.12)
                sx += 0.3 * s
                sy -= 0.34 * s
            }
            phase > 0.9 -> {
                val s = sin(PI * (phase - 0.9) / 0.1)
                sx += 0.12 * s
                sy -= 0.14 * s
            }
        }
        val cy = 15.2 - 6.2 * lift - r * sy
        val points = List(16) { k ->
            val a = k / 16.0 * TAU
            val rr = r * (1 + 0.07 * noise(k / 16f * 6, 6, seed + i * 31))
            Offset((cx + rr * sx * cos(a)).toFloat(), (cy + rr * sy * sin(a)).toFloat())
        }
        HandSpinShape.Blob(points, accent = i == 1)
    }

    private fun burst(seed: Int, w: Double): List<HandSpinShape.Ribbon> {
        val n = 7
        // One ray every two frames. Using the frame index avoids lighting two tips at the wrap.
        val pos = seed / 2.0
        return List(n) { i ->
            val d = ((pos - i) % n + n) % n
            val g = maxOf(0.0, 1 - d / 2.4)
            val angle = -PI / 2 + i * TAU / n + 0.07 * hash(i, 7) + 0.035 * hash(i, seed)
            val ca = cos(angle)
            val sa = sin(angle)
            val len = 5.0 * (0.92 + 0.1 * hash(i, 13)) * (1 + 0.32 * g)
            val bend = 0.35 * hash(i, 21)
            val widths = ArrayList<Float>(10)
            val points = List(10) { k ->
                val u = k / 9.0
                val rr = 2.7 + len * u
                val off = bend * sin(PI * u)
                widths += (w * (0.2 + 0.8 * u.pow(0.6)) * (1 + 0.1 * noise((u * 6).toFloat(), 6, seed + i * 17))).toFloat()
                Offset((12 + rr * ca - off * sa).toFloat(), (12 + rr * sa + off * ca).toFloat())
            }
            val opacity = if (HAS_ACCENT) 1f else (0.32 + 0.68 * g).toFloat()
            HandSpinShape.Ribbon(points, widths, accent = d < 1, opacity = opacity)
        }
    }
}

/** Keep the finished paths in view-box units so a parent redraw can replay the same frame. */
internal class HandSpinPaths(private val kind: SpinKind, size: Dp) {
    class Mark(val path: Path, val accent: Boolean, val opacity: Float, val outlined: Boolean)

    private val sizeDp = size.value.roundToInt()
    private var cachedFrame: Int? = null
    private var marks = emptyList<Mark>()

    fun forFrame(frame: Int): List<Mark> {
        if (frame == cachedFrame) return marks
        marks = HandSpin.shapes(kind, sizeDp, frame).mapIndexed { i, shape ->
            val path = marks.getOrNull(i)?.path ?: Path()
            path.rewind()
            when (shape) {
                is HandSpinShape.Blob -> path.blob(shape.points)
                is HandSpinShape.Ribbon -> path.ribbon(shape)
            }
            Mark(path, shape.accent, shape.opacity, sizeDp == 24 && shape is HandSpinShape.Blob && shape.accent)
        }
        cachedFrame = frame
        return marks
    }
}

private val middleDotOutline = Stroke(width = 0.7f)

@Composable
internal fun HandSpinner(modifier: Modifier, size: Dp, color: Color, kind: SpinKind) {
    val frame = if (Motion.animationsEnabled()) {
        val clock = LocalLoopClock.current
        clock.Use()
        remember(clock) { derivedStateOf(structuralEqualityPolicy()) { HandSpin.frame(clock.millis) } }
    } else null
    val accent = Clauderc.colors.accent
    val paths = remember(kind, size) { HandSpinPaths(kind, size) }
    Canvas(modifier.size(size)) {
        val marks = paths.forFrame(frame?.value ?: 12)
        scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
            for (mark in marks) {
                drawPath(mark.path, if (mark.accent) accent else color, alpha = mark.opacity)
                if (mark.outlined) drawPath(mark.path, color, style = middleDotOutline)
            }
        }
    }
}

private fun Path.blob(points: List<Offset>) {
    val n = points.size
    moveTo(points[0].x, points[0].y)
    for (i in points.indices) {
        val p0 = points[(i + n - 1) % n]
        val p1 = points[i]
        val p2 = points[(i + 1) % n]
        val p3 = points[(i + 2) % n]
        val c1 = p1 + (p2 - p0) / 6f
        val c2 = p2 - (p3 - p1) / 6f
        cubicTo(c1.x, c1.y, c2.x, c2.y, p2.x, p2.y)
    }
    close()
}

private fun Path.ribbon(shape: HandSpinShape.Ribbon) {
    val (points, widths) = shape
    val last = points.lastIndex
    val normals = List(points.size) { i ->
        val tangent = points[minOf(i + 1, last)] - points[maxOf(i - 1, 0)]
        Offset(-tangent.y, tangent.x) * (widths[i] / tangent.getDistance())
    }
    for (i in points.indices) {
        val left = points[i] + normals[i]
        if (i == 0) moveTo(left.x, left.y) else lineTo(left.x, left.y)
    }
    val angle = atan2(normals[last].y, normals[last].x) * (180 / PI).toFloat()
    arcTo(Rect(points[last], widths[last]), angle, -180f, false)
    for (i in last - 1 downTo 0) {
        val right = points[i] - normals[i]
        lineTo(right.x, right.y)
    }
    close()
}
