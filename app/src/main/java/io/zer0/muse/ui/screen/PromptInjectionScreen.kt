package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.promptinjection.DEFAULT_PROMPT_INJECTION_MODE
import io.zer0.muse.data.promptinjection.MAX_PROMPT_INJECTION_RULE_LENGTH
import io.zer0.muse.data.promptinjection.PromptInjectionEntity
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.promptinjection.presetPromptInjectionModes
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseFloatingButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.UUID
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private val promptInjectionSaver = Saver<PromptInjectionEntity?, String>(
    save = { entity -> entity?.let { AppJson.encodeToString(PromptInjectionEntity.serializer(), it) } },
    restore = { json -> AppJson.decodeFromString(PromptInjectionEntity.serializer(), json) },
)

@Composable
fun PromptInjectionScreen(onBack: () -> Unit, repository: PromptInjectionRepository = koinInject()) {
    val modeLabels = presetPromptInjectionModes.mapValues { (_, label) -> stringResource(label) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val assistantRepository: AssistantRepository = koinInject()
    val allowedRulesFlow = remember(assistantRepository) {
        assistantRepository.observeAll
            .map { assistants ->
                assistants.map { assistant -> assistant.name to assistantRepository.parseModeInjectionIds(assistant).toSet() }
            }
            .catch { cause -> Logger.w("PromptInjections", "Could not load assistant rule scopes", cause) }
    }
    val allowedRules by allowedRulesFlow.collectAsStateWithLifecycle(initialValue = null)
    var entries by remember { mutableStateOf<List<PromptInjectionEntity>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0) }
    var editing by rememberSaveable(stateSaver = promptInjectionSaver) { mutableStateOf<PromptInjectionEntity?>(null) }
    var isNew by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<PromptInjectionEntity?>(null) }
    var writing by remember { mutableStateOf(false) }
    var writeError by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(repository, loadAttempt) {
        loadFailed = false
        resultOf { repository.observeAll().collect { entries = it } }
            .onError { _, cause ->
                Logger.w("PromptInjections", "Could not load prompt rules", cause)
                loadFailed = true
            }
    }

    fun write(@StringRes error: Int, action: suspend () -> Boolean, onSuccess: () -> Unit = {}, @StringRes missingError: Int = error) {
        if (writing) return
        writing = true
        writeError = null
        scope.launch {
            try {
                resultOf { action() }
                    .onSuccess { applied -> if (applied) onSuccess() else writeError = missingError }
                    .onError { _, cause ->
                        Logger.w("PromptInjections", "Could not save prompt rule changes", cause)
                        writeError = error
                    }
            } finally {
                writing = false
            }
        }
    }

    val unnamed = stringResource(R.string.prompt_injection_unnamed)
    val defaultName = stringResource(R.string.prompt_injection_new_default_name)
    val newLabel = stringResource(R.string.prompt_injection_new_cd)
    val onCreate: () -> Unit = {
        if (!writing) {
            writeError = null
            isNew = true
            editing = PromptInjectionEntity(
                id = UUID.randomUUID().toString(),
                name = defaultName,
                mode = DEFAULT_PROMPT_INJECTION_MODE,
            )
        }
    }

    val editingEntry = editing
    if (editingEntry != null) {
        PromptInjectionEditPage(
            initial = editingEntry,
            isNew = isNew,
            modeLabels = modeLabels,
            writing = writing,
            writeError = writeError,
            onBack = {
                editing = null
                writeError = null
            },
            onSave = { updated, saveAsNew ->
                if (saveAsNew && !writing) {
                    isNew = true
                    editing = editingEntry.copy(id = updated.id, createdAt = updated.createdAt)
                }
                val creating = isNew
                write(
                    error = R.string.prompt_injection_save_failed,
                    action = {
                        if (creating) {
                            repository.upsert(updated)
                            true
                        } else {
                            repository.update(updated)
                        }
                    },
                    onSuccess = { editing = null },
                    missingError = R.string.prompt_injection_original_removed,
                )
            },
        )
        return
    }

    BackHandler(enabled = writing) {}
    val messages = entries
    val byPosition = remember(messages) {
        messages.orEmpty().partition { it.insertionPosition == PromptInjectionEntity.INSERTION_BEFORE_SYSTEM }
    }
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.prompt_injection_screen_title),
                onBack = { if (!writing) onBack() },
            )
        },
        floatingActionButton = {
            if (!loadFailed && !messages.isNullOrEmpty()) {
                MuseFloatingButton(icon = MuseIcons.plus, onClick = onCreate, contentDescription = newLabel)
            }
        },
    ) { innerPadding ->
        Column(Modifier.fillMaxSize().padding(innerPadding).museBottomBarInsets()) {
            if (deleteTarget == null) {
                writeError?.let { error ->
                    PromptInjectionError(error, Modifier.padding(MusePaddings.pageMargin))
                }
            }
            when {
                loadFailed -> MuseErrorStateBox(
                    message = stringResource(R.string.prompt_injection_load_failed),
                    onRetry = { loadAttempt++ },
                )
                messages == null -> MuseLoadingState()
                messages.isEmpty() -> MuseEmptyState(
                    icon = MuseIcons.robot,
                    title = stringResource(R.string.prompt_injection_empty_title),
                    subtitle = stringResource(R.string.prompt_injection_intro),
                    actionText = newLabel,
                    onAction = onCreate,
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(horizontal = MusePaddings.pageMargin),
                    contentPadding = PaddingValues(
                        top = MuseSpacing.sm,
                        bottom = MuseIconSizes.touchTarget + MuseSpacing.lg,
                    ),
                ) {
                    item(key = "injection_scope") {
                        Ui106RolebookSummary(
                            title = stringResource(R.string.ui106_rolebook_enabled_count, messages.count { it.enabled }),
                            detail = stringResource(R.string.prompt_injection_intro),
                        )
                    }
                    if (writing && deleteTarget == null) item(key = "injection_writing") { MuseSpinner() }
                    val sections = listOf(
                        R.string.lorebook_insertion_before_system to byPosition.first,
                        R.string.lorebook_insertion_after_system to byPosition.second,
                    )
                    sections.forEach { (position, section) ->
                        if (section.isNotEmpty()) {
                            item(key = "injection_position_$position") { Ui106RolebookHeading(stringResource(position)) }
                        }
                        items(section.sortedByDescending { it.priority }, key = { "injection_entry_${it.id}" }) { entry ->
                            PromptInjectionCard(
                                entry = entry,
                                modeLabel = modeLabels[entry.mode] ?: entry.mode,
                                applicableAssistants = allowedRules?.filter { (_, ruleIds) ->
                                    ruleIds.isEmpty() || entry.id in ruleIds
                                }?.map { it.first },
                                writing = writing || deleteTarget != null,
                                onEdit = {
                                    writeError = null
                                    isNew = false
                                    editing = entry
                                },
                                onDelete = {
                                    writeError = null
                                    deleteTarget = entry
                                },
                                onToggleEnabled = { enabled ->
                                    write(R.string.prompt_injection_toggle_failed, { repository.setEnabled(entry.id, enabled) })
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.prompt_injection_delete_title),
            itemName = target.name.ifBlank { unnamed },
            consequence = stringResource(R.string.prompt_injection_delete_consequence),
            deleting = writing,
            errorMessage = writeError?.let { stringResource(it) },
            onConfirm = {
                write(
                    error = R.string.prompt_injection_delete_failed,
                    action = {
                        repository.delete(target.id)
                        true
                    },
                    onSuccess = { deleteTarget = null },
                )
            },
            onDismiss = {
                deleteTarget = null
                writeError = null
            },
        )
    }
}

@Composable
private fun PromptInjectionError(@StringRes error: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(error),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun PromptInjectionCard(
    entry: PromptInjectionEntity,
    modeLabel: String,
    applicableAssistants: List<String>?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    writing: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val unnamedText = stringResource(R.string.prompt_injection_unnamed)
    val enabledStateText = stringResource(R.string.common_state_enabled)
    val disabledStateText = stringResource(R.string.common_state_disabled)
    val editCd = stringResource(R.string.common_edit)
    val deleteCd = stringResource(R.string.common_delete)

    val stateDesc = if (entry.enabled) enabledStateText else disabledStateText
    val displayName = entry.name.ifBlank { unnamedText }
    val switchLabel = stringResource(R.string.prompt_injection_switch_label, displayName)
    val moreCd = stringResource(R.string.prompt_injection_more_label, displayName)
    var menuExpanded by remember { mutableStateOf(false) }

    Ui106RolebookResourceRow(
        title = displayName,
        onOpen = onEdit,
        openLabel = editCd,
        enabled = !writing,
        detail = {
            Text(
                stringResource(R.string.prompt_injection_mode_label, modeLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            applicableAssistants?.let { names ->
                val scopeLabel = if (names.isEmpty()) {
                    stringResource(R.string.ui106_rolebook_no_assistants_scope)
                } else {
                    stringResource(R.string.ui106_rolebook_assistants_scope, names.joinToString(", "))
                }
                Text(
                    scopeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                stringResource(R.string.ui106_rolebook_priority, entry.priority),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        controls = {
            MuseSwitch(
                checked = entry.enabled,
                onCheckedChange = if (writing) null else onToggleEnabled,
                modifier = Modifier.semantics {
                    contentDescription = switchLabel
                    stateDescription = stateDesc
                },
            )
            MuseTactileButton(
                icon = MuseIcons.moreVertical,
                onClick = { menuExpanded = true },
                contentDescription = moreCd,
                size = MuseIconSizes.touchTarget,
                iconSize = MuseIconSizes.iconMedium,
                enabled = !writing,
            )
        },
    )

    if (menuExpanded) {
        MuseDialog(
            onDismissRequest = { menuExpanded = false },
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    MuseActionSheetRow(
                        icon = MuseIcons.edit,
                        text = editCd,
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                    )
                    MuseActionSheetRow(
                        icon = MuseIcons.trash,
                        text = deleteCd,
                        contentColor = MaterialTheme.colorScheme.error,
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { menuExpanded = false },
            onDismiss = { menuExpanded = false },
        )
    }
}

@Composable
private fun PromptInjectionEditPage(
    initial: PromptInjectionEntity,
    isNew: Boolean,
    modeLabels: Map<String, String>,
    writing: Boolean,
    @StringRes writeError: Int?,
    onBack: () -> Unit,
    onSave: (PromptInjectionEntity, Boolean) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var content by rememberSaveable { mutableStateOf(initial.content) }
    var mode by rememberSaveable { mutableStateOf(initial.mode) }
    var displayName by rememberSaveable { mutableStateOf(initial.displayName) }
    var priority by rememberSaveable { mutableStateOf(initial.priority.toString()) }
    var position by rememberSaveable {
        mutableStateOf(
            initial.insertionPosition.takeIf {
                it in PromptInjectionEntity.VALID_INSERTION_POSITIONS
            } ?: PromptInjectionEntity.INSERTION_AFTER_SYSTEM,
        )
    }
    var enabled by rememberSaveable { mutableStateOf(initial.enabled) }
    var validate by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }

    val modeOptions = modeLabels.toList() + if (initial.mode !in modeLabels) {
        listOf(initial.mode to initial.mode)
    } else {
        emptyList()
    }
    val order = priority.trim().ifBlank { "0" }.toIntOrNull()
    val validationError = when {
        content.isBlank() -> R.string.prompt_injection_content_required
        order == null -> R.string.prompt_injection_priority_invalid
        else -> null
    }
    val hasChanges = name != initial.name || content != initial.content || mode != initial.mode ||
        displayName != initial.displayName || priority != initial.priority.toString() ||
        (initial.insertionPosition in PromptInjectionEntity.VALID_INSERTION_POSITIONS && position != initial.insertionPosition) ||
        enabled != initial.enabled
    val back: () -> Unit = {
        if (!writing) {
            if (hasChanges) confirmDiscard = true else onBack()
        }
    }
    BackHandler(onBack = back)
    if (confirmDiscard) {
        MuseDialog(
            onDismissRequest = { confirmDiscard = false },
            title = stringResource(R.string.prompt_injection_unsaved_title),
            content = { Text(stringResource(R.string.prompt_injection_unsaved_content)) },
            confirmText = stringResource(R.string.prompt_injection_discard),
            onConfirm = {
                confirmDiscard = false
                onBack()
            },
            destructive = true,
        )
    }

    val unnamed = stringResource(R.string.prompt_injection_unnamed)
    val saveAsNew = writeError == R.string.prompt_injection_original_removed
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(if (isNew) R.string.prompt_injection_new_title else R.string.prompt_injection_edit_title),
                onBack = back,
                actions = {
                    MuseCapsuleButton(
                        text = stringResource(if (saveAsNew) R.string.prompt_injection_save_as_new else R.string.common_save),
                        loading = writing,
                        onClick = {
                            validate = true
                            if (validationError == null && order != null) {
                                val now = System.currentTimeMillis()
                                onSave(
                                    initial.copy(
                                        id = if (saveAsNew) UUID.randomUUID().toString() else initial.id,
                                        name = name.trim().ifBlank { unnamed },
                                        content = content,
                                        mode = mode,
                                        displayName = displayName.trim(),
                                        priority = order,
                                        insertionPosition = position,
                                        enabled = enabled,
                                        createdAt = if (saveAsNew) now else initial.createdAt,
                                        updatedAt = now,
                                    ),
                                    saveAsNew,
                                )
                            }
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().museBottomBarInsets().padding(innerPadding).imePadding()
                .padding(horizontal = MusePaddings.pageMargin),
        ) {
            val error = if (validate && validationError != null) validationError else writeError
            error?.let { PromptInjectionError(it, Modifier.padding(vertical = MuseSpacing.sm)) }
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(vertical = MuseSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
            ) {
                MuseTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.common_name)) },
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseDropdown(
                    value = mode,
                    onValueChange = { mode = it },
                    label = stringResource(R.string.prompt_injection_field_mode),
                    options = modeOptions,
                    enabled = !writing,
                )
                MuseTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text(stringResource(R.string.prompt_injection_field_content)) },
                    supportingText = if (content.length > MAX_PROMPT_INJECTION_RULE_LENGTH) {
                        { Text(stringResource(R.string.prompt_injection_content_limit, MAX_PROMPT_INJECTION_RULE_LENGTH)) }
                    } else {
                        null
                    },
                    isError = validate && content.isBlank(),
                    enabled = !writing,
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseDivider(startIndent = 0.dp)
                MuseTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text(stringResource(R.string.prompt_injection_field_display_name)) },
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = priority,
                    onValueChange = { priority = it },
                    label = { Text(stringResource(R.string.prompt_injection_field_priority)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = validate && order == null,
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseDropdown(
                    value = position,
                    onValueChange = { position = it },
                    label = stringResource(R.string.prompt_injection_field_insertion_position),
                    options = listOf(
                        PromptInjectionEntity.INSERTION_BEFORE_SYSTEM to stringResource(R.string.lorebook_insertion_before_system),
                        PromptInjectionEntity.INSERTION_AFTER_SYSTEM to stringResource(R.string.lorebook_insertion_after_system),
                    ),
                    enabled = !writing,
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.common_enable),
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                    enabled = !writing,
                    contentPadding = PaddingValues(vertical = MuseSpacing.xs),
                )
            }
        }
    }
}
