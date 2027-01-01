package clauderc.app.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.protocol.ToolImage
import clauderc.app.protocol.SessionState
import clauderc.app.ui.components.HandSpinner
import clauderc.app.ui.components.SpinKind
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.inkText
import clauderc.app.ui.theme.pressShrink
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val CaptionHeight = 40.dp

/** Kept by the list, not the lazy item: scrolling back to it must not replay an arrival. */
internal class QueueHistory {
    var previous = emptyList<QueueMessage>()
    var opened = false
    var expanded by mutableStateOf(false)
    var height = 0
    var frontHeight = 0
    var overflow = false
    var showAction = false
}

internal class Delivery(
    val keys: List<String>, history: QueueHistory, val all: Boolean,
) {
    var previous = if (all) history.previous else emptyList()
    val expanded = history.expanded
    val initialHeight = history.height
    val overflow = history.overflow
    val showAction = history.showAction
    val progress = Animatable(0f)
    val caption = Animatable(1f)
    val room = Animatable(1f)
    val reply = Animatable(0f)
    var replyKey by mutableStateOf<Any?>(null)
    var consumed by mutableIntStateOf(0)
    var dismissed by mutableStateOf(false)
    private val heights = keys.map { mutableIntStateOf(0) }
    private val rising = if (all) keys.lastIndex else keys.size
    private fun heightBefore(index: Int) = (0 until index).sumOf { heights[it].intValue }
    private val line by derivedStateOf { (heightBefore(rising) * progress.value).roundToInt() }

    // The last bubble keeps its bottom edge. All rows above it spend one cut, top to bottom.
    fun cut(index: Int): Modifier {
        val front = all && index == keys.lastIndex
        if (expanded || progress.value == 1f) return Modifier
        val edge = !front && line <= heightBefore(index + 1)
        return Modifier.fadeEdge(if (front) 1f else progress.value, edge).layout { measurable, constraints ->
            val row = measurable.measure(constraints)
            heights[index].intValue = row.height
            val p = progress.value
            val height = if (front) {
                (initialHeight + (row.height - initialHeight) * p).roundToInt()
            } else {
                val above = heightBefore(index)
                (line - above).coerceIn(0, row.height)
            }
            layout(row.width, height) { if (height > 0) row.place(0, (height - row.height).coerceAtLeast(0)) }
        }
    }

    fun replyGrowth() = Modifier.clipToBounds().layout { measurable, constraints ->
        val row = measurable.measure(constraints)
        val height = (row.height * reply.value).roundToInt()
        consumed = minOf(CaptionHeight.roundToPx(), height)
        layout(row.width, height) { row.place(0, 0) }
    }.graphicsLayer { alpha = reply.value }
}

@Composable
internal fun rememberDelivery(
    history: QueueHistory, state: ChatUiState, queue: List<QueueMessage>, animate: Boolean, after: Any?,
): Delivery? {
    val batch = state.deliveredBatch
    val delivery = remember(batch) {
        if (animate && batch.isNotEmpty() && history.previous.any { it.key in batch }) {
            Delivery(batch, history, queue.isEmpty())
        } else null
    }
    SideEffect {
        history.previous = queue
        history.opened = state.opened
        history.showAction = state.showSendNow
        if (queue.isEmpty()) history.expanded = false
    }
    if (delivery == null || delivery.dismissed) return null
    if (!animate || queue.isNotEmpty() && delivery.all || state.sending || !state.online) {
        SideEffect {
            delivery.previous = emptyList()
            delivery.dismissed = true
        }
        return null
    }
    LaunchedEffect(delivery) { delivery.progress.animateTo(1f, InkMotion.enter()) }
    if (delivery.all) {
        LaunchedEffect(delivery) {
            delivery.caption.animateTo(0f, InkMotion.exit())
            delivery.previous = emptyList()
        }
        LaunchedEffect(delivery, state.state) {
            if (state.state != SessionState.Working) delivery.room.animateTo(0f, InkMotion.change())
        }
        if (after != null && delivery.replyKey == null && delivery.room.value > 0f) {
            SideEffect { delivery.replyKey = after }
        }
        LaunchedEffect(delivery, after != null) {
            if (after != null) delivery.reply.animateTo(1f, InkMotion.enter())
        }
    }
    return delivery
}

@Composable
internal fun DeliveredRow(delivery: Delivery?, key: Any, modifier: Modifier, content: @Composable () -> Unit) {
    val index = delivery?.keys?.indexOf(key) ?: -1
    if (delivery == null || index < 0) {
        Box(modifier) { content() }
        return
    }
    Column {
        Box(delivery.cut(index).then(modifier)) { content() }
        if (delivery.all && index == delivery.keys.lastIndex) {
            Box(Modifier.fillMaxWidth().testTag("queueSpace").clearAndSetSemantics {}.clipToBounds().layout { child, constraints ->
                val row = child.measure(constraints)
                val height = (CaptionHeight.roundToPx() * delivery.room.value - delivery.consumed).roundToInt().coerceAtLeast(0)
                layout(row.width, height) { if (height > 0) row.place(0, 0) }
            }) {
                if (delivery.caption.value > 0f && delivery.previous.any { it.ready }) {
                    QueueCaption(delivery.previous, delivery.expanded, delivery.overflow, delivery.showAction,
                        busy = false, animate = false, opacity = delivery.caption.value)
                }
            }
        }
    }
}

private fun Modifier.fadeEdge(opacity: Float, fade: Boolean = true) = graphicsLayer {
    alpha = opacity
    clip = true
    if (fade) compositingStrategy = CompositingStrategy.Offscreen
}.drawWithContent {
    drawContent()
    if (fade) drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - 8.dp.toPx(), size.height), blendMode = BlendMode.DstIn)
}

@Composable
private fun progress(target: Float, animate: Boolean, ms: Int = InkMotion.durFade): Float {
    if (!animate) return target
    return animateFloatAsState(target, tween(ms, easing = Motion.inkEase), label = "queue").value
}

@Composable
internal fun QueueGroup(
    queue: List<QueueMessage>, state: ChatUiState, history: QueueHistory, gap: Dp, animate: Boolean,
    previous: List<QueueMessage>, delivery: Delivery?, openImage: OpenImage, sendNow: () -> Unit,
) {
    val front = queue.last()
    val many = queue.size > 1
    val expanded = history.expanded
    val fold = progress(if (expanded) 1f else 0f, animate, InkMotion.durM)
    val opacity = progress(if (expanded) 1f else 0f, animate, if (expanded) InkMotion.durM else InkMotion.durFade)
    val keyboard = LocalSoftwareKeyboardController.current
    var overflow by remember(front.key) { mutableStateOf(false) }
    val limit = if (many) 2 else 3
    val lines = if (fold > 0f || expanded) Int.MAX_VALUE else limit
    val extraLines = remember(front.key, limit) { mutableIntStateOf(0) }
    val precedingHeight = remember(front.key) { history.frontHeight }
    val enter = remember { Animatable(if (animate && previous.isEmpty()) 0f else 1f) }
    val old = remember(front.key) { previous.lastOrNull()?.takeIf { it.key != front.key && queue.any { q -> q.key == it.key } } }
    val add = remember(front.key) { Animatable(if (animate && old != null) 0f else 1f) }
    val fade = remember(front.key) { Animatable(if (animate && old != null && !expanded) 1f else 0f) }
    LaunchedEffect(enter) { if (enter.value < 1f) enter.animateTo(1f, InkMotion.enter()) }
    LaunchedEffect(add) { if (add.value < 1f) add.animateTo(1f, InkMotion.change()) }
    LaunchedEffect(fade) { if (fade.value > 0f) fade.animateTo(0f, tween(InkMotion.durFade, easing = Motion.inkEase)) }
    val growth = if (animate) enter.value else 1f
    val incoming = if (animate) add.value else 1f
    val edges = (queue.size - 1).coerceAtMost(2)
    val edgeSpace = progress(edges.toFloat(), animate, InkMotion.durS)
    val second = progress(if (edges >= 1 && !expanded) 1f else 0f, animate)
    val third = progress(if (edges == 2 && !expanded) 1f else 0f, animate)
    Column(Modifier.fillMaxWidth().testTag("queueGroup").then(if (growth < 1f) Modifier.clipToBounds() else Modifier).layout { child, constraints ->
        val group = child.measure(constraints)
        val split = delivery != null && !delivery.all && delivery.progress.value < 1f
        val height = if (split) {
            val from = if (delivery.expanded) group.height - 8.dp.roundToPx() else delivery.initialHeight + CaptionHeight.roundToPx()
            (from + (group.height - from) * delivery.progress.value).roundToInt()
        } else (group.height * growth).roundToInt()
        history.height = (height - CaptionHeight.roundToPx()).coerceAtLeast(0)
        layout(group.width, height) { group.place(0, if (split) height - group.height else 0) }
    }.alpha(growth).padding(top = gap)) {
        Spacer(Modifier.height(5.dp * edgeSpace * (1f - fold)))
        if (many && fold > 0f) {
            Column(Modifier.fadeEdge(opacity, fold < 1f).layout { child, constraints ->
                val rest = child.measure(constraints)
                layout(rest.width, (rest.height * fold).roundToInt()) { rest.place(0, 0) }
            }) {
                for (message in queue.dropLast(1)) key(message.key) {
                    QueueBubble(message, openImage, animate)
                    Spacer(Modifier.height(8.dp * (if (message == old) incoming else 1f)))
                }
            }
        }
        val reveal = if (lines != limit && (fold < 1f || incoming < 1f)) Modifier.clipToBounds() else Modifier
        Box(Modifier.fillMaxWidth().then(reveal).layout { child, constraints ->
            val row = child.measure(constraints)
            // Only the folded thumbnails sit inside the bubble, sharing the caption's padding.
            val extraPicture = if (many && front.pictures > 0) {
                val inset = if (front.text.isEmpty()) 24.dp else 8.dp - 6.dp
                picturesHeight(front.pictures, (constraints.maxWidth * 0.82f).roundToInt()) - (44.dp + inset).roundToPx()
            } else 0
            val hidden = if (lines == limit) 0 else extraLines.intValue + extraPicture
            val target = row.height - hidden * (1f - fold)
            val from = if (expanded) 0 else precedingHeight
            val height = (from + (target - from) * incoming).roundToInt()
            history.frontHeight = height
            layout(row.width, height) { row.place(0, if (expanded) 0 else (height - row.height).coerceAtLeast(0)) }
        }) {
            if (old != null && fade.value > 0f && animate) {
                Box(Modifier.matchParentSize().alpha(fade.value).clearAndSetSemantics {}, contentAlignment = Alignment.BottomEnd) {
                    QueueBubble(old, {}, false, if (queue.size > 2) 2 else 3)
                }
            }
            key(front.key) {
                val slide = if (expanded) 0f else (1f - incoming) * 8f
                QueueBubble(front, openImage, animate, lines, stackEdges(second, third).offset(y = slide.dp)) {
                    overflow = it.hasVisualOverflow || it.lineCount > limit
                    extraLines.intValue = if (it.lineCount > limit) it.size.height - it.getLineBottom(limit - 1).roundToInt() else 0
                }
            }
        }
        SideEffect { history.overflow = overflow }
        val acknowledged = queue.any { it.ready }
        val visible = progress(if (acknowledged) 1f else 0f, animate)
        if (!acknowledged) Spacer(Modifier.height(CaptionHeight)) else {
            QueueCaption(queue, expanded, overflow, state.showSendNow, state.sendingNow, animate, visible, sendNow) {
                if (!expanded) keyboard?.hide()
                history.expanded = !expanded
            }
        }
    }
}

@Composable
private fun stackEdges(second: Float, third: Float): Modifier {
    val c = Clauderc.colors
    return Modifier.drawBehind {
        fun card(inset: Float, opacity: Float) {
            if (opacity == 0f || size.width <= 2 * inset) return
            val start = Offset(inset, -inset / 2)
            val box = Size(size.width - 2 * inset, 40.dp.toPx())
            val corner = CornerRadius(20.dp.toPx())
            drawRoundRect(c.float, start, box, corner, alpha = opacity)
            drawRoundRect(c.edge, start, box, corner, alpha = opacity, style = Stroke(1.dp.toPx()))
        }
        card(20.dp.toPx(), third)
        card(10.dp.toPx(), second)
    }
}

@Composable
internal fun QueueBubble(
    message: QueueMessage, openImage: OpenImage, animate: Boolean, lines: Int = Int.MAX_VALUE,
    stack: Modifier = Modifier, onBubbleLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val local = message.local?.attachments.orEmpty()
    val images = message.item?.images.orEmpty()
    val count = message.pictures
    val compact = lines == 2
    val opacity = progress(if (message.ready || message.local?.delivered == true) 1f else 0.5f, animate)
    val radius = with(LocalDensity.current) { (if (compact) 12.dp else 16.dp).toPx() }
    UserBubbleLayout(message.text, if (compact) minOf(4, count) else count, opacity = opacity, maxLines = lines, stack = stack, onBubbleLayout = onBubbleLayout) { i ->
        if (compact && i == 3) {
            Box(Modifier.size(44.dp).background(Clauderc.colors.surface2, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Text("+${count - 3}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Clauderc.colors.fg)
            }
        } else if (local.isNotEmpty()) {
            val a = local[i]
            val bitmap = rememberChatImage(a) { a.jpeg }
            val place = imagePlace(message.key, i)
            ChatPicture(bitmap, place, compact) { from ->
                val image = ToolImage(place, "image/jpeg", a.name, size = a.jpeg.size.toLong())
                openImage(Viewing(image, from, place, Base64.getEncoder().encodeToString(a.jpeg), radius, bitmap))
            }
        } else {
            val item = message.item!!
            val image = images[i]
            val bitmap = rememberChatImage(if (image.id == null) LegacyImageThumb(image.data) else image.data) { Base64.getDecoder().decode(image.data) }
            ChatPicture(bitmap, imagePlace(item.uuid ?: item.seq, i), compact) { from -> openImage(userViewing(item, i, image, from, bitmap, radius)) }
        }
    }
}

@Composable
private fun Modifier.queueButton(enabled: Boolean, click: () -> Unit): Modifier {
    val press = remember { MutableInteractionSource() }
    return height(CaptionHeight).pressShrink(press, PressKind.Pending)
        .clickable(press, controlPress(PressKind.Pending, corner = 100.dp), enabled = enabled, role = Role.Button, onClick = click)
}

@Composable
private fun QueueCaption(
    queue: List<QueueMessage>, expanded: Boolean, overflow: Boolean, showAction: Boolean, busy: Boolean,
    animate: Boolean, opacity: Float, send: (() -> Unit)? = null, toggle: (() -> Unit)? = null,
) {
    val ready = queue.filter { it.ready }
    val count = ready.size
    val first = firstBatch(ready).size
    val label = (if (count > 1) "$count 条排队中" else "排队中") + if (first < count) " · 先发 $first 条" else ""
    val canFold = queue.size > 1 || overflow
    val c = Clauderc.colors
    Row(Modifier.fillMaxWidth().height(CaptionHeight).padding(end = 4.dp).alpha(opacity), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        val button = if (!canFold || toggle == null) Modifier else Modifier.queueButton(!busy, toggle).semantics {
            contentDescription = "$label，${if (expanded) "收起" else "展开"}"
        }
        Row(button.padding(start = 12.dp, end = if (canFold) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = inkText(13.sp, 20.sp, c.fg2).copy(fontFeatureSettings = "tnum"), maxLines = 1)
            if (canFold) {
                val angle = progress(if (expanded) 180f else 0f, animate, InkMotion.durS)
                val arrow = progress(if (busy) 0f else 1f, animate)
                Icon(Symbols.KeyboardArrowUp, null, Modifier.padding(start = 2.dp).size(18.dp).graphicsLayer { rotationZ = angle; alpha = arrow }, tint = c.faint)
            }
        }
        if (showAction) {
            val enabled = !busy && sendThrough(queue) != null
            val color = lerp(c.fg3, c.fg, progress(if (enabled) 1f else 0f, animate))
            var spin by remember { mutableStateOf(false) }
            LaunchedEffect(busy) {
                if (busy) delay(InkMotion.durL.toLong())
                spin = busy
            }
            val ring = progress(if (spin) 1f else 0f, animate)
            Box(Modifier.padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
                val action = if (send == null) Modifier else Modifier.queueButton(enabled, send).semantics {
                    if (busy) stateDescription = "正在发送"
                }
                Box(action.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text("立即发送", color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                if (ring > 0f) HandSpinner(Modifier.offset(x = (-8).dp).alpha(ring).testTag("queueSpinner"), 12.dp, c.fg3, SpinKind.Dots)
            }
        }
    }
}
