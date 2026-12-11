package io.zer0.muse.ui.chat

import io.zer0.muse.ui.common.surface.MuseDivider
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.quickmsg.QuickMessageRepository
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
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.UUID
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private val quickMessageSaver = Saver<QuickMessageEntity?, String>(
    save = { entity -> entity?.let { AppJson.encodeToString(QuickMessageEntity.serializer(), it) } },
    restore = { json -> AppJson.decodeFromString(QuickMessageEntity.serializer(), json) },
)

@Composable
fun QuickMessageScreen(onBack: () -> Unit, viewModel: ChatViewModel = koinInject()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    QuickMessageLibrary(onBack, state.assistants, koinInject())
}

@Composable
internal fun QuickMessageLibrary(
    onBack: () -> Unit,
    assistants: List<AssistantEntity>,
    repository: QuickMessageRepository,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var entries by remember { mutableStateOf<List<QuickMessageEntity>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0) }
    var editing by rememberSaveable(stateSaver = quickMessageSaver) { mutableStateOf<QuickMessageEntity?>(null) }
    var isNew by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<QuickMessageEntity?>(null) }
    var writing by remember { mutableStateOf(false) }
    var writeError by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(repository, loadAttempt) {
        loadFailed = false
        resultOf { repository.observeAll().collect { entries = it } }
            .onError { _, cause ->
                Logger.w("QuickMessages", "Could not load quick messages", cause)
                loadFailed = true
            }
    }

    fun write(
        @StringRes error: Int,
        action: suspend () -> Boolean,
        onSuccess: () -> Unit = {},
        @StringRes missingError: Int = error,
    ) {
        if (writing) return
        writing = true
        writeError = null
        scope.launch {
            try {
                resultOf { action() }
                    .onSuccess { applied -> if (applied) onSuccess() else writeError = missingError }
                    .onError { _, cause ->
                        Logger.w("QuickMessages", "Could not save quick message changes", cause)
                        writeError = error
                    }
            } finally {
                writing = false
            }
        }
    }

    val unnamed = stringResource(R.string.quick_msg_unnamed)
    val defaultName = stringResource(R.string.quick_msg_new_default_name)
    val newLabel = stringResource(R.string.quick_msg_new_cd)
    val onCreate: () -> Unit = {
        if (!writing) {
            writeError = null
            isNew = true
            editing = QuickMessageEntity(id = UUID.randomUUID().toString(), name = defaultName)
        }
    }

    val editingEntry = editing
    if (editingEntry != null) {
        QuickMessageEditPage(
            initial = editingEntry,
            isNew = isNew,
            assistants = assistants,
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
                    error = R.string.quick_msg_save_failed,
                    action = {
                        if (creating) {
                            repository.upsert(updated)
                            true
                        } else {
                            repository.update(updated)
                        }
                    },
                    onSuccess = { editing = null },
                    missingError = R.string.quick_msg_original_removed,
                )
            },
        )
        return
    }

    BackHandler(enabled = writing) {}
    val messages = entries
    val namesById = remember(assistants) { assistants.associate { it.id to it.name } }
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.quick_msg_screen_title),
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
                    QuickMessageError(error, Modifier.padding(MusePaddings.pageMargin))
                }
            }
            when {
                loadFailed -> MuseErrorStateBox(
                    message = stringResource(R.string.quick_msg_load_failed),
                    onRetry = { loadAttempt++ },
                )
                messages == null -> MuseLoadingState()
                messages.isEmpty() -> MuseEmptyState(
                    icon = MuseIcons.bolt,
                    title = stringResource(R.string.quick_msg_empty_title),
                    subtitle = stringResource(R.string.quick_msg_intro),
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
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                ) {
                    items(messages, key = { it.id }) { entry ->
                        QuickMessageCard(
                            entry = entry,
                            assistantName = namesById[entry.assistantId],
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
                                write(R.string.quick_msg_toggle_failed, { repository.setEnabled(entry.id, enabled) })
                            },
                        )
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.quick_msg_delete_title),
            itemName = target.name.ifBlank { unnamed },
            consequence = stringResource(R.string.quick_msg_delete_consequence),
            deleting = writing,
            errorMessage = writeError?.let { stringResource(it) },
            onConfirm = {
                write(
                    error = R.string.quick_msg_delete_failed,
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
private fun QuickMessageError(@StringRes error: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(error),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun QuickMessageCard(
    entry: QuickMessageEntity,
    assistantName: String?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    writing: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val unnamedText = stringResource(R.string.quick_msg_unnamed)
    val scopeGlobalText = stringResource(R.string.quick_msg_scope_global)
    val scopeAssistantText = assistantName?.let { stringResource(R.string.quick_msg_scope_assistant, it) }
        ?: stringResource(R.string.quick_msg_assistant_unavailable)
    val enabledStateText = stringResource(R.string.common_state_enabled)
    val disabledStateText = stringResource(R.string.common_state_disabled)
    val editCd = stringResource(R.string.common_edit)
    val deleteCd = stringResource(R.string.common_delete)

    val scopeLabel = when (entry.scope) {
        "global" -> scopeGlobalText
        "assistant" -> scopeAssistantText
        else -> stringResource(R.string.quick_msg_scope_unavailable)
    }
    val stateDesc = if (entry.enabled) enabledStateText else disabledStateText
    val displayName = entry.name.ifBlank { unnamedText }
    val switchLabel = stringResource(R.string.quick_msg_switch_label, displayName)
    val moreCd = stringResource(R.string.quick_msg_more_label, displayName)
    var menuExpanded by remember { mutableStateOf(false) }

    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = if (entry.enabled) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.bolt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconLarge),
            )
            Spacer(Modifier.size(MuseSpacing.md))
            Column(
                modifier = Modifier.weight(1f).clickable(
                    enabled = !writing,
                    onClickLabel = editCd,
                    onClick = onEdit,
                ),
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = scopeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (entry.content.isNotBlank()) {
                    Text(
                        text = entry.content.lineSequence().first(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
        }
    }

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
private fun QuickMessageEditPage(
    initial: QuickMessageEntity,
    isNew: Boolean,
    assistants: List<AssistantEntity>,
    writing: Boolean,
    @StringRes writeError: Int?,
    onBack: () -> Unit,
    onSave: (QuickMessageEntity, Boolean) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var content by rememberSaveable { mutableStateOf(initial.content) }
    var scope by rememberSaveable { mutableStateOf(initial.scope) }
    var assistantId by rememberSaveable { mutableStateOf(initial.assistantId) }
    var sortIndex by rememberSaveable { mutableStateOf(initial.sortIndex.toString()) }
    var enabled by rememberSaveable { mutableStateOf(initial.enabled) }
    var validate by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }

    val hasChanges = name != initial.name || content != initial.content || scope != initial.scope ||
        assistantId != initial.assistantId || sortIndex != initial.sortIndex.toString() || enabled != initial.enabled
    val assistantOptions = assistants.map { it.id to it.name }
    val selectedAssistant = assistantId.takeIf { id -> assistantOptions.any { it.first == id } }.orEmpty()
    val order = sortIndex.trim().ifBlank { "0" }.toIntOrNull()
    val scopeKnown = scope == "global" || scope == "assistant"
    val validationError = when {
        content.isBlank() -> R.string.quick_msg_content_required
        !scopeKnown -> R.string.quick_msg_scope_required
        scope == "assistant" && selectedAssistant.isEmpty() -> R.string.quick_msg_assistant_required
        order == null -> R.string.quick_msg_order_invalid
        else -> null
    }

    val back: () -> Unit = {
        if (!writing) {
            if (hasChanges) confirmDiscard = true else onBack()
        }
    }
    BackHandler(onBack = back)
    if (confirmDiscard) {
        MuseDialog(
            onDismissRequest = { confirmDiscard = false },
            title = stringResource(R.string.quick_msg_unsaved_title),
            content = { Text(stringResource(R.string.quick_msg_unsaved_content)) },
            confirmText = stringResource(R.string.quick_msg_discard),
            onConfirm = {
                confirmDiscard = false
                onBack()
            },
            destructive = true,
        )
    }

    val unnamed = stringResource(R.string.quick_msg_unnamed)
    val saveAsNew = writeError == R.string.quick_msg_original_removed
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(if (isNew) R.string.quick_msg_new_title else R.string.quick_msg_edit_title),
                onBack = back,
                actions = {
                    MuseCapsuleButton(
                        text = stringResource(if (saveAsNew) R.string.quick_msg_save_as_new else R.string.common_save),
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
                                        scope = scope,
                                        assistantId = if (scope == "assistant") selectedAssistant else "",
                                        sortIndex = order,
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
            modifier = Modifier.fillMaxSize().museBottomBarInsets().padding(innerPadding)
                .padding(horizontal = MusePaddings.pageMargin),
        ) {
            val error = if (validate && validationError != null) validationError else writeError
            error?.let { QuickMessageError(it, Modifier.padding(vertical = MuseSpacing.sm)) }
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
                MuseTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text(stringResource(R.string.quick_msg_field_content)) },
                    supportingText = { Text(stringResource(R.string.quick_msg_variables)) },
                    isError = validate && content.isBlank(),
                    enabled = !writing,
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseDivider(startIndent = 0.dp)
                MuseDropdown(
                    value = scope.takeIf { scopeKnown }.orEmpty(),
                    onValueChange = { scope = it },
                    label = stringResource(R.string.quick_msg_field_scope),
                    options = listOf(
                        "global" to stringResource(R.string.quick_msg_scope_global_opt),
                        "assistant" to stringResource(R.string.quick_msg_scope_assistant_opt),
                    ),
                    enabled = !writing,
                )
                if (scope == "assistant") {
                    MuseDropdown(
                        value = selectedAssistant,
                        onValueChange = { assistantId = it },
                        label = stringResource(R.string.quick_msg_field_bind_assistant),
                        options = assistantOptions,
                        enabled = !writing && assistantOptions.isNotEmpty(),
                    )
                }
                MuseTextField(
                    value = sortIndex,
                    onValueChange = { sortIndex = it },
                    label = { Text(stringResource(R.string.quick_msg_field_sort_index)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = validate && order == null,
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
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
