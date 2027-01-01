package clauderc.app.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import clauderc.app.data.WaitRounds
import clauderc.app.data.waitKey
import clauderc.app.machines.PendingEntry
import clauderc.app.sessions.display
import clauderc.app.ui.theme.OsIcons
import clauderc.app.ui.theme.resolveMachineOs
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.inkText
import clauderc.app.ui.theme.pressShrink
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// What 浮墨 floats over the input (demo.html .hints): 「下一个 · 会话名」 on the left, back to the latest on the right.

/** Another session's wait, offered over this chat: it stays with that one wait until it is over. */
data class NextOffer(val entry: PendingEntry, val round: Int) {
    val key get() = waitKey(entry.machineId, entry.session.id)
}

/**
 * Which session 「下一个」 offers in one chat: once this chat's own request is dealt with, any that waits;
 * before that only one that started waiting after the chat was opened. Lives as long as the page.
 */
class NextUp(private val rounds: WaitRounds, val machineId: String, sessionId: String) : ViewModel() {
    private val self = waitKey(machineId, sessionId)
    private val seen = rounds.now.value
    private var asked = false
    private var taken = false

    /** This chat had something for the user and it is dealt with. */
    var done = false
        private set
    var offer by mutableStateOf<NextOffer?>(null)
        private set

    /** The bar is under the finger or on its way out: nothing changes meanwhile. */
    var busy by mutableStateOf(false)

    /**
     * [asking]: this chat waits for the user itself. [held]: it has a request open or an answer on its way.
     * [typing] parks the existing offer without passing its round and blocks new ones.
     */
    fun update(asking: Boolean, held: Boolean, typing: Boolean, entries: List<PendingEntry>) {
        if (asking) asked = true else if (asked) done = true
        if (busy || taken) return
        val shown = offer
        if (shown != null) {
            val still = !held && rounds.round(shown.key) == shown.round && !rounds.isPassed(shown.key) && entries.any { waitKey(it.machineId, it.session.id) == shown.key }
            if (!still) offer = null
            return
        }
        if (held || typing) return
        offer = entries.firstNotNullOfOrNull { e ->
            val key = waitKey(e.machineId, e.session.id)
            NextOffer(e, rounds.round(key)).takeIf { key != self && !rounds.isPassed(key) && (done || it.round != (seen[key] ?: 0)) }
        }
    }

    /** Swiped away: this wait is not offered again, in no chat. */
    fun dismiss() {
        offer?.let { rounds.pass(it.key, it.round) }
        offer = null
    }

    /** Uses the offer up; false when it already was, so a second tap goes nowhere. */
    fun take(): Boolean {
        val o = offer?.takeIf { !taken } ?: return false
        rounds.pass(o.key, o.round)
        taken = true
        return true
    }

    /** The page is drawn anew, coming back from the session it led to. */
    fun returned() {
        if (taken) offer = null
        taken = false
        busy = false
    }
}

/** How far from the end still counts as being there. */
private val EndSlack = 40.dp

/** The way back to the newest message: shown once something new came in while the user reads further up. */
@Stable
internal class ToLatest(val list: LazyListState) {
    /** Something came in since the end was last in view. */
    var news by mutableStateOf(false)
    private var going by mutableStateOf(false)
    val shown get() = news && !going

    fun atEnd(slackPx: Float) = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < slackPx

    /** Glides to the end; from further than a screen it starts one screen away. A drag stops it. */
    suspend fun go() {
        going = true
        try {
            // The room of the button closes first, so the distance below is the real one.
            repeat(2) { withFrameNanos {} }
            val page = list.layoutInfo.viewportSize.height.toFloat()
            var way = -list.scrollBy(-page)
            if (way >= page - 1f) {
                list.scrollToItem(0)
                way = list.scrollBy(page)
            } else {
                list.scrollBy(way)
            }
            var gone = 0f
            list.scroll {
                animate(0f, way, animationSpec = tween(InkMotion.durM, easing = Motion.inkEase)) { v, _ ->
                    scrollBy(gone - v)
                    gone = v
                }
            }
            list.scrollToItem(0)
        } finally {
            going = false
        }
    }
}

/** Keeps [latest] told whether [mark], which changes with everything new, moved while the end was out of view. */
@Composable
internal fun WatchLatest(latest: ToLatest, mark: String) {
    val slack = with(LocalDensity.current) { EndSlack.toPx() }
    val current by rememberUpdatedState(mark)
    var read by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(latest) {
        launch { snapshotFlow { latest.atEnd(slack) to current }.collect { (end, m) -> if (end || read == null) read = m } }
        snapshotFlow { !latest.atEnd(slack) && read != null && read != current }.collectLatest { on ->
            // A new item is out of view for a moment before the list follows it down.
            if (on) delay(260)
            latest.news = on
        }
    }
}

@Composable
internal fun InkHints(next: NextUp?, latest: ToLatest, keyboard: Float, opening: Boolean, onOpenNext: (PendingEntry) -> Unit) {
    val scope = rememberCoroutineScope()
    var drawn by remember { mutableStateOf(next?.offer) }
    val up = remember { Animatable(if (drawn != null) 1f else 0f) }
    val animate = Motion.animationsEnabled()
    val room by animateFloatAsState(if (next?.offer == null) 0f else 1f, InkMotion.change(), label = "nextRoom")
    LaunchedEffect(next?.offer) {
        val offer = next?.offer
        if (offer != null) {
            drawn = offer
            if (animate) up.animateTo(1f, InkMotion.change()) else up.snapTo(1f)
        } else if (drawn != null) {
            next?.busy = true
            try {
                if (animate && keyboard < 1f) up.animateTo(0f, InkMotion.exit()) else up.snapTo(0f)
                drawn = null
            } finally {
                next?.busy = false
            }
        }
    }
    val last = latest.shown
    val slot by animateDpAsState(if (last) 48.dp else 0.dp, tween(InkMotion.durS, easing = Motion.inkEase), label = "latestSlot")
    val orb by animateFloatAsState(if (last) 1f else 0f, tween(if (last) InkMotion.durS else InkMotion.durFade, easing = if (last) Motion.inkEase else Motion.inkEaseIn), label = "latestOrb")
    val space = (if (animate) room else if (next?.offer != null) 1f else 0f) * (1f - keyboard)
    val opacity = (1f - keyboard / (if (opening) 0.5f else 0.4f)).coerceAtLeast(0f)
    val height = maxOf(48.dp, with(LocalDensity.current) { 22.sp.toDp() } + 26.dp)
    if (drawn == null && space == 0f && !last && orb == 0f) return
    // The island already contributes 6dp of the gap below the bar.
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .padding(top = 6.dp * space, bottom = if (last) 2.dp else 2.dp * space),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).height(height * space), contentAlignment = Alignment.BottomCenter) {
            drawn?.takeIf { keyboard < 1f }?.let { offer ->
                NextBar(
                    offer,
                    modifier = Modifier.requiredHeight(height),
                    enabled = !opening && keyboard == 0f && next?.offer != null,
                    progress = { up.value * opacity },
                    onDrag = { next?.busy = it },
                    onOpen = { onOpenNext(offer.entry) },
                    onGone = {
                        drawn = null
                        next?.dismiss()
                        scope.launch { up.snapTo(0f) }
                    },
                )
            }
        }
        Box(Modifier.width(slot).height(if (last) 40.dp else 0.dp), contentAlignment = Alignment.CenterEnd) {
            if (orb > 0f) LatestOrb(enabled = last, progress = { orb }) { scope.launch { latest.go() } }
        }
    }
}

@Composable
private fun NextBar(
    offer: NextOffer,
    modifier: Modifier,
    enabled: Boolean,
    progress: () -> Float,
    onDrag: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onGone: () -> Unit,
) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    var dx by remember { mutableFloatStateOf(0f) }
    var fade by remember { mutableFloatStateOf(1f) }
    var width by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    val name = display(offer.entry.session)
    val os = resolveMachineOs(offer.entry.os)
    Row(
        modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width.toFloat() }
            .graphicsLayer {
                val p = progress()
                alpha = p * fade
                translationX = dx
                translationY = 8.dp.toPx() * (1f - p)
            }
            .draggable(
                rememberDraggableState { dx = (dx + it).coerceAtLeast(0f) },
                Orientation.Horizontal,
                enabled = enabled,
                onDragStarted = { onDrag(true) },
                onDragStopped = {
                    scope.launch {
                        val from = dx
                        if (from > width / 3f) {
                            val to = width + with(density) { 40.dp.toPx() }
                            animate(0f, 1f, animationSpec = tween(InkMotion.durFade, easing = Motion.inkEaseIn)) { v, _ ->
                                dx = from + (to - from) * v
                                fade = 1f - v
                            }
                            onGone()
                            onDrag(false)
                        } else {
                            onDrag(false)
                            animate(from, 0f, animationSpec = tween(InkMotion.durS, easing = Motion.inkEase)) { v, _ -> dx = v }
                        }
                    }
                },
            )
            .pressShrink(press, PressKind.Pending)
            .shadow(if (c.isDark) 0.dp else 10.dp, RoundedCornerShape(24.dp), ambientColor = c.scrim, spotColor = c.scrim)
            .inkSurface(c.float, c.edge, 24.dp)
            .clickable(press, controlPress(PressKind.Pending, corner = 24.dp), enabled = enabled, role = Role.Button, onClick = onOpen)
            .semantics {
                contentDescription = "下一个，${offer.entry.machineName} 上的 $name"
                if (enabled) customActions = listOf(CustomAccessibilityAction("这一次不再提示") { onGone(); true })
            }
            .testTag("nextBar")
            .padding(start = 12.dp, end = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(OsIcons.forOs(os), contentDescription = null, tint = c.fg, modifier = Modifier.size(24.dp).testTag("nextOs:${os.key}"))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = c.fg2)) { append("下一个 · ") }
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(name) }
            },
            Modifier.weight(1f), style = inkText(14.sp, 22.sp, c.fg), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Icon(Symbols.ArrowForward, contentDescription = null, tint = c.faint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun LatestOrb(enabled: Boolean, progress: () -> Float, onClick: () -> Unit) {
    val c = Clauderc.colors
    val press = remember { MutableInteractionSource() }
    Box(
        Modifier
            .requiredSize(40.dp)
            .graphicsLayer {
                val p = progress()
                alpha = p
                scaleX = 0.8f + 0.2f * p
                scaleY = scaleX
            }
            .pressShrink(press, PressKind.Icon)
            .shadow(if (c.isDark) 0.dp else 8.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
            .inkSurface(c.float, c.edge, 20.dp)
            .clickable(press, controlPress(PressKind.Icon), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "回到最新" }
            .testTag("toLatest"),
        contentAlignment = Alignment.Center,
    ) { Icon(Symbols.ArrowDownward, contentDescription = null, tint = c.fg, modifier = Modifier.size(20.dp)) }
}
