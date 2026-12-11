package clauderc.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import clauderc.app.data.UiStyle

/**
 * How the current style shapes the pages beyond colours and sizes. Pages and components read these
 * instead of repeating style checks for structural traits.
 */
@Immutable
data class ClaudercLook(
    /** Lists and blocks sit on rounded cards 16dp in from the page edges (素卡 / 浮墨). */
    val cards: Boolean,
    /** Lists and controls use crisp editorial rules and square 0dp corners (印版). */
    val ruled: Boolean,
    /** Where a row's content starts inside its group. */
    val rowStart: Dp,
)

fun look(style: UiStyle, spacing: ClaudercSpacing = ClaudercSpacing()): ClaudercLook = when (style) {
    UiStyle.Clear -> ClaudercLook(cards = false, ruled = false, rowStart = spacing.page)
    UiStyle.Plate -> ClaudercLook(cards = false, ruled = true, rowStart = 0.dp)
    UiStyle.Tile -> ClaudercLook(cards = true, ruled = false, rowStart = spacing.sp4)
    UiStyle.Ink -> ClaudercLook(cards = false, ruled = false, rowStart = spacing.page)
}

val LocalLook = staticCompositionLocalOf { look(UiStyle.Ink) }
