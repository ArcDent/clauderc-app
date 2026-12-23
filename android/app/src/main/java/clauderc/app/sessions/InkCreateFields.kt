package clauderc.app.sessions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.protocol.ModelTier
import clauderc.app.ui.baseName
import clauderc.app.ui.components.UnderlineField
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.InkMotion
import clauderc.app.ui.theme.Motion
import clauderc.app.ui.theme.PressRow
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.listRowPress

/** The parts of the form that fold into one row. */
private enum class CreateRow { Dir, Preset, Models }

/**
 * 浮墨's new-session form (demo.html .ns): the first message on top, then the directory, the profile and the
 * models, each one row saying what it stands at. A tap opens a row in place and shuts the other one; picking
 * shuts it too. A mistake opens the row it is in.
 */
@Composable
internal fun InkCreateFields(
    state: CreateUiState,
    onDir: (String) -> Unit,
    onShowAllDirs: () -> Unit,
    onName: (String) -> Unit,
    onPrompt: (String) -> Unit,
    onPreset: (String) -> Unit,
    onUrl: (String) -> Unit,
    onKey: (String) -> Unit,
    onToggleKey: () -> Unit,
    onModel: (ModelTier, String) -> Unit,
) {
    val c = Clauderc.colors
    var open by rememberSaveable { mutableStateOf<CreateRow?>(null) }
    LaunchedEffect(state.note?.serial) {
        if (state.note != null) open = when {
            CreateField.Dir in state.badFields -> CreateRow.Dir
            state.badFields.isNotEmpty() -> CreateRow.Preset
            state.badModels.isNotEmpty() -> CreateRow.Models
            else -> open
        }
    }

    @Composable
    fun Fold(row: CreateRow, label: String, value: String, content: @Composable () -> Unit) {
        val on = open == row
        val turn by animateFloatAsState(if (on) 180f else 0f, tween(InkMotion.durS, easing = Motion.inkEase), label = "createRow")
        Line(
            label,
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .listRowPress(PressRow.Panel, onClickLabel = if (on) "收起" else "展开") { open = row.takeIf { !on } }
                .semantics { stateDescription = if (on) "已展开" else "已收起" }
                .testTag("createRow:${row.name}"),
        ) {
            Text(value, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Symbols.ExpandMore, contentDescription = null, tint = c.faint, modifier = Modifier.size(20.dp).rotate(turn))
        }
        AnimatedVisibility(
            on,
            enter = expandVertically(tween(InkMotion.durS, easing = Motion.inkEase), expandFrom = Alignment.Top),
            exit = shrinkVertically(tween(InkMotion.durS, easing = Motion.inkEaseIn), shrinkTowards = Alignment.Top),
        ) { Column(Modifier.padding(start = 24.dp, end = 12.dp, bottom = 6.dp)) { content() } }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
        UnderlineField(
            state.prompt, onPrompt, Modifier.padding(horizontal = 12.dp).testTag("createPrompt"),
            singleLine = false, minLines = 3, placeholder = "第一句话，可不填", fontSize = 16.sp,
        )
        Fold(CreateRow.Dir, "目录", baseName(state.dir.trim().trimEnd('/')).ifEmpty { "选一个目录" }) {
            UnderlineField(state.dir, onDir, Modifier.padding(top = 2.dp, bottom = 6.dp).testTag("createDir"), mono = true, error = CreateField.Dir in state.badFields, placeholder = "/path/to/project")
            CreateDirs(state, onShowAllDirs) { onDir(it); open = null }
        }
        Fold(CreateRow.Preset, "档位", state.presets.firstOrNull { it.id == state.preset }?.title.orEmpty()) {
            CreatePresets(state, onUrl, onKey, onToggleKey) { id ->
                onPreset(id)
                // 「自己填」 has two fields of its own to fill in here.
                if (id != CUSTOM_PRESET) open = null
            }
        }
        Fold(CreateRow.Models, "模型", state.modelsSummary) { CreateModels(state, onModel) }
        Line("会话名") {
            BasicTextField(
                state.name, onName, Modifier.weight(1f).testTag("createName"),
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = c.fg),
                cursorBrush = SolidColor(c.fg),
                decorationBox = { inner -> Box { if (state.name.isEmpty()) Text("可不填", fontSize = 16.sp, color = c.fg2); inner() } },
            )
        }
    }
}

@Composable
private fun Line(label: String, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(modifier).heightIn(min = 52.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.width(56.dp), fontSize = 14.sp, color = Clauderc.colors.fg2, maxLines = 1)
        content()
    }
}
