package clauderc.app.ui.components

import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.Lift
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.Symbols
import kotlinx.coroutines.delay

@Composable
internal fun FullScreenDialog(
    dismissEnabled: Boolean,
    requestClose: ((() -> Unit)?) -> Unit,
    /** Only drawn: touches and the back key already go to the page underneath. */
    passThrough: Boolean = false,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (dismissEnabled) requestClose(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (passThrough) window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        content()
    }
}

/** A sheet: a [MorphOverlay] blooming elastically from [anchor] into a 30dp floating panel. */
@Composable
fun ClaudercSheet(
    onDismiss: () -> Unit,
    anchor: Rect? = null,
    fromTop: Boolean = false,
    tall: Boolean = false,
    snack: SnackState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    MorphOverlay(onDismiss = onDismiss, anchor = anchor, fromTop = fromTop, tall = tall, snack = snack) {
        Column(Modifier.fillMaxWidth().padding(top = Clauderc.spacing.sp4, bottom = Clauderc.spacing.sp4), content = content)
    }
}

/** .sheet-head */
@Composable
fun SheetHead(title: String, text: String? = null, textContent: (@Composable () -> Unit)? = null) {
    val sp = Clauderc.spacing
    val c = Clauderc.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(
                start = sp.page,
                end = sp.page,
                bottom = sp.sp3,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            title,
            fontSize = Clauderc.fontSizes.headline,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 1.3.em,
            modifier = Modifier
                .fillMaxWidth()

                .semantics { heading() },
        )
        if (text != null) Text(text, fontSize = Clauderc.fontSizes.label, color = c.fg2, lineHeight = 1.6.em)
        textContent?.invoke()
    }
}

/** .sheet-sec */
@Composable
fun SheetSection(text: String) {
    val sp = Clauderc.spacing
    Text(
        text,
        modifier = Modifier.padding(start = sp.page, end = sp.page, top = sp.sp4, bottom = sp.sp1),
        fontSize = Clauderc.fontSizes.caption,
        fontWeight = FontWeight.Medium,
        fontFamily = null,
        color = Clauderc.colors.fg3,
    )
}

/** .mi: a 56dp menu row with optional icon, second line and check mark. */
@Composable
fun MenuItem(
    text: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    supporting: String? = null,
    supportingMono: Boolean = false,
    mono: Boolean = false,
    danger: Boolean = false,
    checked: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val fg = if (danger) c.danger else if (muted) c.fg2 else c.fg
    Row(
        modifier
            .fillMaxWidth()

            .heightIn(min = 56.dp)
            .listRowPress(if (danger) PressRow.Danger else PressRow.Panel, enabled = enabled, onClick = onClick)
            .padding(horizontal = sp.page, vertical = sp.sp2),
        horizontalArrangement = Arrangement.spacedBy(sp.sp4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = if (danger) c.danger else c.fg2)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text,
                color = if (enabled) fg else c.fg3,
                fontSize = if (mono) 15.sp else Clauderc.fontSizes.body,
                fontWeight = FontWeight.Normal,
                fontFamily = if (mono) MonoFamily else null,
            )
            if (supporting != null) {
                Text(
                    supporting,
                    color = c.fg3,
                    fontSize = if (supportingMono) 11.sp else Clauderc.fontSizes.caption,
                    fontFamily = if (supportingMono) MonoFamily else null,
                    lineHeight = 1.45.em,
                    maxLines = if (supportingMono) 1 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (checked) Icon(Symbols.Check, contentDescription = "当前", tint = c.fg)
    }
}

/** .dialog: a confirmation or a form, in a [MorphOverlay] from [anchor]. */
@Composable
fun ClaudercDialog(
    onDismiss: () -> Unit,
    title: String,
    text: String? = null,
    anchor: Rect? = null,
    fromTop: Boolean = false,
    body: (@Composable ColumnScope.() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    onClosing: () -> Unit = {},
    buttons: @Composable RowScope.() -> Unit,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    MorphOverlay(onDismiss = onDismiss, anchor = anchor, fromTop = fromTop, dismissEnabled = dismissEnabled, onClosing = onClosing) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = sp.sp6, end = sp.sp6, top = sp.sp5, bottom = sp.sp4),
            verticalArrangement = Arrangement.spacedBy(sp.sp4),
        ) {
            Text(
                title,
                fontSize = Clauderc.fontSizes.headline,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 1.3.em,
                color = c.fg,
                modifier = Modifier.semantics { heading() },
            )
            if (text != null) Text(text, fontSize = Clauderc.fontSizes.label, lineHeight = 1.65.em, color = c.fg2)
            body?.invoke(this)
            Row(
                Modifier.fillMaxWidth().padding(top = sp.sp2),
                horizontalArrangement = Arrangement.spacedBy(sp.sp1, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = buttons,
            )
        }
    }
}

/** .pmenu: dropdown popup menu growing out from under its anchor. */
@Composable
fun PopMenu(
    open: Boolean,
    onDismiss: () -> Unit,
    place: PopupPositionProvider? = null,
    origin: () -> TransformOrigin = { TransformOrigin(1f, 0f) },
    width: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = open
    if (!shown.currentState && !shown.targetState && shown.isIdle) return
    val c = Clauderc.colors
    val density = LocalDensity.current
    val belowEnd = remember(density) { BelowEnd(with(density) { 4.dp.roundToPx() }, with(density) { 2.dp.roundToPx() }) }
    Popup(popupPositionProvider = place ?: belowEnd, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        AnimatedVisibility(shown, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
            val scale by transition.animateFloat({ if (targetState == EnterExitState.Visible) Motion.enter() else Motion.exit() }, label = "popMenuScale") {
                if (it == EnterExitState.Visible) 1f else 0.86f
            }
            val surface = Modifier.shadow(16.dp, RoundedCornerShape(22.dp)).inkSurface(c.float, c.edge, 22.dp).padding(vertical = 6.dp)
            Column(
                Modifier
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = origin()
                    }
                    .testTag("popMenu")
                    .then(if (width != null) Modifier.width(width) else Modifier.widthIn(min = 188.dp).width(IntrinsicSize.Max))
                    .then(surface),
                content = content,
            )
        }
    }
}

/** A row of [PopMenu]. */
@Composable
fun PopMenuItem(text: String, icon: ImageVector, onClick: () -> Unit, enabled: Boolean = true) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .listRowPress(PressRow.Panel, enabled = enabled, onClick = onClick)
            .padding(start = sp.sp4, end = sp.sp6, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(sp.sp3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) c.fg2 else c.faint)
        Text(
            text,
            color = if (enabled) c.fg else c.fg3,
            fontSize = Clauderc.fontSizes.body,
            fontFamily = null,
            fontWeight = null,
            maxLines = 1,
        )
    }
}

private class BelowEnd(private val inset: Int, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.right - inset - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = (anchorBounds.bottom + gap).coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}

val LocalSnack = staticCompositionLocalOf<SnackState?> { null }

internal val LocalAppNotice = staticCompositionLocalOf<AppNotice?> { null }

internal class AppNotice {
    val snack = SnackState()
    // Only the top Git detail dialog draws the shared notice.
    val panels = mutableStateListOf<Any>()
    var cameraEntry by mutableStateOf<String?>(null)
        private set

    fun setCamera(entry: String, open: Boolean) {
        if (open) cameraEntry = entry
        else if (cameraEntry == entry) cameraEntry = null
    }
}

@Stable
class SnackState {
    var message by mutableStateOf<String?>(null)
        private set
    private var serial by mutableStateOf(0)

    fun show(text: String) {
        message = text
        serial++
    }

    fun dismiss() {
        message = null
    }

    internal val key get() = serial
}

/** .snackbar / .toast: inverse pill, auto-dismissed after 4s. */
@Composable
fun SnackHost(
    state: SnackState,
    modifier: Modifier = Modifier,
    bottom: Dp = Clauderc.spacing.sp3,
    onCamera: Boolean = false,
    autoDismiss: Boolean = true,
) {
    val c = Clauderc.colors
    val sp = Clauderc.spacing
    val bg = if (onCamera) OnCameraSnack else c.inverse
    if (autoDismiss) SnackTimeout(state)
    var shown by remember { mutableStateOf("") }
    state.message?.let { shown = it }
    Lift(visible = state.message != null, modifier = modifier, distance = 16.dp) {
        Box(
            Modifier
                .padding(start = sp.sp3, end = sp.sp3, bottom = bottom)
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(16.dp)).background(bg)
                .padding(horizontal = sp.sp4, vertical = sp.sp3),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                shown,
                color = if (onCamera) OnCameraSnackText else c.onInverse,
                fontSize = Clauderc.fontSizes.label,
                fontWeight = FontWeight.Normal,
                lineHeight = 1.45.em,
            )
        }
    }
}

@Composable
internal fun SnackTimeout(state: SnackState) {
    LaunchedEffect(state.key) {
        if (state.message != null) {
            delay(4000)
            state.dismiss()
        }
    }
}

private val OnCameraSnack = Color(0xFFE6E6E6)
private val OnCameraSnackText = Color(0xFF111111)
