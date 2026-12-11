package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.zer0.muse.ui.common.form.MuseChoiceRow

@Composable
internal fun AppearanceChoiceRow(
    label: String,
    selected: Boolean,
    supportingText: String? = null,
    enabled: Boolean = true,
    onSelect: () -> Unit,
) {
    MuseChoiceRow(
        title = label,
        modifier = Modifier.fillMaxWidth(),
        supportingText = supportingText,
        selected = selected,
        enabled = enabled,
        onClick = onSelect,
    )
}
