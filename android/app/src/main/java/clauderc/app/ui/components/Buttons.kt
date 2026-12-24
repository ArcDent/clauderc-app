package clauderc.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.PressTone
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.pressShrink

/** .btn.accent / .ink / .tonal / .outline / .danger */
enum class PillStyle { Accent, Ink, Tonal, Outline, Danger }

@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PillStyle = PillStyle.Accent,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 48.dp,
) {
    val c = Clauderc.colors
    val (bg, fg) = when {
        !enabled -> c.surface to c.fg3
        style == PillStyle.Danger -> c.danger to Color.White
        style == PillStyle.Accent -> c.inverse to c.onInverse
        style == PillStyle.Ink -> c.inverse to c.onInverse
        style == PillStyle.Tonal -> c.float to c.fg
        else -> Color.Transparent to c.fg
    }
    val press = remember { MutableInteractionSource() }
    val primary = style == PillStyle.Accent || style == PillStyle.Ink
    val kind = if (primary) PressKind.Primary else PressKind.Button
    val tone = when { primary -> PressTone.Primary; style == PillStyle.Danger -> PressTone.Danger; else -> PressTone.Normal }
    val surface = Modifier
        .clip(CircleShape)
        .background(bg)
        .outline((style == PillStyle.Outline || style == PillStyle.Tonal) && enabled, c.edge, CircleShape)
    Row(
        modifier
            .pressShrink(press, kind)
            .height(height)
            .then(surface)
            .clickable(press, controlPress(kind, tone, corner = 100.dp), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (height < 48.dp) Clauderc.spacing.sp4 else Clauderc.spacing.sp6),
        horizontalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp2, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(
            text,
            color = fg,
            fontSize = Clauderc.fontSizes.label,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.01.em,
        )
    }
}

/** A 1dp ring inside the edge when [show], as the outline buttons' inset box-shadow. */
private fun Modifier.outline(show: Boolean, color: Color, shape: Shape): Modifier = if (show) border(1.dp, color, shape) else this

/** .tbtn and its quiet and danger variants. */
enum class TextTone { Accent, Quiet, Danger, Ink }

@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: TextTone = TextTone.Accent,
    enabled: Boolean = true,
    busy: Boolean = false,
    pressKind: PressKind = PressKind.Button,
) {
    val c = Clauderc.colors
    val color = when {
        !enabled || busy -> c.fg3
        tone == TextTone.Accent -> c.fg
        tone == TextTone.Quiet -> c.fg2
        tone == TextTone.Danger -> c.danger
        else -> c.fg
    }
    val press = remember { MutableInteractionSource() }
    val shape = CircleShape
    val danger = tone == TextTone.Danger
    val hit = Color.Unspecified
    Box(
        modifier
            .pressShrink(press, pressKind)
            .height(40.dp)
            .clip(shape)
            .clickable(press, controlPress(pressKind, if (danger) PressTone.Danger else PressTone.Normal, fill = hit, corner = 100.dp), enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = Clauderc.spacing.sp3),
        contentAlignment = Alignment.Center,
    ) {
        BusyLabel(text, color, FontWeight.SemiBold, busy)
    }
}

/** A text button's label, after a 12dp spinner while [busy] (.tbtn:disabled with .spin). */
@Composable
private fun BusyLabel(text: String, color: Color, weight: FontWeight, busy: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp2), verticalAlignment = Alignment.CenterVertically) {
        if (busy) Spinner(size = 12.dp, color = color)
        Text(text, color = color, fontSize = Clauderc.fontSizes.label, fontWeight = weight)
    }
}

/** .icon-btn (48dp) and .icon-btn.sm (40dp with a 20dp icon). */
@Composable
fun SymbolButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    enabled: Boolean = true,
    tint: Color = Clauderc.colors.fg,
    darkPressAlpha: Float? = null,
) {
    SymbolButtonFrame(onClick, modifier, small, enabled, darkPressAlpha) { press ->
        val c = Clauderc.colors
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (!enabled) c.faint else tint,
            modifier = Modifier.size(if (small) 20.dp else 24.dp),
        )
    }
}

/** [SymbolButton]'s press target, a clean circle. */
@Composable
fun SymbolButtonFrame(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    enabled: Boolean = true,
    darkPressAlpha: Float? = null,
    content: @Composable BoxScope.(androidx.compose.runtime.State<Float>) -> Unit,
) {
    val press = remember { MutableInteractionSource() }
    val kind = if (darkPressAlpha != null) PressKind.DarkIcon else PressKind.Icon
    val progress = pressProgress(press, kind)
    val hit = if (darkPressAlpha != null) Color.White.copy(alpha = darkPressAlpha) else Color.Unspecified
    val shape = CircleShape
    Box(
        modifier
            .pressShrink(press, kind)
            .size(if (small) 40.dp else 48.dp)
            .clip(shape)
            .clickable(press, controlPress(kind, fill = hit, corner = 100.dp), enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content(progress) }
}

@Composable
internal fun smallButtonTint(color: Color): Color =
    color

@Composable
internal fun Modifier.smallPressButton(source: MutableInteractionSource, shrink: Boolean = true, onClick: () -> Unit): Modifier {
    return (if (shrink) pressShrink(source, PressKind.SmallButton) else this)
        .clickable(source, controlPress(PressKind.SmallButton), role = Role.Button, onClick = onClick)
}
