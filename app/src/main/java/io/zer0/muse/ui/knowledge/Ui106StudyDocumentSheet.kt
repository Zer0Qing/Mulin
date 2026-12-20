package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

internal data class Ui106StudyDocumentRow(
    val id: String,
    val title: String,
    val libraryId: String,
    val folder: String,
    val excerpt: String,
    val hasStoredText: Boolean,
)

internal fun KnowledgeDocEntity.ui106StudyDocumentRow(query: String = ""): Ui106StudyDocumentRow {
    val match = query.takeIf { it.isNotBlank() }?.let { content.indexOf(it, ignoreCase = true) } ?: -1
    val start = (match - 40).coerceAtLeast(0)
    val excerpt = if (query.isBlank()) "" else content.substring(start, (start + 180).coerceAtMost(content.length)).trim()
    return Ui106StudyDocumentRow(id, title, kbId, KnowledgeFolderBrowser.folderPath(this), excerpt, content.isNotBlank())
}

@Composable
internal fun Ui106StudyDocumentSheet(
    query: String,
    onQueryChange: (String) -> Unit,
    libraryId: String?,
    onLibraryChange: (String?) -> Unit,
    libraries: Map<String, String>,
    documents: List<Ui106StudyDocumentRow>,
    emptyText: String,
    selected: List<Ui106StudyDocumentRow>,
    dirty: Boolean,
    onToggle: (String) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    onOpenLibrary: (() -> Unit)?,
    loading: Boolean,
    openLibraryLabel: String = stringResource(R.string.knowledge_picker_manage),
    onRetry: (() -> Unit)? = null,
    assistantScope: Boolean = false,
    adding: Boolean = false,
    addFailed: Boolean = false,
) {
    val selectedIds = remember(selected) { selected.mapTo(hashSetOf()) { it.id } }
    val footer: @Composable ColumnScope.() -> Unit = {
        val focus = LocalFocusManager.current
        MuseCapsuleButton(
            text = if (selected.isEmpty()) stringResource(R.string.ui107_study_apply_selection)
            else stringResource(R.string.ui107_study_apply_count, selected.size),
            onClick = {
                focus.clearFocus()
                onApply()
            },
            enabled = dirty && !loading && !adding && onRetry == null,
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
            labelMaxLines = 2,
        )
        if (onOpenLibrary != null) {
            MuseCapsuleButton(
                openLibraryLabel,
                onClick = {
                    focus.clearFocus()
                    onOpenLibrary()
                },
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                enabled = !adding,
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                labelMaxLines = 2,
            )
        }
    }
    MuseBottomSheet(
        onDismissRequest = { if (!adding) onDismiss() },
        canDismiss = { !adding },
        scrollContent = false,
        footerContent = footer,
        returnToBottom = true,
        headerContent = {
            val focus = LocalFocusManager.current
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.chat_knowledge_dialog_title),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (adding) MuseSpinner(size = MuseIconSizes.iconMedium)
                MuseTactileButton(
                    icon = MuseIcons.x,
                    contentDescription = stringResource(R.string.common_close),
                    onClick = {
                        focus.clearFocus()
                        onDismiss()
                    },
                    enabled = !adding,
                )
            }
        },
    ) {
        val focus = LocalFocusManager.current
        LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            item(key = "controls") {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        label = { Text(stringResource(R.string.study_topic_filter)) },
                        leadingIcon = { Icon(MuseIcons.search, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !adding,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    )
                    Ui106StudyLibraryFilter(libraryId, onLibraryChange, libraries, enabled = !adding)
                    if (assistantScope) {
                        Text(
                            stringResource(R.string.ui106_study_assistant_scope),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (addFailed) {
                        Text(
                            stringResource(R.string.ui107_study_apply_failed),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            if (selected.isNotEmpty()) {
                item(key = "selected-heading") {
                    Text(
                        stringResource(R.string.ui107_study_selected_documents),
                        modifier = Modifier.padding(vertical = MuseSpacing.sm).semantics { heading() },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                itemsIndexed(selected, key = { _, item -> "selected:${item.id}" }) { _, document ->
                    MuseListItem(
                        headlineContent = {
                            Text(document.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = {
                            MuseTactileButton(
                                icon = MuseIcons.x,
                                contentDescription = stringResource(R.string.ui107_study_remove_document, document.title),
                                enabled = !adding,
                                onClick = { onToggle(document.id) },
                            )
                        },
                    )
                }
            }
            when {
                loading -> item { Ui106StudyPickerProgress() }
                onRetry != null -> item {
                    MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = onRetry)
                }
                documents.isEmpty() -> item {
                    Text(
                        emptyText,
                        modifier = Modifier.padding(vertical = MuseSpacing.md),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    if (query.isBlank()) {
                        item(key = "recent") {
                            Text(
                                stringResource(R.string.ui106_study_recently_updated),
                                modifier = Modifier.padding(vertical = MuseSpacing.sm).semantics { heading() },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    itemsIndexed(documents, key = { _, item -> "result:${item.id}" }) { index, document ->
                        val checked = document.id in selectedIds
                        val library = libraries[document.libraryId].orEmpty()
                        val location = listOf(library, document.folder).filter(String::isNotBlank).joinToString(" / ")
                        MuseListItem(
                            headlineContent = {
                                Text(
                                    document.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                    if (location.isNotBlank()) LibraryLocationText(location)
                                    if (document.excerpt.isNotBlank()) {
                                        Text(document.excerpt, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (!document.hasStoredText) {
                                        Text(
                                            stringResource(R.string.ui106_study_no_preview_text),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            leadingContent = {
                                Icon(MuseIcons.fileText, null, Modifier.size(MuseIconSizes.iconMedium))
                            },
                            modifier = Modifier.toggleable(
                                value = checked,
                                enabled = !adding,
                                role = Role.Checkbox,
                                onValueChange = { onToggle(document.id) },
                            ),
                            trailingContent = { MuseCheckbox(checked = checked, onCheckedChange = null, enabled = !adding) },
                        )
                        if (index < documents.lastIndex) MuseDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106StudyLibraryFilter(
    libraryId: String?,
    onLibraryChange: (String?) -> Unit,
    libraries: Map<String, String>,
    enabled: Boolean,
) {
    if (libraries.size <= 1 && libraryId == null) return
    var expanded by remember(enabled) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val all = stringResource(R.string.ui106_study_all_libraries)
    MuseDropdownAnchor(
        onOpen = {
            focus.clearFocus()
            expanded = true
        },
    ) { open ->
        MuseChoiceRow(
            title = libraryId?.let(libraries::get) ?: all,
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = MuseIcons.chevronDown,
            enabled = enabled,
            onClick = open,
        )
        MuseDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            (listOf(null to all) + libraries.entries.map { it.key to it.value }).forEach { (id, title) ->
                MuseDropdownOption(
                    text = { Text(title) },
                    selected = id == libraryId,
                    onClick = {
                        expanded = false
                        onLibraryChange(id)
                    },
                )
            }
        }
    }
}

@Composable
private fun Ui106StudyPickerProgress() {
    MuseSpinner(
        size = MuseIconSizes.iconMedium,
        modifier = Modifier.padding(MuseSpacing.md),
    )
}
