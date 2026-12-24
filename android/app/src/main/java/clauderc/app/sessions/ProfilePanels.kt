package clauderc.app.sessions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import clauderc.app.protocol.ProfileKind
import clauderc.app.ui.components.ClaudercDialog
import clauderc.app.ui.components.ClaudercSheet
import clauderc.app.ui.components.FieldLabel
import clauderc.app.ui.components.LocalMorphClose
import clauderc.app.ui.components.LocalMorphConfirm
import clauderc.app.ui.components.MenuItem
import clauderc.app.ui.components.SheetHead
import clauderc.app.ui.components.TextAction
import clauderc.app.ui.components.TextTone
import clauderc.app.ui.components.UnderlineField
import clauderc.app.ui.theme.Clauderc

/** Which of a machine's profiles to rename; opened from the status panel of the 会话 and the 设置 tab. */
@Composable
internal fun PickProfileSheet(groups: List<SessionGroup>, anchor: Rect?, onDismiss: () -> Unit, onPick: (SessionGroup) -> Unit) {
    ClaudercSheet(onDismiss = onDismiss, anchor = anchor, fromTop = true) {
        val close = LocalMorphClose.current
        SheetHead("管理启动档位名", "给启动档位起个好认的名字，只保存在这台手机上")
        groups.filter { it.canRename }.forEach { g ->
            MenuItem(
                text = g.title,
                onClick = { if (close != null) close { onPick(g) } else onPick(g) },
                mono = g.titleIsHost,
                supporting = g.note ?: "${g.sessions.size} 个会话",
            )
        }
        Spacer(Modifier.height(Clauderc.spacing.sp2))
    }
}

@Composable
internal fun RenameDialog(group: SessionGroup, machineName: String, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var text by remember { mutableStateOf(group.title) }
    ClaudercDialog(
        onDismiss = onDismiss,
        title = "档位名",
        body = {
            Column(verticalArrangement = Arrangement.spacedBy(Clauderc.spacing.sp2)) {
                FieldLabel(if (group.profile.kind == ProfileKind.Default) "不传 --settings 的档位" else group.profile.id, mono = group.profile.kind != ProfileKind.Default)
                UnderlineField(text, { text = it }, placeholder = group.profile.id)
            }
            Text(
                "只保存在这台手机上，只对$machineName 生效。",
                fontSize = Clauderc.fontSizes.label,
                color = Clauderc.colors.fg2,
            )
        },
        buttons = {
            val close = LocalMorphClose.current
            val confirm = LocalMorphConfirm.current
            fun save(name: String?) {
                val apply = { onSave(name) }
                if (confirm != null) confirm(apply) else { onDismiss(); apply() }
            }
            TextAction("恢复默认", onClick = { save(null) }, tone = TextTone.Quiet)
            Spacer(Modifier.weight(1f))
            TextAction("取消", onClick = { close?.invoke(null) ?: onDismiss() })
            TextAction("保存", onClick = { save(text) })
        },
    )
}
