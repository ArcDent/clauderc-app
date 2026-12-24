package clauderc.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

// Values copied from design/ui-mockup/index.html (synced with design/ui-mockup/demo.html).
// Each property maps to one CSS variable: --c-surface-2 -> surface2 and so on.
// ThemeTokensTest parses index.html and fails when the two drift apart.

@Immutable
data class ClaudercColors(
    val bg: Color,
    val sheet: Color,
    val card: Color,
    val session: Color,
    val surface: Color,
    val surface2: Color,
    val line: Color,
    val fg: Color,
    val fg2: Color,
    val fg3: Color,
    val accent: Color,
    val onAccent: Color,
    val danger: Color,
    val addBg: Color,
    val addFg: Color,
    val delBg: Color,
    val delFg: Color,
    val inverse: Color,
    val onInverse: Color,
    val scrim: Color,
    val camera: Color,
    val onCamera: Color,
    val lane1: Color,
    val lane2: Color,
    val lane3: Color,
    val shadow: Color,
    /** Positive/connected status indicator (--k-ok). */
    val ok: Color,
    /** Fill of floating pills and orbs (--k-float). */
    val float: Color,
    /** Hairline around cards and floating surfaces (--k-edgec). */
    val edge: Color,
    /** Grey of what is drawn but never read, such as arrows and empty circles; text never uses it (--k-deco). */
    val faint: Color,
    val isDark: Boolean,
) {
    /** The accent is too close to the page to be seen as a small dot, so the dot gets a ring in the main colour. */
    val ringedAccent: Boolean get() = contrast(accent, bg) < 3f

    /** Lane colors of the git timeline cycle through --c-lane-1..3. */
    fun lane(index: Int): Color = when (index.mod(3)) {
        0 -> lane1
        1 -> lane2
        else -> lane3
    }
}

/** WCAG contrast of two opaque colours, 1 to 21. */
fun contrast(a: Color, b: Color): Float {
    val x = a.luminance()
    val y = b.luminance()
    return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
}

private fun hex(rgb: Long) = Color(0xFF000000 or rgb)
private fun rgba(r: Int, g: Int, b: Int, a: Float) = Color(r, g, b, (a * 255).roundToInt())

/** Near-black floating pills and orbs on warm stone. The accent marks only what waits for the user. */
val LightColors = ClaudercColors(
    bg = hex(0xF5F4F0),
    sheet = hex(0xFFFFFF),
    card = hex(0xFFFFFF),
    session = hex(0xFFFFFF),
    surface = hex(0xFFFFFF),
    surface2 = hex(0xECEAE4),
    line = rgba(0, 0, 0, 0.07f),
    fg = hex(0x161615),
    fg2 = hex(0x66645F),
    fg3 = hex(0x66645F),
    accent = hex(0xC9653F),
    onAccent = hex(0xFFFFFF),
    danger = hex(0xD2453B),
    addBg = hex(0xEAF6EC),
    addFg = hex(0x2C8A4E),
    delBg = hex(0xFCECEA),
    delFg = hex(0xD2453B),
    inverse = hex(0x161615),
    onInverse = hex(0xF5F4F0),
    scrim = rgba(40, 30, 20, 0.22f),
    camera = hex(0x000000),
    onCamera = hex(0xFFFFFF),
    lane1 = hex(0x161615),
    lane2 = hex(0x66645F),
    lane3 = hex(0x8C8982),
    shadow = rgba(0, 0, 0, 0.22f),
    ok = hex(0x2E9E5B),
    float = hex(0xFFFFFF),
    edge = rgba(0, 0, 0, 0.07f),
    faint = hex(0x8C8982),
    isDark = false,
)

val DarkColors = ClaudercColors(
    bg = hex(0x0B0B0C),
    sheet = hex(0x1F1F22),
    card = hex(0x161618),
    session = hex(0x1C1C1F),
    surface = hex(0x1F1F22),
    surface2 = hex(0x2B2B2F),
    line = rgba(255, 255, 255, 0.07f),
    fg = hex(0xF2F2F3),
    fg2 = hex(0xA1A1A6),
    fg3 = hex(0xA1A1A6),
    accent = hex(0xD97757),
    onAccent = hex(0xFFFFFF),
    danger = hex(0xFF8A80),
    addBg = hex(0x0B1C10),
    addFg = hex(0x6FCF97),
    delBg = hex(0x24100E),
    delFg = hex(0xFF8A80),
    inverse = hex(0xF2F2F4),
    onInverse = hex(0x121214),
    scrim = rgba(0, 0, 0, 0.55f),
    camera = hex(0x000000),
    onCamera = hex(0xFFFFFF),
    lane1 = hex(0xF2F2F3),
    lane2 = hex(0xA1A1A6),
    lane3 = hex(0x707076),
    shadow = rgba(0, 0, 0, 0.7f),
    ok = hex(0x57C27F),
    float = hex(0x1F1F22),
    edge = rgba(255, 255, 255, 0.07f),
    faint = hex(0x707076),
    isDark = true,
)

/** --fs-*: seven sizes, 30, 24, 20, 17, 16, 14 and 13; the smallest text is 13. */
@Immutable
data class ClaudercFontSizes(
    val display: TextUnit = 30.sp,
    val headline: TextUnit = 24.sp,
    val title: TextUnit = 20.sp,
    val body: TextUnit = 16.sp,
    val label: TextUnit = 14.sp,
    val caption: TextUnit = 13.sp,
    val mono: TextUnit = 13.sp,
    val monoSm: TextUnit = 13.sp,
)

/**
 * Text whose lines take their whole [line] height, the first and last included, as in the mockup;
 * Compose trims those two by itself.
 */
fun inkText(size: TextUnit, line: TextUnit, color: Color, weight: FontWeight? = null) = TextStyle(
    color = color,
    fontSize = size,
    fontWeight = weight,
    lineHeight = line,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/** --sp-* */
@Immutable
data class ClaudercSpacing(
    val sp1: Dp = 4.dp,
    val sp2: Dp = 8.dp,
    val sp3: Dp = 12.dp,
    val sp4: Dp = 16.dp,
    val sp5: Dp = 20.dp,
    val sp6: Dp = 24.dp,
    val sp8: Dp = 32.dp,
    val page: Dp = 24.dp,
)

/** --r-*; --r-pill is 999px, i.e. fully rounded. */
@Immutable
data class ClaudercRadii(
    val sm: Dp = 8.dp,
    val md: Dp = 16.dp,
    val lg: Dp = 28.dp,
    /** Cards of the card style. */
    val card: Dp = 20.dp,
    val pill: Dp = 999.dp,
)

/** --ease-* and --dur-* */
@Immutable
data class ClaudercMotion(
    val easeEmph: CubicBezierEasing = CubicBezierEasing(0.25f, 1f, 0.5f, 1f),
    val easeEmphIn: CubicBezierEasing = CubicBezierEasing(0.3f, 0f, 1f, 1f),
    val easeSpring: CubicBezierEasing = CubicBezierEasing(0.34f, 1.3f, 0.64f, 1f),
    val durS: Int = 150,
    val durM: Int = 280,
    val durL: Int = 350,
    /** The theme circle of 设置: slow at both ends, so it can be seen growing from the tap. */
    val easeReveal: CubicBezierEasing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f),
    val durReveal: Int = 650,
    /** How long something takes to leave or to fade into something else. */
    val durFade: Int = durS,
) {
    // The same rules as Motion.enter and friends, in these curves and times.
    fun <T> enter(): FiniteAnimationSpec<T> = tween(durM, easing = easeEmph)
    fun <T> exit(): FiniteAnimationSpec<T> = tween(durFade, easing = easeEmphIn)
    fun <T> change(): FiniteAnimationSpec<T> = tween(durS, easing = easeEmph)
}

/** 浮墨 (demo.html --d-s, --d-m and --d-l): a change in place, a move, a page, and leaving. */
val InkMotion = ClaudercMotion(
    easeEmph = CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
    easeEmphIn = CubicBezierEasing(0.55f, 0f, 0.85f, 0.35f),
    easeSpring = CubicBezierEasing(0.34f, 1.24f, 0.64f, 1f),
    durS = 180,
    durM = 240,
    durL = 280,
    durFade = 120,
)
