package clauderc.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import clauderc.app.data.UiStyle
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressIndication
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressShrink

@Composable
fun AppBar(
    modifier: Modifier = Modifier,
    navigation: (@Composable () -> Unit)? = null,
    title: @Composable RowScope.() -> Unit = { Spacer(Modifier.weight(1f)) },
    actions: @Composable RowScope.() -> Unit = {},
) {
    val sp = Clauderc.spacing
    val ui = Clauderc.style
    val c = Clauderc.colors
    val bottomRule = if (ui == UiStyle.Plate) {
        Modifier.drawBehind {
            val h = 2.dp.toPx()
            drawRect(c.fg, Offset(0f, size.height - h), Size(size.width, h))
        }
    } else {
        Modifier
    }
    Row(
        modifier
            .statusBarsPadding()
            .fillMaxWidth()
            .then(bottomRule)
            .height(56.dp)
            .padding(start = sp.sp1, end = sp.sp2),
        horizontalArrangement = Arrangement.spacedBy(sp.sp1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        navigation?.invoke()
        title()
        actions()
    }
}

/** .bar-title with an optional .bar-sub line of small switches. */
@Composable
fun RowScope.BarTitle(
    title: String,
    mono: Boolean = false,
    subtitle: (@Composable RowScope.() -> Unit)? = null,
) {
    val sp = Clauderc.spacing
    val ui = Clauderc.style
    Column(Modifier.weight(1f).padding(start = sp.sp1), verticalArrangement = Arrangement.Center) {
        Text(
            title,
            fontSize = if (mono) 15.sp else 17.sp,
            fontFamily = if (mono) MonoFamily else null,
            fontWeight = when (ui) {
                UiStyle.Plate -> FontWeight.ExtraBold
                UiStyle.Tile, UiStyle.Ink -> FontWeight.SemiBold
                UiStyle.Clear -> FontWeight.Medium
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(sp.sp3), verticalAlignment = Alignment.CenterVertically, content = subtitle)
        }
    }
}

/**
 * A .bar-sub button: small grey text with a chevron, e.g. the model switch. [busy], where given, sets the
 * text back with a [BusyRing] after it, and a new text fades in.
 */
@Composable
fun BarSubButton(text: String, onClick: () -> Unit, enabled: Boolean = true, mono: Boolean = false, busy: Boolean? = null, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    Row(
        modifier
            .clickable(press, PressIndication(row = PressRow.Title), enabled = enabled, role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val name: @Composable (String) -> Unit = { shown ->
            Text(
                shown,
                fontSize = if (mono) 11.sp else Clauderc.fontSizes.caption,
                fontFamily = if (mono) MonoFamily else null,
                color = if (enabled) c.fg2 else c.fg2.copy(alpha = 0.4f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (busy == null) {
            Box(Modifier.weight(1f, fill = false)) { name(text) }
        } else {
            val animated = Motion.animationsEnabled()
            val faint by animateFloatAsState(if (busy) 0.46f else 1f, if (animated) tween(Clauderc.motion.durS) else snap(), label = "busyName")
            AnimatedContent(
                targetState = text,
                modifier = Modifier.weight(1f, fill = false).graphicsLayer { alpha = faint },
                transitionSpec = {
                    if (animated) (fadeIn(tween(120, delayMillis = 120)) togetherWith fadeOut(tween(120))).using(SizeTransform(clip = false) { _, _ -> snap(120) })
                    else EnterTransition.None togetherWith ExitTransition.None
                },
                label = "busyNameSwap",
            ) { name(it) }
            BusyRing(busy, 14.dp, 5.dp, c.action)
        }
        Icon(Symbols.ExpandMore, contentDescription = null, tint = if (enabled) c.faint else c.faint.copy(alpha = 0.4f), modifier = Modifier.size(16.dp))
    }
}

/** .sec-h: a small section heading in lists. */
@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    val sp = Clauderc.spacing
    val ui = Clauderc.style
    val c = Clauderc.colors
    val horizontal = when (ui) {
        UiStyle.Clear -> sp.page
        UiStyle.Plate -> 18.dp
        else -> sp.sp4
    }
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = horizontal, end = horizontal, top = sp.sp5, bottom = if (Clauderc.look.cards) sp.sp2 else sp.sp1),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            fontSize = Clauderc.fontSizes.caption,
            fontWeight = if (ui == UiStyle.Plate) FontWeight.ExtraBold else FontWeight.SemiBold,
            fontFamily = if (ui == UiStyle.Plate) MonoFamily else null,
            letterSpacing = if (ui == UiStyle.Plate) 0.04.em else 0.em,
            color = if (ui == UiStyle.Plate) c.fg2 else c.fg3,
        )
        trailing?.invoke()
    }
}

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
