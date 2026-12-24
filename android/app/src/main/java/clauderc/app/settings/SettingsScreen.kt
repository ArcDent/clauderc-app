package clauderc.app.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import clauderc.app.protocol.UsageResponse
import clauderc.app.ui.components.WarmupUiState
import clauderc.app.ui.theme.inkText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.data.AccentChoice
import clauderc.app.data.Appearance
import clauderc.app.data.ThemeMode
import clauderc.app.machines.InkStatusPanel
import clauderc.app.machines.NavClearance
import clauderc.app.machines.RelayStatusSheet
import clauderc.app.net.ConnectionState
import clauderc.app.net.RelayLink
import clauderc.app.protocol.Machine
import clauderc.app.sessions.InkTopBar
import clauderc.app.sessions.InkTopRight
import clauderc.app.sessions.PickProfileSheet
import clauderc.app.sessions.RenameDialog
import clauderc.app.sessions.SessionGroup
import clauderc.app.ui.components.ClaudercDialog
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.SnackHost
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.Switch
import clauderc.app.ui.components.TextAction
import clauderc.app.ui.components.TextTone
import clauderc.app.ui.components.captureAnchor
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.LocalMorphConfirm
import clauderc.app.ui.components.rememberAnchorBox
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.PressIndication
import clauderc.app.ui.theme.PressTone
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.accentColor
import clauderc.app.ui.theme.page
import clauderc.app.ui.theme.palette
import clauderc.app.ui.theme.pressShrink

/** Names of the accents, in the order of the swatches. */
val AccentChoice.label: String
    get() = when (this) {
        AccentChoice.Default -> "默认"
        AccentChoice.Wallpaper -> "跟随壁纸"
        AccentChoice.Blue -> "蓝色"
        AccentChoice.Purple -> "紫色"
        AccentChoice.Pink -> "粉色"
        AccentChoice.Red -> "红色"
        AccentChoice.Orange -> "橙色"
        AccentChoice.Yellow -> "黄色"
        AccentChoice.Green -> "绿色"
        AccentChoice.Gray -> "灰色"
    }

private sealed interface SettingsOverlay {
    data class Relay(val anchor: Rect? = null) : SettingsOverlay
    data class ClearConfirm(val anchor: Rect? = null) : SettingsOverlay
    data class About(val anchor: Rect? = null) : SettingsOverlay
    data class MachineStatus(val anchor: Rect? = null) : SettingsOverlay
    /** The profiles of one machine; closed when the current machine becomes another. */
    data class PickProfile(val machineId: String, val anchor: Rect? = null) : SettingsOverlay
    data class Rename(val machineId: String, val group: SessionGroup) : SettingsOverlay
}

/** The 设置 tab (design/ui-mockup/demo.html): one page, each row that opens a panel growing it from itself. */
@Composable
fun SettingsScreen(
    look: Appearance,
    wallpaperAvailable: Boolean,
    onMode: (ThemeMode, Offset) -> Unit,
    onAccent: (AccentChoice, Offset) -> Unit,
    relays: List<RelayLink> = emptyList(),
    onPair: (Rect?) -> Unit = {},
    onClearAll: () -> Unit = {},
    versionName: String? = null,
    onOpenDrawer: (() -> Unit)? = null,
    machine: Machine? = null,
    machines: List<Machine> = emptyList(),
    usage: UsageResponse? = null,
    warmup: WarmupUiState = WarmupUiState(),
    /** The current machine's profiles, for renaming them from its panel. */
    groups: List<SessionGroup> = emptyList(),
    onRenameProfile: (profileId: String, name: String?) -> Unit = { _, _ -> },
    /** Whether the phone tells of sessions that wait for the user while the app is off screen. */
    waitAlerts: Boolean = false,
    onWaitAlerts: (Boolean) -> Unit = {},
    snack: SnackState = remember { SnackState() },
    onOpenUsage: () -> Unit = {},
    onCloseUsage: () -> Unit = {},
    onToggleWarmupWeekly: () -> Unit = {},
    onToggleWarmupFiveHour: () -> Unit = {},
    updateState: UpdateState = UpdateState(),
    onCheckUpdate: () -> Unit = {},
    onDownloadUpdate: () -> Unit = {},
    onCancelUpdate: () -> Unit = {},
    onRetryUpdate: () -> Unit = {},
    onUpdateBannerAction: () -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
) {
    val c = Clauderc.colors
    val dark = c.isDark
    val context = LocalContext.current
    val resolvedVersion = versionName ?: remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty().ifEmpty { "dev" }
    }
    val bottomClearance = NavClearance
    var overlay by remember { mutableStateOf<SettingsOverlay?>(null) }
    val updateRow: @Composable () -> Unit = {
        UpdateRow(state = updateState, onCheck = onCheckUpdate, onDownload = onDownloadUpdate, onCancel = onCancelUpdate, onRetry = onRetryUpdate)
    }
    val updateBanner: @Composable BoxScope.(Dp) -> Unit = { height ->
        UpdateBannerOverlay(
            banner = updateState.banner, onAction = onUpdateBannerAction, onDismiss = onDismissUpdateBanner,
            topBarHeight = height, bottomClearance = bottomClearance, modifier = Modifier.align(Alignment.TopCenter),
        )
    }

    InkSettingsContent(
        look = look,
        wallpaperAvailable = wallpaperAvailable,
        dark = dark,
        relays = relays,
        machine = machine,
        resolvedVersion = resolvedVersion,
        bottomClearance = bottomClearance,
        updateRow = updateRow,
        updateBanner = updateBanner,
        onMode = onMode,
        onAccent = onAccent,
        onOpenDrawer = { onOpenDrawer?.invoke() },
        onOpenMachineStatus = { rect ->
            if (machine != null) overlay = SettingsOverlay.MachineStatus(rect)
            else onPair(rect)
        },
        onOpenRelay = { rect -> overlay = SettingsOverlay.Relay(rect) },
        waitAlerts = waitAlerts,
        onWaitAlerts = onWaitAlerts,
        onPair = onPair,
        onRequestClear = { rect -> overlay = SettingsOverlay.ClearConfirm(rect) },
        onOpenAbout = { rect -> overlay = SettingsOverlay.About(rect) },
    )

    if (overlay !is SettingsOverlay.MachineStatus) {
        Box(Modifier.fillMaxSize()) { SnackHost(snack, Modifier.align(Alignment.BottomCenter), bottom = 88.dp) }
    }

    when (val o = overlay) {
        is SettingsOverlay.Relay -> RelayStatusSheet(
            relays = relays,
            onDismiss = { overlay = null },
            anchor = o.anchor,
            fromTop = false,
        )
        is SettingsOverlay.ClearConfirm -> ClaudercDialog(
            onDismiss = { overlay = null },
            title = "清除全部配对？",
            text = "这台手机会忘记所有中转服务器的凭证，需要重新扫码配对。",
            anchor = o.anchor,
            buttons = {
                val close = LocalMorphClose.current
                val confirm = LocalMorphConfirm.current
                TextAction("取消", onClick = { close?.invoke(null) ?: run { overlay = null } })
                TextAction("清除", onClick = {
                    if (confirm != null) confirm(onClearAll) else { overlay = null; onClearAll() }
                }, tone = TextTone.Danger)
            },
        )
        is SettingsOverlay.About -> ClaudercSheet(
            onDismiss = { overlay = null },
            anchor = o.anchor,
        ) {
            SheetHead("关于 clauderc", "手机远程查看和操作目标机后台 Claude 会话")
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Clauderc.spacing.page, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AboutMetaRow("版本", resolvedVersion, mono = true)
                AboutMetaRow("协议", "v1 · WebSocket Relay", mono = true)
                val onlineCount = machines.count { it.online }
                AboutMetaRow("目标机", "${onlineCount} 台在线 / ${machines.size} 台已配对", mono = false)
                machines.filter { it.claudeVersion.isNotEmpty() }.forEach { AboutMetaRow(it.name, "Claude Code ${it.claudeVersion}", mono = true) }
            }
            Spacer(Modifier.height(Clauderc.spacing.sp3))
        }
        is SettingsOverlay.MachineStatus -> if (machine != null) {
            DisposableEffect(machine.id) {
                onOpenUsage()
                onDispose { onCloseUsage() }
            }
            val renameable = groups.filter { it.canRename }
            InkStatusPanel(
                machine = machine,
                usage = usage,
                profileCount = renameable.size,
                anchor = o.anchor,
                onDismiss = { overlay = null },
                onManageProfiles = {
                    overlay = renameable.singleOrNull()?.let { SettingsOverlay.Rename(machine.id, it) } ?: SettingsOverlay.PickProfile(machine.id, o.anchor)
                },
                warmup = warmup,
                onToggleWarmupWeekly = onToggleWarmupWeekly,
                onToggleWarmupFiveHour = onToggleWarmupFiveHour,
                snack = snack,
            )
        }
        is SettingsOverlay.PickProfile -> if (o.machineId == machine?.id) {
            PickProfileSheet(groups, anchor = o.anchor, onDismiss = { overlay = null }) { overlay = SettingsOverlay.Rename(o.machineId, it) }
        } else {
            SideEffect { overlay = null }
        }
        is SettingsOverlay.Rename -> if (o.machineId == machine?.id) {
            RenameDialog(o.group, machine.name, onDismiss = { overlay = null }, onSave = { name -> onRenameProfile(o.group.profile.id, name) })
        } else {
            SideEffect { overlay = null }
        }
        null -> Unit
    }
}

private fun relaySummary(relays: List<RelayLink>): Pair<String?, String> {
    val host = relays.firstOrNull()?.host?.let { if (relays.size > 1) "$it 等 ${relays.size} 台" else it }
    return host to when {
        relays.isEmpty() -> "未配对"
        relays.all { it.state is ConnectionState.Connected } -> "已连接"
        relays.any { it.state is ConnectionState.Waiting } -> "重连中"
        else -> "连接中"
    }
}

@Composable
private fun AboutMetaRow(label: String, value: String, mono: Boolean) {
    val c = Clauderc.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), fontSize = Clauderc.fontSizes.label, color = c.fg3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontSize = if (mono) Clauderc.fontSizes.monoSm else Clauderc.fontSizes.label, fontFamily = if (mono) MonoFamily else null, color = c.fg)
    }
}

/**
 * One plain page without blocks (demo.html round 26): 外观 with the mode across the whole width and ten
 * colours in two lines of five, then 连接 and 关于.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InkSettingsContent(
    look: Appearance,
    wallpaperAvailable: Boolean,
    dark: Boolean,
    relays: List<RelayLink>,
    machine: Machine?,
    resolvedVersion: String,
    bottomClearance: Dp,
    updateRow: @Composable () -> Unit,
    updateBanner: @Composable BoxScope.(Dp) -> Unit,
    onMode: (ThemeMode, Offset) -> Unit,
    onAccent: (AccentChoice, Offset) -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenMachineStatus: (Rect?) -> Unit,
    onOpenRelay: (Rect?) -> Unit,
    waitAlerts: Boolean,
    onWaitAlerts: (Boolean) -> Unit,
    onPair: (Rect?) -> Unit,
    onRequestClear: (Rect?) -> Unit,
    onOpenAbout: (Rect?) -> Unit,
) {
    val c = Clauderc.colors
    val inkTopPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 70.dp

    @Composable
    fun SettingsRowContent(
        icon: ImageVector, title: String, tag: String, press: Modifier,
        danger: Boolean = false, subtitle: (@Composable () -> Unit)? = null, trailing: @Composable () -> Unit = {},
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .then(press)
                .heightIn(min = settingsRowMinHeight())
                .padding(horizontal = 18.dp, vertical = 10.dp)
                .testTag(tag),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = if (danger) c.danger else c.fg2, modifier = Modifier.size(20.dp))
            val label: @Composable (Modifier) -> Unit = { modifier ->
                Text(title, modifier = modifier, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = if (danger) c.danger else c.fg)
            }
            if (subtitle == null) label(Modifier.weight(1f)) else {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    label(Modifier)
                    subtitle()
                }
            }
            trailing()
        }
    }

    @Composable
    fun SettingsRow(
        icon: ImageVector, title: String, tag: String, onClick: (Rect?) -> Unit,
        danger: Boolean = false, subtitle: (@Composable () -> Unit)? = null, trailing: @Composable () -> Unit = {},
    ) {
        val anchor = rememberAnchorBox()
        val press = Modifier.captureAnchor(anchor).listRowPress(if (danger) PressRow.Danger else PressRow.Panel) { onClick(anchor.rect) }
        SettingsRowContent(icon, title, tag, press, danger, subtitle, trailing)
    }

    Box(Modifier.fillMaxSize().page()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = inkTopPad, bottom = bottomClearance),
        ) {
            Text("设置", Modifier.padding(horizontal = 24.dp), style = inkText(30.sp, 38.sp, c.fg, FontWeight.Medium))

            // No boxes: the sections stand apart by their titles and the space over them.
            InkSettingsSectionLabel("外观", first = true)
            InkSettingLabel("深浅色")
            ModeSegmentRow(look.mode, onMode)
            InkSettingLabel("点缀色", look.accent.label)
            val choices = AccentChoice.entries.filter { it != AccentChoice.Wallpaper || wallpaperAvailable }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).selectableGroup().testTag("inkSwatches")) {
                choices.chunked(5).forEach { line ->
                    Row(Modifier.fillMaxWidth()) {
                        line.forEach { choice -> Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) { InkSwatch(choice, choice == look.accent, dark, onAccent) } }
                        repeat(5 - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            InkSettingsSectionLabel("连接")
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                val (relayHost, relayStateText) = relaySummary(relays)
                SettingsRow(Symbols.Dns, "中转服务器", "settingsRelayRow", onOpenRelay,
                    subtitle = {
                        if (relayHost != null) {
                            Text(
                                relayHost,
                                fontFamily = MonoFamily,
                                fontSize = 13.sp,
                                color = c.fg2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                ) {
                    Text(relayStateText, fontSize = 14.sp, color = if (relayStateText == "已连接") c.ok.takeIf { it != Color.Transparent } ?: c.fg2 else c.fg2)
                }
                if (relays.isNotEmpty()) {
                    val press = remember { MutableInteractionSource() }
                    SettingsRowContent(
                        Symbols.Notifications, "等你时通知", "settingsWaitAlertsRow",
                        Modifier.toggleable(waitAlerts, press, PressIndication(row = PressRow.Panel), role = Role.Switch, onValueChange = onWaitAlerts),
                    ) { Switch(waitAlerts, press) }
                }
                SettingsRow(Symbols.QrCodeScanner, "配对新的目标机", "settingsPairRow", onPair) {
                    Icon(Symbols.ChevronRight, contentDescription = null, tint = c.faint, modifier = Modifier.size(18.dp))
                }
                if (relays.isNotEmpty()) SettingsRow(Symbols.Delete, "清除全部配对", "settingsClearPairingsRow", onRequestClear, danger = true)
            }

            InkSettingsSectionLabel("关于")
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                SettingsRow(Symbols.Description, "clauderc", "settingsAboutRow", onOpenAbout) {
                    Text(resolvedVersion, fontFamily = MonoFamily, fontSize = 13.sp, color = c.fg2)
                }
                updateRow()
            }
        }

        updateBanner(66.dp)

        InkTopBar(
            title = if (relays.isEmpty() && machine == null) "未配对" else machine?.name ?: "设置",
            online = machine?.online == true,
            showDot = machine != null,
            rightAction = InkTopRight.None,
            onOpenDrawer = onOpenDrawer,
            onPillClick = onOpenMachineStatus,
            onRightClick = {},
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun InkSettingsSectionLabel(text: String, first: Boolean = false) {
    Text(
        text,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = if (first) 8.dp else 28.dp, bottom = 6.dp),
        fontSize = 13.sp,
        color = Clauderc.colors.fg2,
    )
}

/** .set-l: one setting's name over its control, with what it stands at on the right. */
@Composable
private fun InkSettingLabel(text: String, value: String? = null) {
    val c = Clauderc.colors
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 8.dp)) {
        Text(text, Modifier.weight(1f).alignByBaseline(), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.fg)
        if (value != null) Text(value, Modifier.alignByBaseline(), fontSize = 14.sp, color = c.fg2)
    }
}

/** .sw: an accent colour, the picked one with a tick and a ring around it. */
@Composable
private fun InkSwatch(choice: AccentChoice, selected: Boolean, dark: Boolean, onPick: (AccentChoice, Offset) -> Unit) {
    val color = accentColor(choice, dark) ?: palette(dark).accent
    val ring = Clauderc.colors.fg
    val m = Clauderc.motion
    var center by remember { mutableStateOf(Offset.Zero) }
    val press = remember { MutableInteractionSource() }
    val on by animateFloatAsState(if (selected) 1f else 0f, tween(m.durFade, easing = m.easeEmph), label = "swatch")
    val size by animateFloatAsState(if (selected) 1f else 0f, tween(m.durS, easing = m.easeSpring), label = "swatchSize")
    Box(
        Modifier
            .size(38.dp)
            .onGloballyPositioned { center = it.boundsInRoot().center }
            .semantics { contentDescription = choice.label }
            .pressShrink(press, PressKind.Swatch)
            .selectable(selected, press, indication = null, role = Role.RadioButton) { onPick(choice, center) }
            .drawBehind {
                if (on > 0f) drawCircle(ring.copy(alpha = on), radius = (this.size.minDimension / 2 - 0.75.dp.toPx()) * (0.7f + 0.3f * size), style = Stroke(1.5.dp.toPx()))
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
            val tint = palette(dark, color).onAccent
            if (choice == AccentChoice.Wallpaper && on < 1f) Icon(Symbols.Wallpaper, contentDescription = null, tint = tint.copy(alpha = 1f - on), modifier = Modifier.size(14.dp))
            if (on > 0f) {
                Icon(
                    Symbols.Check, contentDescription = null, tint = tint,
                    modifier = Modifier.size(18.dp).graphicsLayer { alpha = on; scaleX = 0.6f + 0.4f * size; scaleY = scaleX },
                )
            }
        }
    }
}

@Composable
private fun ModeSegmentRow(
    picked: ThemeMode,
    onPick: (ThemeMode, Offset) -> Unit,
) {
    val c = Clauderc.colors
    val options = listOf(ThemeMode.System to "跟随系统", ThemeMode.Light to "浅色", ThemeMode.Dark to "深色")
    Row(
        Modifier
            .fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 44.dp).height(IntrinsicSize.Min)
            .clip(CircleShape)
            .background(c.surface2)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (mode, label) ->
            val on = mode == picked
            var center by remember { mutableStateOf(Offset.Zero) }
            val press = remember { MutableInteractionSource() }
            val pillBg = if (!on) Color.Transparent else c.inverse
            val pillFg = if (!on) c.fg2 else c.onInverse
            Box(
                Modifier
                    .weight(1f).fillMaxHeight()
                    .onGloballyPositioned { center = it.boundsInRoot().center }
                    .pressShrink(press, PressKind.Segment)
                    .clip(CircleShape)
                    .background(pillBg)
                    .selectable(on, press, controlPress(PressKind.Segment, if (on) PressTone.Primary else PressTone.Normal, corner = 100.dp), role = Role.RadioButton) { onPick(mode, center) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = pillFg,
                    maxLines = 1,
                )
            }
        }
    }
}
