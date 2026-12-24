package clauderc.app.sessions

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.lerp
import clauderc.app.protocol.Session
import clauderc.app.ui.components.OnlineDot
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import clauderc.app.protocol.Machine
import clauderc.app.ui.components.captureAnchor
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.components.rememberAnchorBox
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.inkText
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.pressShrink
import kotlinx.coroutines.launch

/** Right action slot of 浮墨's shared floating top bar (demo.html `drawTop`). */
enum class InkTopRight { Add, Refresh, None }

/**
 * 浮墨's floating top bar (demo.html `.top`):
 * subtle top-down gradient fade so scrolled text glides cleanly beneath the 3 floating controls:
 * left asymmetric 3-bar `.burger` orb, centered 40dp status/dir pill, and right `+` / refresh orb.
 */
@Composable
fun InkTopBar(
    title: String,
    online: Boolean,
    showDot: Boolean,
    rightAction: InkTopRight,
    rightEnabled: Boolean = true,
    onOpenDrawer: () -> Unit,
    onPillClick: (Rect?) -> Unit,
    onRightClick: (Rect?) -> Unit,
    modifier: Modifier = Modifier,
    rightDesc: String? = null,
) {
    val c = Clauderc.colors
    val pillAnchor = rememberAnchorBox()
    val rightAnchor = rememberAnchorBox()
    val spin = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    Row(
        modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to c.bg,
                    0.65f to c.bg,
                    1f to Color.Transparent,
                ),
            )
            .statusBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val drawerPress = remember { MutableInteractionSource() }
        Box(
            Modifier
                .pressShrink(drawerPress, PressKind.Icon)
                .size(48.dp)
                .inkSurface(c.float, c.edge, 24.dp)
                .clickable(drawerPress, controlPress(PressKind.Icon), role = Role.Button, onClick = onOpenDrawer)
                .semantics { contentDescription = "打开目录抽屉" }
                .testTag("inkDrawerButton"),
            contentAlignment = Alignment.Center,
        ) {
            // Asymmetric 3-bar burger matching demo.html `.burger` (20 / 15 / 10 dp).
            Canvas(Modifier.size(20.dp, 14.dp)) {
                val h = 1.6.dp.toPx()
                val gap = 5.dp.toPx()
                val r = CornerRadius(h / 2f, h / 2f)
                val widths = floatArrayOf(20.dp.toPx(), 15.dp.toPx(), 10.dp.toPx())
                widths.forEachIndexed { idx, w ->
                    val y = idx * (h + gap)
                    drawRoundRect(c.fg, Offset(0f, y), Size(w, h), r)
                }
            }
        }

        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            val pillPress = remember { MutableInteractionSource() }
            Row(
                Modifier
                    .captureAnchor(pillAnchor)
                    .widthIn(max = 244.dp)
                    .height(40.dp)
                    .pressShrink(pillPress, PressKind.Title)
                    .inkSurface(c.float, c.edge, 20.dp)
                    .clickable(pillPress, controlPress(PressKind.Title, corner = 100.dp), role = Role.Button) { onPillClick(pillAnchor.rect) }
                    .padding(start = 14.dp, end = 10.dp)
                    .testTag("inkMachinePill"),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showDot) {
                    OnlineDot(online)
                }
                Text(
                    title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = c.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(Symbols.ExpandMore, contentDescription = null, tint = c.fg2, modifier = Modifier.size(18.dp))
            }
        }

        when (rightAction) {
            InkTopRight.None -> Spacer(Modifier.size(48.dp))
            InkTopRight.Add, InkTopRight.Refresh -> {
                val addPress = remember { MutableInteractionSource() }
                val desc = rightDesc ?: if (rightAction == InkTopRight.Add) "新建会话" else "刷新"
                val icon = if (rightAction == InkTopRight.Add) Symbols.Add else Symbols.Refresh
                Box(
                    Modifier
                        .captureAnchor(rightAnchor)
                        .pressShrink(addPress, PressKind.Icon)
                        .size(48.dp)
                        .inkSurface(c.float, c.edge, 24.dp)
                        .clickable(addPress, controlPress(PressKind.Icon), enabled = rightEnabled, role = Role.Button) {
                            if (rightAction == InkTopRight.Refresh) {
                                scope.launch {
                                    spin.snapTo(0f)
                                    spin.animateTo(360f, tween(520, easing = Motion.inkEase))
                                    spin.snapTo(0f)
                                }
                            }
                            onRightClick(rightAnchor.rect)
                        }
                        .semantics { contentDescription = desc }
                        .testTag(if (rightAction == InkTopRight.Add) "inkAddButton" else "inkRefreshButton"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (rightEnabled) c.fg else c.faint,
                        modifier = Modifier
                            .size(21.dp)
                            .graphicsLayer { rotationZ = spin.value },
                    )
                }
            }
        }
    }
}

/**
 * 浮墨's signature push-aside drawer layout (demo.html `.phone.drawer-open .app`):
 * The drawer lives UNDERNEATH the main app. Opening shrinks the entire app (including the floating
 * nav bar) to 0.84x with 40dp corners and shifts it 290dp to the right; tapping the shrunk card
 * springs it smoothly back.
 *
 * Its first row searches the machine's sessions: the app goes all the way out, the drawer takes the whole
 * width and the row turns into the search field in its place. Back first puts the keyboard away, then
 * returns to the drawer as it was scrolled.
 */
@Composable
fun InkPushDrawerHost(
    open: Boolean,
    machine: Machine?,
    dirs: List<DirGroup>,
    totalSessions: Int,
    selectedDir: String?,
    onSelectDir: (String?) -> Unit,
    onScanPairAt: (Rect?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    sessions: List<Session> = emptyList(),
    /** Opens a session found by searching; its page has to be in place at once, the app layer brings it in. */
    onOpenSession: (Session) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val c = Clauderc.colors
    val density = LocalDensity.current
    val target = if (open) 1f else 0f
    val progress = if (!Motion.animationsEnabled()) rememberUpdatedState(target)
    else animateFloatAsState(target, tween(Motion.INK_DRAWER_MS, easing = Motion.inkEase), label = "inkDrawer")
    val p by progress
    val visible by remember(progress) { derivedStateOf { p > 0.01f } }
    var finding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val q by animateFloatAsState(if (finding) 1f else 0f, tween(if (open) InkMotion.durM else Motion.INK_DRAWER_MS, easing = Motion.inkEase), label = "inkFind")
    val swap by animateFloatAsState(if (finding) 1f else 0f, tween(InkMotion.durFade, easing = Motion.inkEase), label = "inkFindSwap")
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    @OptIn(ExperimentalLayoutApi::class)
    val typing = WindowInsets.isImeVisible
    LaunchedEffect(open) { if (!open) finding = false }
    LaunchedEffect(finding) { if (finding) focus.requestFocus() else focusManager.clearFocus() }
    val scanAnchor = rememberAnchorBox()
    BackHandler(enabled = open, onBack = onClose)
    BackHandler(enabled = open && finding) { if (typing) keyboard?.hide() else finding = false }

    Box(modifier.fillMaxSize().background(c.bg)) {
        // Layer 1 (underneath): the directory drawer with bottom-left 56dp QR scan orb.
        if (open || visible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = p
                        translationX = with(density) { (-24).dp.toPx() } * (1f - p)
                    }
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .testTag("inkDrawer"),
            ) {
                Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
                    Row(
                        Modifier.padding(start = 26.dp, end = 20.dp, bottom = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BrandMark()
                        Text("clauderc", fontSize = 24.sp, fontWeight = FontWeight.Medium, color = c.fg)
                    }
                    HorizontalDivider(Modifier.padding(start = 24.dp, bottom = 12.dp).width(248.dp), thickness = 1.dp, color = c.edge)
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(52.dp), contentAlignment = Alignment.CenterStart) {
                        if (swap < 1f) {
                            Row(
                                Modifier
                                    .graphicsLayer { alpha = 1f - swap }
                                    .width(270.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(22.dp))
                                    .listRowPress(PressRow.Panel, enabled = open && !finding) { query = ""; finding = true }
                                    .padding(horizontal = 14.dp)
                                    .testTag("inkDrawerFind"),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Symbols.Search, contentDescription = null, tint = c.fg2, modifier = Modifier.size(22.dp))
                                Text("搜索会话", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.fg)
                            }
                        }
                        if (finding || swap > 0f) {
                            SearchField(query, { query = it }, focus, Modifier.graphicsLayer { alpha = swap }.width(lerp(270.dp, maxWidth, q)).height(48.dp))
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp)) {
                        val scroll = rememberScrollState()
                        if (swap < 1f) Column(
                            Modifier
                                .graphicsLayer { alpha = 1f - swap }
                                .width(286.dp)
                                .fillMaxHeight()
                                .verticalScroll(scroll)
                                .padding(bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            DrawerRow(
                                icon = Symbols.Forum,
                                title = "全部目录",
                                subtitle = "${machine?.name ?: "未配对"} · $totalSessions 个会话",
                                selected = selectedDir == null,
                                onClick = { if (open && !finding) onSelectDir(null) },
                            )
                            if (dirs.isNotEmpty()) {
                                Text(
                                    "目录",
                                    modifier = Modifier.padding(start = 28.dp, top = 12.dp, bottom = 6.dp),
                                    fontSize = 13.sp,
                                    color = c.fg2,
                                )
                                dirs.forEach { d ->
                                    val sub = buildString {
                                        append("${d.sessions.size} 个会话")
                                        d.currentBranch?.let { append(" · $it") }
                                    }
                                    DrawerRow(
                                        icon = Symbols.Folder,
                                        title = d.title,
                                        subtitle = sub,
                                        selected = selectedDir == d.cwd,
                                        onClick = { if (open && !finding) onSelectDir(d.cwd) },
                                    )
                                }
                            }
                        }
                        if (finding || swap > 0f) {
                            SearchHits(
                                sessions, dirs, query, enabled = machine?.online == true,
                                onOpen = { s -> if (finding) { onOpenSession(s); finding = false; onClose() } },
                                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = swap },
                            )
                        }
                    }
                }
                if (swap < 1f) {
                    val scanPress = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 24.dp, bottom = 24.dp)
                            .graphicsLayer { alpha = 1f - swap }
                            .captureAnchor(scanAnchor)
                            .pressShrink(scanPress, PressKind.Icon)
                            .size(56.dp)
                            .shadow(if (c.isDark) 0.dp else 10.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
                            .inkSurface(c.float, c.edge, 28.dp)
                            .clickable(scanPress, controlPress(PressKind.Icon), enabled = !finding, role = Role.Button) { onScanPairAt(scanAnchor.rect) }
                            .semantics { contentDescription = "扫码配对" }
                            .testTag("inkDrawerScanOrb"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Symbols.QrCodeScanner, contentDescription = null, tint = c.fg, modifier = Modifier.size(23.dp))
                    }
                }
            }
        }

        // Layer 2 (on top): the entire app shrinking & pushing right into a 40dp rounded card.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    translationX = lerp(with(density) { 290.dp.toPx() } * p, size.width, q)
                    val s = lerp(1f, 0.84f, p)
                    scaleX = s
                    scaleY = s
                    shape = RoundedCornerShape((40f * p).dp)
                    clip = p > 0.001f
                    shadowElevation = with(density) { (28f * p).dp.toPx() }
                }
                .drawWithContent {
                    drawContent()
                    if (visible) drawRoundRect(c.edge, cornerRadius = CornerRadius(40.dp.toPx() * p), style = Stroke(2.dp.toPx()))
                }
                .background(c.bg)
                .testTag("inkAppLayer"),
        ) {
            content()
            if (open) {
                // Tapping the shrunk right-hand card closes the drawer without triggering app content.
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClose)
                        .testTag("inkDrawerCloseTap"),
                )
            }
        }
    }
}

/** .dr-mark: the launcher icon's paper plane, drawn from design/app-icon/icon.svg, in the theme's colours. */
@Composable
private fun BrandMark() {
    val c = Clauderc.colors
    val plane = remember(c.accent, c.fg) {
        val fold = c.accent.run { copy(red = red * 0.8f, green = green * 0.8f, blue = blue * 0.8f) }
        ImageVector.Builder("plane", 38.dp, 25.dp, 50.1f, 33.2f).apply {
            addGroup(translationX = -28.9f, translationY = -37.9f)
            addPath(addPathNodes("M28.91,49.99 Q53.73,43.22 78.91,37.94 Q57.24,46.55 35.8,54.98 Q32.24,52.66 28.91,49.99 Z"), fill = SolidColor(c.accent))
            addPath(addPathNodes("M37.82,56.46 Q58.48,47.85 78.91,37.94 Q60.03,53.26 40.08,66.68 Q38.77,61.69 37.82,56.46 Z"), fill = SolidColor(fold))
            addPath(addPathNodes("M46.96,63.71 Q63.83,51.71 78.91,37.94 L56.29,71.07 L46.96,63.71 Z"), fill = SolidColor(c.fg))
            clearGroup()
        }.build()
    }
    Image(plane, contentDescription = null)
}

@Composable
private fun DrawerRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = Clauderc.colors
    val shape = RoundedCornerShape(22.dp)
    Row(
        Modifier
            .width(268.dp)
            .padding(start = 14.dp, top = 2.dp, bottom = 2.dp)
            .clip(shape)
            .background(if (selected) c.card else Color.Transparent)
            .then(if (selected) Modifier.border(1.dp, c.edge, shape) else Modifier)
            .listRowPress(PressRow.Panel, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) c.fg else c.fg2, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 13.sp, color = c.fg2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * 浮墨's signature oversized two-tab switcher with a hand-painted ink brush stroke gliding beneath
 * the active label on `--goo` spring (demo.html `.brush-tabs`, shared by Sessions 活跃/全部 and Git 时间线/改动).
 */
@Composable
fun InkBrushTabs(
    labels: List<Pair<String, String?>>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    brush: Int = selected,
    allFocus: FocusRequester? = null,
) {
    val c = Clauderc.colors
    val density = LocalDensity.current
    val slots = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val active = slots[brush]
    val padPx = with(density) { 8.dp.toPx() }
    val targetLeft = active?.let { it.first - padPx } ?: 0f
    val targetWidth = active?.let { it.second + padPx * 2f } ?: 0f
    val brushLeft by animateFloatAsState(targetLeft, tween(Motion.INK_BRUSH_MS, easing = Motion.inkGoo), label = "brushL")
    val brushWidth by animateFloatAsState(targetWidth, tween(Motion.INK_BRUSH_MS, easing = Motion.inkGoo), label = "brushW")

    Box(
        modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 14.dp)
            .drawBehind {
                if (brushWidth > 1f) {
                    // Exact hand-painted SVG brush path from demo.html (viewBox 0 0 100 30) mapped to active label.
                    val bx = brushLeft
                    val by = with(density) { 18.dp.toPx() }
                    val bw = brushWidth
                    val bh = with(density) { 26.dp.toPx() }
                    fun sx(x: Float) = bx + (x / 100f) * bw
                    fun sy(y: Float) = by + (y / 30f) * bh
                    val path = Path().apply {
                        moveTo(sx(3f), sy(13f))
                        cubicTo(sx(14f), sy(6f), sx(38f), sy(9f), sx(58f), sy(7f))
                        cubicTo(sx(78f), sy(5f), sx(90f), sy(5f), sx(97f), sy(10f))
                        cubicTo(sx(100f), sy(15f), sx(97f), sy(22f), sx(88f), sy(24f))
                        cubicTo(sx(70f), sy(26f), sx(46f), sy(23f), sx(27f), sy(26f))
                        cubicTo(sx(14f), sy(28f), sx(5f), sy(25f), sx(2f), sy(20f))
                        close()
                    }
                    drawPath(path, c.surface2)
                }
            }
            .testTag("inkBrushTabs"),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            labels.forEachIndexed { idx, (text, badge) ->
                val on = idx == selected
                val press = remember { MutableInteractionSource() }
                val hit by pressProgress(press, PressKind.Segment)
                Row(
                    Modifier
                        .onGloballyPositioned { coords ->
                            slots[idx] = coords.positionInParent().x to coords.size.width.toFloat()
                        }
                        .pressShrink(press, PressKind.Segment)
                        .then(if (idx == 1 && allFocus != null) Modifier.focusRequester(allFocus).focusProperties { canFocus = true } else Modifier)
                        .selectable(on, press, indication = null, role = Role.Tab) { onSelect(idx) }
                        .testTag("brushTab:$idx"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text,
                        style = inkText(30.sp, 38.sp, if (on) c.fg else lerp(c.faint, c.fg, hit), FontWeight.Medium),
                    )
                    if (!badge.isNullOrEmpty()) {
                        Text(
                            badge,
                            modifier = Modifier.padding(top = 4.dp),
                            fontSize = 15.sp,
                            color = c.fg3,
                        )
                    }
                }
            }
        }
    }
}
