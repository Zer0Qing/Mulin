package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import io.zer0.muse.ui.common.form.MuseCheckbox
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
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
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

private val lorebookSaver = Saver<LorebookEntity?, String>(
    save = { entry -> entry?.let { AppJson.encodeToString(LorebookEntity.serializer(), it) } },
    restore = { AppJson.decodeFromString(LorebookEntity.serializer(), it) },
)

@Composable
fun LorebookScreen(onBack: () -> Unit, repository: LorebookRepository = koinInject()) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val assistantRepository: AssistantRepository = koinInject()
    val bindingFlow = remember(assistantRepository) {
        assistantRepository.observeAll
            .map { assistants ->
                assistants.flatMap { assistant ->
                    assistantRepository.parseLorebookIds(assistant).map { it to assistant.name }
                }.groupBy({ it.first }, { it.second })
            }
            .catch { cause -> Logger.w("LorebookScreen", "Could not load assistant bindings", cause) }
    }
    val bindings by bindingFlow.collectAsStateWithLifecycle(initialValue = null)
    var catalog by remember { mutableStateOf<List<LorebookEntity>?>(null) }
    val entries = catalog?.filterNot { LorebookRepository.isVolume(it.id) }
    val volumes = catalog.orEmpty().filter { LorebookRepository.isVolume(it.id) }
    var selectedVolumeId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedVolume = volumes.firstOrNull { it.id == selectedVolumeId }
    val memberIds = selectedVolume?.let { LorebookRepository.parseKeywords(it.keywordsJson).toSet() }
    var volumeDraft by rememberSaveable(stateSaver = lorebookSaver) { mutableStateOf<LorebookEntity?>(null) }
    var newVolume by rememberSaveable { mutableStateOf(false) }
    var deletingVolume by rememberSaveable(stateSaver = lorebookSaver) { mutableStateOf<LorebookEntity?>(null) }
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
        resultOf { repository.observeCatalog().collect { catalog = it } }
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

    val loaded = entries?.filter { memberIds == null || it.id in memberIds }
    val canEdit = loaded != null && !loadFailed && !writing
    val closeVolume = {
        selectedVolumeId = null
        failure = null
    }
    val volumeTitle = stringResource(R.string.ui107_rolebook_volume_title)
    fun editVolume(volume: LorebookEntity?) {
        generation = ProcessWriteGate.generation
        newVolume = volume == null
        failure = null
        volumeDraft = volume ?: LorebookEntity(id = LorebookRepository.VOLUME_PREFIX + UUID.randomUUID(), name = "")
    }
    val newLabel = stringResource(R.string.lorebook_new_cd)
    val newName = stringResource(R.string.lorebook_new_default_name)
    val create = { edit(LorebookEntity(id = newLorebookId(), name = newName), new = true) }
    BackHandler(enabled = (writing || selectedVolume != null) && deleting == null) {
        if (!writing) closeVolume()
    }
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = selectedVolume?.name ?: stringResource(R.string.lorebook_screen_title),
                onBack = { if (!writing) { if (selectedVolume == null) onBack() else closeVolume() } },
            )
        },
        floatingActionButton = {
            if (selectedVolume == null && canEdit && !loaded.isNullOrEmpty()) {
                MuseFloatingButton(icon = MuseIcons.plus, onClick = create, contentDescription = newLabel)
            }
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(innerPadding).museBottomBarInsets().padding(horizontal = MusePaddings.pageMargin),
            contentPadding = PaddingValues(bottom = MuseIconSizes.touchTarget + MuseSpacing.md),
        ) {
            failure?.takeIf { deleting == null && volumeDraft == null && deletingVolume == null }
                ?.let { item(key = "lorebook_error") { LorebookError(it) } }
            if (loaded != null && !loadFailed) {
                if (selectedVolume == null) {
                    item(key = "lorebook_volumes_heading") { Ui106RolebookHeading(volumeTitle) }
                    items(volumes, key = { it.id }) { volume ->
                        val members = LorebookRepository.parseKeywords(volume.keywordsJson).toSet()
                        MuseListItem(
                            onClick = { selectedVolumeId = volume.id },
                            headlineContent = { Text(volume.name) },
                            supportingContent = {
                                Text(stringResource(R.string.ui106_rolebook_enabled_count, loaded.count { it.id in members && it.enabled }))
                            },
                        )
                    }
                    item(key = "lorebook_volume_add") {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_rolebook_volume_add),
                            enabled = canEdit,
                            onClick = { editVolume(null) },
                            variant = IosCapsuleButtonVariant.Text,
                        )
                    }
                } else {
                    item(key = "lorebook_volume_actions") {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            val names = bindings?.get(selectedVolume.id).orEmpty()
                            if (bindings != null) {
                                Text(
                                    names.takeIf { it.isNotEmpty() }?.joinToString()
                                        ?: stringResource(R.string.ui107_rolebook_volume_unbound),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            MuseCapsuleButton(
                                text = stringResource(R.string.lorebook_bind_assistant),
                                enabled = canEdit,
                                onClick = { choosingAssistant = true },
                                variant = IosCapsuleButtonVariant.Text,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui107_rolebook_volume_edit),
                                enabled = canEdit,
                                onClick = { editVolume(selectedVolume) },
                                variant = IosCapsuleButtonVariant.Text,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui107_rolebook_volume_delete),
                                enabled = canEdit,
                                onClick = {
                                    generation = ProcessWriteGate.generation
                                    failure = null
                                    deletingVolume = selectedVolume
                                },
                                variant = IosCapsuleButtonVariant.Text,
                            )
                        }
                    }
                }
            }
            when {
                loadFailed -> item(key = "lorebook_load_failed") {
                    MuseErrorStateBox(
                        message = stringResource(R.string.lorebook_load_failed),
                        onRetry = { loadAttempt++ },
                    )
                }
                loaded == null -> item(key = "lorebook_loading") { MuseLoadingState() }
                loaded.isEmpty() && selectedVolume != null -> item(key = "lorebook_volume_empty") {
                    Text(stringResource(R.string.lorebook_empty_title))
                }
                loaded.isEmpty() -> item(key = "lorebook_empty") {
                    MuseEmptyState(
                        icon = MuseIcons.bookOpen,
                        title = stringResource(R.string.lorebook_empty_title),
                        actionText = newLabel,
                        onAction = create,
                    )
                }
                else -> {
                    if (selectedVolume == null) item(key = "lorebook_usage") {
                        Ui106RolebookSummary(
                            title = stringResource(R.string.ui106_rolebook_enabled_count, loaded.count { it.enabled }),
                            action = {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.lorebook_bind_assistant),
                                    enabled = canEdit,
                                    onClick = { choosingAssistant = true },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    labelMaxLines = 2,
                                )
                            },
                        )
                    }
                    if (writing && deleting == null) item(key = "lorebook_writing") { MuseSpinner() }
                    val sections = loaded.partition { it.enabled }
                    listOf(true to sections.first, false to sections.second).forEach { (enabled, section) ->
                        if (section.isNotEmpty()) {
                            item(key = "lorebook_section_$enabled") {
                                Ui106RolebookHeading(
                                    stringResource(if (enabled) R.string.common_state_enabled else R.string.common_state_disabled),
                                )
                            }
                        }
                        items(section, key = { "lorebook_entry_${it.id}" }) { entry ->
                            LorebookCard(
                                entry = entry,
                                assistantNames = (
                                    bindings?.get(entry.id).orEmpty() + volumes.filter {
                                        LorebookRepository.parseKeywords(it.keywordsJson).contains(entry.id)
                                    }.flatMap { bindings?.get(it.id).orEmpty() }
                                ).distinct(),
                                bindingsKnown = bindings != null,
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
    }

    if (entries != null && !loadFailed) volumeDraft?.let { draft ->
        LorebookVolumeEditor(
            original = draft,
            entries = entries,
            writing = writing,
            failure = failure,
            onClose = {
                volumeDraft = null
                failure = null
            },
            onSave = { updated ->
                val expected = draft.takeUnless { newVolume }
                val writeGeneration = generation
                write(R.string.lorebook_save_failed, { repository.saveIfCurrent(expected, updated, writeGeneration) }) {
                    volumeDraft = null
                    selectedVolumeId = updated.id
                }
            },
        )
    }
    deletingVolume?.let { volume ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.ui107_rolebook_volume_delete),
            itemName = volume.name,
            deleting = writing,
            errorMessage = failure?.let { stringResource(it) },
            onConfirm = {
                val writeGeneration = generation
                write(R.string.lorebook_delete_failed, { repository.deleteIfCurrent(volume, writeGeneration) }) {
                    deletingVolume = null
                    closeVolume()
                }
            },
            onDismiss = {
                deletingVolume = null
                failure = null
            },
        )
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
private fun LorebookVolumeEditor(
    original: LorebookEntity,
    entries: List<LorebookEntity>,
    writing: Boolean,
    @StringRes failure: Int?,
    onClose: () -> Unit,
    onSave: (LorebookEntity) -> Unit,
) {
    var name by rememberSaveable(original.id) { mutableStateOf(original.name) }
    var members by rememberSaveable(original.id) {
        mutableStateOf(ArrayList(LorebookRepository.parseKeywords(original.keywordsJson)))
    }
    MuseDialog(
        title = stringResource(if (original.name.isBlank()) R.string.ui107_rolebook_volume_add else R.string.ui107_rolebook_volume_edit),
        onDismissRequest = { if (!writing) onClose() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !writing && name.trim().length in 1..80,
        onConfirm = {
            onSave(original.copy(
                name = name.trim(),
                keywordsJson = LorebookRepository.encodeKeywords(entries.map { it.id }.filter { it in members }),
            ))
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                MuseTextField(
                    value = name,
                    onValueChange = { name = it },
                    enabled = !writing,
                    label = { Text(stringResource(R.string.ui107_rolebook_volume_name)) },
                )
                Text(stringResource(R.string.ui107_rolebook_volume_members), style = MaterialTheme.typography.titleSmall)
                failure?.let { LorebookError(it) }
                if (entries.isEmpty()) Text(stringResource(R.string.lorebook_empty_title))
                entries.forEach { entry ->
                    val checked = entry.id in members
                    MuseListItem(
                        modifier = Modifier.toggleable(
                            value = checked,
                            enabled = !writing,
                            role = Role.Checkbox,
                            onValueChange = { selected ->
                                members = ArrayList(if (selected) members + entry.id else members - entry.id)
                            },
                        ),
                        headlineContent = { Text(entry.name) },
                        trailingContent = { MuseCheckbox(checked, onCheckedChange = null, enabled = !writing) },
                    )
                }
            }
        },
    )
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
    assistantNames: List<String>,
    bindingsKnown: Boolean,
    controlsEnabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val unnamed = stringResource(R.string.lorebook_unnamed)
    val name = entry.name.ifBlank { unnamed }
    val keywords = LorebookRepository.parseKeywords(entry.keywordsJson).joinToString(", ")
    Ui106RolebookResourceRow(
        title = name,
        onOpen = onEdit,
        openLabel = stringResource(R.string.common_edit),
        enabled = controlsEnabled,
        detail = {
            if (bindingsKnown) {
                val binding = if (assistantNames.isEmpty()) {
                    stringResource(R.string.ui106_rolebook_no_binding)
                } else {
                    stringResource(R.string.ui106_rolebook_bound_to, assistantNames.joinToString(", "))
                }
                Text(
                    binding,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (keywords.isNotBlank()) {
                Text(
                    stringResource(R.string.lorebook_keywords_label, keywords),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            entry.activationIssue()?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        controls = {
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
        },
    )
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
                                keywordsJson = if (keywords == initialKeywordText) {
                                    original.keywordsJson
                                } else {
                                    LorebookRepository.encodeKeywords(parseKeywordInput(keywords, initialKeywords))
                                },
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
        Column(Modifier.fillMaxSize().museBottomBarInsets().padding(innerPadding).imePadding().padding(horizontal = MusePaddings.pageMargin)) {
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
                Text(
                    text = stringResource(R.string.lorebook_activation_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
