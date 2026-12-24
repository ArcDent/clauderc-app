package clauderc.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Corner radius of grouped cards. */
val CardCorner = 24.dp

/** A card or a floating pill: a solid fill with a 1dp hairline edge. */
fun Modifier.inkSurface(fill: Color, edge: Color, corner: Dp = CardCorner): Modifier {
    val shape = RoundedCornerShape(corner)
    return clip(shape).background(fill).border(1.dp, edge, shape)
}
