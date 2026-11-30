package app.shiru.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.shiru.ui.theme.Icon
import app.shiru.ui.theme.Lucide
import app.shiru.ui.theme.Shiru
import app.shiru.ui.theme.text

/**
 * A framed text field (search, a word to mute). With `clearable`, an × empties it.
 * `onSubmit` runs on the keyboard's action key; the keyboard then goes away.
 */
@Composable
fun TextField(
    state: TextFieldState,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String = placeholder,
    clearable: Boolean = false,
    imeAction: ImeAction = ImeAction.Search,
    maxLength: Int? = null,
    onSubmit: () -> Unit = {},
) {
    val c = Shiru.colors
    val focus = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(6.dp)
    val empty = state.text.isEmpty()

    BasicTextField(
        state = state,
        modifier = modifier.semantics { contentDescription = label },
        textStyle = text(16f).copy(color = c.ink),
        cursorBrush = SolidColor(c.link),
        lineLimits = TextFieldLineLimits.SingleLine,
        inputTransformation = maxLength?.let { InputTransformation.maxLength(it) },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = imeAction,
        ),
        onKeyboardAction = {
            onSubmit()
            focus.clearFocus()
        },
        interactionSource = interaction,
        decorator = { field ->
            Box(
                Modifier
                    .heightIn(min = 44.dp)
                    .clip(shape)
                    .background(c.sheet)
                    .border(if (focused) 2.dp else 1.5.dp, if (focused) c.link else c.frame, shape),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = if (clearable) 44.dp else 12.dp, top = 10.dp, bottom = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (empty) Text(placeholder, style = text(16f), color = c.ink2, maxLines = 1)
                    field()
                }
                if (clearable && !empty) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .size(44.dp)
                            .clickable(role = Role.Button, onClickLabel = "Clear") { state.clearText() }
                            .semantics { contentDescription = "Clear search" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Lucide.X, c.ink2, size = 20.dp)
                    }
                }
            }
        },
    )
}
