package clauderc.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import clauderc.app.data.UiStyle
import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.KeepAliveEnd
import clauderc.app.protocol.KeepAliveMode
import clauderc.app.protocol.KeepAliveSkip
import clauderc.app.protocol.SessionCache
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.LocalLoopClock
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.pressShrink
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

const val DEFAULT_KEEP_ALIVE_LEAD_MINUTES = 5
private const val MINUTE_MILLIS = 60_000L
private const val INK_CACHE_RUN_MILLIS = 1_600
private const val INK_CACHE_RUN_SHARE = 0.24f
private val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** Supplies the current epoch milliseconds for cache countdowns; tests override it for deterministic clocks. */
val LocalCacheNow = staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

/** Current time and its aligned minute tick, matching demo.html's cacheTick/shownLeft. */
data class CacheClock(val nowMillis: Long, val tickMillis: Long)

fun cacheTtlMillis(ttl: CacheTtl): Long = when (ttl) {
    CacheTtl.FiveMinutes -> 5L * MINUTE_MILLIS
    CacheTtl.OneHour -> 60L * MINUTE_MILLIS
}

fun formatHHMM(t: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
    HH_MM.format(t.atZone(zone))

/** Remaining cache time aligned to the minute tick while >= 1 minute, or exact ms below 1 minute. */
fun shownLeftMillis(cache: SessionCache, nowMillis: Long, tickMillis: Long): Long {
    val exp = cache.expiresAt.toEpochMilli()
    val raw = (exp - nowMillis).coerceAtLeast(0L)
    if (raw < MINUTE_MILLIS) return raw
    return (exp - tickMillis).coerceIn(0L, cacheTtlMillis(cache.ttl))
}

internal fun nextCacheTickDelayMillis(expiresAtMillis: List<Long>, now: Long, epoch: Long): Long? {
    val nextExpiry = expiresAtMillis.filter { it > now }.minOfOrNull { it - now } ?: return null
    // Wake once when a cache drops just under 60s so it shows 「不到 1 分钟」 instead of jumping to expired.
    val nextUnderMinute = expiresAtMillis
        .map { it - MINUTE_MILLIS + 1L }
        .filter { it > now }
        .minOfOrNull { it - now }
    val mod = Math.floorMod(now - epoch, MINUTE_MILLIS)
    val nextMinute = MINUTE_MILLIS - mod
    val wait = if (nextUnderMinute != null) minOf(nextMinute, nextExpiry, nextUnderMinute) else minOf(nextMinute, nextExpiry)
    return wait.coerceAtLeast(1L)
}

/**
 * Ticks once a minute and at the exact moment any cache in [expiresAtMillis] expires while the
 * page lifecycle is at least STARTED; refreshes immediately on returning to STARTED.
 */
@Composable
fun rememberCacheClock(expiresAtMillis: List<Long>): CacheClock {
    val nowFn = LocalCacheNow.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val epoch = remember(nowFn) { nowFn() }
    var now by remember(nowFn) { mutableLongStateOf(epoch) }
    LaunchedEffect(lifecycle, expiresAtMillis, nowFn) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            now = nowFn()
            while (true) {
                val wait = nextCacheTickDelayMillis(expiresAtMillis, now, epoch) ?: break
                delay(wait)
                now = nowFn()
            }
        }
    }
    val tick = now - Math.floorMod(now - epoch, MINUTE_MILLIS)
    return CacheClock(now, tick)
}

data class CacheFace(
    val keepAliveOn: Boolean,
    val warn: Boolean,
    val expired: Boolean,
    val share: Float,
    val text: String,
    val label: String,
    val working: Boolean = false,
)

private fun leftText(ms: Long): String = when {
    ms <= 0L -> "已过期"
    ms < MINUTE_MILLIS -> "不到 1 分钟"
    else -> "${ms / MINUTE_MILLIS} 分钟"
}

fun cacheFace(cache: SessionCache, clock: CacheClock, forBar: Boolean, working: Boolean = false): CacheFace {
    val keepAlive = cache.keepAlive
    val keepAliveOn = keepAlive != null && keepAlive.mode != KeepAliveMode.Off
    if (forBar && working) {
        return CacheFace(
            keepAliveOn = keepAliveOn,
            warn = false,
            expired = false,
            share = 1f,
            text = "",
            label = "Claude 工作中，回复结束后开始倒计时",
            working = true,
        )
    }
    val left = shownLeftMillis(cache, clock.nowMillis, clock.tickMillis)
    val expired = left <= 0L
    val warn = if (keepAliveOn) keepAlive.last?.skipped != null else left <= 5L * MINUTE_MILLIS
    val text = when {
        expired -> ""
        !forBar -> leftText(left)
        left < MINUTE_MILLIS -> "<1"
        else -> (left / MINUTE_MILLIS).toString()
    }
    val label = "缓存" + (if (left >= MINUTE_MILLIS) " " else "") + leftText(left)
    val share = (left.toFloat() / cacheTtlMillis(cache.ttl).toFloat()).coerceIn(0f, 1f)
    return CacheFace(keepAliveOn, warn, expired, share, text, label, working = false)
}

/** Prefix of the remaining cache line inside the keep-alive panel: 「缓存还剩 」「缓存还剩」「缓存」. */
fun keepAliveLeftPrefix(cache: SessionCache, clock: CacheClock): String {
    val left = shownLeftMillis(cache, clock.nowMillis, clock.tickMillis)
    return when {
        left <= 0L -> "缓存"
        left < MINUTE_MILLIS -> "缓存还剩"
        else -> "缓存还剩 "
    }
}

/** Bold remaining-time portion inside the keep-alive panel: 「N 分钟」「不到 1 分钟」「已过期」. */
fun keepAliveLeftValue(cache: SessionCache, clock: CacheClock): String =
    leftText(shownLeftMillis(cache, clock.nowMillis, clock.tickMillis))

private fun skipReason(skip: KeepAliveSkip): String = when (skip) {
    KeepAliveSkip.Input -> "电脑输入框有字"
    KeepAliveSkip.Usage -> "5 小时用量超过 90%"
    KeepAliveSkip.Blocked -> "有待确认或对话框"
    KeepAliveSkip.Failed -> "没等到回答"
}

/** Status line at the bottom of the keep-alive panel; empty string means omit the row. */
fun keepAliveNote(
    cache: SessionCache,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    working: Boolean = false,
): String {
    val k = cache.keepAlive
    if (k == null || k.mode == KeepAliveMode.Off) {
        return when (k?.ended) {
            null -> ""
            KeepAliveEnd.TimeUp -> "已关：时长到了"
            KeepAliveEnd.Stopped -> "已关：会话已停止"
            KeepAliveEnd.Limit -> "已关：卡在限额"
        }
    }
    if (working) {
        val bits = ArrayList<String>(2)
        k.last?.let { last ->
            val at = formatHHMM(last.at, zone)
            bits += if (last.skipped != null) "上次 $at 没发：${skipReason(last.skipped)}" else "上次 $at 已续上"
        }
        k.until?.let { bits += "${formatHHMM(it, zone)} 关" }
        return bits.joinToString(" · ")
    }
    if (cache.expiresAt.toEpochMilli() <= nowMillis) {
        return "等下一条回复后开始"
    }
    val last = k.last
    if (last != null && last.skipped != null) {
        return "上次 ${formatHHMM(last.at, zone)} 没发：${skipReason(last.skipped)}"
    }
    val lead = k.leadMinutes.coerceIn(1, 50)
    val nextAt = Instant.ofEpochMilli(maxOf(nowMillis, cache.expiresAt.toEpochMilli() - lead * MINUTE_MILLIS))
    val bits = ArrayList<String>(3)
    if (last != null) bits += "上次 ${formatHHMM(last.at, zone)} 已续上"
    val until = k.until
    if (until == null || nextAt.isBefore(until)) {
        bits += "下次 ${formatHHMM(nextAt, zone)}"
    }
    if (until != null) bits += "${formatHHMM(until, zone)} 关"
    return bits.joinToString(" · ")
}

/**
 * Text slot whose old value fades out (rising 35% when [rise] is true) while the new value fades in,
 * matching demo.html's `changeText`. Switches directly when system animations are disabled.
 */
@Composable
fun CacheSwapText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    rise: Boolean = false,
    contentAlignment: Alignment = Alignment.CenterStart,
    maxLines: Int = Int.MAX_VALUE,
) {
    val m = Motion.base
    val animated = Motion.animationsEnabled()
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        contentAlignment = contentAlignment,
        transitionSpec = {
            if (!animated) {
                (EnterTransition.None togetherWith ExitTransition.None).using(SizeTransform(clip = false))
            } else {
                val enter = fadeIn(tween(m.durM, easing = m.easeEmph))
                val exit = if (rise) {
                    slideOutVertically(tween(m.durS)) { -(it * 0.35f).roundToInt() } + fadeOut(tween(m.durS))
                } else {
                    fadeOut(tween(m.durS))
                }
                (enter togetherWith exit).using(SizeTransform(clip = false))
            }
        },
        label = "cacheSwapText",
    ) { value ->
        Text(value, style = style, maxLines = maxLines, softWrap = maxLines != 1)
    }
}

/**
 * Prompt-cache ring (or square in 印版) from demo.html `glyphHTML`:
 * clockwise from 12 o'clock with only the trailing remaining segment drawn so the head always
 * ends at 12 o'clock, plus a triangular arrowhead while keep-alive is on. While Claude works the 浮墨
 * arc spins, carrying its own arrowhead at its clockwise end while the 12 o'clock one fades out.
 */
@Composable
fun CacheGlyph(
    face: CacheFace,
    big: Boolean,
    tint: Color,
    plateSolid: Boolean,
    successAt: Instant?,
    modifier: Modifier = Modifier,
) {
    val ui = Clauderc.style
    val m = Motion.base
    val animated = Motion.animationsEnabled()
    val plate = ui == UiStyle.Plate

    val inkRun = ui == UiStyle.Ink && big && face.working && animated

    val share by animateFloatAsState(
        targetValue = face.share,
        animationSpec = if (animated) tween(m.durM, easing = m.easeEmph) else snap(),
        label = "kcShare",
    )
    val arcAlpha by animateFloatAsState(
        targetValue = when {
            face.expired -> 0f
            inkRun -> 0.3f
            else -> 1f
        },
        animationSpec = if (animated) tween(m.durS) else snap(),
        label = "kcArcAlpha",
    )
    // Keep the Ink working arc spinning on the shared clock through fade-out so it never snaps back to 12 o'clock.
    val runAlpha by animateFloatAsState(
        targetValue = if (inkRun) 1f else 0f,
        animationSpec = if (animated) tween(m.durM) else snap(),
        label = "kcRunAlpha",
    )
    val runActive = ui == UiStyle.Ink && big && animated && (inkRun || runAlpha > 0.005f)
    val loopClock = LocalLoopClock.current
    if (runActive) loopClock.Use()
    val headAlpha by animateFloatAsState(
        targetValue = if (face.keepAliveOn && !face.expired) 1f else 0f,
        animationSpec = if (animated) tween(if (ui == UiStyle.Ink && big) m.durM else m.durS) else snap(),
        label = "kcHeadAlpha",
    )
    val headScale by animateFloatAsState(
        targetValue = if (face.keepAliveOn && !face.expired) 1f else 0.3f,
        animationSpec = if (animated) tween(m.durM, easing = m.easeEmph) else snap(),
        label = "kcHeadScale",
    )
    val solidAlpha by animateFloatAsState(
        targetValue = if (plateSolid) 1f else 0f,
        animationSpec = if (animated) tween(m.durM) else snap(),
        label = "kcPlateSolid",
    )
    val solidTrackAlpha by animateFloatAsState(
        targetValue = if (face.expired) 0f else 0.2f,
        animationSpec = if (animated) tween(m.durM) else snap(),
        label = "kcTrackSolid",
    )
    val dashedTrackAlpha by animateFloatAsState(
        targetValue = if (face.expired && !plateSolid) 0.55f else 0f,
        animationSpec = if (animated) tween(m.durM, delayMillis = if (face.expired && !plateSolid) m.durM else 0) else snap(),
        label = "kcTrackDash",
    )

    // Pulse arrowhead when a keep-alive attempt newly succeeds.
    val pulse = remember { Animatable(1f) }
    var seenSuccess by remember { mutableStateOf(successAt) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(successAt, face.keepAliveOn, face.expired) {
        if (!ready) {
            ready = true
            seenSuccess = successAt
            return@LaunchedEffect
        }
        if (successAt != null && successAt != seenSuccess) {
            seenSuccess = successAt
            if (animated && face.keepAliveOn && !face.expired) {
                val up = (m.durL * 0.35f).roundToInt()
                val down = (m.durL - up).coerceAtLeast(1)
                pulse.snapTo(1f)
                pulse.animateTo(1.7f, tween(up, easing = m.easeEmph))
                pulse.animateTo(1f, tween(down, easing = m.easeEmph))
            }
        } else if (successAt == null) {
            seenSuccess = null
        }
    }

    val boxDp = if (big) 26.dp else 13.dp
    val strokeDp = when {
        ui == UiStyle.Clear -> if (big) 1.5.dp else 1.3.dp
        plate -> if (big) 1.5.dp else 1.6.dp
        else -> if (big) 2.dp else 1.6.dp
    }
    val cap = if (plate) StrokeCap.Square else StrokeCap.Round
    val join = if (plate) StrokeJoin.Miter else StrokeJoin.Round

    Canvas(modifier.size(boxDp)) {
        val turn = if (runActive) loopClock.millis.mod(INK_CACHE_RUN_MILLIS) / INK_CACHE_RUN_MILLIS.toFloat() else 0f
        val box = if (big) 26f else 13f
        val u = size.minDimension / box
        val c = box / 2f * u
        val r = (if (big) 10.5f else 5f) * u
        val top = c - r
        val side = c + r
        val a = (if (big) 2.1f else 1.6f) * u
        val sw = strokeDp.toPx()
        val stroke = Stroke(width = sw, cap = cap, join = join)
        val dashStroke = Stroke(
            width = sw,
            cap = cap,
            join = join,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * u, 2.6f * u), 0f),
        )

        if (plate) {
            val sq = Path().apply {
                moveTo(c, top)
                lineTo(side, top)
                lineTo(side, side)
                lineTo(top, side)
                lineTo(top, top)
                close()
            }
            if (solidAlpha > 0.005f) {
                drawPath(sq, tint.copy(alpha = tint.alpha * solidAlpha))
                drawPath(sq, tint.copy(alpha = tint.alpha * solidAlpha), style = stroke)
            }
            if (solidTrackAlpha > 0.005f && solidAlpha < 0.995f) {
                drawPath(sq, tint.copy(alpha = tint.alpha * solidTrackAlpha * (1f - solidAlpha)), style = stroke)
            }
            if (dashedTrackAlpha > 0.005f && solidAlpha < 0.995f) {
                drawPath(sq, tint.copy(alpha = tint.alpha * dashedTrackAlpha * (1f - solidAlpha)), style = dashStroke)
            }
            if (arcAlpha > 0.005f && share > 0.001f) {
                val pm = PathMeasure()
                pm.setPath(sq, false)
                val len = pm.length
                val seg = Path()
                if (pm.getSegment(len * (1f - share), len, seg, true)) {
                    drawPath(seg, tint.copy(alpha = tint.alpha * arcAlpha), style = stroke)
                }
            }
        } else {
            val topLeft = Offset(top, top)
            val arcSize = Size(r * 2f, r * 2f)
            if (solidTrackAlpha > 0.005f) {
                drawCircle(tint.copy(alpha = tint.alpha * solidTrackAlpha), radius = r, center = Offset(c, c), style = stroke)
            }
            if (dashedTrackAlpha > 0.005f) {
                drawCircle(tint.copy(alpha = tint.alpha * dashedTrackAlpha), radius = r, center = Offset(c, c), style = dashStroke)
            }
            if (arcAlpha > 0.005f && share > 0.001f) {
                val arcColor = tint.copy(alpha = tint.alpha * arcAlpha)
                if (share >= 0.999f) {
                    drawCircle(arcColor, radius = r, center = Offset(c, c), style = stroke)
                } else {
                    val sweep = 360f * share
                    drawArc(
                        color = arcColor,
                        startAngle = -90f + (360f - sweep),
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = stroke,
                    )
                }
            }
            if (runActive && runAlpha > 0.005f) {
                drawArc(
                    color = tint.copy(alpha = tint.alpha * runAlpha),
                    startAngle = -90f + 360f * turn,
                    sweepAngle = 360f * INK_CACHE_RUN_SHARE,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = stroke,
                )
            }
        }

        if (headAlpha > 0.005f) {
            val head = Path().apply {
                moveTo(c - a * 0.6f, top - a * 1.4f)
                lineTo(c + a * 1.4f, top)
                lineTo(c - a * 0.6f, top + a * 1.4f)
                close()
            }
            val ride = if (runActive) runAlpha else 0f
            val restAlpha = headAlpha * (1f - ride)
            if (restAlpha > 0.005f) {
                val totalScale = headScale * pulse.value
                scale(scaleX = totalScale, scaleY = totalScale, pivot = Offset(c, top)) {
                    drawPath(head, tint.copy(alpha = tint.alpha * restAlpha))
                }
            }
            if (headAlpha * ride > 0.005f) {
                rotate(360f * (turn + INK_CACHE_RUN_SHARE), pivot = Offset(c, c)) {
                    scale(scaleX = pulse.value, scaleY = pulse.value, pivot = Offset(c, top)) {
                        drawPath(head, tint.copy(alpha = tint.alpha * headAlpha * ride))
                    }
                }
            }
        }
    }
}

@Composable
private fun cacheTint(face: CacheFace): Color {
    val c = Clauderc.colors
    val m = Motion.base
    val animated = Motion.animationsEnabled()
    val target = when {
        face.working && Clauderc.style == UiStyle.Ink -> c.fg
        face.warn && Clauderc.style != UiStyle.Plate -> c.action
        face.warn -> c.fg
        face.keepAliveOn -> c.fg
        else -> c.fg2
    }
    val color by animateColorAsState(
        targetValue = target,
        animationSpec = if (animated) tween(m.durM) else snap(),
        label = "kcTint",
    )
    return color
}

/**
 * Session-row cache countdown (demo.html `.kc-row`): small 13dp glyph + remaining minutes.
 * Display-only; when expired, fades and collapses to zero width after the arc fades out.
 */
@Composable
fun CacheRowBadge(
    cache: SessionCache,
    clock: CacheClock,
    modifier: Modifier = Modifier,
    /** At the size of the row's other small text, bold once it is running out (浮墨). */
    inline: Boolean = false,
) {
    val ui = Clauderc.style
    val m = Motion.base
    val animated = Motion.animationsEnabled()
    val face = cacheFace(cache, clock, forBar = false)
    val tint = cacheTint(face)
    val plateSolid = ui == UiStyle.Plate && face.warn && !face.expired

    val collapse by animateFloatAsState(
        targetValue = if (face.expired) 0f else 1f,
        animationSpec = if (!animated) snap() else tween(m.durM, delayMillis = if (face.expired) m.durM else 0, easing = m.easeEmph),
        label = "kcRowCollapse",
    )
    val rowAlpha by animateFloatAsState(
        targetValue = if (face.expired) 0f else 1f,
        animationSpec = if (!animated) snap() else tween(m.durS, delayMillis = if (face.expired) m.durM else 0),
        label = "kcRowAlpha",
    )
    if (face.expired && collapse <= 0.001f) return

    val plate = ui == UiStyle.Plate
    Row(
        modifier
            .clipToBounds()
            .layout { measurable, constraints ->
                val p = measurable.measure(constraints)
                layout((p.width * collapse).roundToInt(), p.height) { p.placeRelative(0, 0) }
            }
            .graphicsLayer { alpha = rowAlpha }
            .padding(start = 8.dp * collapse)
            .semantics { contentDescription = face.label },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CacheGlyph(
            face = face,
            big = false,
            tint = tint,
            plateSolid = plateSolid,
            successAt = cache.keepAlive?.last?.takeIf { it.skipped == null }?.at,
        )
        CacheSwapText(
            text = face.text,
            rise = true,
            maxLines = 1,
            style = TextStyle(
                fontSize = if (inline) 13.sp else 11.sp,
                lineHeight = if (inline) 20.sp else 16.5.sp,
                fontFamily = if (plate) MonoFamily else null,
                fontWeight = if (inline && face.warn) FontWeight.Bold else if (plate) FontWeight.SemiBold else FontWeight.Normal,
                fontFeatureSettings = "tnum",
                color = tint,
            ),
        )
    }
}

/**
 * Chat top-bar cache countdown button styled per look:
 * - 素卡: 40dp leftmost segment inside the right white pill group.
 * - 清玻: 48dp borderless icon button matching terminal/git.
 * - 印版: 48dp square frame button with mono digit and solid-ink warn state.
 * - 浮墨: 48dp floating orb matching back/terminal orbs, capturing its anchor for MorphOverlay.
 */
@Composable
fun CacheBarButton(
    cache: SessionCache,
    clock: CacheClock,
    onClick: (androidx.compose.ui.geometry.Rect?) -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = Clauderc.style == UiStyle.Tile,
    working: Boolean = false,
) {
    val c = Clauderc.colors
    val ui = Clauderc.style
    val m = Motion.base
    val animated = Motion.animationsEnabled()
    val face = cacheFace(cache, clock, forBar = true, working = working)
    val tint = cacheTint(face)
    val plateSolid = ui == UiStyle.Plate && face.warn
    val successAt = cache.keepAlive?.last?.takeIf { it.skipped == null }?.at
    val anchor = rememberAnchorBox()

    @Composable
    fun FaceMark(pressProgress: Float) {
        val flippedTint = if (ui == UiStyle.Plate) lerp(tint, c.bg, pressProgress) else tint
        val targetNumber = when {
            ui == UiStyle.Plate && plateSolid -> lerp(c.bg, c.fg, pressProgress)
            else -> flippedTint
        }
        val numberColor by animateColorAsState(
            targetValue = targetNumber,
            animationSpec = if (animated) tween(m.durM) else snap(),
            label = "kcBarNumColor",
        )
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            CacheGlyph(
                face = face,
                big = true,
                tint = flippedTint,
                plateSolid = plateSolid,
                successAt = successAt,
            )
            CacheSwapText(
                text = face.text,
                rise = true,
                contentAlignment = Alignment.Center,
                maxLines = 1,
                style = TextStyle(
                    fontFamily = MonoFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp,
                    lineHeight = 10.sp,
                    fontFeatureSettings = "tnum",
                    color = numberColor,
                ),
            )
        }
    }

    if (ui == UiStyle.Ink) {
        val press = remember { MutableInteractionSource() }
        Box(
            modifier
                .captureAnchor(anchor)
                .pressShrink(press, PressKind.Icon)
                .size(48.dp)
                .shadow(if (c.isDark) 0.dp else 8.dp, CircleShape, ambientColor = c.scrim, spotColor = c.scrim)
                .inkSurface(c.float, c.edge, 24.dp)
                .clickable(press, controlPress(PressKind.Icon), role = Role.Button) { onClick(anchor.rect) }
                .semantics { contentDescription = face.label }
                .testTag("chatCacheButton"),
            contentAlignment = Alignment.Center,
        ) {
            FaceMark(0f)
        }
    } else {
        SymbolButtonFrame(
            onClick = { onClick(anchor.rect) },
            small = small,
            modifier = modifier
                .captureAnchor(anchor)
                .semantics { contentDescription = face.label }
                .testTag("chatCacheButton"),
        ) { press ->
            FaceMark(press.value)
        }
    }
}
