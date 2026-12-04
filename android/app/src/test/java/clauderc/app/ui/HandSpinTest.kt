package clauderc.app.ui

import androidx.compose.ui.geometry.Offset
import clauderc.app.ui.components.HandSpin
import clauderc.app.ui.components.HandSpinShape
import clauderc.app.ui.components.SpinKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HandSpinTest {
    @Test fun frameStartsAtTheFirstWholeMillisecondPastEachBoundary() {
        assertEquals(listOf(0, 0, 1, 1, 2), listOf(82L, 83L, 84L, 166L, 167L).map(HandSpin::frame))
    }

    // Expected values come from running the mockup's hsh, vn, drawC and drawD under Node.
    @Test fun hashMatchesJavaScriptIntMultiplicationAndUnsignedShift() {
        assertEquals(-0.020792557f, HandSpin.hash(0, 0), 1e-6f)
        assertEquals(0.182842409f, HandSpin.hash(1, 0), 1e-6f)
        assertEquals(0.379073346f, HandSpin.hash(-7, 19), 1e-6f)
        assertEquals(-0.721237891f, HandSpin.hash(123, -456), 1e-6f)
        assertEquals(-0.141698443f, HandSpin.hash(Int.MIN_VALUE, Int.MAX_VALUE), 1e-6f)
    }

    @Test fun noiseMatchesJavaScriptAcrossNegativePeriods() {
        assertEquals(0.806246941f, HandSpin.noise(1.25f, 6, 9), 1e-6f)
        assertEquals(0.412704722f, HandSpin.noise(-0.25f, 6, 9), 1e-6f)
        assertEquals(0.412704722f, HandSpin.noise(-12.25f, 6, 9), 1e-6f)
        assertEquals(-0.108074350f, HandSpin.noise(2.5f, 3, -17), 1e-6f)
    }

    @Test fun fourteenDpMatchesTheInterpolatedMockup() {
        val blob = HandSpin.shapes(SpinKind.Dots, 14, 5)[1] as HandSpinShape.Blob
        assertEquals(9.414216f, blob.points[4].y, 1e-5f)
        val ray = HandSpin.shapes(SpinKind.Burst, 14, 5).single { it.accent } as HandSpinShape.Ribbon
        assertEquals(20.336683f, ray.points.last().x, 1e-5f)
        assertEquals(14.059647f, ray.points.last().y, 1e-5f)
        assertEquals(1.535382f, ray.widths.last(), 1e-6f)
    }

    @Test fun smallShapesRepeatAndFitIncludingTheRoundTips() {
        fun inside(p: Offset, halfWidth: Float = 0f) {
            assertTrue("point $p with half width $halfWidth", p.x in halfWidth..24f - halfWidth && p.y in halfWidth..24f - halfWidth)
        }
        for (size in listOf(12, 14, 16, 18, 24)) for (frame in 0..28) {
            val dots = HandSpin.shapes(SpinKind.Dots, size, frame)
            assertEquals(dots, HandSpin.shapes(SpinKind.Dots, size, frame))
            assertEquals(listOf(false, true, false), dots.map { it.accent })
            for (dot in dots) {
                val points = (dot as HandSpinShape.Blob).points
                assertEquals(16, points.size)
                points.forEach { inside(it) }
            }
            val burst = HandSpin.shapes(SpinKind.Burst, size, frame)
            assertEquals(burst, HandSpin.shapes(SpinKind.Burst, size, frame))
            assertEquals(7, burst.size)
            assertEquals(1, burst.count { it.accent })
            for (ray in burst) {
                ray as HandSpinShape.Ribbon
                assertEquals(1f, ray.opacity, 0f)
                assertEquals(10, ray.points.size)
                assertEquals(10, ray.widths.size)
                ray.points.forEachIndexed { i, point -> inside(point, ray.widths[i]) }
            }
        }
    }
}
