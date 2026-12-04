package clauderc.app.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import clauderc.app.ui.components.HandSpin
import clauderc.app.ui.components.HandSpinPaths
import clauderc.app.ui.components.SpinKind
import clauderc.app.ui.theme.LocalLoopClock
import clauderc.app.ui.theme.LoopClock
import org.junit.Assert.assertEquals
import clauderc.app.ui.components.StatusGlyph
import clauderc.app.ui.components.Glyph
import clauderc.app.ui.components.CliGlyphs
import clauderc.app.data.UiStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.theme.ClaudercTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlyphsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun spinnerKeepsTurningAtMostEveryOtherFrame() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Tile) {
                Box(Modifier.testTag("spin").size(48.dp).background(Color.White), contentAlignment = Alignment.Center) {
                    Spinner(size = 40.dp, color = Color.Black)
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        fun shot() = compose.onNodeWithTag("spin").captureToImage().asAndroidBitmap()
        val start = shot()
        // About a quarter of the 0.9s turn.
        compose.mainClock.advanceTimeBy(225)
        val quarter = shot()
        assertFalse("the ring did not turn", start.sameAs(quarter))
        // The loop steps at most every 33ms, so over 12 frames of 16ms the ring moves at most 6 times.
        var last = quarter
        var moves = 0
        repeat(12) {
            compose.mainClock.advanceTimeByFrame()
            val now = shot()
            if (!now.sameAs(last)) moves++
            last = now
        }
        assertTrue("the ring moved $moves times in 12 frames", moves in 2..6)
    }

    @Test fun inkDotsChangeOnlyWhenTheHandDrawnFrameChanges() {
        compose.mainClock.autoAdvance = false
        lateinit var clock: LoopClock
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                clock = LocalLoopClock.current
                Spinner(Modifier.testTag("dots"), size = 24.dp, color = Color.Black)
            }
        }
        fun shot() = compose.onNodeWithTag("dots").captureToImage().asAndroidBitmap()
        var last = shot()
        var tick = clock.millis
        var holds = 0
        repeat(7) {
            compose.mainClock.advanceTimeUntil(300) { clock.millis != tick }
            val next = shot()
            val sameFrame = HandSpin.frame(tick) == HandSpin.frame(clock.millis)
            assertEquals("ticks $tick and ${clock.millis}", sameFrame, last.sameAs(next))
            if (sameFrame) holds++
            tick = clock.millis
            last = next
        }
        assertTrue("expected both repeated and new drawings", holds in 1..6)
    }

    @Test fun inkWithAnimationsOffShowsFrameTwelve() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        val setting = Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = Settings.Global.getFloat(resolver, setting, 1f)
        compose.mainClock.autoAdvance = false
        lateinit var clock: LoopClock
        var restart by mutableStateOf(false)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                clock = LocalLoopClock.current
                key(restart) { Spinner(Modifier.testTag("dots"), size = 24.dp, color = Color.Black) }
            }
        }
        fun shot() = compose.onNodeWithTag("dots").captureToImage().asAndroidBitmap()
        compose.mainClock.advanceTimeUntil(1500) { HandSpin.frame(clock.millis) == 12 }
        val twelve = shot()
        compose.mainClock.advanceTimeBy(160)
        assertFalse(twelve.sameAs(shot()))
        try {
            Settings.Global.putFloat(resolver, setting, 0f)
            restart = true
            compose.mainClock.advanceTimeBy(64)
            assertTrue(twelve.sameAs(shot()))
            compose.mainClock.advanceTimeBy(1000)
            assertTrue(twelve.sameAs(shot()))
        } finally {
            Settings.Global.putFloat(resolver, setting, previous)
        }
    }

    @Test fun inkMiddleDotFollowsTheCustomAccent() {
        compose.mainClock.autoAdvance = false
        var accent by mutableStateOf(Color.Blue)
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink, accent = accent) {
                Spinner(Modifier.testTag("dots"), size = 24.dp, color = Color.Black)
            }
        }
        fun checkColors() {
            val image = compose.onNodeWithTag("dots").captureToImage().asAndroidBitmap()
            for ((cx, color) in listOf(5 to Color.Black, 12 to accent, 19 to Color.Black)) {
                val x = cx * image.width / 24
                assertTrue("dot at $cx has $color", (0 until image.height).any { image.getPixel(x, it) == color.toArgb() })
            }
        }
        checkColors()
        accent = Color.Magenta
        compose.mainClock.advanceTimeByFrame()
        checkColors()
    }

    @Test fun redrawingTheSameHandSpinFrameDoesNotRebuildItsPaths() {
        for (kind in listOf(SpinKind.Dots, SpinKind.Burst)) {
            val cache = HandSpinPaths(kind, 14.dp)
            val first = cache.forFrame(5)
            // Android changes a path's generation ID when its geometry is rewritten.
            fun generations(marks: List<HandSpinPaths.Mark>) = marks.map { it.path.asAndroidPath().generationId }
            val original = generations(first)
            val redraw = cache.forFrame(5)
            assertSame(first, redraw)
            assertEquals(original, generations(redraw))
            assertNotEquals(original, generations(cache.forFrame(6)))
        }
    }

    @Test fun onlyThe24DpMiddleDotHasAForegroundOutlineAroundItsAccentFill() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink, accent = Color.Magenta) {
                // Magnify the 0.7-unit outline enough to sample its solid color.
                CompositionLocalProvider(LocalDensity provides Density(4f)) {
                    Row {
                        for (dp in listOf(18, 24)) {
                            Spinner(Modifier.testTag("dots$dp").background(Color.White), size = dp.dp, color = Color.Blue)
                        }
                    }
                }
            }
        }
        for (dp in listOf(18, 24)) {
            val image = compose.onNodeWithTag("dots$dp").captureToImage().asAndroidBitmap()
            val column = (0 until image.height).map { image.getPixel(image.width / 2, it) }
            val fill = column.indexOf(Color.Magenta.toArgb())
            assertTrue("the center of the dot keeps its accent", fill >= 0)
            assertEquals(dp == 24, Color.Blue.toArgb() in column.take(fill))
            assertEquals(dp == 24, Color.Blue.toArgb() in column.drop(column.lastIndexOf(Color.Magenta.toArgb()) + 1))
        }
    }

    @Test fun fourteenDpUsesTheSameShapeWhenLowDensityRoundsItToElevenPixels() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Ink) {
                Row {
                    for ((tag, density) in listOf("rounded" to 0.75f, "exact" to 11f / 14f)) {
                        CompositionLocalProvider(LocalDensity provides Density(density)) {
                            Spinner(Modifier.testTag(tag).background(Color.White), size = 14.dp, color = Color.Black)
                        }
                    }
                }
            }
        }
        fun image(tag: String) = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val rounded = image("rounded")
        val exact = image("exact")
        assertEquals(11, rounded.width)
        assertEquals(11, exact.width)
        assertTrue("both should draw the 14dp midpoint at the same pixel scale", rounded.sameAs(exact))
    }

    /** 印版's star steps through Claude Code's ten frames every 1.2s and comes back to the dot. */
    @Test fun plateStarStepsLikeClaudeCode() {
        val frames = (0 until 10).map { CliGlyphs.star(it * 120L + 60) }
        assertEquals(listOf("·", "✢", "✳", "✶", "✻", "✽", "✻", "✶", "✳", "✢"), frames)
        assertEquals("·", CliGlyphs.star(1_200))
        assertEquals("✢", CliGlyphs.star(1_200 + 120))
    }

    /** 印版's spinner turns the braille dots in ten steps of 80ms. */
    @Test fun plateSpinnerTurnsBrailleDots() {
        val frames = (0 until 10).map { CliGlyphs.braille(it * 80L) }
        assertEquals(listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"), frames)
        assertEquals("⠋", CliGlyphs.braille(800))
        assertEquals("⠋", CliGlyphs.braille(879))
        assertEquals("⠙", CliGlyphs.braille(880))
    }

    /** 印版's 「等你」 dot is full for 61% of each 1.2s and faint for the rest. */
    @Test fun plateNeedDotBlinks() {
        assertEquals(1f, CliGlyphs.blink(0), 0f)
        assertEquals(1f, CliGlyphs.blink(731), 0f)
        assertEquals(0.25f, CliGlyphs.blink(732), 0f)
        assertEquals(0.25f, CliGlyphs.blink(1_199), 0f)
        assertEquals(1f, CliGlyphs.blink(1_200), 0f)
    }

    /** The star redraws its own canvas when the frame changes, and only then. */
    @Test fun plateStarRedrawsOnItsSteps() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ClaudercTheme(darkTheme = false, style = UiStyle.Plate) {
                Box(Modifier.testTag("star").size(48.dp).background(Color.White), contentAlignment = Alignment.Center) { StatusGlyph(Glyph.Work) }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        fun shot() = compose.onNodeWithTag("star").captureToImage().asAndroidBitmap()
        val first = shot()
        fun ink(b: android.graphics.Bitmap) = (0 until b.height).sumOf { y -> (0 until b.width).count { x -> b.getPixel(x, y) != android.graphics.Color.WHITE } }
        assertTrue("the first frame draws something", ink(first) > 0)
        // The loop clock steps about every 49ms here, so 250ms surely crosses the first 120ms step.
        compose.mainClock.advanceTimeBy(250)
        val next = shot()
        assertFalse("the star did not change past its first 120ms step (${ink(first)} -> ${ink(next)} inked pixels)", first.sameAs(next))
    }
}
