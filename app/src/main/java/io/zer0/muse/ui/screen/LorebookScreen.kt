package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantExtensionKind
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.lorebook.LorebookEntity
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.ui.assistant.AssistantExtensionPicker
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseFloatingButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SectionLabel
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.UUID
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private val lorebookSaver = Saver<LorebookEntity?, String>(
    save = { entry -> entry?.let { AppJson.encodeToString(LorebookEntity.serializer(), it) } },
    restore = { AppJson.decodeFromString(LorebookEntity.serializer(), it) },
)

@Composable
fun LorebookScreen(onBack: () -> Unit, repository: LorebookRepository = koinInject()) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<LorebookEntity>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0) }
    var editing by rememberSaveable(stateSaver = lorebookSaver) { mutableStateOf<LorebookEntity?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable(stateSaver = lorebookSaver) { mutableStateOf<LorebookEntity?>(null) }
    var generation by remember { mutableStateOf(ProcessWriteGate.generation) }
    var writing by remember { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<Int?>(null) }
    var choosingAssistant by rememberSaveable { mutableStateOf(false) }
    var bindingAssistantId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(repository, loadAttempt) {
        loadFailed = false
        resultOf { repository.observeAll().collect { entries = it } }
            .onError { _, cause ->
                Logger.w("LorebookScreen", "Could not load lorebook entries", cause)
                loadFailed = true
            }
    }

    fun write(@StringRes error: Int, change: suspend () -> Boolean, onSuccess: () -> Unit = {}) {
        if (writing) return
        writing = true
        failure = null
        scope.launch {
            try {
                resultOf { change() }
                    .onSuccess { saved ->
                        if (saved) onSuccess() else failure = R.string.lorebook_entry_changed
                    }
                    .onError { _, cause ->
                        Logger.w("LorebookScreen", "Could not change a lorebook entry", cause)
                        failure = error
                    }
            } finally {
                writing = false
            }
        }
    }

    fun edit(entry: LorebookEntity, new: Boolean) {
        failure = null
        generation = ProcessWriteGate.generation
        creating = new
        editing = entry
    }

    val original = editing
    if (original != null) {
        LorebookEditor(
            original = original,
            creating = creating,
            writing = writing,
            failure = failure,
            onClose = {
                editing = null
                failure = null
            },
            onSave = { draft, saveAsNew ->
                val now = System.currentTimeMillis()
                val entry = if (saveAsNew) draft.copy(id = newLorebookId(), createdAt = now, updatedAt = now) else draft
                val expected = if (creating || saveAsNew) null else original
                if (saveAsNew) {
                    editing = entry
                    creating = true
                    generation = ProcessWriteGate.generation
                }
                val writeGeneration = generation
                write(R.string.lorebook_save_failed, { repository.saveIfCurrent(expected, entry, writeGeneration) }) {
                    editing = null
                }
            },
        )
        return
    }

    val selectedAssistant = bindingAssistantId
    if (selectedAssistant != null) {
        LorebookAssistantBinding(selectedAssistant, onClose = { bindingAssistantId = null })
        return
    }

    val loaded = entries
    val canEdit = loaded != null && !loadFailed && !writing
    val newLabel = stringResource(R.string.lorebook_new_cd)
    val newName = stringResource(R.string.lorebook_new_default_name)
    val create = { edit(LorebookEntity(id = newLorebookId(), name = newName), new = true) }
    BackHandler(enabled = writing && deleting == null) {}
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.lorebook_screen_title),
                onBack = { if (!writing) onBack() },
                actions = {
                    if (!loaded.isNullOrEmpty() && !loadFailed) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.lorebook_bind_assistant),
                            enabled = canEdit,
                            onClick = { choosingAssistant = true },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (canEdit && !loaded.isNullOrEmpty()) {
                MuseFloatingButton(icon = MuseIcons.plus, onClick = create, contentDescription = newLabel)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = MusePaddings.pageMargin),
            contentPadding = PaddingValues(bottom = MuseIconSizes.touchTarget + MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        ) {
            failure?.takeIf { deleting == null }?.let { item(key = "lorebook_error") { LorebookError(it) } }
            when {
                loadFailed -> item(key = "lorebook_load_failed") {
                    MuseErrorStateBox(
                        message = stringResource(R.string.lorebook_load_failed),
                        onRetry = { loadAttempt++ },
                    )
                }
                loaded == null -> item(key = "lorebook_loading") { MuseLoadingState() }
                loaded.isEmpty() -> item(key = "lorebook_empty") {
                    MuseEmptyState(
                        icon = MuseIcons.bookOpen,
                        title = stringResource(R.string.lorebook_empty_title),
                        subtitle = stringResource(R.string.lorebook_activation_help),
                        actionText = newLabel,
                        onAction = create,
                    )
                }
                else -> {
                    item(key = "lorebook_usage") {
                        Text(
                            stringResource(R.string.lorebook_activation_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(loaded, key = { it.id }) { entry ->
                        LorebookCard(
                            entry = entry,
                            controlsEnabled = canEdit,
                            onEdit = { edit(entry, new = false) },
                            onDelete = {
                                failure = null
                                generation = ProcessWriteGate.generation
                                deleting = entry
                            },
                            onToggle = { enabled ->
                                val update = entry.copy(enabled = enabled)
                                val issue = update.activationIssue()
                                if (issue != null) {
                                    failure = issue
                                } else {
                                    val currentGeneration = ProcessWriteGate.generation
                                    write(R.string.lorebook_toggle_failed, { repository.saveIfCurrent(entry, update, currentGeneration) })
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    deleting?.let { entry ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.lorebook_delete_title),
            itemName = entry.name,
            deleting = writing,
            errorMessage = failure?.let { stringResource(it) },
            onConfirm = {
                val writeGeneration = generation
                write(R.string.lorebook_delete_failed, { repository.deleteIfCurrent(entry, writeGeneration) }) {
                    deleting = null
                }
            },
            onDismiss = {
                deleting = null
                failure = null
            },
        )
    }
    if (choosingAssistant) {
        LorebookAssistantChooser(
            onSelect = { assistant ->
                choosingAssistant = false
                bindingAssistantId = assistant
            },
            onClose = { choosingAssistant = false },
        )
    }
}

@Composable
private fun LorebookAssistantChooser(onSelect: (String) -> Unit, onClose: () -> Unit) {
    val repository: AssistantRepository = koinInject()
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    val flow = remember(repository, attempt) {
        repository.observeAll.catch { cause ->
            Logger.w("LorebookScreen", "Could not load assistants for binding", cause)
            failed = true
        }
    }
    val assistants by flow.collectAsStateWithLifecycle(initialValue = null)
    MuseSelectionSheet(
        title = stringResource(R.string.lorebook_bind_assistant),
        subtitle = stringResource(R.string.lorebook_binding_pick),
        onDismissRequest = onClose,
    ) {
        val options = assistants
        when {
            failed -> MuseErrorStateBox(
                message = stringResource(R.string.common_load_failed),
                onRetry = {
                    failed = false
                    attempt++
                },
            )
            options == null -> MuseLoadingState()
            options.isEmpty() -> Text(stringResource(R.string.chat_switch_assistant_empty))
            else -> LazyColumn(modifier = Modifier.heightIn(max = MusePaddings.dialogContentMaxHeight)) {
                items(options, key = { it.id }) { assistant ->
                    MuseListItem(
                        headlineContent = { Text(assistant.name) },
                        onClick = { onSelect(assistant.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LorebookAssistantBinding(assistantId: String, onClose: () -> Unit) {
    val repository: AssistantRepository = koinInject()
    var attempt by remember(assistantId) { mutableStateOf(0) }
    val flow = remember(repository, assistantId, attempt) {
        repository.observeById(assistantId)
            .map { Result.success(it) }
            .catch { cause ->
                Logger.w("LorebookScreen", "Could not open the assistant binding", cause)
                emit(Result.failure(cause))
            }
    }
    val result by flow.collectAsStateWithLifecycle(initialValue = null)
    val selected = result?.getOrNull()
    if (selected != null) {
        AssistantExtensionPicker(selected, AssistantExtensionKind.LOREBOOK, repository, onClose)
    } else {
        MusePageScaffold(topBar = { MuseTopBar(stringResource(R.string.lorebook_bind_assistant), onBack = onClose) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                when {
                    result == null -> MuseLoadingState()
                    result?.isFailure == true -> MuseErrorStateBox(
                        message = stringResource(R.string.common_load_failed),
                        onRetry = { attempt++ },
                    )
                    else -> MuseErrorStateBox(message = stringResource(R.string.lorebook_binding_unavailable), onDismiss = onClose)
                }
            }
        }
    }
}

@Composable
private fun LorebookCard(
    entry: LorebookEntity,
    controlsEnabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val unnamed = stringResource(R.string.lorebook_unnamed)
    val name = entry.name.ifBlank { unnamed }
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.clickable(enabled = controlsEnabled, onClick = onEdit)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val keywords = LorebookRepository.parseKeywords(entry.keywordsJson).joinToString(", ")
                if (keywords.isNotBlank()) {
                    Text(
                        stringResource(R.string.lorebook_keywords_label, keywords),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.content.isNotBlank()) {
                    Text(
                        entry.content,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            MuseSwitch(
                checked = entry.enabled,
                onCheckedChange = onToggle.takeIf { controlsEnabled },
                contentDescription = stringResource(R.string.lorebook_entry_switch, name),
            )
            Box {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    onClick = { menu = true },
                    contentDescription = stringResource(R.string.lorebook_entry_actions, name),
                    enabled = controlsEnabled,
                )
                MuseAnchoredMenu(expanded = menu && controlsEnabled, onDismissRequest = { menu = false }, alignEnd = true) {
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.common_edit)) },
                        onClick = {
                            menu = false
                            onEdit()
                        },
                    )
                    MuseListItem(
                        headlineContent = { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LorebookEditor(
    original: LorebookEntity,
    creating: Boolean,
    writing: Boolean,
    @StringRes failure: Int?,
    onClose: () -> Unit,
    onSave: (LorebookEntity, Boolean) -> Unit,
) {
    var name by rememberSaveable(original.id) { mutableStateOf(original.name) }
    val initialKeywords = remember(original.keywordsJson) { LorebookRepository.parseKeywords(original.keywordsJson) }
    val initialKeywordText = remember(initialKeywords) { initialKeywords.joinToString("\n") }
    var keywords by rememberSaveable(original.id) { mutableStateOf(initialKeywordText) }
    var content by rememberSaveable(original.id) { mutableStateOf(original.content) }
    var priority by rememberSaveable(original.id) { mutableStateOf(original.priority.toString()) }
    var caseSensitive by rememberSaveable(original.id) { mutableStateOf(original.caseSensitive) }
    var wholeWord by rememberSaveable(original.id) { mutableStateOf(original.wholeWord) }
    var position by rememberSaveable(original.id) { mutableStateOf(original.insertionPosition) }
    var enabled by rememberSaveable(original.id) { mutableStateOf(original.enabled) }
    var discard by rememberSaveable(original.id) { mutableStateOf(false) }
    var validation by rememberSaveable(original.id) { mutableStateOf<Int?>(null) }

    val close = {
        if (!writing) {
            val changed = name != original.name || keywords != initialKeywordText || content != original.content ||
                priority != original.priority.toString() || caseSensitive != original.caseSensitive ||
                wholeWord != original.wholeWord || position != original.insertionPosition || enabled != original.enabled
            if (changed) discard = true else onClose()
        }
    }
    BackHandler(onBack = close)
    if (discard) {
        MuseDialog(
            onDismissRequest = { discard = false },
            title = stringResource(R.string.lorebook_unsaved_title),
            content = { Text(stringResource(R.string.lorebook_unsaved_content)) },
            confirmText = stringResource(R.string.lorebook_discard),
            onConfirm = onClose,
            destructive = true,
        )
    }

    val unnamed = stringResource(R.string.lorebook_unnamed)
    val saveAsNew = !creating && failure == R.string.lorebook_entry_changed
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(if (creating) R.string.lorebook_new_title else R.string.lorebook_edit_title),
                onBack = close,
                actions = {
                    MuseCapsuleButton(
                        text = stringResource(if (saveAsNew) R.string.lorebook_save_as_new else R.string.common_save),
                        loading = writing,
                        onClick = {
                            val number = priority.trim().toIntOrNull()
                            val draft = original.copy(
                                name = name.trim().ifBlank { unnamed },
                                keywordsJson = if (keywords == initialKeywordText) original.keywordsJson
                                else LorebookRepository.encodeKeywords(parseKeywordInput(keywords, initialKeywords)),
                                content = content,
                                priority = number ?: original.priority,
                                caseSensitive = caseSensitive,
                                wholeWord = wholeWord,
                                insertionPosition = position,
                                enabled = enabled,
                            )
                            validation = if (number == null) R.string.lorebook_priority_invalid else draft.activationIssue()
                            if (validation == null) onSave(draft, saveAsNew)
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(Modifier.fillMaxSize().museBottomBarInsets().padding(innerPadding).padding(horizontal = MusePaddings.pageMargin)) {
            val error = validation ?: if (saveAsNew) R.string.lorebook_entry_changed_draft else failure
            if (error != null) LorebookError(error)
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
                    value = keywords,
                    onValueChange = {
                        keywords = it
                        validation = null
                    },
                    label = { Text(stringResource(R.string.lorebook_field_keywords)) },
                    supportingText = { Text(stringResource(R.string.lorebook_keywords_hint)) },
                    isError = validation == R.string.lorebook_keywords_required,
                    enabled = !writing,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = content,
                    onValueChange = {
                        content = it
                        validation = null
                    },
                    label = { Text(stringResource(R.string.lorebook_field_content)) },
                    isError = validation == R.string.lorebook_content_required,
                    enabled = !writing,
                    minLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
                SectionLabel(stringResource(R.string.lorebook_section_behavior))
                MuseTextField(
                    value = priority,
                    onValueChange = {
                        priority = it
                        validation = null
                    },
                    label = { Text(stringResource(R.string.lorebook_field_priority)) },
                    isError = validation == R.string.lorebook_priority_invalid,
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseDropdown(
                    value = position,
                    onValueChange = { position = it },
                    label = stringResource(R.string.lorebook_field_insertion_position),
                    options = listOf(
                        "before_system" to stringResource(R.string.lorebook_insertion_before_system),
                        "after_system" to stringResource(R.string.lorebook_insertion_after_system),
                        "before_last" to stringResource(R.string.lorebook_insertion_before_last),
                    ),
                    enabled = !writing,
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.lorebook_field_case_sensitive),
                    checked = caseSensitive,
                    enabled = !writing,
                    onCheckedChange = { caseSensitive = it },
                    contentPadding = PaddingValues(),
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.lorebook_field_whole_word),
                    checked = wholeWord,
                    enabled = !writing,
                    onCheckedChange = { wholeWord = it },
                    contentPadding = PaddingValues(),
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.common_enable),
                    checked = enabled,
                    enabled = !writing,
                    onCheckedChange = {
                        enabled = it
                        validation = null
                    },
                    contentPadding = PaddingValues(),
                )
            }
        }
    }
}

@Composable
private fun LorebookError(@StringRes message: Int) {
    Text(
        stringResource(message),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(vertical = MuseSpacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private fun LorebookEntity.activationIssue(): Int? = when {
    !enabled -> null
    content.isBlank() -> R.string.lorebook_content_required
    LorebookRepository.parseKeywords(keywordsJson).none(String::isNotBlank) -> R.string.lorebook_keywords_required
    else -> null
}

private fun parseKeywordInput(text: String, original: List<String>): List<String> {
    val preservedKeywords = original.toSet()
    return text.lineSequence().map(String::trim)
        .flatMap { line -> if (line in preservedKeywords) sequenceOf(line) else line.splitToSequence(',', '，') }
        .map(String::trim).filter(String::isNotEmpty).distinct().toList()
}

private fun newLorebookId(): String = "lorebook-" + UUID.randomUUID()
