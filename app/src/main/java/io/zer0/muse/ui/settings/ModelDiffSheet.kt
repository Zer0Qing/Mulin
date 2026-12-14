package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.Model
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
fun ModelDiffSheet(
    localModels: List<Model>,
    upstreamModels: List<Model>,
    onAdd: (List<Model>) -> Unit,
    onRemove: (List<Model>) -> Unit,
    onDismiss: () -> Unit,
) {
    val local = remember(localModels) { localModels.distinctBy { it.id.lowercase() }.associateBy { it.id.lowercase() } }
    val upstream = remember(upstreamModels) { upstreamModels.distinctBy { it.id.lowercase() }.associateBy { it.id.lowercase() } }
    val additions = remember(local, upstream) { upstream.filterKeys { it !in local }.values.toList() }
    val removals = remember(local, upstream) { local.filterKeys { it !in upstream }.values.toList() }
    val addedIds = remember(additions) { additions.map { it.id } }
    val removedIds = remember(removals) { removals.map { it.id } }
    var addSelection by rememberSaveable(addedIds) { mutableStateOf(ArrayList(addedIds)) }
    var removeSelection by rememberSaveable(removedIds) { mutableStateOf(ArrayList(removedIds)) }
    val addSelected = remember(addSelection) { addSelection.toHashSet() }
    val removeSelected = remember(removeSelection) { removeSelection.toHashSet() }
    val unchangedCount = remember(local, upstream) { local.keys.intersect(upstream.keys).size }

    MuseSelectionSheet(
        title = stringResource(R.string.model_diff_title),
        subtitle = stringResource(R.string.model_diff_unchanged, unchangedCount),
        onDismissRequest = onDismiss,
        scrollContent = false,
        returnToBottom = true,
        footerContent = {
            if (additions.isNotEmpty() || removals.isNotEmpty()) {
                MuseCapsuleButton(
                    text = stringResource(R.string.model_diff_apply),
                    enabled = additions.any { it.id in addSelected } || removals.any { it.id in removeSelected },
                    labelMaxLines = 2,
                    onClick = {
                        val toAdd = additions.filter { it.id in addSelected }
                        val toRemove = removals.filter { it.id in removeSelected }
                        if (toAdd.isNotEmpty()) onAdd(toAdd)
                        if (toRemove.isNotEmpty()) onRemove(toRemove)
                        onDismiss()
                    },
                )
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            item(key = "add_header") {
                Ui106ModelDiffHeader(
                    label = stringResource(R.string.model_diff_new, additions.size),
                    emptyLabel = stringResource(R.string.model_diff_empty_new),
                    action = stringResource(
                        if (addSelected.containsAll(addedIds)) R.string.model_diff_clear_add else R.string.model_diff_add_all,
                    ),
                    hasChanges = additions.isNotEmpty(),
                    onBulkToggle = {
                        addSelection = if (addSelected.containsAll(addedIds)) arrayListOf() else ArrayList(addedIds)
                    },
                )
            }
            items(additions, key = { "add:${it.id}" }) { model ->
                Ui106ModelDiffRow(model, model.id in addSelected, removing = false) { checked ->
                    addSelection = ArrayList(if (checked) addSelection + model.id else addSelection - model.id)
                }
            }
            item(key = "remove_header") {
                Ui106ModelDiffHeader(
                    label = stringResource(R.string.model_diff_removed, removals.size),
                    emptyLabel = stringResource(R.string.model_diff_empty_removed),
                    action = stringResource(
                        if (removeSelected.containsAll(removedIds)) R.string.model_diff_clear_remove else R.string.model_diff_remove_all,
                    ),
                    hasChanges = removals.isNotEmpty(),
                    onBulkToggle = {
                        removeSelection = if (removeSelected.containsAll(removedIds)) arrayListOf() else ArrayList(removedIds)
                    },
                )
            }
            items(removals, key = { "remove:${it.id}" }) { model ->
                Ui106ModelDiffRow(model, model.id in removeSelected, removing = true) { checked ->
                    removeSelection = ArrayList(if (checked) removeSelection + model.id else removeSelection - model.id)
                }
            }
        }
    }
}

@Composable
private fun Ui106ModelDiffHeader(
    label: String,
    emptyLabel: String,
    action: String,
    hasChanges: Boolean,
    onBulkToggle: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = MuseSpacing.md)) {
        Text(
            if (hasChanges) label else emptyLabel,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        if (hasChanges) {
            TextButton(onClick = onBulkToggle, modifier = Modifier.heightIn(min = MusePaddings.touchTarget)) {
                Text(action)
            }
        }
    }
}

@Composable
private fun Ui106ModelDiffRow(model: Model, checked: Boolean, removing: Boolean, onToggle: (Boolean) -> Unit) {
    val title = model.name.ifBlank { model.id }
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .testTag("ui106_models_diff_${if (removing) "remove" else "add"}_${model.id}")
            .toggleable(checked, role = Role.Checkbox, onValueChange = onToggle)
            .padding(MusePaddings.cardInner),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseCheckbox(checked = checked, onCheckedChange = null)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (title != model.id) {
                Text(model.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (removing) {
                Text(
                    stringResource(if (checked) R.string.ui106_models_remove_on_apply else R.string.model_diff_kept_badge),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (checked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    MuseDivider()
}
