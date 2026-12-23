package clauderc.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressShrink
import kotlinx.coroutines.launch

/** The number on the orb and how it came: rolling up (1) or down (-1) from the one before, or just there (0). */
internal data class OrbNumber(val value: Int, val roll: Int)

/** Remembers the last number, so it can fade out with the orange when nobody waits any more; 0 is never shown. */
internal class OrbCount(private var count: Int) {
    var number = OrbNumber(count, 0)
        private set

    /** Takes the new [next] and tells whether somebody more is waiting now. */
    fun update(next: Int): Boolean {
        val more = next > count
        if (next > 0 && next != number.value) number = OrbNumber(next, if (count == 0) 0 else next.compareTo(count))
        count = next
        return more
    }
}

/**
 * 浮墨's orb at the bottom right (demo.html .orb-machine), always in its place: with somebody waiting it is
 * orange with their number, otherwise a quiet circle with a computer. The two are layers fading into each
 * other. Only a change from one number to another rolls, and each new wait sends one ring outwards.
 */
@Composable
internal fun InkOrb(waiting: Int, onOpen: (Rect?) -> Unit) {
    val c = Clauderc.colors
    val m = InkMotion
    val press = remember { MutableInteractionSource() }
    val anchor = rememberAnchorBox()
    val count = remember { OrbCount(waiting) }
    val has = waiting > 0
    val on = animateFloatAsState(if (has) 1f else 0f, tween(m.durS, easing = Motion.inkEase), label = "orbWaiting")
    val ring = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val more = remember(waiting) { count.update(waiting) }
    LaunchedEffect(waiting) {
        if (more && !ring.isRunning) scope.launch {
            ring.snapTo(0f)
            ring.animateTo(1f, tween(Motion.INK_ORB_RING_MS, easing = Motion.inkEase))
        }
    }
    Box(
        Modifier
            .captureAnchor(anchor)
            .pressShrink(press, PressKind.Icon)
            .size(64.dp)
            .drawBehind {
                val p = ring.value
                if (p < 1f) drawCircle(
                    c.accent.copy(alpha = 0.65f * (1f - p)),
                    radius = size.minDimension / 2f + 16.dp.toPx() * p,
                    style = Stroke(2.5.dp.toPx()),
                )
            }
            .shadow(if (c.isDark) 0.dp else 10.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
            .clip(CircleShape)
            .background(c.float)
            .border(1.dp, c.edge, CircleShape)
            .drawBehind { if (on.value > 0f) drawRect(c.accent.copy(alpha = on.value)) }
            .clickable(press, controlPress(PressKind.Icon, fill = if (has) lerp(c.accent, c.bg, 0.14f) else c.surface2), role = Role.Button) { onOpen(anchor.rect) }
            .semantics { contentDescription = if (has) "$waiting 个会话在等你" else "换目标机" }
            .testTag("inkPendingOrb"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Symbols.Computer, contentDescription = null, tint = c.faint, modifier = Modifier.size(24.dp).graphicsLayer { alpha = 1f - on.value })
        if (has || on.value > 0f) {
            val px = with(LocalDensity.current) { 4.dp.roundToPx() }
            AnimatedContent(
                count.number,
                Modifier.graphicsLayer { alpha = on.value },
                transitionSpec = {
                    val up = targetState.roll
                    if (up == 0) EnterTransition.None togetherWith ExitTransition.None
                    else (fadeIn(tween(m.durFade, easing = Motion.inkEase)) + slideInVertically(tween(m.durFade, easing = Motion.inkEase)) { px * up })
                        .togetherWith(fadeOut(tween(m.durFade, easing = Motion.inkEaseIn)) + slideOutVertically(tween(m.durFade, easing = Motion.inkEaseIn)) { -px * up })
                },
                contentAlignment = Alignment.Center,
                contentKey = { it.value },
                label = "orbNumber",
            ) { Text(it.value.toString(), color = c.onAccent, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}
