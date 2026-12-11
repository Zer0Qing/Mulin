package io.zer0.muse.ui.common.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val selectedDisplay = options.firstOrNull { it.first == value }?.second ?: value
    LaunchedEffect(enabled) { if (!enabled) expanded = false }

    MuseChoiceRow(
        title = selectedDisplay.ifBlank { label },
        caption = label.takeIf {
            showLabel && selectedDisplay.isNotBlank() && selectedDisplay != label && (!compact || value.isNotBlank())
        },
        trailingIcon = MuseIcons.chevronDown,
        enabled = enabled,
        singleLine = compact,
        modifier = if (compact) modifier.widthIn(max = MusePaddings.compactSelectorMaxWidth) else modifier.fillMaxWidth(),
        onClick = { expanded = true },
    )
    if (expanded && enabled) {
        MuseSelectionSheet(onDismissRequest = { expanded = false }, title = label, returnToBottom = true) {
            val dismiss = LocalMuseSheetDismiss.current ?: { expanded = false }
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                options.forEach { (optionValue, optionLabel) ->
                    MuseChoiceRow(
                        title = optionLabel,
                        modifier = Modifier.fillMaxWidth(),
                        selected = optionValue == value,
                    ) {
                        onValueChange(optionValue)
                        dismiss()
                    }
                }
            }
        }
    }
}
