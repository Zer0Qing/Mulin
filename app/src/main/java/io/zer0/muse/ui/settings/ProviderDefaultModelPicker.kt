package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.zer0.ai.core.Model
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderModelChoiceSheet(
    models: List<Model>,
    providerName: String,
    title: String,
    actionLabel: String,
    onConfirm: (Model) -> Unit,
    onDismiss: () -> Unit,
    onDismissed: () -> Unit = onDismiss,
    secondaryLabel: String,
    initialModelId: String? = null,
    saving: Boolean = false,
    closing: Boolean = false,
    error: String? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf(initialModelId) }
    val keyboard = LocalSoftwareKeyboardController.current
    val selected = models.firstOrNull { it.id == selectedId }
    val keyword = query.trim()
    val matches = models.filter { it.name.contains(keyword, ignoreCase = true) || it.id.contains(keyword, ignoreCase = true) }

    MuseSelectionSheet(
        title = title,
        subtitle = providerName,
        onDismissRequest = { if (!saving || closing) onDismissed() },
        onCloseClick = { if (!saving && !closing) onDismiss() },
        maxHeightFraction = 1f,
        scrollContent = false,
        dismissRequested = closing,
        canDismiss = { !saving },
        returnToBottom = true,
    ) {
        LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup()) {
            item(key = "model-choice-search", contentType = "search") {
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.provider_edit_search_models),
                    onSearch = { keyboard?.hide() },
                )
            }
            if (matches.isEmpty()) {
                item(key = "model-choice-empty", contentType = "empty") {
                    Text(
                        text = stringResource(if (models.isEmpty()) R.string.settings_provider_no_models else R.string.provider_edit_no_model_matches),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MuseSpacing.lg),
                    )
                }
            }
            items(matches, key = { "model:${it.id}" }, contentType = { "model" }) { model ->
                val name = model.name.takeUnless { it.isBlank() || it == model.id } ?: model.id.substringAfterLast('/')
                val checked = model.id == selectedId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = MusePaddings.touchTarget)
                        .selectable(selected = checked, enabled = !saving && !closing, role = Role.RadioButton) {
                            selectedId = model.id
                            keyboard?.hide()
                        }
                        .padding(vertical = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseRadioIndicator(selected = checked)
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.bodyLarge)
                        if (name != model.id) {
                            Text(model.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            MuseCapsuleButton(
                text = secondaryLabel,
                onClick = onDismiss,
                enabled = !saving && !closing,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                labelMaxLines = 2,
            )
            MuseCapsuleButton(
                text = actionLabel,
                onClick = { selected?.let(onConfirm) },
                enabled = selected != null && !closing,
                loading = saving,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
    }
}
