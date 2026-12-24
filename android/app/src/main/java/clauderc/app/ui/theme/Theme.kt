package clauderc.app.ui.theme

import android.os.Build
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import clauderc.app.R
import clauderc.app.data.AccentChoice
import clauderc.app.data.Appearance

val LocalColors = staticCompositionLocalOf { DarkColors }
val LocalFontSizes = staticCompositionLocalOf { ClaudercFontSizes() }
val LocalSpacing = staticCompositionLocalOf { ClaudercSpacing() }
val LocalRadii = staticCompositionLocalOf { ClaudercRadii() }
val LocalMotion = staticCompositionLocalOf { InkMotion }

/** What is picked in 设置 right now, for the page that changes it. */
val LocalAppearance = staticCompositionLocalOf { Appearance() }

/** Short accessors for the design tokens inside composables. */
object Clauderc {
    val colors: ClaudercColors @Composable @ReadOnlyComposable get() = LocalColors.current
    val fontSizes: ClaudercFontSizes @Composable @ReadOnlyComposable get() = LocalFontSizes.current
    val spacing: ClaudercSpacing @Composable @ReadOnlyComposable get() = LocalSpacing.current
    val radii: ClaudercRadii @Composable @ReadOnlyComposable get() = LocalRadii.current
    val motion: ClaudercMotion @Composable @ReadOnlyComposable get() = LocalMotion.current
}

/** The colours in light or [dark], with a custom [accent] in place of the default one; the number on it turns black when white is too weak. */
fun palette(dark: Boolean, accent: Color? = null): ClaudercColors {
    val base = if (dark) DarkColors else LightColors
    if (accent == null) return base
    return base.copy(accent = accent, onAccent = if (contrast(accent, Color.White) >= 3f) Color.White else Color(0xFF111111))
}

/** The accent for [choice], or null when [AccentChoice.Default] keeps the default one. */
@Composable
fun accentColor(choice: AccentChoice, dark: Boolean): Color? {
    if (choice == AccentChoice.Default) return null
    choice.rgb?.let { return Color(0xFF000000 or it) }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return Color(0xFF000000 or AccentChoice.Blue.rgb!!)
    val context = LocalContext.current
    return if (dark) dynamicDarkColorScheme(context).primary else dynamicLightColorScheme(context).primary
}

/** --font-mono. --font-ui is Roboto with Noto Sans SC, which is the system default. */
val MonoFamily = FontFamily(
    Font(R.font.roboto_mono, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.roboto_mono, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
)

@Composable
fun ClaudercTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: Color? = null,
    content: @Composable () -> Unit,
) {
    val c = palette(darkTheme, accent)
    val sizes = ClaudercFontSizes()
    val spacing = ClaudercSpacing()
    val base = if (darkTheme) darkColorScheme(primary = c.fg) else lightColorScheme(primary = c.fg)
    val scheme = base.copy(
        onPrimary = c.onAccent, background = c.bg, onBackground = c.fg,
        surface = c.bg, onSurface = c.fg, onSurfaceVariant = c.fg2, surfaceContainerLow = c.sheet,
        surfaceContainer = c.surface, surfaceContainerHigh = c.sheet, outline = c.surface2,
        outlineVariant = c.line, error = c.danger, scrim = c.scrim,
        inverseSurface = c.inverse, inverseOnSurface = c.onInverse,
    )
    val loops = remember { LoopClock() }
    LaunchedEffect(loops) { loops.run() }
    CompositionLocalProvider(
        LocalColors provides c,
        LocalFontSizes provides sizes,
        LocalSpacing provides spacing,
        LocalRadii provides ClaudercRadii(),
        LocalMotion provides InkMotion,
        LocalLoopClock provides loops,
    ) {
        MaterialTheme(colorScheme = scheme) {
            CompositionLocalProvider(
                LocalIndication provides PressIndication(),
                LocalContentColor provides c.fg,
                LocalTextStyle provides TextStyle(fontSize = sizes.body, color = c.fg),
                content = content,
            )
        }
    }
}
