package clauderc.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InkAccentTest {
    @Test fun onlyWaitingUsesTheAccent() {
        for (dark in listOf(true, false)) {
            val c = palette(dark)
            assertEquals(Color.White, c.onAccent)
            assertEquals("text has two greys at most", c.fg2, c.fg3)
            assertTrue(kotlin.math.abs(c.faint.luminance() - c.bg.luminance()) < kotlin.math.abs(c.fg2.luminance() - c.bg.luminance()))
            assertFalse(c.accent in listOf(c.lane1, c.lane2, c.lane3))
        }
    }
}
