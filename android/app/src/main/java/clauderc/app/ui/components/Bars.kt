package clauderc.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressShrink

/** One of 浮墨's round buttons over a page (demo.html .orb). */
@Composable
fun InkRoundButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    Box(
        modifier
            .pressShrink(press, PressKind.Icon)
            .size(48.dp)
            .shadow(if (c.isDark) 0.dp else 8.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
            .inkSurface(c.float, c.edge, 24.dp)
            .clickable(press, controlPress(PressKind.Icon), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = c.fg, modifier = Modifier.size(20.dp)) }
}

/** 浮墨's bar of a deeper page (demo.html .top): back on the left, [pill] in the middle, and [end] or as much room on the right. */
@Composable
fun InkPageBar(onBack: () -> Unit, end: (@Composable () -> Unit)? = null, pill: @Composable () -> Unit) {
    val c = Clauderc.colors
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to c.bg, 0.65f to c.bg, 1f to Color.Transparent))
            .statusBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InkRoundButton(Symbols.ArrowBack, "返回", onBack)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { pill() }
        if (end != null) end() else Spacer(Modifier.size(48.dp))
    }
}

/** The title pill of an [InkPageBar]: [title], then [sub] in the second grey. */
@Composable
fun InkTitlePill(title: String, sub: String?, modifier: Modifier = Modifier, arrow: Boolean = false) {
    val c = Clauderc.colors
    Row(
        Modifier
            .widthIn(max = 246.dp)
            .height(40.dp)
            .then(modifier)
            .padding(start = 14.dp, end = if (arrow) 10.dp else 14.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                append(title)
                if (sub != null) withStyle(SpanStyle(color = c.fg3, fontWeight = FontWeight.Normal)) { append(" · $sub") }
            },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = c.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (arrow) Icon(Symbols.ExpandMore, contentDescription = null, tint = c.fg2, modifier = Modifier.size(18.dp))
    }
}

/** What an [InkTitlePill] floats on. */
@Composable
fun Modifier.inkPillSurface(): Modifier {
    val c = Clauderc.colors
    return shadow(if (c.isDark) 0.dp else 8.dp, RoundedCornerShape(20.dp), ambientColor = c.scrim, spotColor = c.scrim).inkSurface(c.float, c.edge, 20.dp)
}
