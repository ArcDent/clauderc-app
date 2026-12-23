package clauderc.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.data.UiStyle
import clauderc.app.protocol.Account
import clauderc.app.protocol.Machine
import clauderc.app.protocol.UsageResponse
import clauderc.app.protocol.UsageWindow
import clauderc.app.protocol.Warmup
import clauderc.app.protocol.WarmupFailure
import clauderc.app.protocol.WarmupOutcome
import clauderc.app.protocol.WarmupResult
import clauderc.app.ui.TimeText
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import java.time.ZoneId
import kotlin.math.roundToInt

/** Warmup switches and status shown for a machine, accounting for another online machine on the same account. */
data class WarmupUiState(
    val local: Warmup? = null,
    val peerMachineName: String? = null,
    val peerWarmup: Warmup? = null,
) {
    // Both machines have warmup on for this account, so keep local switches live for turning this one off.
    val clash: Boolean get() = peerMachineName != null && (local?.weekly == true || local?.fiveHour == true)
    val away: Boolean get() = peerMachineName != null && !clash
    val weekly: Boolean get() = if (away) (peerWarmup?.weekly == true) else (local?.weekly == true)
    val fiveHour: Boolean get() = if (away) (peerWarmup?.fiveHour == true) else (local?.fiveHour == true)
    val last: WarmupResult? get() = if (away) peerWarmup?.last else local?.last
}

/** Status line under the warmup switches; empty when there is neither a peer lock nor a past attempt. */
fun warmupNote(
    peerMachineName: String?,
    last: WarmupResult?,
    zone: ZoneId = ZoneId.systemDefault(),
    clash: Boolean = false,
): String {
    val bits = ArrayList<String>(2)
    if (!peerMachineName.isNullOrEmpty()) {
        bits += if (clash) "在 $peerMachineName 上也开着，只能留一台" else "在 $peerMachineName 上开着"
    }
    if (last != null) {
        val at = formatHHMM(last.at, zone)
        val outcome = when (last.outcome) {
            WarmupOutcome.Sent -> "上次 $at 成功"
            WarmupOutcome.Skipped -> "上次 $at 没发：新窗口已有用量"
            WarmupOutcome.Failed -> when (last.failure) {
                WarmupFailure.Timeout -> "上次 $at 失败：2 分钟没结束"
                WarmupFailure.Error, null -> "上次 $at 失败：claude 出错"
            }
        }
        bits += outcome
    }
    return bits.joinToString(" · ")
}

/** Account row (demo.html `accountHTML`): 「账号」 + email and plan tags aligned to the end. */
@Composable
fun AccountMetaRow(account: Account, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .testTag("usageAccountRow"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "账号",
            modifier = Modifier.width(52.dp),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.fg,
        )
        BoxWithConstraints(Modifier.weight(1f)) {
            val planMaxWidth = maxWidth / 2
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccountTag(account.email, Modifier.weight(1f, fill = false))
                if (!account.plan.isNullOrBlank()) {
                    AccountTag(account.plan, Modifier.widthIn(max = planMaxWidth))
                }
            }
        }
    }
}

@Composable
private fun AccountTag(text: String, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    val ui = Clauderc.style
    val shape = when (ui) {
        UiStyle.Tile -> RoundedCornerShape(7.dp)
        UiStyle.Ink -> RoundedCornerShape(8.dp)
        UiStyle.Clear -> RoundedCornerShape(6.dp)
        UiStyle.Plate -> RectangleShape
    }
    val boxModifier = when (ui) {
        UiStyle.Tile -> modifier.background(c.surface, shape)
        UiStyle.Ink -> modifier.background(c.surface2, shape).border(1.dp, c.edge, shape)
        UiStyle.Clear -> modifier.background(c.surface, shape).border(1.dp, c.line, shape)
        UiStyle.Plate -> modifier.border(1.5.dp, c.fg, shape)
    }
    Text(
        text,
        modifier = boxModifier.padding(horizontal = 8.dp, vertical = 2.dp),
        fontSize = 13.sp,
        lineHeight = 20.sp,
        fontWeight = if (ui == UiStyle.Plate) FontWeight.SemiBold else FontWeight.Normal,
        color = c.fg,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Two warmup toggles and their status line (demo.html `warmHTML`), with no heading or peer list. */
@Composable
fun WarmupControls(
    warmup: WarmupUiState,
    onToggleWeekly: () -> Unit,
    onToggleFiveHour: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val awayAlpha by animateFloatAsState(
        targetValue = if (warmup.away) 0.52f else 1f,
        animationSpec = if (animated) tween(m.durM) else snap(),
        label = "wuAwayAlpha",
    )
    val note = warmupNote(warmup.peerMachineName, warmup.last, clash = warmup.clash)
    var lastNote by remember { mutableStateOf(note) }
    if (note.isNotEmpty()) lastNote = note
    val noteColor by animateColorAsState(
        targetValue = if (warmup.clash) c.action else c.fg2,
        animationSpec = if (animated) tween(m.durM) else snap(),
        label = "wuNoteColor",
    )

    Column(modifier.fillMaxWidth().testTag("warmupControls")) {
        WarmupSwitchRow(
            label = "每周重置时预热",
            checked = warmup.weekly,
            alpha = awayAlpha,
            tag = "warmupSwitchWeekly",
            onClick = onToggleWeekly,
        )
        WarmupSwitchRow(
            label = "5 小时到期时续上",
            checked = warmup.fiveHour,
            alpha = awayAlpha,
            tag = "warmupSwitchFiveHour",
            onClick = onToggleFiveHour,
        )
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
                    .padding(top = 4.dp, bottom = 6.dp)
                    .semantics(mergeDescendants = true) {}
                    .testTag("warmupNote"),
                style = TextStyle(
                    fontSize = 13.sp,
                    lineHeight = 20.8.sp,
                    fontWeight = if (warmup.clash && Clauderc.style == UiStyle.Ink) FontWeight.SemiBold else null,
                    color = noteColor,
                ),
            )
        }
    }
}

@Composable
private fun WarmupSwitchRow(
    label: String,
    checked: Boolean,
    alpha: Float,
    tag: String,
    onClick: () -> Unit,
) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { this.alpha = alpha }
            .toggleable(
                value = checked,
                interactionSource = press,
                indication = null,
                role = Role.Switch,
                onValueChange = { onClick() },
            )
            .heightIn(min = if (Clauderc.style == UiStyle.Ink) 44.dp else 0.dp)
            .padding(vertical = if (Clauderc.style == UiStyle.Ink) 4.dp else 10.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = c.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Switch(on = checked, press = press)
    }
}

@Composable
private fun UsageWindowRow(title: String, window: UsageWindow?, reset: String?) {
    val w = window ?: return
    val c = Clauderc.colors
    val pct = w.utilization.roundToInt().coerceIn(0, 100)
    UsageMetaRow(title) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontFamily = MonoFamily, fontWeight = FontWeight.Bold, color = c.fg)) {
                    append("$pct%")
                }
                if (reset != null) append(" · $reset")
            },
            fontSize = 13.5.sp,
            color = c.fg,
        )
    }
}

/** 「额度与用量」 modal for 素卡, 清玻 and 印版 (demo.html `openUsageModal`). */
@Composable
fun UsageSheet(
    machine: Machine,
    usage: UsageResponse,
    warmup: WarmupUiState,
    onDismiss: () -> Unit,
    onRefreshUsage: () -> Unit,
    onToggleWarmupWeekly: () -> Unit,
    onToggleWarmupFiveHour: () -> Unit,
    snack: SnackState? = null,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val ui = Clauderc.style
    val padH = if (ui == UiStyle.Plate) 16.dp else sp.page

    ClaudercSheet(onDismiss = onDismiss, snack = snack) {
        val close = LocalMorphClose.current
        val dismiss = { close?.invoke(null) ?: onDismiss() }
        SheetHead("额度与用量")
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = padH)
                .padding(bottom = 10.dp)
                .testTag("usageSheet"),
        ) {
            usage.account?.let { AccountMetaRow(it) }
            // Reset texts are worked out here, as the sheet recomposes, so a day change shows on the next one.
            UsageWindowRow("5 小时", usage.fiveHour, usage.fiveHour?.resetsAt?.let { TimeText.resets(it) })
            UsageWindowRow("每周", usage.sevenDay, usage.sevenDay?.resetsAt?.let { TimeText.resets(it) })
            UsageMetaRow("目标机") {
                Text(
                    if (machine.claudeVersion.isNotEmpty()) "${machine.name} · Claude Code ${machine.claudeVersion}" else machine.name,
                    fontSize = 13.5.sp,
                    color = c.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            usage.fetchedAt?.let { t ->
                UsageMetaRow("更新") {
                    Text(TimeText.clock(t), fontSize = 13.5.sp, color = c.fg)
                }
            }
            usage.account?.let {
                WarmupControls(
                    warmup = warmup,
                    onToggleWeekly = onToggleWarmupWeekly,
                    onToggleFiveHour = onToggleWarmupFiveHour,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(if (ui == UiStyle.Plate) 12.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PillButton(
                    text = "刷新用量",
                    onClick = onRefreshUsage,
                    style = PillStyle.Tonal,
                    height = 44.dp,
                    modifier = Modifier.weight(1f).testTag("usageRefreshButton"),
                )
                PillButton(
                    text = "好",
                    onClick = dismiss,
                    style = PillStyle.Accent,
                    height = 44.dp,
                    modifier = Modifier.weight(1f).testTag("usageDoneButton"),
                )
            }
        }
    }
}

@Composable
private fun UsageMetaRow(label: String, value: @Composable () -> Unit) {
    val c = Clauderc.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.width(52.dp), fontSize = 12.5.sp, color = c.fg3)
        value()
    }
}
