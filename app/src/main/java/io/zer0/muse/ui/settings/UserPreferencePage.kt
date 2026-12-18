package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.space.MemorySpaceEntity
import io.zer0.memory.space.MemorySpaceRepository
import io.zer0.muse.R
import io.zer0.muse.data.PreferenceEditResult
import io.zer0.muse.data.PreferencePriority
import io.zer0.muse.data.PreferenceScope
import io.zer0.muse.data.PreferenceStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.UserPreference
import io.zer0.muse.data.UserPreferenceRevision
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.memory.memorySpaceDisplayName
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private data class PreferencePageData(
    val preferences: List<UserPreference>,
    val assistants: List<AssistantEntity>,
    val space: MemorySpaceEntity?,
) {
    fun inCurrentSpace(preference: UserPreference): Boolean {
        val scope = preference.scope ?: return true
        return scope.spaceId == space?.id && assistants.any { it.id == scope.assistantId }
    }
}

private data class PreferenceAudience(val id: String?, val label: String)

private const val GLOBAL_AUDIENCE = ""
private const val NEW_PREFERENCE = ""

@Composable
fun UserPreferencePage(
    onBack: () -> Unit,
    store: PreferenceStore = koinInject(),
    assistants: AssistantRepository = koinInject(),
    settings: SettingsRepository = koinInject(),
    spaces: MemorySpaceRepository = koinInject(),
) {
    var readFailed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val pageFlow = remember(store, assistants, settings, spaces, reload) {
        combine(store.preferencesFlow, assistants.observeAll, settings.currentSpaceIdFlow, spaces.observeSpaces()) {
            preferences, assistantList, activeSpaceId, spaceList ->
            PreferencePageData(preferences, assistantList, spaceList.firstOrNull { it.id == activeSpaceId })
        }.catch { failure ->
            Logger.w("UserPreferencePage", "读取回复偏好或适用范围失败", failure)
            readFailed = true
        }
    }
    val page by pageFlow.collectAsStateWithLifecycle(initialValue = null)
    val loaded = page
    val coroutineScope = rememberCoroutineScope()
    val listStateHolder = rememberSaveableStateHolder()
    val saveFailed = stringResource(R.string.settings_preference_save_failed)
    val stale = stringResource(R.string.settings_preference_changed)
    var selectedAudience by rememberSaveable { mutableStateOf<String?>(null) }
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }
    var choosingAudience by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingRevision by rememberSaveable { mutableStateOf(0L) }
    var editingSpaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var newAudience by rememberSaveable { mutableStateOf(GLOBAL_AUDIENCE) }
    var pendingIds by remember { mutableStateOf(emptySet<String>()) }

    val openId = editingId
    if (!readFailed && openId != null && loaded != null) {
        val original = remember(openId, editingRevision) {
            loaded.preferences.firstOrNull { it.id == openId && it.revision == editingRevision && loaded.inCurrentSpace(it) }
        }
        if ((openId != NEW_PREFERENCE && original == null) ||
            (original?.scope != null && !loaded.inCurrentSpace(original))
        ) {
            LaunchedEffect(openId) {
                editingId = null
                MuseToast.show(stale)
            }
        } else {
            key(openId, editingRevision) {
                PreferenceEditorRoute(
                    original = original,
                    initialAudience = newAudience,
                    data = loaded,
                    spaceId = editingSpaceId,
                    store = store,
                    assistants = assistants,
                    settings = settings,
                    spaces = spaces,
                    onBack = { editingId = null },
                )
            }
            return
        }
    }

    val allAudiences = stringResource(R.string.common_all)
    val audienceChoices = preferenceAudiences(loaded?.assistants.orEmpty(), loaded?.space)
    val activeAudience = audienceChoices.firstOrNull { it.id == selectedAudience }?.id
    listStateHolder.SaveableStateProvider("preference-list") {
        PreferenceList(
            loaded = loaded,
            onBack = onBack,
            readFailed = readFailed,
            activeAudience = activeAudience,
            audienceChoices = audienceChoices,
            filterIndex = filterIndex,
            onFilterChange = { filterIndex = it },
            pendingIds = pendingIds,
            onChooseAudience = { choosingAudience = true },
            onRetry = {
                readFailed = false
                reload += 1
            },
            onAdd = {
                editingRevision = 0L
                editingSpaceId = loaded?.space?.id
                newAudience = activeAudience.orEmpty()
                editingId = NEW_PREFERENCE
            },
            onEdit = { preference ->
                editingRevision = preference.revision
                editingSpaceId = loaded?.space?.id
                editingId = preference.id
            },
            onToggle = { preference, enabled ->
                pendingIds = pendingIds + preference.id
                coroutineScope.launch {
                    try {
                        val permission = preferenceAuthorization(settings, assistants, spaces, preference.scope)
                        if (permission == null || !store.setEnabled(preference, enabled, permission)) {
                            MuseToast.show(stale)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("UserPreferencePage", "切换回复偏好状态失败", failure)
                        MuseToast.show(saveFailed)
                    } finally {
                        pendingIds = pendingIds - preference.id
                    }
                }
            },
        )
    }

    if (choosingAudience && loaded != null && !readFailed) {
        PreferenceAudiencePicker(
            options = listOf(PreferenceAudience(null, allAudiences)) + audienceChoices,
            selected = activeAudience,
            space = loaded.space,
            onSelect = {
                selectedAudience = it
                choosingAudience = false
            },
            onDismiss = { choosingAudience = false },
        )
    }
}

@Composable
private fun PreferenceEditorRoute(
    original: UserPreference?,
    initialAudience: String,
    data: PreferencePageData,
    spaceId: String?,
    store: PreferenceStore,
    assistants: AssistantRepository,
    settings: SettingsRepository,
    spaces: MemorySpaceRepository,
    onBack: () -> Unit,
) {
    PreferenceEditor(
        original = original,
        initialAudience = initialAudience,
        space = data.space?.takeIf { it.id == spaceId },
        assistants = data.assistants,
        onBack = onBack,
        save = { rule, audience, priority ->
            val permission = preferenceAuthorization(settings, assistants, spaces, original?.scope, audience)
            when {
                permission == null -> PreferenceEditResult.STALE
                original == null -> store.insert(rule, "", audience, priority, permission)
                else -> store.update(original, rule, audience, priority, permission)
            }
        },
        restore = { revision ->
            if (original == null) {
                PreferenceEditResult.STALE
            } else {
                val permission = preferenceAuthorization(settings, assistants, spaces, original.scope)
                if (permission == null) PreferenceEditResult.STALE else store.restore(original, revision, permission)
            }
        },
        delete = {
            if (original == null) {
                false
            } else {
                val permission = preferenceAuthorization(settings, assistants, spaces, original.scope)
                permission != null && store.remove(original, permission)
            }
        },
    )
}

@Composable
private fun PreferenceList(
    loaded: PreferencePageData?,
    onBack: () -> Unit,
    readFailed: Boolean,
    activeAudience: String?,
    audienceChoices: List<PreferenceAudience>,
    filterIndex: Int,
    onFilterChange: (Int) -> Unit,
    pendingIds: Set<String>,
    onChooseAudience: () -> Unit,
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (UserPreference) -> Unit,
    onToggle: (UserPreference, Boolean) -> Unit,
) {
    val allAudiences = stringResource(R.string.common_all)
    SettingsSubPageScaffold(
        title = stringResource(R.string.ui107_preference_title),
        onBack = onBack,
        headerActions = {
            if (loaded != null && !readFailed) {
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_preference_add),
                    onClick = onAdd,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
            }
        },
    ) {
        when {
            readFailed -> item(key = "read_failed") {
                MuseEmptyState(
                    title = stringResource(R.string.ui106_graph_preference_read_failed),
                    actionText = stringResource(R.string.common_retry),
                    onAction = onRetry,
                )
            }
            loaded == null -> item(key = "loading") { MuseLoadingState() }
            else -> {
                item(key = "filters") {
                    val currentAudience = audienceChoices.firstOrNull { it.id == activeAudience }?.label ?: allAudiences
                    CardGroup {
                        navigationItem(
                            title = stringResource(R.string.ui107_preference_audience),
                            value = currentAudience,
                            onClick = onChooseAudience,
                        )
                        content {
                            SettingsSegmentedRow(
                                title = stringResource(R.string.ui106_graph_preference_filter),
                                options = listOf(
                                    stringResource(R.string.common_all),
                                    stringResource(R.string.common_state_enabled),
                                    stringResource(R.string.settings_preference_disabled_tag),
                                ),
                                selectedIndex = filterIndex,
                                onSelectedChange = onFilterChange,
                            )
                        }
                    }
                }
                val visible = loaded.preferences.asSequence()
                    .filter(loaded::inCurrentSpace)
                    .filter { activeAudience == null || it.scope?.assistantId.orEmpty() == activeAudience }
                    .filter { filterIndex == 0 || (filterIndex == 1) == it.enabled }
                    .sortedWith(compareBy<UserPreference> { it.priority }.thenBy { it.scope == null })
                    .toList()
                if (visible.isEmpty()) item(key = "empty") {
                    MuseEmptyState(title = stringResource(R.string.ui107_preference_scope_empty))
                }
                items(visible, key = { it.id }) { preference ->
                    val audience = audienceChoices.firstOrNull { it.id == preference.scope?.assistantId.orEmpty() }?.label.orEmpty()
                    val priority = stringResource(preference.priority.labelRes())
                    val scopedLabel = spaceLabel(loaded.space).takeIf { preference.scope != null }
                    val metadata = if (scopedLabel == null) {
                        stringResource(R.string.ui107_preference_metadata, audience, priority)
                    } else {
                        stringResource(R.string.ui107_preference_scoped_metadata, audience, scopedLabel, priority)
                    }
                    val pending = preference.id in pendingIds
                    CardGroup {
                        navigationItem(
                            title = preference.rule,
                            subtitle = metadata,
                            enabled = !pending,
                            titleMaxLines = 3,
                            onClick = { onEdit(preference) },
                        )
                        switchItem(
                            title = stringResource(R.string.ui107_preference_enabled),
                            checked = preference.enabled,
                            enabled = !pending,
                            onCheckedChange = { onToggle(preference, it) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferenceEditor(
    original: UserPreference?,
    initialAudience: String,
    space: MemorySpaceEntity?,
    assistants: List<AssistantEntity>,
    onBack: () -> Unit,
    save: suspend (String, PreferenceScope?, PreferencePriority) -> PreferenceEditResult,
    restore: suspend (UserPreferenceRevision) -> PreferenceEditResult,
    delete: suspend () -> Boolean,
) {
    val coroutineScope = rememberCoroutineScope()
    var rule by rememberSaveable { mutableStateOf(original?.rule.orEmpty()) }
    val startingAudience = if (original == null) initialAudience else original.scope?.assistantId.orEmpty()
    var audience by rememberSaveable { mutableStateOf(startingAudience) }
    var priority by rememberSaveable { mutableStateOf(original?.priority ?: PreferencePriority.NORMAL) }
    var showAudience by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmMove by rememberSaveable { mutableStateOf(false) }
    var restoreIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    val choices = preferenceAudiences(assistants, space)
    val selected = choices.firstOrNull { it.id == audience }
    val targetScope = space?.takeIf { audience.isNotBlank() }?.let { PreferenceScope(audience, it.id) }
    val scopeChanged = targetScope != original?.scope
    val dirty = rule.trim() != original?.rule.orEmpty() || scopeChanged ||
        priority != (original?.priority ?: PreferencePriority.NORMAL)

    fun commit(action: suspend () -> PreferenceEditResult) {
        if (busy) return
        busy = true
        error = null
        coroutineScope.launch {
            try {
                when (action()) {
                    PreferenceEditResult.UPDATED, PreferenceEditResult.UNCHANGED -> onBack()
                    PreferenceEditResult.DUPLICATE -> error = R.string.settings_preference_duplicate
                    PreferenceEditResult.STALE -> error = R.string.settings_preference_changed
                    PreferenceEditResult.INVALID -> error = R.string.settings_preference_save_failed
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("UserPreferencePage", "写入回复偏好失败", failure)
                error = R.string.settings_preference_save_failed
            } finally {
                busy = false
            }
        }
    }

    PreferenceEditorForm(
        original = original,
        rule = rule,
        priority = priority,
        audienceLabel = selected?.label,
        global = targetScope == null,
        dirty = dirty,
        busy = busy,
        error = error,
        canSave = dirty && rule.isNotBlank() && selected != null,
        showHistory = showHistory,
        onSave = {
            if (original != null && scopeChanged) confirmMove = true else commit { save(rule, targetScope, priority) }
        },
        onDismiss = { if (!busy) onBack() },
        onRuleChange = {
            rule = it.take(PreferenceStore.MAX_RULE_LENGTH)
            error = null
        },
        onPriorityChange = { priority = it },
        onChooseAudience = { showAudience = true },
        onToggleHistory = { showHistory = !showHistory },
        onRestore = { restoreIndex = it },
        onDelete = { confirmDelete = true },
    )

    if (showAudience) {
        PreferenceAudiencePicker(
            options = choices,
            selected = audience,
            space = space,
            onSelect = {
                audience = it.orEmpty()
                showAudience = false
            },
            onDismiss = { showAudience = false },
        )
    }

    PreferenceEditDialogs(
        original = original,
        audienceLabel = selected?.label,
        space = space,
        scopedTarget = targetScope != null,
        confirmMove = confirmMove,
        onDismissMove = { confirmMove = false },
        onMove = { commit { save(rule, targetScope, priority) } },
        revision = restoreIndex?.let { original?.history?.getOrNull(it) },
        onDismissRestore = { restoreIndex = null },
        onRestore = { revision -> commit { restore(revision) } },
        confirmDelete = confirmDelete,
        onDismissDelete = { confirmDelete = false },
        onDelete = { commit { if (delete()) PreferenceEditResult.UPDATED else PreferenceEditResult.STALE } },
    )
}

@Composable
private fun PreferenceEditorForm(
    original: UserPreference?,
    rule: String,
    priority: PreferencePriority,
    audienceLabel: String?,
    global: Boolean,
    dirty: Boolean,
    busy: Boolean,
    error: Int?,
    canSave: Boolean,
    showHistory: Boolean,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onRuleChange: (String) -> Unit,
    onPriorityChange: (PreferencePriority) -> Unit,
    onChooseAudience: () -> Unit,
    onToggleHistory: () -> Unit,
    onRestore: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    SettingsFormScaffold(
        title = stringResource(if (original == null) R.string.ui107_preference_add else R.string.ui107_preference_edit),
        dirty = dirty,
        saving = busy,
        saveEnabled = canSave,
        onSave = onSave,
        onDismiss = onDismiss,
    ) {
        item(key = "rule") {
            MuseTextField(
                value = rule,
                onValueChange = onRuleChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.ui107_preference_rule)) },
                enabled = !busy,
                isError = error != null,
                supportingText = error?.let { message -> { Text(stringResource(message)) } },
            )
        }
        item(key = "options") {
            val priorities = PreferencePriority.entries.map { stringResource(it.labelRes()) }
            CardGroup {
                navigationItem(
                    title = stringResource(R.string.ui107_preference_audience),
                    value = audienceLabel,
                    enabled = !busy,
                    onClick = onChooseAudience,
                )
                if (!busy) {
                    content {
                        SettingsSegmentedRow(
                            title = stringResource(R.string.ui107_preference_priority),
                            options = priorities,
                            selectedIndex = priority.ordinal,
                            onSelectedChange = { onPriorityChange(PreferencePriority.entries[it]) },
                        )
                    }
                }
            }
            if (global) {
                Text(
                    text = stringResource(R.string.settings_preference_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MuseSpacing.xs),
                )
            }
        }
        if (original != null) {
            if (original.source.isNotBlank()) item(key = "source") {
                Text(
                    text = stringResource(R.string.settings_preference_source, original.source),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (original.history.isNotEmpty()) item(key = "history") {
                CardGroup {
                    navigationItem(
                        title = stringResource(R.string.memory_menu_history),
                        onClick = onToggleHistory,
                        expanded = showHistory,
                    )
                    if (showHistory) original.history.indices.reversed().forEach { index ->
                        navigationItem(
                            title = original.history[index].rule,
                            titleMaxLines = 3,
                            enabled = !dirty && !busy,
                            onClick = { onRestore(index) },
                        )
                    }
                }
            }
            item(key = "delete") {
                CardGroup {
                    destructiveItem(
                        title = stringResource(R.string.common_delete),
                        enabled = !busy,
                        onClick = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreferenceEditDialogs(
    original: UserPreference?,
    audienceLabel: String?,
    space: MemorySpaceEntity?,
    scopedTarget: Boolean,
    confirmMove: Boolean,
    onDismissMove: () -> Unit,
    onMove: () -> Unit,
    revision: UserPreferenceRevision?,
    onDismissRestore: () -> Unit,
    onRestore: (UserPreferenceRevision) -> Unit,
    confirmDelete: Boolean,
    onDismissDelete: () -> Unit,
    onDelete: () -> Unit,
) {
    if (confirmMove && audienceLabel != null) {
        val targetLabel = if (scopedTarget && space != null) {
            stringResource(R.string.ui107_preference_metadata, audienceLabel, spaceLabel(space).orEmpty())
        } else {
            audienceLabel
        }
        MuseDialog(
            title = stringResource(R.string.ui107_preference_move),
            content = { Text(stringResource(R.string.ui107_preference_move_to, targetLabel)) },
            onDismissRequest = onDismissMove,
            onDismiss = onDismissMove,
            onConfirm = {
                onDismissMove()
                onMove()
            },
        )
    }
    if (revision != null) {
        MuseDialog(
            title = stringResource(R.string.ui107_preference_restore),
            confirmText = stringResource(R.string.ui107_preference_restore),
            content = { Text(stringResource(R.string.ui107_preference_restore_body, revision.rule)) },
            onDismissRequest = onDismissRestore,
            onDismiss = onDismissRestore,
            onConfirm = {
                onDismissRestore()
                onRestore(revision)
            },
        )
    }
    if (confirmDelete && original != null) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            itemName = original.rule,
            consequence = stringResource(R.string.settings_preference_delete_confirm),
            onDismiss = onDismissDelete,
            onConfirm = {
                onDismissDelete()
                onDelete()
            },
        )
    }
}

@Composable
private fun preferenceAudiences(
    assistants: List<AssistantEntity>,
    space: MemorySpaceEntity?,
): List<PreferenceAudience> {
    val global = PreferenceAudience(GLOBAL_AUDIENCE, stringResource(R.string.ui107_preference_global))
    if (space == null) return listOf(global)
    return listOf(global) + assistants.map { assistant ->
        PreferenceAudience(assistant.id, stringResource(R.string.ui107_preference_only_assistant, assistant.name))
    }
}

@Composable
private fun PreferenceAudiencePicker(
    options: List<PreferenceAudience>,
    selected: String?,
    space: MemorySpaceEntity?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseSelectionSheet(
        title = stringResource(R.string.ui107_preference_audience),
        onDismissRequest = onDismiss,
        subtitle = spaceLabel(space),
    ) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            options.forEach { option ->
                MuseChoiceRow(
                    title = option.label,
                    selected = option.id == selected,
                    onClick = { onSelect(option.id) },
                )
            }
        }
    }
}

@Composable
private fun spaceLabel(space: MemorySpaceEntity?): String? =
    space?.let { memorySpaceDisplayName(it.name, stringResource(R.string.memory_space_default_name)) }

private fun PreferencePriority.labelRes(): Int = when (this) {
    PreferencePriority.HIGH -> R.string.ui107_preference_priority_high
    PreferencePriority.NORMAL -> R.string.ui107_preference_priority_normal
    PreferencePriority.LOW -> R.string.ui107_preference_priority_low
}

private suspend fun preferenceAuthorization(
    settings: SettingsRepository,
    assistants: AssistantRepository,
    spaces: MemorySpaceRepository,
    vararg scopes: PreferenceScope?,
): (() -> Boolean)? {
    val targets = scopes.filterNotNull().distinct()
    if (targets.isEmpty()) return { true }
    val tickets = targets.map { ConversationMemoryAuthorization.capture(it.assistantId) ?: return null }
    val activeSpaceId = settings.currentSpaceIdFlow.first()
    if (targets.any { it.spaceId != activeSpaceId || assistants.getById(it.assistantId) == null } ||
        spaces.getSpace(activeSpaceId) == null
    ) return null
    return { tickets.all { it.isCurrent() } }
}
