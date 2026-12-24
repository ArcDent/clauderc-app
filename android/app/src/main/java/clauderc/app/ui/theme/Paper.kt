package clauderc.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The page surface under everything (--c-bg). */
@Composable
fun Modifier.page(): Modifier = background(Clauderc.colors.bg)
