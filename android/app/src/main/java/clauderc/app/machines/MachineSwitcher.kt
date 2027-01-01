package clauderc.app.machines

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.selected
import clauderc.app.protocol.UsageWindow
import clauderc.app.ui.components.LocalMorphLeave
import clauderc.app.ui.components.WaitDot
import clauderc.app.ui.theme.inkText
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.PressRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.net.ConnectionState
import clauderc.app.net.RelayLink
import clauderc.app.protocol.Machine
import clauderc.app.protocol.Session
import clauderc.app.protocol.SessionList
import clauderc.app.protocol.UsageResponse
import clauderc.app.sessions.display
import clauderc.app.ui.TimeText
import clauderc.app.ui.components.AccountMetaRow
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.Glyph
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.MorphOverlay
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.SnackState
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.components.StatusGlyph
import clauderc.app.ui.components.WarmupControls
import clauderc.app.ui.components.WarmupUiState
import clauderc.app.ui.waitWord
import kotlin.math.roundToInt
import clauderc.app.ui.needsYou
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.OsIcons
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.resolveMachineOs

/** Bottom space so the last row clears the floating nav bar (.screen.has-nav .content). */
val NavClearance @Composable get() = 92.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** A session on an online machine currently waiting for the user's permission, answer or reply. */
data class PendingEntry(
    val machineId: String,
    val machineName: String,
    val session: Session,
    val os: String? = null,
)

/**
 * All sessions waiting for the user across currently online machines.
 * Sessions on [preferredMachineId] come first, then other online machines, newest active first.
 */
fun collectPendingOnline(
    machines: List<Machine>?,
    sessions: Map<String, SessionList>,
    preferredMachineId: String? = null,
): List<PendingEntry> {
    if (machines.isNullOrEmpty()) return emptyList()
    val online = machines.filter { it.online }.associateBy { it.id }
    return sessions.entries.flatMap { (id, list) ->
        val m = online[id] ?: return@flatMap emptyList()
        list.sessions.filter(::needsYou).map { s -> PendingEntry(m.id, m.name, s, m.os) }
    }.sortedWith(
        compareByDescending<PendingEntry> { it.machineId == preferredMachineId }
            .thenByDescending { it.session.lastActiveAt },
    )
}

/** 浮墨's panel title (demo.html .pn-title). */
@Composable
internal fun InkPanelTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
        style = inkText(24.sp, 32.sp, Clauderc.colors.fg, FontWeight.SemiBold),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The panel of 浮墨's bottom-right orb (demo.html `machinePanel`): the sessions waiting on any machine under
 * 「等你」, then the machines to switch to. A session opens without waiting for the panel to shrink.
 */
@Composable
fun InkHubSheet(
    pending: List<PendingEntry>,
    machines: List<Machine>,
    currentMachineId: String?,
    onDismiss: () -> Unit,
    onOpenPending: (PendingEntry) -> Unit,
    onSelectMachine: (Machine) -> Unit,
    onPair: () -> Unit,
    anchor: Rect? = null,
) {
    val c = Clauderc.colors
    MorphOverlay(onDismiss = onDismiss, anchor = anchor) {
        val close = LocalMorphClose.current
        val leave = LocalMorphLeave.current
        fun dismissThen(action: () -> Unit) {
            if (close != null) close(action) else { onDismiss(); action() }
        }
        InkPanelTitle(if (pending.isEmpty()) "目标机" else "等你")
        pending.forEach { entry -> WaitingRow(entry) { if (leave != null) leave { onOpenPending(entry) } else { onDismiss(); onOpenPending(entry) } } }
        if (pending.isNotEmpty()) HorizontalDivider(Modifier.padding(horizontal = 22.dp, vertical = 8.dp), thickness = 1.dp, color = c.edge)
        machines.forEach { m -> MachineRow(m, current = m.id == currentMachineId) { dismissThen { onSelectMachine(m) } } }
        // Dashed circle + 「添加目标机」 matching demo.html .pm .dashed
        Row(
            Modifier
                .fillMaxWidth()
                .listRowPress(PressRow.Panel) { dismissThen(onPair) }
                .padding(start = 18.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .drawBehind {
                        drawCircle(
                            color = c.faint,
                            radius = size.minDimension / 2f - 1.dp.toPx(),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                            ),
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Symbols.Add, contentDescription = null, tint = c.fg2, modifier = Modifier.size(18.dp))
            }
            Text("添加目标机", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.fg)
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** One waiting session: its name over 「目标机 · 待确认 · 那句话」 (demo.html .wq). */
@Composable
private fun WaitingRow(entry: PendingEntry, onClick: () -> Unit) {
    val c = Clauderc.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .listRowPress(PressRow.Panel, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .testTag("waitingRow:${entry.session.id}"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WaitDot()
        Column(Modifier.weight(1f)) {
            Text(display(entry.session), style = inkText(17.sp, 24.sp, c.fg, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildAnnotatedString {
                    append(entry.machineName)
                    append(" · ")
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.fg)) { append(waitWord(entry.session)) }
                    entry.session.detail?.takeIf { it.isNotBlank() }?.let { append(" · ${it.trim()}") }
                },
                style = inkText(14.sp, 22.sp, c.fg2),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One machine: its OS, name, online status and a tick on the current one (demo.html .mc). */
@Composable
private fun MachineRow(m: Machine, current: Boolean, onClick: () -> Unit) {
    val c = Clauderc.colors
    val nameColor = if (m.online) c.fg else c.fg2
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .listRowPress(PressRow.Panel, onClick = onClick)
            .padding(start = 18.dp, end = 20.dp, top = 6.dp, bottom = 6.dp)
            .semantics { selected = current }
            .testTag("machineRow:${m.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).testTag("machineOs:${m.id}"), contentAlignment = Alignment.Center) {
            Icon(OsIcons.forOs(resolveMachineOs(m.os)), contentDescription = null, tint = nameColor, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(14.dp))
        // Keep name and status on one row when room allows; on narrow screens or large fonts where a long
        // offline timestamp would squeeze the machine name unreadable, drop the status onto a second line.
        Layout(
            modifier = Modifier.weight(1f),
            content = {
                Text(
                    m.name,
                    fontSize = 16.sp,
                    fontWeight = if (m.online) FontWeight.Medium else FontWeight.Normal,
                    color = nameColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (m.online) "在线" else "离线 · ${TimeText.clock(m.lastSeenAt)}",
                    fontSize = 14.sp,
                    color = c.fg2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        ) { measurables, constraints ->
            val maxW = constraints.maxWidth
            val hGap = 10.dp.roundToPx()
            val vGap = 2.dp.roundToPx()
            val statusMeasurable = measurables[1]
            val nameMeasurable = measurables[0]
            val status = statusMeasurable.measure(Constraints(maxWidth = maxW))
            val nameNatural = nameMeasurable.maxIntrinsicWidth(Constraints.Infinity)
            val minName = minOf(nameNatural, 72.dp.roundToPx())
            val oneLineNameMax = (maxW - status.width - hGap).coerceAtLeast(0)
            if (oneLineNameMax >= minName) {
                val name = nameMeasurable.measure(Constraints(maxWidth = oneLineNameMax))
                val height = maxOf(name.height, status.height)
                layout(maxW, height) {
                    name.placeRelative(0, (height - name.height) / 2)
                    status.placeRelative(maxW - status.width, (height - status.height) / 2)
                }
            } else {
                val name = nameMeasurable.measure(Constraints(maxWidth = maxW))
                val height = name.height + vGap + status.height
                layout(maxW, height) {
                    name.placeRelative(0, 0)
                    status.placeRelative(0, name.height + vGap)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.size(20.dp)) {
            if (current) Icon(Symbols.Check, contentDescription = "当前", tint = c.fg, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * The panel of 浮墨's pill at the top (demo.html `statusPanel`): how much of its limits the current machine
 * has used, its account and warmup switches. Numbers that could not be read are left out, never the old ones.
 */
@Composable
fun InkStatusPanel(
    machine: Machine,
    usage: UsageResponse?,
    /** How many profiles can be renamed; without any the panel does not offer it. */
    profileCount: Int,
    anchor: Rect?,
    onDismiss: () -> Unit,
    onManageProfiles: () -> Unit,
    warmup: WarmupUiState = WarmupUiState(),
    onToggleWarmupWeekly: () -> Unit = {},
    onToggleWarmupFiveHour: () -> Unit = {},
    snack: SnackState? = null,
) {
    val c = Clauderc.colors
    MorphOverlay(onDismiss = onDismiss, anchor = anchor, fromTop = true, tag = "inkStatusPanel", snack = snack) {
        val close = LocalMorphClose.current
        fun dismissThen(action: () -> Unit) {
            if (close != null) close(action) else { onDismiss(); action() }
        }
        Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            InkPanelTitle(machine.name)
            val known = usage?.takeIf { machine.online }
            if (known == null) {
                Text(
                    if (machine.online) "在线" else "离线 · ${TimeText.clock(machine.lastSeenAt)}",
                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
                    fontSize = 14.sp,
                    color = c.fg2,
                )
            }
            if (known != null && known.available && known.stale == null) {
                known.fiveHour?.let { UsageBar("5 小时", it) }
                known.sevenDay?.let { UsageBar("每周", it) }
            }
            known?.account?.let { account ->
                AccountMetaRow(account, Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp))
                WarmupControls(
                    warmup = warmup,
                    onToggleWeekly = onToggleWarmupWeekly,
                    onToggleFiveHour = onToggleWarmupFiveHour,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            if (profileCount > 0) {
                HorizontalDivider(Modifier.padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 8.dp), thickness = 1.dp, color = c.edge)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .listRowPress(PressRow.Panel) { dismissThen(onManageProfiles) }
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Symbols.Edit, contentDescription = null, tint = c.fg2, modifier = Modifier.size(20.dp))
                    Text("管理启动档位名", modifier = Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.fg)
                    Text("$profileCount 档", fontSize = 14.sp, color = c.fg2)
                    Icon(Symbols.ChevronRight, contentDescription = null, tint = c.faint, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** One limit: the share used in large figures, when it starts over, and a bar (demo.html .us). */
@Composable
private fun UsageBar(label: String, window: UsageWindow) {
    val c = Clauderc.colors
    val pct = window.utilization.roundToInt().coerceIn(0, 100)
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$pct%", Modifier.alignByBaseline(), style = inkText(24.sp, 32.sp, c.fg, FontWeight.SemiBold))
            Text(label, Modifier.alignByBaseline().weight(1f), fontSize = 13.sp, color = c.fg2)
            window.resetsAt?.let { Text(TimeText.resets(it), Modifier.alignByBaseline(), fontSize = 13.sp, color = c.fg2) }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(c.surface2)) {
            Box(Modifier.fillMaxWidth(pct / 100f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(c.fg))
        }
    }
}

/** Shared live relay connection status panel (used from 浮墨's status panel & settings「中转服务器」). */
@Composable
fun RelayStatusSheet(
    relays: List<RelayLink>,
    onDismiss: () -> Unit,
    anchor: Rect? = null,
    fromTop: Boolean = false,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    ClaudercSheet(onDismiss = onDismiss, anchor = anchor, fromTop = fromTop) {
        SheetHead("中转服务器", if (relays.isEmpty()) "扫描目标机二维码后会自动连接中转服务器" else "当前已配对的中转连接状态")
        if (relays.isEmpty()) {
            Text(
                "尚未配对目标机",
                modifier = Modifier.padding(horizontal = sp.page, vertical = sp.sp3),
                fontSize = Clauderc.fontSizes.label,
                color = c.fg3,
            )
        } else {
            relays.forEach { link ->
                val status = when (link.state) {
                    ConnectionState.Connected -> "已连接"
                    ConnectionState.Connecting -> "正在连接"
                    is ConnectionState.Waiting -> "等待重连"
                    ConnectionState.Revoked -> "凭证已被吊销，请重新配对"
                    ConnectionState.Idle -> "未连接"
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = sp.page, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (link.state) {
                        ConnectionState.Connected -> StatusGlyph(Glyph.On)
                        ConnectionState.Connecting -> Spinner(size = 12.dp, color = c.fg2)
                        ConnectionState.Revoked -> StatusGlyph(Glyph.Need)
                        else -> StatusGlyph(Glyph.Stop)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(link.host, fontFamily = MonoFamily, fontSize = 14.sp, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(status, fontSize = 12.5.sp, color = c.fg2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.height(sp.sp2))
    }
}
