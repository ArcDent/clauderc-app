package clauderc.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.AccentChoice
import clauderc.app.data.UiStyle
import clauderc.app.ui.components.WaitDot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** 浮墨 keeps its accent for the sessions waiting for the user, and keeps that readable on any picked accent. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkAccentTest {
    @get:Rule val compose = createComposeRule()

    private val yellow = Color(0xFF000000 or AccentChoice.Yellow.rgb!!)
    private val black = Color(0xFF111111)

    @Test fun theDefaultAccentIsClearEnoughOnBothPages() {
        for (dark in listOf(true, false)) {
            val c = palette(UiStyle.Ink, dark)
            assertFalse("no ring, dark=$dark", c.ringedAccent)
            assertEquals("number, dark=$dark", Color.White, c.onAccent)
        }
    }

    @Test fun yellowTakesABlackNumberAndOnTheLightPageARing() {
        val night = palette(UiStyle.Ink, dark = true, accent = yellow)
        val day = palette(UiStyle.Ink, dark = false, accent = yellow)
        assertEquals(black, night.onAccent)
        assertEquals(black, day.onAccent)
        assertFalse(night.ringedAccent)
        assertTrue(day.ringedAccent)
    }

    @Test fun everyPickableAccentCarriesAReadableNumber() {
        for (choice in AccentChoice.entries) for (dark in listOf(true, false)) {
            val c = palette(UiStyle.Ink, dark, choice.rgb?.let { Color(0xFF000000 or it) })
            assertTrue("$choice dark=$dark ${contrast(c.accent, c.onAccent)}", contrast(c.accent, c.onAccent) >= 3f)
        }
    }

    @Test fun onlyWaitingUsesTheAccent() {
        for (dark in listOf(true, false)) {
            val c = palette(UiStyle.Ink, dark, accent = yellow)
            assertEquals(c.fg, c.action)
            assertEquals("text has two greys at most", c.fg2, c.fg3)
            assertTrue("the drawn grey is weaker than the read one", contrast(c.faint, c.bg) < contrast(c.fg2, c.bg))
            assertFalse(yellow in listOf(c.lane1, c.lane2, c.lane3))
            assertEquals(yellow, palette(UiStyle.Tile, dark, accent = yellow).action)
        }
    }

    @Test fun theRingIsDrawnAroundTheDot() {
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink, accent = yellow) {
                Box(Modifier.testTag("dot").background(Clauderc.colors.bg).size(16.dp), contentAlignment = Alignment.Center) { WaitDot() }
            }
        }
        val image = compose.onNodeWithTag("dot").captureToImage().asAndroidBitmap()
        val row = (0 until image.width).map { image.getPixel(it, image.height / 2) }
        assertEquals(yellow.toArgb(), row[image.width / 2])
        val fg = InkLightColors.fg.toArgb()
        assertTrue("ring left and right of the fill", row.indexOf(fg) in 0 until row.indexOf(yellow.toArgb()) && row.lastIndexOf(fg) > row.lastIndexOf(yellow.toArgb()))
    }
}
