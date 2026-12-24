package clauderc.app.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

enum class PressRow { Page, Panel, Choice, Compact, CompactPanel, Agent, Timeline, Danger, Title }

/** The default indication is for rows; a supplied fill is for an individual control. */
data class PressIndication(
    val color: Color = Color.Unspecified,
    val row: PressRow = PressRow.Page,
    val corner: Dp = 0.dp,
    val kind: PressKind = PressKind.Still,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressLayerNode(interactionSource, this)
}

private abstract class PressNode(private var source: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var observer: kotlinx.coroutines.Job? = null
    protected val progress = Animatable(0f)
    abstract val kind: PressKind
    protected open val transform = false

    override fun onAttach() = followPresses()

    fun follow(next: InteractionSource) {
        if (source == next) return
        source = next
        if (isAttached) followPresses()
    }

    private fun followPresses() {
        observer?.cancel()
        // A lazily attached indication must subscribe before clickable emits the first press.
        observer = coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val active = mutableSetOf<PressInteraction.Press>()
            source.interactions.mapNotNull {
                when (it) {
                    is PressInteraction.Press -> active.add(it)
                    is PressInteraction.Release -> active.remove(it.press)
                    is PressInteraction.Cancel -> active.remove(it.press)
                    else -> return@mapNotNull null
                }
                active.isNotEmpty()
            }.distinctUntilChanged().collectLatest { pressed ->
                progress.animateTo(if (pressed) 1f else 0f, Motion.press(kind, pressed, transform))
            }
        }
    }
}

private class PressLayerNode(source: InteractionSource, private val indication: PressIndication) : PressNode(source) {
    override val kind get() = indication.kind

    override fun ContentDrawScope.draw() {
        val p = progress.value
        if (p <= 0f) { drawContent(); return }
        if (indication.color != Color.Unspecified) {
            val color = indication.color
            drawRoundRect(color.copy(alpha = color.alpha * p), cornerRadius = CornerRadius(indication.corner.toPx()))
            drawContent()
            return
        }
        val c = currentValueOf(LocalColors)
        val row = indication.row
        val compact = row == PressRow.Choice || row == PressRow.Compact || row == PressRow.CompactPanel || row == PressRow.Agent
        val panel = row == PressRow.Choice || row == PressRow.Panel || row == PressRow.CompactPanel
        val choice = row == PressRow.Choice
        val inset = (if (row == PressRow.Title || choice) 0.dp else if (panel) 6.dp else 8.dp).toPx().coerceAtMost(size.width / 2)
        val radius = (if (compact || row == PressRow.Title) 12.dp else 16.dp).toPx()
        val fill = if (panel || row == PressRow.Title) c.surface2 else c.card
        // Choice rows start their radio/checkbox at x=0 inside a padded container; bleed symmetrically into the gutter.
        val left = if (choice) -8.dp.toPx() else inset
        val right = if (choice) size.width + 8.dp.toPx() else size.width - inset
        drawRoundRect(fill.copy(alpha = fill.alpha * p), Offset(left, 0f), Size((right - left).coerceAtLeast(0f), size.height), CornerRadius(radius))
        drawContent()
    }
}

/** How far a control shrinks while pressed. */
enum class PressKind(val scale: Float) {
    Plain(0.95f),
    Button(0.95f),
    Primary(0.95f),
    Icon(0.91f),
    Stage(0.91f),
    SmallButton(0.95f),
    Key(0.95f),
    Card(0.97f),
    Preview(0.95f),
    Swatch(0.88f),
    ToolImage(0.975f),
    Attachment(0.95f),
    Chip(0.94f),
    Segment(0.95f),
    Switch(0.94f),
    Title(0.94f),
    Branch(0.95f),
    Nav(0.92f),
    Attach(0.90f),
    Send(0.88f),
    Pending(0.96f),
    Badge(0.91f),
    Capsule(0.975f),
    DarkIcon(0.92f),
    Still(1f),
}

/** Drawing the pose leaves layout, focus bounds, and the pointer target at rest. */
fun Modifier.pressShrink(source: InteractionSource, kind: PressKind = PressKind.Plain): Modifier =
    if (kind == PressKind.Still) this else this then PressShrinkElement(source, kind)

@Composable
fun pressProgress(source: InteractionSource, kind: PressKind = PressKind.Button, transform: Boolean = false): State<Float> {
    val pressed by source.collectIsPressedAsState()
    return animateFloatAsState(if (pressed) 1f else 0f, Motion.press(kind, pressed, transform), label = "pressProgress")
}

@Composable
fun Modifier.listRowPress(
    row: PressRow = PressRow.Page,
    enabled: Boolean = true,
    role: Role = Role.Button,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = clickable(null, PressIndication(row = row), enabled, onClickLabel, role, onClick)

enum class PressTone { Normal, Primary, Danger }

@Composable
fun controlPress(kind: PressKind, tone: PressTone = PressTone.Normal, fill: Color = Color.Unspecified, corner: Dp? = null): PressIndication {
    val c = Clauderc.colors
    val icon = kind == PressKind.Icon || kind == PressKind.Badge
    val radius = corner ?: when {
        icon || kind == PressKind.Branch -> 100.dp
        kind == PressKind.Title -> 10.dp
        else -> 12.dp
    }
    val hit = if (fill != Color.Unspecified) fill else when {
        tone == PressTone.Danger -> lerp(c.danger, c.bg, 0.16f)
        tone == PressTone.Primary -> lerp(c.inverse, c.bg, 0.14f)
        kind == PressKind.Segment -> c.fg.copy(alpha = 0.12f)
        icon || kind in listOf(PressKind.Stage, PressKind.Card, PressKind.Title, PressKind.Attachment, PressKind.Capsule, PressKind.Branch, PressKind.Pending) -> c.surface2
        else -> lerp(c.surface2, c.fg, 0.14f)
    }
    return PressIndication(hit, corner = radius, kind = kind)
}

private data class PressShrinkElement(val source: InteractionSource, val kind: PressKind) : ModifierNodeElement<PressShrinkNode>() {
    override fun create() = PressShrinkNode(source, kind)
    override fun update(node: PressShrinkNode) { node.kind = kind; node.follow(source) }
}

private class PressShrinkNode(source: InteractionSource, override var kind: PressKind) : PressNode(source) {
    override val transform = true
    override fun ContentDrawScope.draw() = drawPressPose(kind, progress.value) { this@draw.drawContent() }
}

private inline fun ContentDrawScope.drawPressPose(kind: PressKind, p: Float, content: () -> Unit) {
    if (p == 0f) { content(); return }
    scale(1f + (kind.scale - 1f) * p) { content() }
}
