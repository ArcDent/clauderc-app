package clauderc.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.data.AccentChoice
import clauderc.app.data.Appearance
import clauderc.app.data.ThemeMode
import clauderc.app.settings.SettingsScreen
import clauderc.app.ui.components.GlassNavBar
import clauderc.app.ui.components.NavTab
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A pick in 设置 spreads the new theme out from the tapped option over durReveal; outside the circle the old one stays. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeRevealTest {
    @get:Rule val compose = createComposeRule()
    private val motion = ClaudercMotion()
    private lateinit var reveal: ThemeReveal

    private val start = Appearance(ThemeMode.Light, AccentChoice.Blue)

    /** The nav bar's tabs picked, in order. */
    private val picked = mutableListOf<Int>()

    /** The 设置 page over the nav bar, with the pick kept in memory so a change lands in the same frame. */
    private fun app(initial: Appearance = start) {
        compose.setContent {
            var look by remember { mutableStateOf(initial) }
            ClaudercRoot(look) {
                val r = LocalThemeReveal.current!!
                reveal = r
                Box(Modifier.fillMaxSize().background(Clauderc.colors.bg)) {
                    SettingsScreen(
                        look = look,
                        wallpaperAvailable = false,
                        onMode = { m, at -> r.start(at) { look = look.copy(mode = m) } },
                        onAccent = { a, at -> r.start(at) { look = look.copy(accent = a) } },
                    )
                    // Something in the accent colour, far from the swatches.
                    Box(Modifier.padding(4.dp).size(12.dp).background(Clauderc.colors.accent).testTag("accentProbe"))
                    GlassNavBar(
                        tabs = listOf(
                            NavTab("会话", Symbols.Forum, Symbols.ForumFilled),
                            NavTab("git", Symbols.AccountTree, Symbols.AccountTreeFilled),
                            NavTab("设置", Symbols.Settings, Symbols.SettingsFilled),
                        ),
                        selected = 2,
                        onSelect = { picked += it },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    /** Taps [node] with the clock frozen and stops at the frame the circle starts growing from radius 0. */
    private fun tapAndWaitForTheCircle(node: SemanticsNodeInteraction) {
        compose.mainClock.autoAdvance = false
        shot()
        node.performClick()
        var frames = 0
        while (!reveal.radius.isRunning) {
            compose.mainClock.advanceTimeByFrame()
            assertTrue("the circle never started", ++frames < 60)
        }
    }

    private fun bounds(node: SemanticsNodeInteraction): Rect = node.fetchSemanticsNode().boundsInRoot

    private fun shot(): ImageBitmap = compose.onRoot().captureToImage()

    private fun ImageBitmap.at(p: Offset): Int {
        val px = IntArray(1)
        readPixels(px, startX = p.x.toInt(), startY = p.y.toInt(), width = 1, height = 1)
        return px[0]
    }

    /** The screen corner farthest from [c], 9dp in. */
    private fun farCorner(c: Offset, w: Int, h: Int): Offset {
        val i = with(compose.density) { 9.dp.toPx() }
        return listOf(Offset(i, i), Offset(w - i, i), Offset(i, h - i), Offset(w - i, h - i)).maxBy { hypot(it.x - c.x, it.y - c.y) }
    }

    private fun assertClose(message: String, expected: Int, actual: Int) {
        val e = Color(expected)
        val a = Color(actual)
        val ok = listOf(e.red to a.red, e.green to a.green, e.blue to a.blue).all { (x, y) -> abs(x - y) <= 4f / 255 }
        assertTrue("$message: expected ${Integer.toHexString(expected)} got ${Integer.toHexString(actual)}", ok)
    }

    @Test fun darkSpreadsFromTheDarkOption() {
        app()
        val option = compose.onNodeWithText("深色")
        val b = bounds(option)
        val below = Offset(b.center.x, b.bottom + with(compose.density) { 8.dp.toPx() })
        val lightCorner = shot().let { it.at(farCorner(b.center, it.width, it.height)) }
        tapAndWaitForTheCircle(option)

        // Slow at the start: a quarter of the way in, the circle has not reached half its size.
        compose.mainClock.advanceTimeBy(motion.durReveal / 4L, ignoreFrameDuration = true)
        assertTrue("radius ${reveal.radius.value} of ${reveal.farthest()}", reveal.radius.value > 0f && reveal.radius.value <= reveal.farthest() / 2)

        compose.mainClock.advanceTimeBy(motion.durReveal / 4L, ignoreFrameDuration = true)
        var image = shot()
        val corner = farCorner(b.center, image.width, image.height)
        assertClose("next to the option the page is already dark", DarkColors.bg.toArgb(), image.at(below))
        assertClose("the far corner still shows the light page", lightCorner, image.at(corner))

        compose.mainClock.advanceTimeBy(motion.durReveal.toLong())
        image = shot()
        assertClose("the far corner is dark at the end", DarkColors.bg.toArgb(), image.at(corner))
        assertFalse(reveal.running)
    }

    @Test fun accentSpreadsFromTheSwatch() {
        app()
        val green = compose.onNodeWithContentDescription("绿色")
        val swatch = bounds(green)
        // The ring round the picked swatch, a little inside its 38dp box.
        val ring = Offset(swatch.center.x, swatch.center.y - with(compose.density) { 18.25.dp.toPx() })
        val probe = bounds(compose.onNodeWithTag("accentProbe")).center
        tapAndWaitForTheCircle(green)

        val reach = with(compose.density) { 30.dp.toPx() }
        while (reveal.radius.value < reach) compose.mainClock.advanceTimeByFrame()
        var image = shot()
        assertClose("the far accent is still blue", Color(0xFF007AFF).toArgb(), image.at(probe))
        assertClose("the picked swatch already has its ring", LightColors.fg.toArgb(), image.at(ring))

        compose.mainClock.advanceTimeBy(motion.durReveal.toLong())
        image = shot()
        assertClose("the far accent is green at the end", Color(0xFF34C759).toArgb(), image.at(probe))
    }

    /** The old page's picture covers the nav bar while the circle grows: a tap on a tab there switches nothing. */
    @Test fun aTabTappedWhileTheCircleGrowsIsNotPicked() {
        app()
        val tab = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))[0]
        tapAndWaitForTheCircle(compose.onNodeWithText("深色"))
        compose.mainClock.advanceTimeBy(motion.durReveal / 2L, ignoreFrameDuration = true)
        tab.performClick()
        assertTrue("the tap lands mid reveal", reveal.running)
        assertEquals("no tab picked mid reveal", emptyList<Int>(), picked)

        compose.mainClock.advanceTimeBy(motion.durReveal.toLong())
        assertFalse(reveal.running)
        tab.performClick()
        assertEquals("once the reveal ends the tab takes the tap", listOf(0), picked)
    }

}
