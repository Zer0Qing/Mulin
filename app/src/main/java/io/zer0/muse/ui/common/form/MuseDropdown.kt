package io.zer0.muse.ui.common.form

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MusePaddings

@Composable
fun MuseDropdown(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    options: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    showLabel: Boolean = true,
    useSelectionSemantics: Boolean = false,
) {
    val available = enabled && options.isNotEmpty()
    var expanded by remember(available) { mutableStateOf(false) }
    val trigger = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    var triggerFocused by remember { mutableStateOf(false) }
    var restoreKeyboardFocus by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, available, restoreKeyboardFocus) {
        if (!expanded && restoreKeyboardFocus) {
            if (available) {
                withFrameNanos { }
                trigger.requestFocus()
            }
            restoreKeyboardFocus = false
        }
    }
    val selectedDisplay = options.firstOrNull { it.first == value }?.second ?: value
    val describeSelection = useSelectionSemantics && label.isNotBlank()
    val showCaption = showLabel && (!compact || value.isNotBlank())
    val caption = label.takeIf { showCaption && it.isNotBlank() && selectedDisplay.isNotBlank() && selectedDisplay != it }
    val width = if (compact) modifier.widthIn(max = MusePaddings.compactSelectorMaxWidth) else modifier.fillMaxWidth()
    MuseDropdownAnchor(
        onOpen = {
            restoreKeyboardFocus = triggerFocused && inputMode.inputMode == InputMode.Keyboard
            expanded = true
        },
        modifier = width,
        propagateMinConstraints = true,
    ) { open ->
        MuseChoiceRow(
            title = selectedDisplay.ifBlank { label },
            caption = caption,
            trailingIcon = MuseIcons.chevronDown,
            enabled = available,
            announceText = !describeSelection,
            modifier = Modifier.focusRequester(trigger).onFocusChanged { triggerFocused = it.isFocused }.semantics {
                if (describeSelection) {
                    contentDescription = label
                    if (selectedDisplay.isNotBlank() && selectedDisplay != label) stateDescription = selectedDisplay
                }
                if (available) {
                    if (expanded) {
                        collapse {
                            expanded = false
                            true
                        }
                    } else {
                        expand {
                            open()
                            true
                        }
                    }
                }
            },
            onClick = open,
        )
        MuseDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (optionValue, optionLabel) ->
                key(optionValue, optionLabel) {
                    MuseDropdownOption(
                        text = { Text(optionLabel) },
                        selected = optionValue == value,
                        onClick = {
                            expanded = false
                            onValueChange(optionValue)
                        },
                    )
                }
            }
        }
    }
}
