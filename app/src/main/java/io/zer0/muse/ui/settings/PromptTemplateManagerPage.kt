package io.zer0.muse.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.prompttemplate.PromptTemplate
import io.zer0.muse.data.prompttemplate.copyForEditing
import io.zer0.muse.data.prompttemplate.usesLegacyFields
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.UUID
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private val templateSaver = Saver<PromptTemplate?, String>(
    save = { value -> value?.let { AppJson.encodeToString(PromptTemplate.serializer(), it) } },
    restore = { AppJson.decodeFromString(PromptTemplate.serializer(), it) },
)

@Composable
fun PromptTemplateManagerPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    var templates by remember { mutableStateOf<List<PromptTemplate>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0) }
    var editing by rememberSaveable(stateSaver = templateSaver) { mutableStateOf<PromptTemplate?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable(stateSaver = templateSaver) { mutableStateOf<PromptTemplate?>(null) }
    var writing by remember { mutableStateOf(false) }
    var writeError by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(settings, loadAttempt) {
        loadFailed = false
        resultOf { settings.promptTemplateLibraryFlow.collect { templates = it } }
            .onError { _, cause ->
                Logger.w("PromptTemplateManager", "Could not load prompt templates", cause)
                loadFailed = true
            }
    }

    fun write(
        @StringRes error: Int,
        change: (List<PromptTemplate>) -> List<PromptTemplate>?,
        onSuccess: () -> Unit = {},
    ) {
        if (writing) return
        writing = true
        writeError = null
        scope.launch {
            try {
                resultOf { settings.updatePromptTemplates(change) }
                    .onSuccess { applied ->
                        if (applied) onSuccess() else writeError = R.string.prompt_template_manager_changed
                    }
                    .onError { _, cause ->
                        Logger.w("PromptTemplateManager", "Could not change prompt templates", cause)
                        writeError = error
                    }
            } finally {
                writing = false
            }
        }
    }

    fun openEditor(template: PromptTemplate, isNew: Boolean) {
        writeError = null
        creating = isNew
        editing = template
    }

    val entryList = templates
    val canWrite = entryList != null && !loadFailed && !writing
    val newLabel = stringResource(R.string.prompt_template_manager_add)
    val openCreate = {
        openEditor(PromptTemplate(newTemplateId(), "", "", ""), isNew = true)
    }
    BackHandler(enabled = writing && editing == null && deleting == null) {}
    SettingsSubPageScaffold(
        title = stringResource(R.string.prompt_template_manager_title),
        onBack = { if (!writing) onBack() },
        headerActions = {
            if (!entryList.isNullOrEmpty() && !loadFailed) {
                MuseTactileButton(icon = MuseIcons.plus, onClick = openCreate, contentDescription = newLabel, enabled = canWrite)
            }
        },
    ) {
        if (editing == null && deleting == null) {
            writeError?.let { error -> item(key = "template_error") { TemplateError(error) } }
        }
        when {
            loadFailed -> item(key = "template_load_error") {
                MuseErrorStateBox(
                    message = stringResource(R.string.prompt_template_manager_load_failed),
                    onRetry = { loadAttempt++ },
                )
            }
            entryList == null -> item(key = "template_loading") { MuseLoadingState() }
            entryList.isEmpty() -> item(key = "templates_empty") {
                MuseEmptyState(
                    icon = MuseIcons.note,
                    title = stringResource(R.string.prompt_template_manager_empty),
                    actionText = newLabel,
                    onAction = openCreate,
                )
            }
            else -> item(key = "templates_list") {
                if (writing && editing == null && deleting == null) MuseSpinner()
                CardGroup {
                    entryList.forEachIndexed { index, template ->
                        item(
                            key = template.id,
                            onClick = if (canWrite) ({ openEditor(template, isNew = false) }) else null,
                            headlineContent = {
                                Text(template.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                val details = listOfNotNull(
                                    stringResource(R.string.prompt_template_manager_built_in).takeIf { template.builtIn },
                                    template.category.takeIf { it.isNotBlank() },
                                )
                                if (details.isNotEmpty()) {
                                    Text(details.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            },
                            trailingContent = {
                                val copyName = stringResource(R.string.prompt_template_manager_copy_name, template.name)
                                TemplateActions(
                                    name = template.name,
                                    enabled = canWrite,
                                    onMoveUp = if (index > 0) ({
                                        write(R.string.prompt_template_manager_move_failed, { it.moveTemplate(template.id, -1) })
                                    }) else null,
                                    onMoveDown = if (index < entryList.lastIndex) ({
                                        write(R.string.prompt_template_manager_move_failed, { it.moveTemplate(template.id, 1) })
                                    }) else null,
                                    onCopy = { openEditor(template.copyForEditing(newTemplateId(), copyName), isNew = true) },
                                    onDelete = if (!template.builtIn) ({
                                        writeError = null
                                        deleting = template
                                    }) else null,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    editing?.let { original ->
        PromptTemplateEditor(
            original = original,
            creating = creating,
            writing = writing,
            writeError = writeError,
            onEdit = { if (writeError != R.string.prompt_template_manager_changed) writeError = null },
            onClose = {
                editing = null
                writeError = null
            },
            onSave = { draft, saveAsCopy ->
                val updated = if (saveAsCopy) draft.copyForEditing(newTemplateId(), draft.name) else draft
                if (saveAsCopy) {
                    editing = updated
                    creating = true
                }
                val insert = creating
                write(
                    R.string.prompt_template_manager_save_failed,
                    change = { latest ->
                        val current = latest.firstOrNull { it.id == updated.id }
                        when {
                            current == updated -> latest
                            insert && current == null -> latest + updated
                            !insert && current == original -> latest.map { if (it.id == updated.id) updated else it }
                            else -> null
                        }
                    },
                    onSuccess = { editing = null },
                )
            },
        )
    }
    deleting?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.prompt_template_manager_delete_title),
            itemName = target.name,
            deleting = writing,
            errorMessage = writeError?.let { stringResource(it) },
            onConfirm = {
                write(
                    R.string.prompt_template_manager_delete_failed,
                    change = { latest ->
                        val current = latest.firstOrNull { it.id == target.id }
                        when {
                            current == null -> latest
                            current == target && !current.builtIn -> latest.filterNot { it.id == target.id }
                            else -> null
                        }
                    },
                    onSuccess = { deleting = null },
                )
            },
            onDismiss = {
                deleting = null
                writeError = null
            },
        )
    }
}

@Composable
private fun TemplateActions(
    name: String,
    enabled: Boolean,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onCopy: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    val actions = listOf(
        Triple(R.string.prompt_template_manager_move_up, MuseIcons.arrowUp, onMoveUp),
        Triple(R.string.prompt_template_manager_move_down, MuseIcons.arrowDown, onMoveDown),
        Triple(R.string.prompt_template_manager_create_copy, MuseIcons.copy, onCopy),
        Triple(R.string.common_delete, MuseIcons.trash, onDelete),
    )
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            contentDescription = stringResource(R.string.prompt_template_manager_actions, name),
            enabled = enabled,
            onClick = { expanded = true },
        )
        MuseAnchoredMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }, alignEnd = true) {
            actions.forEach { (label, icon, action) ->
                if (action != null) {
                    val tint = if (label == R.string.common_delete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    MuseListItem(
                        onClick = {
                            expanded = false
                            action()
                        },
                        leadingContent = { Icon(icon, null, Modifier.size(MuseIconSizes.iconSmall), tint = tint) },
                        headlineContent = { Text(stringResource(label), color = tint) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptTemplateEditor(
    original: PromptTemplate,
    creating: Boolean,
    writing: Boolean,
    @StringRes writeError: Int?,
    onEdit: () -> Unit,
    onClose: () -> Unit,
    onSave: (PromptTemplate, Boolean) -> Unit,
) {
    var name by rememberSaveable(original.id) { mutableStateOf(original.name) }
    var category by rememberSaveable(original.id) { mutableStateOf(original.category) }
    var content by rememberSaveable(original.id) { mutableStateOf(original.content) }
    var validate by rememberSaveable(original.id) { mutableStateOf(false) }
    var discard by rememberSaveable(original.id) { mutableStateOf(false) }
    val dismiss = {
        if (!writing) {
            if (name != original.name || category != original.category || content != original.content) discard = true
            else onClose()
        }
    }
    if (discard) {
        MuseDialog(
            onDismissRequest = { discard = false },
            title = stringResource(R.string.prompt_injection_unsaved_title),
            content = { Text(stringResource(R.string.prompt_injection_unsaved_content)) },
            confirmText = stringResource(R.string.prompt_injection_discard),
            destructive = true,
            onConfirm = onClose,
        )
        return
    }

    val missingName = validate && name.isBlank()
    val missingContent = validate && content.isBlank()
    val saveAsCopy = !creating && writeError == R.string.prompt_template_manager_changed
    MuseDialog(
        onDismissRequest = dismiss,
        title = stringResource(if (creating) R.string.prompt_template_manager_add else R.string.common_edit),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        onEdit()
                    },
                    label = { Text(stringResource(R.string.common_name)) },
                    supportingText = if (missingName) ({ Text(stringResource(R.string.prompt_template_manager_name_required)) }) else null,
                    isError = missingName,
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = category,
                    onValueChange = {
                        category = it
                        onEdit()
                    },
                    label = { Text(stringResource(R.string.prompt_template_manager_category_optional)) },
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = content,
                    onValueChange = {
                        content = it
                        onEdit()
                    },
                    label = { Text(stringResource(R.string.prompt_template_manager_content)) },
                    supportingText = when {
                        missingContent -> ({ Text(stringResource(R.string.prompt_template_manager_content_required)) })
                        original.usesLegacyFields -> null
                        else -> ({ Text(stringResource(R.string.prompt_template_draft_field_hint)) })
                    },
                    isError = missingContent,
                    enabled = !writing,
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (writing) MuseSpinner()
                writeError?.let {
                    TemplateError(if (saveAsCopy) R.string.prompt_template_manager_changed_draft else it)
                }
            }
        },
        confirmText = stringResource(if (saveAsCopy) R.string.prompt_template_manager_save_as_copy else R.string.common_save),
        confirmEnabled = !writing,
        onConfirm = {
            validate = true
            if (name.isNotBlank() && content.isNotBlank()) {
                onSave(original.copy(name = name.trim(), category = category.trim(), content = content), saveAsCopy)
            }
        },
        dismissText = if (writing) null else stringResource(R.string.common_cancel),
    )
}

@Composable
private fun TemplateError(@StringRes message: Int) {
    Text(
        stringResource(message),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(vertical = MuseSpacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private fun newTemplateId(): String = "custom_" + UUID.randomUUID()

private fun List<PromptTemplate>.moveTemplate(id: String, offset: Int): List<PromptTemplate>? {
    val from = indexOfFirst { it.id == id }
    val to = from + offset
    if (from < 0 || to !in indices) return null
    return toMutableList().apply { add(to, removeAt(from)) }
}
