package io.zer0.muse.ui.worldbook

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseFloatingButton
import io.zer0.muse.ui.common.form.MusePropertyOptions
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
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.screen.Ui106RolebookHeading
import io.zer0.muse.ui.screen.Ui106RolebookResourceRow
import io.zer0.muse.ui.screen.Ui106RolebookSummary
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookEntryIssue
import io.zer0.muse.worldbook.WorldBookInjectPosition
import io.zer0.muse.worldbook.WorldBookInjectTarget
import io.zer0.muse.worldbook.WorldBookRepository
import io.zer0.muse.worldbook.activationIssue
import io.zer0.muse.worldbook.withEditedTriggers
import java.util.UUID
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

private val worldBookEntrySaver = Saver<WorldBookEntryEntity?, String>(
    save = { entry -> entry?.let { AppJson.encodeToString(WorldBookEntryEntity.serializer(), it) } },
    restore = { AppJson.decodeFromString(WorldBookEntryEntity.serializer(), it) },
)

/**
 * P1-2: Worldbook(动态世界书)管理页。
 *
 * 顶层: 全部 Worldbook 条目列表(可新增/编辑/删除/启停)。
 * 编辑态: 单条 Worldbook 表单(基础信息 + 内容 + 高级注入配置)。
 *
 * 与 LorebookScreen 的区别:
 *  - 支持 alwaysActive 常驻激活、scanDepth 多层扫描、isRegex 正则关键词
 *  - 支持 injectTarget(system/user/assistant) + injectPosition(prepend/append/at_depth) + insertionDepth
 *  - 支持 assistantId 绑定特定助手
 *  - 支持 SillyTavern World Info JSON 导入导出
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorldBookScreen(onBack: () -> Unit, viewModel: WorldBookViewModel = koinViewModel()) {
    val state by viewModel.entries.collectAsStateWithLifecycle()
    val files by viewModel.files.collectAsStateWithLifecycle()
    val recentHits by viewModel.recentKeywordHits.collectAsStateWithLifecycle()
    var editing by rememberSaveable(stateSaver = worldBookEntrySaver) { mutableStateOf<WorldBookEntryEntity?>(null) }
    var isNew by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by rememberSaveable(stateSaver = worldBookEntrySaver) { mutableStateOf<WorldBookEntryEntity?>(null) }
    var writing by remember { mutableStateOf(false) }
    var writeError by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirmScopedExport by rememberSaveable { mutableStateOf(false) }
    var previewOpen by remember { mutableStateOf(false) }
    // Keep the comparison available across edits without saving the sample to a Bundle.
    var rulePreview by remember { mutableStateOf(WorldBookPreviewInput()) }
    val listState = rememberLazyListState()
    var filter by rememberSaveable { mutableStateOf(0) }
    val assistantRepository: AssistantRepository = koinInject()
    val scopeNamesFlow = remember(assistantRepository) {
        assistantRepository.observeAll
            .map { assistants -> assistants.associate { it.id to it.name } }
            .catch { cause -> Logger.w("WorldBookScreen", "Could not load assistant names for rules", cause) }
    }
    val scopeNames by scopeNamesFlow.collectAsStateWithLifecycle(initialValue = emptyMap())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::readImport)
    }
    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(viewModel::writeExport)
    }

    LaunchedEffect(files.message) {
        files.message?.let { message ->
            MuseToast.show(message)
            viewModel.clearFileMessage()
        }
    }

    fun write(@StringRes failure: Int, action: suspend () -> Boolean, onSuccess: () -> Unit = {}) {
        if (writing || files.busy) return
        writing = true
        writeError = null
        scope.launch {
            try {
                resultOf { action() }
                    .onSuccess { applied ->
                        if (applied) onSuccess() else writeError = R.string.worldbook_entry_changed
                    }
                    .onError { _, cause ->
                        Logger.w("WorldBookScreen", "Could not change a world book entry", cause)
                        writeError = failure
                    }
            } finally {
                writing = false
            }
        }
    }

    val newDefaultName = stringResource(R.string.worldbook_new_default_name)
    // 新建动作只在一处定义：FAB 与空态按钮共用，避免两处各写一份实体构造。
    val onCreate: () -> Unit = {
        writeError = null
        val now = System.currentTimeMillis()
        editing = WorldBookEntryEntity(
            id = "wb-${UUID.randomUUID()}",
            name = newDefaultName,
            createdAt = now,
            updatedAt = now,
        )
        isNew = true
    }
    val original = editing
    if (original != null) {
        WorldBookEditPage(
            initial = original,
            isNew = isNew,
            writing = writing,
            writeError = writeError,
            onBack = {
                editing = null
                writeError = null
            },
            onSave = { saved, saveAsNew ->
                val updated = if (saveAsNew) saved.copy(id = "wb-" + UUID.randomUUID()) else saved
                val expected = if (isNew || saveAsNew) null else original
                if (saveAsNew) {
                    editing = updated
                    isNew = true
                }
                write(R.string.worldbook_entry_save_failed, { viewModel.save(expected, updated) }) {
                    editing = null
                }
            },
        )
        return
    }

    val loaded = (state as? WorldBookListState.Loaded)?.entries
    val canEdit = !writing && !files.busy
    if (previewOpen) {
        WorldBookRulePreviewPage(
            entryState = state,
            input = rulePreview,
            onInputChange = { rulePreview = it },
            viewModel = viewModel,
            onBack = { previewOpen = false },
        )
        return
    }
    BackHandler(enabled = !canEdit && deleteTarget == null && files.preview == null) {}

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.worldbook_screen_title),
                onBack = onBack,
                backEnabled = canEdit,
            )
        },
        floatingActionButton = {
            if (!loaded.isNullOrEmpty() && canEdit) {
                MuseFloatingButton(
                    icon = MuseIcons.plus,
                    onClick = onCreate,
                    contentDescription = stringResource(R.string.worldbook_new_cd),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .museBottomBarInsets()
                .padding(horizontal = MusePaddings.pageMargin),
            contentPadding = PaddingValues(bottom = MuseIconSizes.touchTarget + MuseSpacing.md),
        ) {
            if ((files.busy || writing) && files.preview == null && deleteTarget == null) {
                item(key = "worldbook_busy") { MuseSpinner() }
            }
            writeError?.takeIf { deleteTarget == null }?.let { error ->
                item(key = "worldbook_error") { WorldBookError(error) }
            }
            when (state) {
                WorldBookListState.Loading -> item(key = "worldbook_loading") { MuseLoadingState() }
                WorldBookListState.Failed -> item(key = "worldbook_load_failed") {
                    MuseErrorStateBox(message = stringResource(R.string.worldbook_load_failed), onRetry = viewModel::retryLoad)
                }
                is WorldBookListState.Loaded -> Unit
            }
            item(key = "worldbook_rule_preview") {
                Ui106RolebookSummary(
                    title = if (loaded == null) {
                        stringResource(R.string.ux89_world_preview_title)
                    } else {
                        stringResource(R.string.ui106_rolebook_enabled_count, loaded.count { it.enabled })
                    },
                    action = {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            if (loaded != null) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.ux89_world_preview_title),
                                    onClick = { previewOpen = true },
                                    enabled = canEdit,
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    labelMaxLines = 2,
                                )
                            }
                            MuseCapsuleButton(
                                text = stringResource(R.string.worldbook_import),
                                enabled = canEdit,
                                onClick = {
                                    importFile.launchSafely(
                                        arrayOf("application/json", "text/plain", "application/octet-stream"),
                                        context,
                                    )
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                labelMaxLines = 2,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.worldbook_export),
                                enabled = canEdit && !loaded.isNullOrEmpty(),
                                onClick = {
                                    if (loaded.orEmpty().any { it.assistantId != null }) {
                                        confirmScopedExport = true
                                    } else {
                                        exportFile.launchSafely("worldbook.json", context)
                                    }
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                labelMaxLines = 2,
                            )
                        }
                    },
                )
            }
            if (!loaded.isNullOrEmpty()) {
                item(key = "worldbook_filter") {
                    Column(Modifier.padding(bottom = MuseSpacing.md)) {
                        val filterLabel = stringResource(R.string.ui106_rolebook_filter_state)
                        MusePropertyOptions(
                            title = filterLabel,
                            options = listOf(
                                stringResource(R.string.common_all),
                                stringResource(R.string.common_state_enabled),
                                stringResource(R.string.common_state_disabled),
                            ),
                            selectedIndex = filter,
                            onSelect = { filter = it },
                        )
                    }
                }
            }
            val visible = when (filter) {
                1 -> loaded.orEmpty().filter { it.enabled }
                2 -> loaded.orEmpty().filterNot { it.enabled }
                else -> loaded.orEmpty()
            }
            if (!loaded.isNullOrEmpty() && visible.isEmpty()) {
                item(key = "worldbook_filter_empty") {
                    Text(
                        stringResource(R.string.ui106_rolebook_filter_empty),
                        modifier = Modifier.padding(MuseSpacing.md),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(visible, key = { "worldbook_entry_${it.id}" }) { entry ->
                WorldBookCard(
                    entry = entry,
                    controlsEnabled = canEdit,
                    scopeName = entry.assistantId?.let(scopeNames::get),
                    onEdit = {
                        writeError = null
                        editing = entry
                        isNew = false
                    },
                    onDelete = {
                        writeError = null
                        deleteTarget = entry
                    },
                    recentHit = recentHits[entry.id]?.takeIf { it.entryUpdatedAt == entry.updatedAt },
                    onToggleEnabled = { enabled ->
                        val updated = entry.copy(enabled = enabled)
                        if (updated.activationIssue() != null) {
                            writeError = R.string.worldbook_entry_check_before_enable
                        } else {
                            write(R.string.worldbook_entry_toggle_failed, { viewModel.save(entry, updated) })
                        }
                    },
                )
            }
            if (loaded?.isEmpty() == true) {
                item {
                    MuseEmptyState(
                        icon = MuseIcons.bookOpen,
                        title = stringResource(R.string.worldbook_empty_title),
                        actionText = stringResource(R.string.worldbook_new_cd),
                        onAction = onCreate.takeIf { canEdit },
                    )
                }
            }
        }
    }

    deleteTarget?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.worldbook_delete_title),
            itemName = target.name,
            deleting = writing,
            errorMessage = writeError?.let { stringResource(it) },
            onConfirm = {
                write(R.string.worldbook_entry_delete_failed, { viewModel.delete(target) }) {
                    deleteTarget = null
                }
            },
            onDismiss = {
                deleteTarget = null
                writeError = null
            },
        )
    }
    files.preview?.let { preview ->
        MuseDialog(
            onDismissRequest = viewModel::dismissImport,
            title = stringResource(R.string.worldbook_import_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(R.string.worldbook_import_confirm, preview.entries.size))
                    if (preview.skipped > 0) Text(stringResource(R.string.worldbook_import_skipped, preview.skipped))
                    if (preview.ignoredFields.isNotEmpty()) {
                        Text(
                            stringResource(R.string.worldbook_import_ignored_summary, preview.ignoredFields.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        preview.ignoredFields.forEach { item ->
                            Text(
                                stringResource(
                                    R.string.worldbook_import_ignored_entry,
                                    item.entryName,
                                    item.fields.joinToString(", "),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (files.importFailed) WorldBookError(R.string.worldbook_import_write_failed)
                    if (files.busy) MuseSpinner()
                }
            },
            confirmText = stringResource(R.string.worldbook_import),
            confirmEnabled = !files.busy,
            onConfirm = viewModel::confirmImport,
            dismissText = if (files.busy) null else stringResource(R.string.common_cancel),
        )
    }
    if (confirmScopedExport) {
        MuseDialog(
            onDismissRequest = { confirmScopedExport = false },
            title = stringResource(R.string.worldbook_export),
            content = { Text(stringResource(R.string.worldbook_export_scoped_note)) },
            confirmText = stringResource(R.string.worldbook_export),
            onConfirm = {
                confirmScopedExport = false
                exportFile.launchSafely("worldbook.json", context)
            },
        )
    }
}

@Composable
private fun WorldBookRulePreviewPage(
    entryState: WorldBookListState,
    input: WorldBookPreviewInput,
    onInputChange: (WorldBookPreviewInput) -> Unit,
    viewModel: WorldBookViewModel,
    onBack: () -> Unit,
) {
    val assistantRepository: AssistantRepository = koinInject()
    var assistantLoadAttempt by remember { mutableStateOf(0) }
    val assistantFlow = remember(assistantRepository, assistantLoadAttempt) {
        assistantRepository.observeAll.map { Result.success(it) }.catch { cause ->
            Logger.w("WorldBookScreen", "Could not read assistant scopes", cause)
            emit(Result.failure(cause))
        }
    }
    val assistants by assistantFlow.collectAsStateWithLifecycle(initialValue = null)
    val assistantOptions = assistants?.getOrNull().orEmpty()
    val assistantAvailable = input.assistantId == null || assistantOptions.any { it.id == input.assistantId }
    val entries = (entryState as? WorldBookListState.Loaded)?.entries
    val canRun = entries != null && assistantAvailable && input.question.isNotBlank()
    val resultState = remember(entries, assistantAvailable, input.assistantId, input.question, input.submitted) {
        mutableStateOf<List<WorldBookPreviewRow>?>(null)
    }
    LaunchedEffect(resultState) {
        if (entries != null && canRun && input.submitted) {
            resultState.value = viewModel.previewRules(entries, input.assistantId, input.question)
        }
    }
    val rows = resultState.value
    val statuses = remember(rows) { rows?.associate { it.id to it.status } }
    val (matches, otherRules) = remember(rows) { rows.orEmpty().partition { it.status.isMatch } }
    val unnamed = stringResource(R.string.worldbook_unnamed)
    val rowNames = worldBookPreviewNames(rows.orEmpty().map { it.id to it.name.ifBlank { unnamed } })

    BackHandler(onBack = onBack)
    MusePageScaffold(
        topBar = { MuseTopBar(title = stringResource(R.string.ux89_world_preview_title), onBack = onBack) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).museBottomBarInsets().imePadding(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            contentPadding = PaddingValues(horizontal = MusePaddings.pageMargin, vertical = MuseSpacing.md),
        ) {
            item(key = "preview_inputs") {
                WorldBookPreviewControls(
                    input = input,
                    assistants = assistants,
                    assistantAvailable = assistantAvailable,
                    canRun = canRun,
                    onInputChange = onInputChange,
                    onRetry = { assistantLoadAttempt++ },
                )
            }
            when {
                entryState == WorldBookListState.Failed -> item(key = "preview_load_failed") {
                    MuseErrorStateBox(message = stringResource(R.string.worldbook_load_failed), onRetry = viewModel::retryLoad)
                }
                entryState == WorldBookListState.Loading || (canRun && input.submitted && rows == null) -> {
                    item(key = "preview_loading") { MuseSpinner() }
                }
                rows?.isEmpty() == true -> item(key = "preview_empty") {
                    Text(stringResource(R.string.ux89_world_no_rules), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
            if (statuses != null && input.previousRulesOutsideScope(statuses)) {
                item(key = "preview_comparison_missing") {
                    Text(
                        stringResource(R.string.ux89_world_comparison_scope_changed),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (!rows.isNullOrEmpty() && statuses != null) {
                val baseline = input.baseline
                item(key = "preview_matches") {
                    Ui106RolebookSummary(
                        title = stringResource(R.string.ui106_rolebook_match_count, matches.size),
                        action = {
                            MuseCapsuleButton(
                                text = stringResource(R.string.ux89_world_keep_comparison),
                                onClick = { onInputChange(input.copy(baseline = statuses)) },
                                enabled = baseline != statuses,
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                labelMaxLines = 2,
                            )
                        },
                    )
                }
                listOf(matches, otherRules).forEachIndexed { index, group ->
                    if (index > 0 && group.isNotEmpty()) {
                        item(key = "preview_other_rules") {
                            Ui106RolebookHeading(stringResource(R.string.ui106_rolebook_other_rules))
                        }
                    }
                    items(group, key = { "preview_entry_" + it.id }) { row ->
                        val previous = baseline?.let { it[row.id]?.labelRes ?: R.string.ux89_world_not_previously_in_scope }
                        WorldBookPreviewCard(row, rowNames.getValue(row.id), previous)
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldBookPreviewControls(
    input: WorldBookPreviewInput,
    assistants: Result<List<AssistantEntity>>?,
    assistantAvailable: Boolean,
    canRun: Boolean,
    onInputChange: (WorldBookPreviewInput) -> Unit,
    onRetry: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val unnamed = stringResource(R.string.worldbook_unnamed)
    val assistantOptions = assistants?.getOrNull().orEmpty()
    val scopeLabels = worldBookPreviewNames(assistantOptions.map { it.id to it.name.ifBlank { unnamed } })
    val global = stringResource(R.string.ux89_world_global)
    val scopeTitle = stringResource(R.string.ux89_world_scope)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(stringResource(R.string.ux89_world_preview_info), style = MaterialTheme.typography.bodySmall)
        MuseDropdown(
            value = if (assistantAvailable) input.assistantId.orEmpty() else scopeTitle,
            onValueChange = { onInputChange(input.selectAssistant(it.ifEmpty { null })) },
            label = scopeTitle,
            options = listOf("" to global) + assistantOptions.map { it.id to scopeLabels.getValue(it.id) },
        )
        when {
            assistants?.isFailure == true -> MuseErrorStateBox(
                message = stringResource(R.string.ux89_world_scope_load_failed),
                onRetry = onRetry,
            )
            assistants == null -> MuseSpinner()
            !assistantAvailable -> WorldBookError(R.string.ux89_world_assistant_unavailable)
        }
        MuseTextField(
            value = input.question,
            onValueChange = { onInputChange(input.editQuestion(it)) },
            label = { Text(stringResource(R.string.ux89_world_question)) },
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
        MuseCapsuleButton(
            text = stringResource(R.string.ux89_world_check),
            onClick = {
                focusManager.clearFocus()
                onInputChange(input.copy(submitted = true))
            },
            enabled = canRun && !input.submitted,
            labelMaxLines = 2,
        )
    }
}

@Composable
private fun WorldBookPreviewCard(row: WorldBookPreviewRow, name: String, @StringRes previous: Int?) {
    MuseSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(if (row.assistantSpecific) R.string.ux89_world_selected_only else R.string.ux89_world_global),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(row.status.labelRes), style = MaterialTheme.typography.bodyMedium)
            if (previous != null) {
                Text(
                    stringResource(R.string.ux89_world_comparison_value, stringResource(previous)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun worldBookPreviewNames(entries: List<Pair<String, String>>): Map<String, String> {
    val duplicateIndices = remember(entries) {
        entries.groupBy { it.second }.values.filter { it.size > 1 }
            .flatMap { group -> group.sortedBy { it.first }.mapIndexed { index, (id, _) -> id to index + 1 } }
            .toMap()
    }
    return entries.associate { (id, name) ->
        val index = duplicateIndices[id]
        id to if (index == null) name else stringResource(R.string.ux89_world_same_name, name, index)
    }
}

private val WorldBookPreviewStatus.labelRes: Int
    @StringRes get() = when (this) {
        WorldBookPreviewStatus.MATCHED -> R.string.ux89_world_matched
        WorldBookPreviewStatus.ALWAYS_ACTIVE -> R.string.ux89_world_always
        WorldBookPreviewStatus.DISABLED -> R.string.ux89_world_disabled
        WorldBookPreviewStatus.NO_CONTENT -> R.string.ux89_world_no_content
        WorldBookPreviewStatus.NO_KEYWORDS -> R.string.ux89_world_no_keywords
        WorldBookPreviewStatus.NO_MATCH -> R.string.ux89_world_no_match
        WorldBookPreviewStatus.NEEDS_HISTORY -> R.string.ux89_world_needs_history
        WorldBookPreviewStatus.INVALID_REGEX -> R.string.ux89_world_invalid_regex
    }

@Composable
private fun WorldBookError(@StringRes error: Int) {
    Text(
        stringResource(error),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun WorldBookCard(
    entry: WorldBookEntryEntity,
    controlsEnabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    recentHit: io.zer0.muse.worldbook.WorldBookTriggerReason?,
    scopeName: String?,
) {
    val unnamedText = stringResource(R.string.worldbook_unnamed)
    val enabledStateText = stringResource(R.string.common_state_enabled)
    val disabledStateText = stringResource(R.string.common_state_disabled)
    val editCd = stringResource(R.string.common_edit)
    val deleteCd = stringResource(R.string.common_delete)
    val alwaysActiveText = stringResource(R.string.worldbook_badge_always_active)
    val stateDesc = if (entry.enabled) enabledStateText else disabledStateText
    // v2.x 统一化: 行内动作收敛为「更多」菜单(防止窄屏文本列被多个按钮挤压)
    val displayName = entry.name.ifBlank { unnamedText }
    val moreCd = stringResource(R.string.worldbook_entry_actions, displayName)
    val switchCd = stringResource(R.string.worldbook_entry_enabled_label, displayName)
    var menuExpanded by remember { mutableStateOf(false) }

    val scopeLabel = when {
        entry.assistantId == null -> stringResource(R.string.ux89_world_global)
        scopeName.isNullOrBlank() -> stringResource(R.string.ui106_rolebook_assistant_rule)
        else -> stringResource(R.string.ui106_rolebook_bound_to, scopeName)
    }
    val keywords = WorldBookRepository.parseKeywords(entry.keywordsJson).joinToString(", ")
    Ui106RolebookResourceRow(
        title = displayName,
        onOpen = onEdit,
        openLabel = editCd,
        enabled = controlsEnabled,
        detail = {
            Text(scopeLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (recentHit != null && entry.enabled) {
                val reason = if (recentHit.regex) R.string.worldbook_recent_regex_reason else R.string.worldbook_recent_keyword_reason
                Text(
                    stringResource(reason, recentHit.messageOffset, recentHit.keyword),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (entry.alwaysActive || keywords.isNotBlank()) {
                Text(
                    if (entry.alwaysActive) alwaysActiveText else stringResource(R.string.worldbook_keywords_label, keywords),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        controls = {
            MuseSwitch(
                checked = entry.enabled,
                onCheckedChange = onToggleEnabled.takeIf { controlsEnabled },
                modifier = Modifier.semantics {
                    contentDescription = switchCd
                    stateDescription = stateDesc
                },
            )
            MuseTactileButton(
                icon = MuseIcons.moreVertical,
                onClick = { menuExpanded = true },
                contentDescription = moreCd,
                enabled = controlsEnabled,
                size = MuseIconSizes.touchTarget,
                iconSize = MuseIconSizes.iconMedium,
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
private fun WorldBookEditPage(
    initial: WorldBookEntryEntity,
    isNew: Boolean,
    writing: Boolean,
    @StringRes writeError: Int?,
    onBack: () -> Unit,
    onSave: (WorldBookEntryEntity, Boolean) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    val initialKeywordsText = remember(initial.keywordsJson) { WorldBookRepository.parseKeywords(initial.keywordsJson).joinToString("\n") }
    var keywordsText by rememberSaveable { mutableStateOf(initialKeywordsText) }
    var content by rememberSaveable { mutableStateOf(initial.content) }
    var priority by rememberSaveable { mutableStateOf(initial.priority.toString()) }
    var caseSensitive by rememberSaveable { mutableStateOf(initial.caseSensitive) }
    // v2.x: 全词匹配开关
    var wholeWord by rememberSaveable { mutableStateOf(initial.wholeWord) }
    var isRegex by rememberSaveable { mutableStateOf(initial.isRegex) }
    var alwaysActive by rememberSaveable { mutableStateOf(initial.alwaysActive) }
    var scanDepth by rememberSaveable { mutableStateOf(initial.scanDepth.toString()) }
    var injectTarget by rememberSaveable { mutableStateOf(initial.injectTarget) }
    var injectPosition by rememberSaveable { mutableStateOf(initial.injectPosition) }
    var insertionDepth by rememberSaveable { mutableStateOf(initial.insertionDepth.toString()) }
    var enabled by rememberSaveable { mutableStateOf(initial.enabled) }

    val unnamedText = stringResource(R.string.worldbook_unnamed)
    val saveText = stringResource(R.string.common_save)
    val newTitleText = stringResource(R.string.worldbook_new_title)
    val editTitleText = stringResource(R.string.worldbook_edit_title)
    val unsavedTitle = stringResource(R.string.worldbook_unsaved_title)
    val unsavedContent = stringResource(R.string.worldbook_unsaved_content)
    val discardText = stringResource(R.string.worldbook_discard)

    var showDiscardConfirm by rememberSaveable { mutableStateOf(false) }
    var validationError by rememberSaveable { mutableStateOf<Int?>(null) }
    val saveAsNew = !isNew && writeError == R.string.worldbook_entry_changed
    val hasUnsavedChanges = remember(
        name, keywordsText, content, priority, caseSensitive, wholeWord, isRegex, alwaysActive,
        scanDepth, injectTarget, injectPosition, insertionDepth, enabled,
    ) {
        name != initial.name || keywordsText != initialKeywordsText || content != initial.content ||
            priority != initial.priority.toString() ||
            caseSensitive != initial.caseSensitive ||
            wholeWord != initial.wholeWord ||
            isRegex != initial.isRegex ||
            alwaysActive != initial.alwaysActive ||
            scanDepth != initial.scanDepth.toString() ||
            injectTarget != initial.injectTarget ||
            injectPosition != initial.injectPosition ||
            insertionDepth != initial.insertionDepth.toString() ||
            enabled != initial.enabled
    }
    BackHandler {
        if (!writing) {
            if (hasUnsavedChanges) showDiscardConfirm = true else onBack()
        }
    }
    if (showDiscardConfirm) {
        MuseDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = unsavedTitle,
            content = { Text(unsavedContent) },
            confirmText = discardText,
            onConfirm = {
                showDiscardConfirm = false
                onBack()
            },
            destructive = true,
        )
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = if (isNew) newTitleText else editTitleText,
                backEnabled = !writing,
                onBack = {
                    if (!writing) {
                        if (hasUnsavedChanges) showDiscardConfirm = true else onBack()
                    }
                },
                actions = {
                    MuseCapsuleButton(
                        text = if (saveAsNew) stringResource(R.string.worldbook_entry_save_as_new) else saveText,
                        loading = writing,
                        onClick = {
                            val parsedPriority = priority.trim().toIntOrNull()
                            val parsedScanDepth = scanDepth.trim().toIntOrNull()
                            val parsedInsertionDepth = insertionDepth.trim().toIntOrNull()
                            val saved = initial.withEditedTriggers(
                                keywordsText,
                                isRegex,
                                parsedScanDepth ?: initial.scanDepth,
                                alwaysActive,
                            ).copy(
                                name = name.trim().ifBlank { unnamedText },
                                content = content,
                                priority = parsedPriority ?: initial.priority,
                                caseSensitive = caseSensitive,
                                wholeWord = wholeWord,
                                injectTarget = injectTarget,
                                injectPosition = injectPosition,
                                insertionDepth = parsedInsertionDepth ?: initial.insertionDepth,
                                enabled = enabled,
                            )
                            validationError = when {
                                parsedPriority == null -> R.string.worldbook_priority_invalid
                                (!alwaysActive || scanDepth != initial.scanDepth.toString()) && (parsedScanDepth == null || parsedScanDepth < 1) -> R.string.worldbook_scan_depth_invalid
                                !alwaysActive && injectPosition == WorldBookInjectPosition.AT_DEPTH.storage &&
                                    (parsedInsertionDepth == null || parsedInsertionDepth < 0) -> R.string.worldbook_insertion_depth_invalid
                                else -> saved.activationIssue()?.let { issue ->
                                    when (issue) {
                                        WorldBookEntryIssue.MISSING_CONTENT -> R.string.worldbook_content_required
                                        WorldBookEntryIssue.MISSING_KEYWORDS -> R.string.worldbook_keywords_required
                                        WorldBookEntryIssue.INVALID_REGEX -> R.string.worldbook_regex_invalid
                                    }
                                }
                            }
                            if (validationError == null) onSave(saved, saveAsNew)
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .museBottomBarInsets()
                .padding(innerPadding).imePadding()
                .padding(horizontal = MusePaddings.pageMargin),
        ) {
            val error = validationError ?: writeError
            if (error != null) {
                WorldBookError(if (saveAsNew && validationError == null) R.string.worldbook_entry_changed_draft else error)
            }
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Spacer(Modifier.height(MuseSpacing.xs))

                SectionLabel(stringResource(R.string.worldbook_section_basic))
                MuseTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.common_name)) },
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.worldbook_field_always_active),
                    subtitle = stringResource(R.string.worldbook_field_always_active_desc),
                    checked = alwaysActive,
                    enabled = !writing,
                    onCheckedChange = { alwaysActive = it },
                    contentPadding = PaddingValues(),
                )
                if (!alwaysActive) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.worldbook_field_is_regex),
                        subtitle = stringResource(R.string.worldbook_field_is_regex_desc),
                        checked = isRegex,
                        enabled = !writing,
                        onCheckedChange = { isRegex = it },
                        contentPadding = PaddingValues(),
                    )
                    MuseTextField(
                        value = keywordsText,
                        onValueChange = { keywordsText = it },
                        label = { Text(stringResource(R.string.worldbook_field_keywords)) },
                        supportingText = {
                            Text(stringResource(if (isRegex) R.string.worldbook_regex_lines else R.string.worldbook_keywords_lines))
                        },
                        enabled = !writing,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                MuseDivider(startIndent = 0.dp, modifier = Modifier.padding(vertical = MuseSpacing.xs))
                SectionLabel(stringResource(R.string.worldbook_section_content))
                MuseTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text(stringResource(R.string.worldbook_field_content)) },
                    enabled = !writing,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 6,
                )

                MuseDivider(startIndent = 0.dp, modifier = Modifier.padding(vertical = MuseSpacing.xs))
                SectionLabel(stringResource(R.string.worldbook_section_injection))
                MuseTextField(
                    value = priority,
                    onValueChange = { priority = it },
                    label = { Text(stringResource(R.string.worldbook_field_priority)) },
                    enabled = !writing,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!alwaysActive) {
                    MuseDropdown(
                        value = injectTarget,
                        onValueChange = { injectTarget = it },
                        label = stringResource(R.string.worldbook_field_inject_target),
                        options = WorldBookInjectTarget.entries.map { it.storage to stringResource(worldbookInjectTargetLabelRes(it)) },
                        enabled = !writing,
                    )
                    MuseDropdown(
                        value = injectPosition,
                        onValueChange = { injectPosition = it },
                        label = stringResource(R.string.worldbook_field_inject_position),
                        options = WorldBookInjectPosition.entries.map { it.storage to stringResource(worldbookInjectPositionLabelRes(it)) },
                        enabled = !writing,
                    )
                    if (injectPosition == WorldBookInjectPosition.AT_DEPTH.storage) {
                        MuseTextField(
                            value = insertionDepth,
                            onValueChange = { insertionDepth = it },
                            label = { Text(stringResource(R.string.worldbook_field_insertion_depth)) },
                            supportingText = { Text(stringResource(R.string.worldbook_insertion_depth_hint)) },
                            enabled = !writing,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    MuseDivider(startIndent = 0.dp, modifier = Modifier.padding(vertical = MuseSpacing.xs))
                    SectionLabel(stringResource(R.string.worldbook_section_behavior))
                    MuseTextField(
                        value = scanDepth,
                        onValueChange = { scanDepth = it },
                        label = { Text(stringResource(R.string.worldbook_field_scan_depth)) },
                        enabled = !writing,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SettingsSwitchRow(
                        title = stringResource(R.string.worldbook_field_case_sensitive),
                        subtitle = stringResource(R.string.worldbook_field_case_sensitive_desc),
                        checked = caseSensitive,
                        enabled = !writing,
                        onCheckedChange = { caseSensitive = it },
                        contentPadding = PaddingValues(),
                    )
                    if (!isRegex) {
                        SettingsSwitchRow(
                            title = stringResource(R.string.worldbook_field_whole_word),
                            subtitle = stringResource(R.string.worldbook_field_whole_word_desc),
                            checked = wholeWord,
                            enabled = !writing,
                            onCheckedChange = { wholeWord = it },
                            contentPadding = PaddingValues(),
                        )
                    }
                }
                SettingsSwitchRow(
                    title = stringResource(R.string.common_enable),
                    subtitle = stringResource(R.string.worldbook_field_enabled_desc),
                    checked = enabled,
                    enabled = !writing,
                    onCheckedChange = { enabled = it },
                    contentPadding = PaddingValues(),
                )

                Spacer(Modifier.height(MuseSpacing.lg))
            }
        }
    }
}

/** v2.0.1: 注入目标本地化显示名（value 匹配仍用 storage 存储键）。 */
@androidx.annotation.StringRes
private fun worldbookInjectTargetLabelRes(target: WorldBookInjectTarget): Int = when (target) {
    WorldBookInjectTarget.SYSTEM -> R.string.worldbook_inject_target_system
    WorldBookInjectTarget.USER -> R.string.worldbook_inject_target_user
    WorldBookInjectTarget.ASSISTANT -> R.string.worldbook_inject_target_assistant
}

/** v2.0.1: 注入位置本地化显示名（value 匹配仍用 storage 存储键）。 */
@androidx.annotation.StringRes
private fun worldbookInjectPositionLabelRes(position: WorldBookInjectPosition): Int = when (position) {
    WorldBookInjectPosition.PREPEND -> R.string.worldbook_inject_position_prepend
    WorldBookInjectPosition.APPEND -> R.string.worldbook_inject_position_append
    WorldBookInjectPosition.AT_DEPTH -> R.string.worldbook_inject_position_at_depth
}
