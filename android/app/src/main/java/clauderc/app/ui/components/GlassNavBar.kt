package clauderc.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.pressProgress
import clauderc.app.ui.theme.pressShrink
import kotlinx.coroutines.launch

data class NavTab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/** The bottom navigation bar: a floating capsule and, with [onPendingOrbAt], the orb at its right (design/ui-mockup/demo.html). */
@Composable
fun GlassNavBar(
    tabs: List<NavTab>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    pendingCount: Int = 0,
    onPendingOrbAt: ((Rect?) -> Unit)? = null,
) {
    val c = Clauderc.colors

    // Indicator edges, in cells.
    // It moves as ONE whole elastic ink blob on --goo.
    val left = remember { Animatable(selected.toFloat()) }
    val right = remember { Animatable(selected + 1f) }
    LaunchedEffect(selected) {
        val spec = tween<Float>(InkMotion.durM, easing = Motion.inkGoo)
        launch { left.animateTo(selected.toFloat(), spec) }
        launch { right.animateTo(selected + 1f, spec) }
    }

    Row(
        modifier
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val pillShape = RoundedCornerShape(32.dp)
        Box(
            Modifier
                .weight(1f)
                .height(64.dp)
                .shadow(if (c.isDark) 0.dp else 10.dp, pillShape, ambientColor = c.scrim, spotColor = c.scrim)
                .inkSurface(c.float, c.edge, 32.dp)
                .padding(6.dp),
        ) {
            NavCells(tabs, selected, left.value, right.value, onSelect)
        }
        if (onPendingOrbAt != null) {
            InkOrb(pendingCount, onPendingOrbAt)
        }
    }
}

@Composable
private fun NavCells(
    tabs: List<NavTab>,
    selected: Int,
    left: Float,
    right: Float,
    onSelect: (Int) -> Unit,
) {
    val c = Clauderc.colors
    val presses = remember(tabs.size) { List(tabs.size) { MutableInteractionSource() } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cell = maxWidth / tabs.size
        val indicator = Modifier
            .offset(x = cell * left)
            .width(cell * (right - left))
            .fillMaxHeight()
        Box(
            indicator
                .clip(RoundedCornerShape(26.dp))
                .background(c.surface2)
                .border(0.5.dp, c.edge, RoundedCornerShape(26.dp)),
        )
        Row(Modifier.fillMaxSize()) {
            tabs.forEachIndexed { i, tab -> NavCell(tab, i == selected, Modifier.weight(1f), presses[i]) { onSelect(i) } }
        }
    }
}

@Composable
private fun NavCell(tab: NavTab, selected: Boolean, modifier: Modifier, press: MutableInteractionSource, onClick: () -> Unit) {
    val c = Clauderc.colors
    val on by animateFloatAsState(if (selected) 1f else 0f, Clauderc.motion.enter(), label = "navCell")
    val picked = c.fg
    val hit = pressProgress(press, PressKind.Nav).value
    val restingTint = lerp(c.fg2, picked, on)
    val tint = lerp(restingTint, c.fg, hit)
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier
            .pressShrink(press, PressKind.Nav)
            .fillMaxHeight()
            .clip(shape)
            .selectable(selected = selected, interactionSource = press, indication = null, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val iconSize = 22.dp
        val icon: @Composable () -> Unit = {
            Box(Modifier.size(iconSize)) {
                Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.fillMaxSize().alpha(1f - on))
                Icon(tab.selectedIcon, contentDescription = null, tint = tint, modifier = Modifier.fillMaxSize().alpha(on))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            icon()
            Text(tab.label, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = tint)
        }
    }
}
