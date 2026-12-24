package clauderc.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.pressShrink

/** .switch: a 48 x 28 floating pill, inverse when on; the knob greys out when off (demo.html `.toggle`). */
@Composable
fun Switch(on: Boolean, press: MutableInteractionSource) {
    val c = Clauderc.colors
    val m = Clauderc.motion
    val pose = Modifier.pressShrink(press, PressKind.Switch)
    val track by animateColorAsState(if (on) c.inverse else c.surface2, tween(m.durS, easing = m.easeEmph), label = "track")
    val knob by animateColorAsState(if (on) c.onInverse else c.fg3, tween(m.durS, easing = m.easeEmph), label = "knobColor")
    val x by animateDpAsState(if (on) 20.dp else 0.dp, tween(m.durM, easing = m.easeSpring), label = "knob")
    Box(pose.size(48.dp, 28.dp).clip(RoundedCornerShape(14.dp)).background(track).border(1.dp, c.edge, RoundedCornerShape(14.dp))) {
        Box(Modifier.offset(x = 3.dp + x, y = 3.dp).size(22.dp).clip(CircleShape).background(knob))
    }
}
