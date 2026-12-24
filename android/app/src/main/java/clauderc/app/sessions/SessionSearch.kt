package clauderc.app.sessions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.protocol.Session
import clauderc.app.ui.TimeText
import clauderc.app.ui.baseName
import clauderc.app.ui.components.Glyph
import clauderc.app.ui.components.StatusGlyph
import clauderc.app.ui.components.inkSurface
import clauderc.app.ui.needsReply
import clauderc.app.ui.needsYou
import clauderc.app.ui.sessionStateText
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily
import clauderc.app.ui.theme.PressKind
import clauderc.app.ui.theme.Symbols
import clauderc.app.ui.theme.controlPress
import clauderc.app.ui.theme.inkText
import clauderc.app.ui.theme.listRowPress
import clauderc.app.ui.theme.pressShrink
import clauderc.app.ui.waitWord

/**
 * The [sessions] whose name, directory, one-line progress or branch contains [query], in their own order;
 * without a query all of them, the ones used last first.
 */
internal fun searchSessions(sessions: List<Session>, query: String, dirName: (Session) -> String): List<Session> {
    val q = query.trim()
    if (q.isEmpty()) return sessions.sortedByDescending { it.lastActiveAt }
    return sessions.filter { s -> listOf(display(s), dirName(s), s.detail, s.branch).any { it != null && it.contains(q, ignoreCase = true) } }
}

/** [text] with the first place [query] is found in it set bold. */
internal fun AnnotatedString.Builder.appendHit(text: String, query: String, style: SpanStyle) {
    val at = if (query.isEmpty()) -1 else text.indexOf(query, ignoreCase = true)
    if (at < 0) { append(text); return }
    append(text.substring(0, at))
    withStyle(style) { append(text.substring(at, at + query.length)) }
    append(text.substring(at + query.length))
}

/** The search field of 浮墨's drawer (demo.html .find-box). */
@Composable
internal fun SearchField(text: String, onText: (String) -> Unit, focus: FocusRequester, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        modifier.inkSurface(c.float, c.edge, 24.dp).padding(start = 14.dp, end = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Search, contentDescription = null, tint = c.fg2, modifier = Modifier.size(22.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text("搜索会话", fontSize = 16.sp, color = c.fg2)
            BasicTextField(
                text,
                onText,
                Modifier.fillMaxWidth().focusRequester(focus).testTag("sessionSearch"),
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = c.fg),
                cursorBrush = SolidColor(c.fg),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            )
        }
        if (text.isNotEmpty()) {
            val press = remember { MutableInteractionSource() }
            Box(
                Modifier.pressShrink(press, PressKind.Icon).size(36.dp).clip(CircleShape)
                    .clickable(press, controlPress(PressKind.Icon), role = Role.Button) { onText("") },
                contentAlignment = Alignment.Center,
            ) { Icon(Symbols.Close, contentDescription = "清除", tint = c.fg, modifier = Modifier.size(20.dp)) }
        } else {
            Box(Modifier.size(36.dp))
        }
    }
}

@Composable
internal fun SearchHits(sessions: List<Session>, dirs: List<DirGroup>, query: String, enabled: Boolean, onOpen: (Session) -> Unit, modifier: Modifier = Modifier) {
    val c = Clauderc.colors
    val names = remember(dirs) { dirs.associate { it.cwd to it.title } }
    val dirName = { s: Session -> names[listedDir(s)] ?: baseName(listedDir(s)) }
    val hits = remember(sessions, names, query) { searchSessions(sessions, query, dirName) }
    if (hits.isEmpty()) {
        Text("没有匹配的会话", modifier.padding(horizontal = 28.dp, vertical = 20.dp), fontSize = 16.sp, color = c.fg2)
        return
    }
    val q = query.trim()
    val bold = SpanStyle(fontWeight = FontWeight.Bold, color = c.fg)
    LazyColumn(modifier.imePadding().testTag("searchHits"), contentPadding = PaddingValues(bottom = 24.dp)) {
        items(hits, key = { it.id }) { s ->
            Row(
                Modifier.fillMaxWidth().listRowPress(enabled = enabled) { onOpen(s) }.padding(horizontal = 22.dp, vertical = 12.dp).testTag("searchHit:${s.id}"),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatusGlyph(if (needsReply(s)) Glyph.Need else glyphOf(s.state), Modifier.padding(top = 7.dp))
                Column(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            buildAnnotatedString { appendHit(display(s), q, bold) },
                            Modifier.weight(1f),
                            style = inkText(17.sp, 24.sp, c.fg, FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(TimeText.short(s.lastActiveAt), fontSize = 13.sp, color = c.fg2, maxLines = 1)
                    }
                    Text(
                        buildAnnotatedString {
                            appendHit(dirName(s), q, bold)
                            append(" · ")
                            if (needsYou(s)) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = c.fg)) { append(waitWord(s)) } else append(sessionStateText(s))
                            s.branch?.takeIf { q.isNotEmpty() && it.contains(q, ignoreCase = true) }?.let {
                                append(" · ")
                                withStyle(SpanStyle(fontFamily = MonoFamily, fontSize = 13.sp)) { appendHit(it, q, bold) }
                            }
                            s.detail?.takeIf { it.isNotBlank() }?.let { append(" · "); appendHit(it.trim(), q, bold) }
                        },
                        Modifier.padding(top = 4.dp),
                        style = inkText(14.sp, 22.sp, c.fg2),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
