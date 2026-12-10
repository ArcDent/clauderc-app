package clauderc.app.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.data.UiStyle
import clauderc.app.protocol.KeepAliveMode
import clauderc.app.protocol.SessionCache
import clauderc.app.ui.components.CacheClock
import clauderc.app.ui.components.CacheSwapText
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.DEFAULT_KEEP_ALIVE_LEAD_MINUTES
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.PillButton
import clauderc.app.ui.components.PillStyle
import clauderc.app.ui.components.PlateSweep
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.keepAliveLeftPrefix
import clauderc.app.ui.components.keepAliveLeftValue
import clauderc.app.ui.components.keepAliveNote
import clauderc.app.ui.components.plateStamp
import clauderc.app.ui.components.plateSweepFill
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.PressTone
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.pressShrink

private val KeepAliveModes = listOf(
    KeepAliveMode.Off to "关",
    KeepAliveMode.OneHour to "1 小时",
    KeepAliveMode.ThreeHours to "3 小时",
    KeepAliveMode.EightHours to "8 小时",
    KeepAliveMode.Always to "一直开",
)

@Composable
internal fun KeepAliveSheet(
    cache: SessionCache,
    clock: CacheClock,
    working: Boolean,
    enabled: Boolean,
    anchor: Rect?,
    snack: SnackState?,
    onKeepAlive: (KeepAliveMode, Int?) -> Unit,
    onStepLead: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val ui = Clauderc.style
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val mode = cache.keepAlive?.mode ?: KeepAliveMode.Off
    val liveLead = cache.keepAlive?.leadMinutes?.takeIf { it in 1..50 }
    var shownLead by remember { mutableIntStateOf(liveLead ?: DEFAULT_KEEP_ALIVE_LEAD_MINUTES) }
    if (liveLead != null) shownLead = liveLead
    val note = keepAliveNote(cache, clock.nowMillis, working = working)
    var lastNote by remember { mutableStateOf(note) }
    if (note.isNotEmpty()) lastNote = note

    val padH = if (ui == UiStyle.Plate) 16.dp else sp.page

    ClaudercSheet(onDismiss = onDismiss, anchor = anchor, fromTop = true, snack = snack) {
        val close = LocalMorphClose.current
        val dismiss = { close?.invoke(null) ?: onDismiss() }
        SheetHead("缓存自动续期")
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = padH)
                .padding(bottom = 10.dp)
                .testTag("keepAlivePanel"),
        ) {
            AnimatedContent(
                targetState = working,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .semantics(mergeDescendants = true) {}
                    .testTag("keepAliveLeft"),
                contentAlignment = Alignment.CenterStart,
                transitionSpec = {
                    if (!animated) {
                        (EnterTransition.None togetherWith ExitTransition.None).using(SizeTransform(clip = false))
                    } else {
                        val spec = tween<Float>(m.durM, easing = m.easeEmph)
                        (fadeIn(spec) togetherWith fadeOut(spec)).using(SizeTransform(clip = false))
                    }
                },
                label = "keepAliveLeftLine",
            ) { isWorking ->
                if (isWorking) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("工作中") }
                            append("，回复结束后开始倒计时")
                        },
                        fontSize = 13.5.sp,
                        color = c.fg,
                        modifier = Modifier.testTag("keepAliveWorking"),
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            keepAliveLeftPrefix(cache, clock),
                            fontSize = 13.5.sp,
                            color = c.fg,
                            maxLines = 1,
                            modifier = Modifier.testTag("keepAliveLeftPrefix"),
                        )
                        CacheSwapText(
                            text = keepAliveLeftValue(cache, clock),
                            rise = true,
                            maxLines = 1,
                            modifier = Modifier.testTag("keepAliveLeftValue"),
                            style = TextStyle(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                                color = c.fg,
                            ),
                        )
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KeepAliveModes.forEach { (m, label) ->
                    val picked = m == mode
                    KeepAliveModeChip(
                        label = label,
                        selected = picked,
                        enabled = enabled,
                        modifier = Modifier.weight(1f).testTag("keepMode:${m.name}"),
                        onClick = { onKeepAlive(m, null) },
                    )
                }
            }

            AnimatedVisibility(
                visible = mode != KeepAliveMode.Off,
                enter = if (animated) Motion.growIn + fadeIn(Motion.enter()) else EnterTransition.None,
                exit = if (animated) Motion.growOut + fadeOut(Motion.exit()) else ExitTransition.None,
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 5.dp)
                        .testTag("keepAliveLeadRow"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("提前", fontSize = 12.5.sp, color = c.fg3)
                    Spacer(Modifier.weight(1f))
                    LeadStepButton(
                        symbol = "−",
                        desc = "减少提前分钟数",
                        enabled = enabled && shownLead > 1,
                        modifier = Modifier.testTag("keepLeadMinus"),
                        onClick = { onStepLead(-1) },
                    )
                    CacheSwapText(
                        text = "$shownLead 分钟",
                        rise = true,
                        maxLines = 1,
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.widthIn(min = 54.dp).testTag("keepLeadValue"),
                        style = TextStyle(
                            fontSize = 13.5.sp,
                            fontFeatureSettings = "tnum",
                            textAlign = TextAlign.Center,
                            color = c.fg,
                        ),
                    )
                    LeadStepButton(
                        symbol = "+",
                        desc = "增加提前分钟数",
                        enabled = enabled && shownLead < 50,
                        modifier = Modifier.testTag("keepLeadPlus"),
                        onClick = { onStepLead(1) },
                    )
                }
            }

            AnimatedVisibility(
                visible = note.isNotEmpty(),
                enter = if (animated) Motion.growIn + fadeIn(Motion.enter()) else EnterTransition.None,
                exit = if (animated) Motion.growOut + fadeOut(Motion.exit()) else ExitTransition.None,
            ) {
                CacheSwapText(
                    text = lastNote,
                    rise = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 4.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag("keepAliveNote"),
                    style = TextStyle(
                        fontSize = 13.sp,
                        lineHeight = 20.8.sp,
                        color = c.fg2,
                    ),
                )
            }

            Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                PillButton(
                    text = "好",
                    onClick = dismiss,
                    style = PillStyle.Accent,
                    height = 44.dp,
                    modifier = Modifier.fillMaxWidth().testTag("keepAliveDone"),
                )
            }
        }
    }
}

@Composable
private fun KeepAliveModeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = Clauderc.colors
    val ui = Clauderc.style
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val press = remember { MutableInteractionSource() }

    if (ui == UiStyle.Plate) {
        val sweep = if (selected) 0f else pressProgress(press, PressKind.Chip, sweep = true).value
        val fg = when {
            selected -> c.bg
            !enabled -> c.fg3
            else -> lerp(c.fg, c.bg, sweep)
        }
        Box(
            modifier
                .pressShrink(press, if (selected) PressKind.Stamp else PressKind.Chip)
                .then(if (selected) Modifier.plateStamp(c.fg, c.bg, c.fg, press, enabled) else Modifier.background(c.bg, RectangleShape))
                .plateSweepFill(sweep, c.fg, PlateSweep.LeftToRight)
                .border(1.5.dp, if (enabled || selected) c.fg else c.fg3, RectangleShape)
                .clickable(press, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                .semantics { this.selected = selected }
                .padding(vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                fontFamily = MonoFamily,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Bold,
                color = fg,
                maxLines = 1,
                softWrap = false,
            )
        }
        return
    }

    val targetBg = when {
        selected && ui == UiStyle.Ink -> c.inverse
        selected -> c.accent
        ui == UiStyle.Ink -> c.surface2
        else -> c.surface
    }
    val targetFg = when {
        selected && ui == UiStyle.Ink -> c.onInverse
        selected -> c.onAccent
        !enabled -> c.fg3
        else -> c.fg2
    }
    val bg by animateColorAsState(targetBg, if (animated) tween(m.durS) else snap(), label = "kcChipBg")
    val fg by animateColorAsState(targetFg, if (animated) tween(m.durS) else snap(), label = "kcChipFg")
    val tone = if (selected) PressTone.Primary else PressTone.Normal

    Box(
        modifier
            .pressShrink(press, PressKind.Chip)
            .clip(CircleShape)
            .background(bg)
            .then(if (!selected && ui == UiStyle.Ink) Modifier.border(1.dp, c.edge, CircleShape) else Modifier)
            .clickable(press, controlPress(PressKind.Chip, tone, corner = 100.dp), enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun LeadStepButton(
    symbol: String,
    desc: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val press = remember { MutableInteractionSource() }
    val alpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.3f,
        animationSpec = if (animated) tween(m.durS) else snap(),
        label = "kcStepAlpha",
    )
    val shape = if (Clauderc.style == UiStyle.Plate) RectangleShape else CircleShape
    Box(
        modifier
            .pressShrink(press, PressKind.Icon)
            .size(32.dp)
            .clip(shape)
            .clickable(press, controlPress(PressKind.Icon), enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { this.alpha = alpha }
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, fontSize = 18.sp, color = c.fg)
    }
}
