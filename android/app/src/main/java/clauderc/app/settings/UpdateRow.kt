package clauderc.app.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import clauderc.app.ui.components.Spinner
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercColors
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.PressTone
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.pressShrink
import kotlin.math.roundToInt

private enum class UpdateSlot { Action, Progress, Verifying }

/** Every button's tappable square, however small the shape drawn inside it. */
private val TapTarget = 48.dp

/** From here up a row's text no longer fits beside its buttons, so they are stacked. */
private const val STACKED_FONT_SCALE = 1.5f

@Composable
private fun stackedForFont() = LocalDensity.current.fontScale >= STACKED_FONT_SCALE

/** The least height of one settings row (demo.html `.sitem`). */
@Composable
internal fun settingsRowMinHeight(): Dp = 56.dp

/** The 「检查更新」 row directly below 「clauderc」 (demo.html `.upd-wrap`). */
@Composable
internal fun UpdateRow(
    state: UpdateState,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val ease = m.easeEmph

    val rowStateText = when (state.phase) {
        UpdatePhase.Checking -> "正在检查更新"
        UpdatePhase.Downloading -> "正在下载"
        UpdatePhase.Verifying -> if (state.release == null) "正在校验" else null
        UpdatePhase.Interrupted -> "下载中断"
        UpdatePhase.Available, UpdatePhase.BadHash, UpdatePhase.BadSig -> state.release?.let { "有新版本 ${it.version}" }
        UpdatePhase.Idle -> null
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .listRowPress(PressRow.Panel, enabled = !state.isBusy, role = Role.Button, onClick = onCheck)
                .heightIn(min = settingsRowMinHeight())
                .padding(horizontal = 18.dp, vertical = 10.dp)
                .semantics { if (rowStateText != null) stateDescription = rowStateText }
                .testTag("settingsUpdateRow"),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Symbols.SystemUpdate, contentDescription = null, tint = c.fg2, modifier = Modifier.size(20.dp))
            Text(
                "检查更新",
                modifier = Modifier.weight(1f),
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = c.fg,
            )
            UpdateTailGlyph(state.phase, animated)
        }

        // Keep the version and active slot visible while the expand container collapses.
        var shownVersion by remember { mutableStateOf("") }
        state.release?.version?.let { shownVersion = it }
        var shownSlot by remember { mutableStateOf(UpdateSlot.Action) }
        when (state.phase) {
            UpdatePhase.Available, UpdatePhase.BadHash, UpdatePhase.BadSig -> shownSlot = UpdateSlot.Action
            UpdatePhase.Downloading, UpdatePhase.Interrupted -> shownSlot = UpdateSlot.Progress
            UpdatePhase.Verifying -> shownSlot = UpdateSlot.Verifying
            UpdatePhase.Idle, UpdatePhase.Checking -> Unit
        }

        AnimatedVisibility(
            visible = state.isExpanded,
            enter = if (animated) expandVertically(tween(m.durM, easing = ease), expandFrom = Alignment.Top) + fadeIn(tween(m.durS, easing = ease)) else EnterTransition.None,
            exit = if (animated) shrinkVertically(tween(m.durM, easing = ease), shrinkTowards = Alignment.Top) + fadeOut(tween(m.durS, easing = ease)) else ExitTransition.None,
        ) {
            val stacked = stackedForFont()
            val bodyPadding = Modifier.padding(start = if (stacked) 18.dp else 54.dp, end = if (stacked) 12.dp else 10.dp, top = 2.dp, bottom = 10.dp)
            FlowRow(
                Modifier.fillMaxWidth().then(bodyPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(if (stacked) 8.dp else 6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    shownVersion,
                    fontFamily = MonoFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.fg,
                    maxLines = 1,
                )
                val slotWidth = if (stacked && shownSlot == UpdateSlot.Progress) Modifier.fillMaxWidth() else Modifier.weight(1f).widthIn(min = 180.dp)
                Box(slotWidth.heightIn(min = TapTarget), contentAlignment = Alignment.CenterEnd) {
                    AnimatedContent(
                        targetState = shownSlot,
                        transitionSpec = {
                            if (animated) {
                                (fadeIn(tween(m.durS, easing = ease)) + scaleIn(tween(m.durM, easing = ease), initialScale = 0.94f))
                                    .togetherWith(fadeOut(tween(m.durS, easing = ease)) + scaleOut(tween(m.durM, easing = ease), targetScale = 0.94f))
                            } else {
                                EnterTransition.None.togetherWith(ExitTransition.None)
                            }
                        },
                        contentAlignment = Alignment.CenterEnd,
                        label = "updateSlot",
                    ) { slot ->
                        when (slot) {
                            UpdateSlot.Action -> UpdatePrimaryButton(
                                label = if (state.phase == UpdatePhase.BadHash) "重新下载" else "下载安装",
                                compact = false,
                                modifier = Modifier.testTag("updateDownload"),
                                onClick = onDownload,
                            )
                            UpdateSlot.Progress -> UpdateProgressSlot(state.progress, state.phase == UpdatePhase.Interrupted, animated, onCancel, onRetry)
                            UpdateSlot.Verifying -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Spinner(
                                    modifier = Modifier.semantics { hideFromAccessibility() },
                                    size = 16.dp, color = c.fg2,
                                )
                                Text("正在校验", fontSize = 13.sp, color = c.fg2)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateTailGlyph(phase: UpdatePhase, animated: Boolean) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val ease = m.easeEmph
    val showSpin = phase == UpdatePhase.Checking
    val showRefresh = phase == UpdatePhase.Available || phase == UpdatePhase.BadHash || phase == UpdatePhase.BadSig || phase == UpdatePhase.Interrupted
    val alphaSpec = if (animated) tween<Float>(m.durS, easing = ease) else snap()
    val scaleSpec = if (animated) tween<Float>(m.durM, easing = ease) else snap()

    val spinAlpha by animateFloatAsState(if (showSpin) 1f else 0f, alphaSpec, label = "updSpinAlpha")
    val spinScale by animateFloatAsState(if (showSpin) 1f else 0.5f, scaleSpec, label = "updSpinScale")
    val refreshAlpha by animateFloatAsState(if (showRefresh) 1f else 0f, alphaSpec, label = "updRefreshAlpha")
    val refreshScale by animateFloatAsState(if (showRefresh) 1f else 0.5f, scaleSpec, label = "updRefreshScale")

    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        if (showRefresh || refreshAlpha > 0.01f) {
            Icon(
                Symbols.Refresh, contentDescription = null, tint = c.faint,
                modifier = Modifier.size(19.dp).graphicsLayer { alpha = refreshAlpha; scaleX = refreshScale; scaleY = refreshScale },
            )
        }
        if (showSpin || spinAlpha > 0.01f) {
            Spinner(
                size = 16.dp, color = c.fg2,
                modifier = Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = spinAlpha; scaleX = spinScale; scaleY = spinScale },
            )
        }
    }
}

@Composable
private fun UpdateProgressSlot(
    progress: Float,
    interrupted: Boolean,
    animated: Boolean,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val c = Clauderc.colors
    val clamped = progress.coerceIn(0f, 1f)
    val pct = (clamped * 100f).roundToInt().coerceIn(0, 100)
    val colorSpec = if (animated) tween<Color>(Clauderc.motion.durS) else snap()
    val fillColor by animateColorAsState(if (interrupted) c.danger else primaryBg(c), colorSpec, label = "updFillColor")
    val pctColor by animateColorAsState(if (interrupted) c.danger else c.fg2, colorSpec, label = "updPctColor")
    val trackHeight = 4.dp
    val trackShape = RoundedCornerShape(2.dp)
    val trackBg = c.surface2

    val stacked = stackedForFont()
    val track: @Composable (Modifier) -> Unit = { modifier ->
        Box(
            modifier
                .height(trackHeight)
                .clip(trackShape)
                .background(trackBg)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) }
                .testTag("updateProgress"),
        ) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(clamped).background(fillColor))
        }
    }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (!stacked) track(Modifier.weight(1f))
            Text(
                "$pct%",
                modifier = Modifier.widthIn(min = 34.dp).semantics { hideFromAccessibility() },
                fontFamily = MonoFamily,
                fontSize = 12.sp,
                color = pctColor,
                textAlign = if (stacked) TextAlign.Start else TextAlign.End,
                maxLines = 1,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
            if (stacked) Spacer(Modifier.weight(1f))
            if (interrupted) {
                UpdatePrimaryButton("重试", compact = true, modifier = Modifier.testTag("updateRetry"), onClick = onRetry)
            } else {
                UpdateCloseIconButton("取消下载", filled = true, modifier = Modifier.testTag("updateCancel"), onClick = onCancel)
            }
        }
        if (stacked) track(Modifier.fillMaxWidth())
    }
}

@Composable
private fun UpdatePrimaryButton(label: String, compact: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val bg = primaryBg(c)
    val surface = Modifier.clip(CircleShape).background(bg)

    Box(
        modifier
            .sizeIn(minWidth = TapTarget, minHeight = TapTarget)
            .clickable(press, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .pressShrink(press, PressKind.Button)
                .then(surface)
                .indication(press, controlPress(PressKind.Button, PressTone.Primary, corner = 100.dp))
                .heightIn(min = if (compact) 30.dp else 34.dp)
                .padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 5.dp else 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = primaryFg(c),
                fontSize = if (compact) 12.5.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun UpdateCloseIconButton(label: String, filled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val restBg = if (!filled) Color.Transparent else c.surface2
    val baseFg = if (filled) c.fg2 else c.fg3
    val hit = lerp(c.surface2, c.fg, 0.14f)

    Box(
        modifier
            .size(TapTarget)
            .clickable(press, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .pressShrink(press, PressKind.Icon)
                .size(30.dp)
                .clip(CircleShape)
                .background(restBg)
                .indication(press, controlPress(PressKind.Icon, fill = hit, corner = 100.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Symbols.Close, contentDescription = null, tint = baseFg, modifier = Modifier.size(if (filled) 17.dp else 18.dp))
        }
    }
}

/**
 * Floating error card sliding out from under the top bar; re-emitting the same message nudges sideways.
 * It is as wide as its text asks for and never reaches below [bottomClearance]: longer text scrolls inside.
 */
@Composable
internal fun UpdateBannerOverlay(
    banner: UpdateBanner?,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    topBarHeight: Dp,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val animated = Motion.animationsEnabled()
    val ease = m.easeEmph

    var shown by remember { mutableStateOf<UpdateBanner?>(null) }
    banner?.let { shown = it }

    val shake = remember { Animatable(1f) }
    var last by remember { mutableStateOf<UpdateBanner?>(null) }
    LaunchedEffect(banner) {
        val prev = last
        last = banner
        if (animated && prev != null && banner != null && banner.serial != prev.serial && banner.message == prev.message) {
            shake.snapTo(0f)
            shake.animateTo(1f, tween(240))
        }
    }

    val extraPx = with(LocalDensity.current) { 18.dp.roundToPx() }
    val hPad = 14.dp
    val stacked = stackedForFont()

    // The card slides out from under the bar, so only its top is clipped; its shadow spreads on the other sides.
    val underBar = Modifier.drawWithContent { clipRect(-size.width, 0f, size.width * 2f, size.height * 2f) { this@drawWithContent.drawContent() } }
    Box(
        modifier.fillMaxWidth().statusBarsPadding().padding(top = topBarHeight, bottom = bottomClearance).then(underBar),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = banner != null,
            enter = if (animated) slideInVertically(tween(m.durM, easing = ease)) { -it - extraPx } + fadeIn(tween(m.durS, easing = ease)) else EnterTransition.None,
            exit = if (animated) slideOutVertically(tween(m.durS, easing = m.easeEmphIn)) { -it - extraPx } + fadeOut(tween(m.durS, easing = m.easeEmphIn)) else ExitTransition.None,
        ) {
            val current = shown ?: return@AnimatedVisibility
            val surface = Modifier.shadow(if (c.isDark) 0.dp else 8.dp, RoundedCornerShape(20.dp), ambientColor = c.scrim, spotColor = c.scrim).inkSurface(c.float, c.edge, 20.dp)

            val message: @Composable (Modifier) -> Unit = { modifier ->
                Row(
                    modifier.verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 4.dp, end = if (stacked) 6.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = if (stacked) Alignment.Top else Alignment.CenterVertically,
                ) {
                    Icon(Symbols.Error, contentDescription = null, tint = c.danger, modifier = Modifier.padding(top = if (stacked) 6.dp else 0.dp).size(20.dp))
                    Text(
                        current.message,
                        modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Assertive },
                        fontSize = 13.sp, lineHeight = 1.45.em, color = c.fg,
                    )
                }
            }
            val buttons: @Composable () -> Unit = {
                UpdateBannerActionButton(current.action.label, onAction)
                UpdateCloseIconButton("关闭", filled = false, onClick = onDismiss)
            }
            val card = Modifier
                .padding(start = hPad, end = hPad, top = 4.dp, bottom = if (stacked) 10.dp else 16.dp)
                .offset(x = Motion.nudgeDp(shake.value).dp)
                .then(surface)
                .pointerInput(Unit) { detectTapGestures {} }
                .testTag("updateBanner")
            if (stacked) {
                Column(card.padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 4.dp).width(IntrinsicSize.Max), Arrangement.spacedBy(4.dp)) {
                    message(Modifier.weight(1f, fill = false))
                    FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically) { buttons() }
                }
            } else {
                Row(card.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    message(Modifier.weight(1f, fill = false))
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) { buttons() }
                }
            }
        }
    }
}

@Composable
private fun UpdateBannerActionButton(label: String, onClick: () -> Unit) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val fg = c.fg
    val hit = c.surface2

    Box(
        Modifier
            .sizeIn(minWidth = TapTarget, minHeight = TapTarget)
            .clickable(press, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp)
            .testTag("updateBannerAction"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .pressShrink(press, PressKind.Plain)
                .clip(CircleShape)
                .indication(press, controlPress(PressKind.Plain, fill = hit, corner = 100.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

private fun primaryBg(c: ClaudercColors): Color = c.inverse

private fun primaryFg(c: ClaudercColors): Color = c.onInverse
