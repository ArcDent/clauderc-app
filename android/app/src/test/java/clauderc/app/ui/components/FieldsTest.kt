package clauderc.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.palette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class FieldsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fieldsRenderFocusErrorAndSingleAndMultilineLayout() {
        var error by mutableStateOf(false)
        compose.setContent {
            ClaudercTheme(darkTheme = false) {
                Column(
                    Modifier.testTag("fields").background(Clauderc.colors.bg).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UnderlineField("", {}, Modifier.testTag("single"), placeholder = "Single", error = error)
                    UnderlineField("", {}, Modifier.testTag("multi"), placeholder = "Multiple", singleLine = false, minLines = 2)
                }
            }
        }

        val single = compose.onNodeWithTag("single")
        val multi = compose.onNodeWithTag("multi")
        fun border() = single.captureToImage().toPixelMap().let { it[1, it.height / 2] }

        multi.performClick()
        val c = palette(false)
        val fill = c.surface2
        val idleBorder = c.edge
        val expected = idleBorder.compositeOver(fill)
        val actual = border()
        assertEquals("idle red", expected.red, actual.red, 1.01f / 255f)
        assertEquals("idle green", expected.green, actual.green, 1.01f / 255f)
        assertEquals("idle blue", expected.blue, actual.blue, 1.01f / 255f)
        single.assertHeightIsEqualTo(42.dp)
        multi.assertHeightIsEqualTo(76.dp)
        val singleBounds = single.fetchSemanticsNode().boundsInRoot
        val multiBounds = multi.fetchSemanticsNode().boundsInRoot
        val singleHint = compose.onNodeWithText("Single", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val multiHint = compose.onNodeWithText("Multiple", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals("single hint centered", singleBounds.center.y, singleHint.center.y, 1f)
        assertEquals("multi hint top padding", 24f, multiHint.top - multiBounds.top, 1f)

        single.performClick().assertIsFocused()
        val focus = c.inverse
        assertEquals("focus", focus, border())
        compose.runOnUiThread { error = true }
        assertEquals("focused error", c.danger, border())
    }
}
