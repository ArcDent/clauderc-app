package clauderc.app.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput

internal fun Modifier.blockTouches(key: Any, block: () -> Boolean): Modifier = pointerInput(key) {
    val blocked = mutableSetOf<PointerId>()
    awaitPointerEventScope {
        while (true) {
            for (change in awaitPointerEvent(PointerEventPass.Initial).changes) {
                // Keep consuming a blocked press through its release, even after the animation ends.
                if (change.id in blocked || block()) {
                    change.consume()
                    if (change.pressed) blocked.add(change.id) else blocked.remove(change.id)
                }
            }
        }
    }
}
