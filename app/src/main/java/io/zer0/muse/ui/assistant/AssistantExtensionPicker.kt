package io.zer0.muse.ui.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantExtensionKind
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.hasKnowledgeSelection
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeFolderDao
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.quickmsg.QuickMessageRepository
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal val AssistantExtensionKind.titleRes: Int
    get() = when (this) {
        AssistantExtensionKind.QUICK_MESSAGE -> R.string.assistant_detail_ext_quick_message
        AssistantExtensionKind.LOREBOOK -> R.string.assistant_detail_ext_lorebook
        AssistantExtensionKind.MODE_INJECTION -> R.string.assistant_detail_ext_mode_injection
        AssistantExtensionKind.SKILL -> R.string.assistant_detail_ext_skill
        AssistantExtensionKind.MCP_SERVER -> R.string.assistant_detail_ext_mcp_server
        AssistantExtensionKind.KNOWLEDGE_BASE -> R.string.assistant_detail_ext_knowledge_base
    }

internal val AssistantExtensionKind.defaultRes: Int?
    get() = when (this) {
        AssistantExtensionKind.MODE_INJECTION -> R.string.assistant_extension_default_injections
        AssistantExtensionKind.SKILL -> R.string.assistant_extension_default_skills
        AssistantExtensionKind.KNOWLEDGE_BASE -> R.string.assistant_extension_default_knowledge
        AssistantExtensionKind.QUICK_MESSAGE, AssistantExtensionKind.LOREBOOK, AssistantExtensionKind.MCP_SERVER -> null
    }

@Composable
internal fun extensionCountLabel(count: Int, defaultRes: Int?): String = if (count == 0 && defaultRes != null) {
    stringResource(defaultRes)
} else {
    stringResource(R.string.assistant_detail_selected_count, count)
}

internal fun AssistantEntity.hasUnavailableKnowledgeSelection(kind: AssistantExtensionKind, count: Int): Boolean =
    kind == AssistantExtensionKind.KNOWLEDGE_BASE && count == 0 && hasKnowledgeSelection

internal data class ExtensionOption(val id: String, val name: String, val enabled: Boolean = true)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantExtensionPicker(
    assistant: AssistantEntity,
    kind: AssistantExtensionKind,
    repo: AssistantRepository,
    onClose: () -> Unit,
) {
    val source = extensionOptions(kind, assistant.id)
    val result by source.collectAsStateWithLifecycle(initialValue = null)
    val options = result?.getOrNull()
    val currentIds = remember(assistant, kind) { repo.extensionIds(assistant, kind) }
    val currentFields = kind.fields(assistant)
    var baseline by rememberSaveable { mutableStateOf(ArrayList(currentFields)) }
    var restoreGeneration by rememberSaveable { mutableStateOf(ProcessWriteGate.generation) }
    var selection by rememberSaveable { mutableStateOf(ArrayList(currentIds)) }
    val lostKnowledgeSelection = assistant.hasUnavailableKnowledgeSelection(kind, currentIds.size)
    var defaultChosen by rememberSaveable { mutableStateOf(currentIds.isEmpty() && !lostKnowledgeSelection) }
    var query by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val defaultRes = kind.defaultRes
    val stale = rejected || currentFields != baseline || ProcessWriteGate.generation != restoreGeneration
    val editable = !saving && !stale && options != null
    val matching = remember(options, query) {
        options.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) }
    }
    val knownIds = remember(options) { options.orEmpty().mapTo(mutableSetOf(), ExtensionOption::id) }
    val missing = selection.filterNot(knownIds::contains).filter { it.contains(query.trim(), ignoreCase = true) }
    val removed = selection.any { it !in knownIds && it !in currentIds }
    val bulk = keepWholeLibraries(kind, (selection + matching.map(ExtensionOption::id)).distinct())
    val allowSaveEmpty = defaultRes == null || defaultChosen
    val canSave = editable && !removed && (selection.isNotEmpty() || allowSaveEmpty) &&
        (selection.toSet() != currentIds.toSet() || lostKnowledgeSelection && defaultChosen)

    BackHandler { if (!saving) onClose() }

    fun choose(ids: List<String>, useDefault: Boolean = false) {
        if (!editable) return
        selection = ArrayList(ids)
        defaultChosen = useDefault
        failed = false
    }

    MusePageScaffold(
        modifier = Modifier.imePadding().museBottomBarInsets(),
        topBar = {
            MuseTopBar(
                title = stringResource(kind.titleRes),
                onBack = onClose.takeUnless { saving },
                actions = {
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_save),
                        enabled = canSave,
                        loading = saving,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                        onClick = {
                            if (!canSave) return@MuseCapsuleButton
                            focus.clearFocus()
                            saving = true
                            failed = false
                            scope.launch {
                                when (
                                    val saved = resultOf {
                                        repo.saveExtensionIds(assistant.id, kind, baseline, selection, restoreGeneration)
                                    }
                                ) {
                                    is Result.Success -> if (saved.data) onClose() else rejected = true
                                    is Result.Error -> {
                                        Logger.w("AssistantExtensions", "Could not save extension selection", saved.throwable)
                                        failed = true
                                    }
                                }
                                saving = false
                            }
                        },
                    )
                },
            )
        },
    ) { padding ->
        if (options == null) {
            val body = Modifier.fillMaxSize().padding(padding)
            if (result?.isFailure == true) {
                MuseEmptyState(title = stringResource(R.string.common_load_failed), modifier = body)
            } else {
                MuseLoadingState(modifier = body)
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.assistant_extension_search),
                    onSearch = { focus.clearFocus() },
                )
                Text(
                    if (lostKnowledgeSelection && selection.isEmpty() && !defaultChosen) {
                        stringResource(R.string.knowledge_selection_unavailable)
                    } else {
                        extensionCountLabel(selection.size, defaultRes.takeIf { defaultChosen })
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (stale) {
                    Text(stringResource(R.string.assistant_extension_changed), style = MaterialTheme.typography.bodyMedium)
                    MuseCapsuleButton(
                        text = stringResource(R.string.assistant_tool_reload),
                        variant = IosCapsuleButtonVariant.Secondary,
                        enabled = !saving && !ProcessWriteGate.restoring,
                        fillWidth = false,
                        onClick = {
                            baseline = ArrayList(currentFields)
                            restoreGeneration = ProcessWriteGate.generation
                            selection = ArrayList(currentIds)
                            defaultChosen = currentIds.isEmpty() && !lostKnowledgeSelection
                            rejected = false
                            failed = false
                        },
                    )
                } else {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(
                                if (query.isBlank()) {
                                    R.string.assistant_detail_select_all
                                } else {
                                    R.string.assistant_extension_select_results
                                },
                            ),
                            fillWidth = false,
                            variant = IosCapsuleButtonVariant.Secondary,
                            enabled = editable && bulk != selection,
                            onClick = { choose(bulk) },
                        )
                        MuseCapsuleButton(
                            text = stringResource(
                                if (defaultRes == null) {
                                    R.string.assistant_extension_clear
                                } else {
                                    R.string.assistant_extension_restore_default
                                },
                            ),
                            fillWidth = false,
                            variant = IosCapsuleButtonVariant.Secondary,
                            enabled = editable && (selection.isNotEmpty() || !allowSaveEmpty),
                            onClick = { choose(emptyList(), useDefault = defaultRes != null) },
                        )
                    }
                }
                when {
                    failed -> Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
                    removed -> Text(stringResource(R.string.assistant_extension_removed), style = MaterialTheme.typography.bodySmall)
                    selection.isEmpty() && !allowSaveEmpty ->
                        Text(stringResource(R.string.assistant_extension_choose), style = MaterialTheme.typography.bodySmall)
                }
                if (matching.isEmpty() && missing.isEmpty()) {
                    MuseEmptyState(
                        title = stringResource(
                            if (query.isBlank()) R.string.assistant_detail_no_options else R.string.search_no_result,
                        ),
                    )
                } else {
                    key(query) {
                        LazyColumn(contentPadding = PaddingValues(bottom = MuseSpacing.lg)) {
                            items(missing, key = { "missing:$it" }) { id ->
                                val label = if (kind == AssistantExtensionKind.SKILL) {
                                    id.removePrefix(io.zer0.muse.tools.ToolSchemaRules.UNRESOLVED_SKILL_PREFIX)
                                } else {
                                    id
                                }
                                ExtensionRow(label, R.string.assistant_extension_unavailable, true, editable) {
                                    choose(selection - id)
                                }
                            }
                            items(matching, key = { "option:${it.id}" }) { option ->
                                ExtensionRow(
                                    label = option.name,
                                    status = R.string.assistant_extension_paused.takeUnless { option.enabled },
                                    checked = option.id in selection,
                                    editable = editable,
                                ) { choose(toggleExtension(kind, selection, option.id)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionRow(label: String, status: Int?, checked: Boolean, editable: Boolean, toggle: () -> Unit) {
    MuseListItem(
        onClick = toggle.takeIf { editable },
        modifier = Modifier.semantics { selected = checked },
        headlineContent = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = status?.let { res -> { Text(stringResource(res)) } },
        trailingContent = {
            Icon(
                if (checked) MuseIcons.check else MuseIcons.circle,
                contentDescription = null,
                tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        },
    )
}

private fun toggleExtension(kind: AssistantExtensionKind, selection: List<String>, id: String): List<String> {
    if (id in selection) return selection - id
    if (kind != AssistantExtensionKind.KNOWLEDGE_BASE) return selection + id
    val rootId = id.substringBefore("::") + "::"
    return selection.filterNot { if (id == rootId) it.startsWith(rootId) else it == rootId } + id
}

private fun keepWholeLibraries(kind: AssistantExtensionKind, ids: List<String>): List<String> {
    if (kind != AssistantExtensionKind.KNOWLEDGE_BASE) return ids
    val roots = ids.filter { it.substringAfter("::").isEmpty() }.toSet()
    return ids.filter { it in roots || it.substringBefore("::") + "::" !in roots }
}

@Composable
private fun extensionOptions(kind: AssistantExtensionKind, assistantId: String): Flow<kotlin.Result<List<ExtensionOption>>> = when (kind) {
    AssistantExtensionKind.QUICK_MESSAGE -> {
        val repo = koinInject<QuickMessageRepository>()
        // 全局消息始终可见，白名单只控制本助手的专属消息。
        remember(repo, assistantId) {
            repo.observeAll().map { list ->
                list.filter { it.scope == "assistant" && it.assistantId == assistantId }
                    .map { ExtensionOption(it.id, it.name, it.enabled) }
            }.asOptions()
        }
    }
    AssistantExtensionKind.LOREBOOK -> {
        val repo = koinInject<LorebookRepository>()
        val volumeLabel = stringResource(R.string.ui107_rolebook_volume_title)
        remember(repo, volumeLabel) {
            repo.observeCatalog().map { list ->
                list.map {
                    val title = if (LorebookRepository.isVolume(it.id)) "$volumeLabel · ${it.name}" else it.name
                    ExtensionOption(it.id, title, it.enabled)
                }
            }.asOptions()
        }
    }
    AssistantExtensionKind.MODE_INJECTION -> {
        val repo = koinInject<PromptInjectionRepository>()
        remember(repo) {
            repo.observeAll()
                .map { list -> list.map { ExtensionOption(it.id, it.displayName.ifBlank { it.name }, it.enabled) } }
                .asOptions()
        }
    }
    AssistantExtensionKind.SKILL -> {
        val repo = koinInject<SkillRepository>()
        remember(repo) { repo.observeAll.map { list -> list.map { ExtensionOption(it.id, it.name, it.enabled) } }.asOptions() }
    }
    AssistantExtensionKind.MCP_SERVER -> {
        val settings = koinInject<SettingsRepository>()
        remember(settings) { settings.mcpServersFlow.map { list -> list.map { ExtensionOption(it.id, it.name, it.enabled) } }.asOptions() }
    }
    AssistantExtensionKind.KNOWLEDGE_BASE -> knowledgeScopeOptions()
}

@Composable
internal fun knowledgeScopeOptions(): Flow<kotlin.Result<List<ExtensionOption>>> {
    val bases = koinInject<KnowledgeBaseDao>()
    val folders = koinInject<KnowledgeFolderDao>()
    val docs = koinInject<KnowledgeDocDao>()
    val whole = stringResource(R.string.assistant_kb_scope_whole)
    return remember(bases, folders, docs, whole) {
        combine(bases.observeAll(), folders.observeAll(), docs.observeLibraryScopePlacements()) { libraries, savedFolders, placements ->
            val explicit = savedFolders.groupBy({ it.kbId }, { KnowledgeFolderBrowser.normalize(it.path) })
            val virtual = placements.groupBy({ it.kbId }, { KnowledgeFolderBrowser.folderPath(it.filePath, it.metadataJson) })
            libraries.flatMap { kb ->
                val paths = (explicit[kb.id].orEmpty() + virtual[kb.id].orEmpty())
                    .asSequence()
                    .flatMap { path ->
                        generateSequence(path, KnowledgeFolderBrowser::parent).takeWhile(String::isNotEmpty)
                    }
                    .distinct()
                    .sorted()
                    .toList()
                listOf(ExtensionOption("${kb.id}::", kb.name + whole)) +
                    paths.map { ExtensionOption("${kb.id}::$it", "${kb.name} / $it") }
            }
        }.flowOn(Dispatchers.Default).asOptions()
    }
}

private fun Flow<List<ExtensionOption>>.asOptions(): Flow<kotlin.Result<List<ExtensionOption>>> =
    map { kotlin.Result.success(it) }.catch { error ->
        Logger.w("AssistantExtensions", "Could not observe extension options", error)
        emit(kotlin.Result.failure(error))
    }
