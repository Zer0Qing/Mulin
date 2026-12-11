package io.zer0.muse.ui.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.screen.filterTools
import io.zer0.muse.ui.screen.rememberToolCatalog
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun AssistantToolsPage(
    assistantId: String,
    onBack: () -> Unit,
    repository: AssistantRepository = koinInject(),
    registry: ToolRegistry = koinInject(),
) {
    val updates = remember(repository, assistantId) {
        repository.observeById(assistantId)
            .map { kotlin.Result.success(it) }
            .catch { error ->
                Logger.w("AssistantTools", "Could not observe assistant", error)
                emit(kotlin.Result.failure(error))
            }
    }
    val result by updates.collectAsStateWithLifecycle(initialValue = null)
    val assistant = result?.getOrNull()
    if (assistant != null) {
        AssistantToolDraft(assistant, repository, registry, onBack)
    } else {
        MusePageScaffold(topBar = { MuseTopBar(stringResource(R.string.assistant_detail_ext_tool), onBack) }) { padding ->
            val body = Modifier.fillMaxSize().padding(padding)
            if (result == null) MuseLoadingState(modifier = body)
            else MuseEmptyState(
                title = stringResource(
                    if (result?.isFailure == true) R.string.common_load_failed else R.string.assistant_tool_missing,
                ),
                modifier = body,
            )
        }
    }
}

@Composable
private fun AssistantToolDraft(
    assistant: AssistantEntity,
    repository: AssistantRepository,
    registry: ToolRegistry,
    onBack: () -> Unit,
) {
    val initialIds = repository.parseToolIds(assistant).distinct()
    var baseline by rememberSaveable(assistant.id) { mutableStateOf(assistant.toolIdsJson) }
    var selected by rememberSaveable(assistant.id) { mutableStateOf(ArrayList(initialIds)) }
    var useDefault by rememberSaveable(assistant.id) { mutableStateOf(initialIds.isEmpty()) }
    var query by rememberSaveable(assistant.id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val catalog = rememberToolCatalog(registry)
    val visible = remember(catalog, query) { catalog.filterTools(query) }
    val availableIds = remember(catalog) { catalog.mapTo(mutableSetOf()) { it.tool.name } }
    val unavailableIds = selected.filterNot(availableIds::contains).filter { it.contains(query.trim(), ignoreCase = true) }
    val stale = rejected || assistant.toolIdsJson != baseline
    val draftIds = if (useDefault) emptyList() else selected.toList()
    val canSave = !saving && !stale && (useDefault || draftIds.isNotEmpty()) && draftIds != initialIds
    BackHandler(enabled = saving) { }

    fun toggle(id: String) {
        if (!saving && !stale) selected = ArrayList(if (id in selected) selected - id else selected + id)
    }

    MusePageScaffold(
        modifier = Modifier.imePadding().museBottomBarInsets(),
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.assistant_detail_ext_tool),
                onBack = onBack.takeUnless { saving },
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
                            saveFailed = false
                            scope.launch {
                                when (val result = resultOf {
                                    repository.updateToolIdsIfCurrent(assistant.id, baseline, draftIds)
                                }) {
                                    is Result.Success -> if (result.data) onBack() else rejected = true
                                    is Result.Error -> {
                                        Logger.w("AssistantTools", "Could not save tool selection", result.throwable)
                                        saveFailed = true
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
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            MuseTwoPageTabs(
                first = stringResource(R.string.assistant_tool_defaults),
                second = stringResource(R.string.assistant_tool_custom),
                selectedIndex = if (useDefault) 0 else 1,
                onSelect = { if (!saving && !stale) useDefault = it == 0 },
            )
            if (stale) {
                Text(stringResource(R.string.assistant_tool_changed), style = MaterialTheme.typography.bodyMedium)
                MuseCapsuleButton(
                    text = stringResource(R.string.assistant_tool_reload),
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    onClick = {
                        baseline = assistant.toolIdsJson
                        selected = ArrayList(initialIds)
                        useDefault = initialIds.isEmpty()
                        rejected = false
                        saveFailed = false
                    },
                )
            }
            if (saveFailed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
            if (!useDefault) {
                if (selected.isEmpty()) {
                    Text(
                        stringResource(R.string.assistant_tool_choose),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.tools_settings_search_hint),
                    onSearch = { focus.clearFocus() },
                )
                if (visible.isEmpty() && unavailableIds.isEmpty()) {
                    MuseEmptyState(title = stringResource(R.string.tools_settings_empty))
                } else {
                    key(query) {
                        LazyColumn(contentPadding = PaddingValues(bottom = MuseSpacing.lg)) {
                            items(unavailableIds, key = { "unavailable:$it" }) { id ->
                                AssistantToolRow(id, stringResource(R.string.tools_catalog_unavailable), true, !saving && !stale) {
                                    toggle(id)
                                }
                            }
                            items(visible, key = { "tool:${it.tool.name}" }) { entry ->
                                AssistantToolRow(
                                    title = entry.title,
                                    description = entry.source ?: entry.description,
                                    checked = entry.tool.name in selected,
                                    enabled = !saving && !stale,
                                ) { toggle(entry.tool.name) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantToolRow(title: String, description: String, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    MuseListItem(
        onClick = onToggle.takeIf { enabled },
        modifier = Modifier.semantics { selected = checked },
        headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            if (description.isNotBlank()) Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = {
            Icon(
                if (checked) MuseIcons.check else MuseIcons.circle,
                contentDescription = null,
                tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = MuseSpacing.sm),
            )
        },
    )
}
