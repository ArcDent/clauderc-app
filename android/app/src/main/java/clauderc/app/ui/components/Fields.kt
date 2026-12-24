package clauderc.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import clauderc.app.ui.theme.Clauderc
import clauderc.app.ui.theme.MonoFamily

/**
 * Form text field (demo.html `.f-inp` and `.f-ta`): a 16dp rounded well with a hairline edge, darker when focused.
 * Single-line fields sit centered in at least 42dp; multi-line fields align top in at least 76dp.
 */
@Composable
fun UnderlineField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    mono: Boolean = false,
    error: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
    fontSize: TextUnit = if (mono) 14.sp else 15.sp,
    keyboardOptions: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = !mono),
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val c = Clauderc.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(16.dp)
    val fill = c.surface2
    val focusColor = c.inverse
    val borderColor = when {
        error -> c.danger
        focused -> focusColor
        else -> c.edge
    }
    val cursorColor = if (error) c.danger else c.fg
    val selection = remember(cursorColor) {
        TextSelectionColors(handleColor = cursorColor, backgroundColor = cursorColor.copy(alpha = 0.24f))
    }
    val textLineHeight = if (singleLine) TextUnit.Unspecified else 26.sp
    CompositionLocalProvider(LocalTextSelectionColors provides selection) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.fillMaxWidth(),
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            interactionSource = interaction,
            keyboardOptions = keyboardOptions,
            visualTransformation = visualTransformation,
            cursorBrush = SolidColor(cursorColor),
            textStyle = TextStyle(
                color = if (enabled) c.fg else c.fg3,
                fontSize = fontSize,
                fontWeight = FontWeight.Normal,
                fontFamily = if (mono) MonoFamily else null,
                lineHeight = textLineHeight,
            ),
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (singleLine) 42.dp else 76.dp)
                        .clip(shape)
                        .background(fill)
                        .border(1.5.dp, borderColor, shape)
                        .padding(horizontal = 12.dp, vertical = if (singleLine) 9.dp else 12.dp),
                    contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            placeholder,
                            color = c.fg3,
                            fontSize = fontSize,
                            fontFamily = if (mono) MonoFamily else null,
                            lineHeight = textLineHeight,
                            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

/** .f-lbl: form field label over an input. */
@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier, mono: Boolean = false) {
    Text(
        text,
        modifier = modifier,
        fontSize = if (mono) Clauderc.fontSizes.monoSm else Clauderc.fontSizes.caption,
        fontWeight = FontWeight.Medium,
        fontFamily = if (mono) MonoFamily else null,
        color = Clauderc.colors.fg2,
    )
}

/** .ferr */
@Composable
fun FieldError(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, fontSize = Clauderc.fontSizes.caption, color = Clauderc.colors.danger)
}
