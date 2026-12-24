package clauderc.app.ui.components

import androidx.compose.runtime.BroadcastFrameClock
import clauderc.app.ui.theme.Motion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ContentSwapTest {
    private val frames = BroadcastFrameClock()
    private var shown = "A"
    private val commits = mutableListOf<String>()
    private val scope = TestScope(frames)
    private val swap = ContentSwap<String>(scope) { 1f }

    private fun tick(ms: Long) = with(scope) {
        advanceTimeBy(ms)
        runCurrent()
        frames.sendFrame(currentTime * 1_000_000)
        runCurrent()
    }

    private fun pick(next: String, pace: SwapPace = SwapPace.Quick) {
        swap.swapTo(shown, next, pace) { shown = next; commits += next }
        tick(0)
    }

    @Test fun retargetKeepsTheOriginalDeadlineAndUnlocksBeforeTheEntranceEnds() = scope.runTest {
        pick("B")
        assertTrue(swap.blocked)
        tick(45)
        val half = 1f - Motion.inkEaseIn.transform(0.5f)
        assertEquals(half, swap.alpha, 0.001f)
        pick("B")
        pick("C")
        assertEquals(half, swap.alpha, 0.001f)
        tick(44)
        assertEquals("A", shown)
        tick(1)
        assertEquals(listOf("C"), commits)
        assertEquals(0f, swap.alpha)
        assertEquals(8f, swap.shift)
        tick(89)
        assertTrue(swap.blocked)
        tick(1)
        assertFalse(swap.blocked)
        assertEquals(Motion.inkEase.transform(90f / 210), swap.alpha, 0.001f)
        tick(120)
        assertFalse(swap.running)
        assertEquals(0f, swap.shift)
    }

    @Test fun reversingRetracesTheFadeAndInterruptingAnEntranceKeepsItsOffset() = scope.runTest {
        pick("B")
        tick(45)
        val before = swap.alpha
        pick("A")
        assertEquals(before, swap.alpha)
        tick(20)
        assertEquals(1f - Motion.inkEaseIn.transform(25f / 90), swap.alpha, 0.001f)
        tick(25)
        assertFalse(swap.running)
        assertTrue(commits.isEmpty())
        pick("B")
        tick(111)
        val alpha = swap.alpha
        val y = swap.shift
        pick("C")
        assertEquals(alpha, swap.alpha)
        tick(10)
        assertEquals(y, swap.shift)
        tick((90 * alpha).toInt() - 11L)
        assertEquals("B", shown)
        tick(2)
        assertEquals("C", shown)
        swap.cancel()
    }

    @Test fun aDrawerPickShowsTheListLaterAndUnlocksWithTheDrawer() = scope.runTest {
        pick("B", SwapPace.Drawer)
        tick(90)
        assertEquals("B", shown)
        tick(40)
        assertEquals(0f, swap.alpha)
        assertEquals(12f, swap.shift)
        tick(120)
        assertEquals(Motion.inkEase.transform(0.5f), swap.alpha, 0.001f)
        tick(120)
        assertEquals(1f, swap.alpha)
        tick(59)
        assertTrue(swap.blocked)
        tick(1)
        assertFalse(swap.blocked)
    }
}
