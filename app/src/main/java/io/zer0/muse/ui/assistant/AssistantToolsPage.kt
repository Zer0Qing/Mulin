package io.zer0.muse.ui.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantExtensionKind
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolSchemaRules
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.screen.filterTools
import io.zer0.muse.ui.screen.rememberToolCatalog
import io.zer0.muse.ui.settings.ToolsSettingsPage
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.edgeGlowIndication
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private sealed interface AssistantToolsState {
    data object Loading : AssistantToolsState
    data object Missing : AssistantToolsState
    data object Failed : AssistantToolsState
    data class Content(val assistant: AssistantEntity) : AssistantToolsState
}

@Composable
internal fun AssistantToolsPage(
    assistantId: String,
    onBack: () -> Unit,
    repository: AssistantRepository = koinInject(),
    registry: ToolRegistry = koinInject(),
) {
    var attempt by remember(repository, assistantId) { mutableStateOf(0) }
    val state = key(repository, assistantId, attempt) {
        val updates = remember {
            flow { emitAll(repository.observeById(assistantId)) }
                .map<AssistantEntity?, AssistantToolsState> {
                    if (it == null) AssistantToolsState.Missing else AssistantToolsState.Content(it)
                }
                .catch { error ->
                    Logger.w("AssistantTools", "Could not observe assistant", error)
                    emit(AssistantToolsState.Failed)
                }
        }
        updates.collectAsStateWithLifecycle(initialValue = AssistantToolsState.Loading).value
    }
    when (state) {
        is AssistantToolsState.Content -> AssistantToolDraft(state.assistant, repository, registry, onBack)
        AssistantToolsState.Loading -> AssistantToolsStatus(onBack) { body ->
            MuseLoadingState(stringResource(R.string.assistant_detail_loading), modifier = body)
        }
        AssistantToolsState.Missing -> AssistantToolsStatus(onBack) { body ->
            MuseEmptyState(title = stringResource(R.string.assistant_tool_missing), modifier = body)
        }
        AssistantToolsState.Failed -> AssistantToolsStatus(onBack) { body ->
            MuseErrorStateBox(
                message = stringResource(R.string.common_load_failed),
                onRetry = { attempt++ },
                modifier = body,
            )
        }
    }
}

@Composable
private fun AssistantToolsStatus(onBack: () -> Unit, content: @Composable (Modifier) -> Unit) {
    MusePageScaffold(topBar = { MuseTopBar(stringResource(R.string.ui106_assistant_tools_permissions), onBack) }) { padding ->
        content(Modifier.fillMaxSize().padding(padding))
    }
}

@Composable
private fun AssistantToolDraft(assistant: AssistantEntity, repository: AssistantRepository, registry: ToolRegistry, onBack: () -> Unit) {
    var showAssistantPolicies by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(false) }
    val initialIds = repository.parseToolIds(assistant).distinct()
    val damaged = ToolConfigStore.UNREADABLE in initialIds
    val editable = initialIds - ToolConfigStore.UNREADABLE
    var baseline by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(assistant.toolIdsJson) }
    var selected by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(ArrayList(editable)) }
    var useDefault by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(initialIds.isEmpty()) }
    var query by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf("") }
    var showPermissions by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(false) }
    var permissionTool by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf<String?>(null) }
    var showKnowledge by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val catalog = rememberToolCatalog(registry)
    val toolConfig: ToolConfigStore = koinInject()
    val policies by toolConfig.policiesFlow.collectAsStateWithLifecycle(initialValue = null)
    val unreadablePolicies = policies?.containsKey(ToolConfigStore.UNREADABLE) == true
    val visible = remember(catalog, query, useDefault, assistant.mcpServerIdsJson) {
        val criteria = ToolSchemaRules.criteriaFor(assistant.copy(toolIdsJson = "[]"))
        catalog.filterTools(query).filter { !useDefault || ToolSchemaRules.localSelected(it.tool.name, criteria) }
    }
    val availableIds = remember(catalog) { catalog.mapTo(mutableSetOf()) { it.tool.name } }
    val unavailableIds = selected.filterNot(availableIds::contains).filter { it.contains(query.trim(), ignoreCase = true) }
    val stale = rejected || assistant.toolIdsJson != baseline
    val draftIds = if (useDefault) emptyList() else selected.toList()
    val canSave = !saving && !stale && (useDefault || draftIds.isNotEmpty()) && draftIds != initialIds
    if (showPermissions) {
        ToolsSettingsPage(
            onBack = {
                showPermissions = false
                permissionTool = null
            },
            toolRegistry = registry,
            initialToolName = permissionTool,
        )
        return
    }
    if (showKnowledge) {
        AssistantExtensionPicker(assistant, AssistantExtensionKind.KNOWLEDGE_BASE, repository) { showKnowledge = false }
        return
    }
    if (showAssistantPolicies && assistant.enabled) {
        AssistantToolPoliciesPage(assistant, registry) { showAssistantPolicies = false }
        return
    }
    BackHandler(enabled = saving) { }

    fun toggle(id: String) {
        if (!saving && !stale) selected = ArrayList(if (id in selected) selected - id else selected + id)
    }

    MusePageScaffold(
        modifier = Modifier.imePadding().museBottomBarInsets(),
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.ui106_assistant_tools_permissions),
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
                                when (
                                    val result = resultOf {
                                        repository.updateToolIdsIfCurrent(assistant.id, baseline, draftIds)
                                    }
                                ) {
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
            Text(
                text = stringResource(R.string.hana_policy_runtime_timing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            CardGroup {
                if (assistant.enabled) {
                    item(
                        onClick = if (saving) null else { { showAssistantPolicies = true } },
                        leadingContent = { Icon(MuseIcons.shield, null, Modifier.size(MuseIconSizes.iconMedium)) },
                        headlineContent = { Text(stringResource(R.string.ui107_toolpolicy_title)) },
                        trailingContent = { ChevronRight() },
                    )
                }
                item(
                    onClick = if (saving) null else { { showPermissions = true } },
                    leadingContent = { Icon(MuseIcons.shield, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.settings_nav_approval)) },
                    trailingContent = { ChevronRight() },
                )
                continuation(key = "global_policy_scope") {
                    Text(
                        stringResource(R.string.settings141_scope_global_policy),
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(
                    onClick = if (saving) null else { { showKnowledge = true } },
                    leadingContent = { Icon(MuseIcons.bookOpen, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_ext_knowledge_base)) },
                    supportingContent = { Ui106AssistantKnowledgeScope(assistant, repository) },
                    trailingContent = { ChevronRight() },
                )
            }
            AssistantToolReadErrors(unreadablePolicies, damaged)
            if (stale) {
                Text(stringResource(R.string.assistant_tool_changed), style = MaterialTheme.typography.bodyMedium)
                MuseCapsuleButton(
                    text = stringResource(R.string.assistant_tool_reload),
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    onClick = {
                        baseline = assistant.toolIdsJson
                        selected = ArrayList(editable)
                        useDefault = initialIds.isEmpty()
                        rejected = false
                        saveFailed = false
                    },
                )
            }
            if (saveFailed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
            if (!useDefault && selected.isEmpty()) {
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
            if (visible.isEmpty() && (useDefault || unavailableIds.isEmpty())) {
                MuseEmptyState(title = stringResource(R.string.tools_settings_empty))
            } else {
                key(query) {
                    LazyColumn(contentPadding = PaddingValues(bottom = MuseSpacing.lg)) {
                        if (!useDefault) {
                            items(unavailableIds, key = { "unavailable:$it" }) { id ->
                                AssistantToolRow(
                                    title = id,
                                    description = stringResource(R.string.tools_catalog_unavailable),
                                    enabled = !saving && !stale,
                                    scopeChoice = AssistantToolScopeChoice(checked = true) { toggle(id) },
                                )
                            }
                        }
                        items(visible, key = { "tool:${it.tool.name}" }) { entry ->
                            val name = entry.tool.name
                            val approval = policies?.let { configured ->
                                when {
                                    unreadablePolicies -> stringResource(R.string.tools_policy_unreadable)
                                    configured[name] == ToolApprovalPolicy.ALWAYS_DENY ->
                                        stringResource(R.string.hana_policy_tool_global_denied)
                                    else -> stringResource(
                                        R.string.hana_policy_tool_global_rule,
                                        stringResource(configured[name].labelRes),
                                    )
                                }
                            }
                            val openPolicy = {
                                permissionTool = name
                                showPermissions = true
                            }
                            AssistantToolRow(
                                title = entry.title,
                                description = entry.source ?: entry.description,
                                enabled = !saving && !stale,
                                approval = approval,
                                scopeChoice = if (useDefault) null else AssistantToolScopeChoice(name in selected) { toggle(name) },
                                onOpenPolicy = openPolicy,
                                policyEnabled = !saving,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantToolReadErrors(unreadablePolicies: Boolean, damaged: Boolean) {
    if (unreadablePolicies) {
        Text(
            text = stringResource(R.string.tools_policy_unreadable),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (damaged) Text(stringResource(R.string.common_load_failed), color = MaterialTheme.colorScheme.error)
}

private data class AssistantToolScopeChoice(val checked: Boolean, val onToggle: () -> Unit)

@Composable
private fun AssistantToolRow(
    title: String,
    description: String,
    enabled: Boolean,
    approval: String? = null,
    scopeChoice: AssistantToolScopeChoice? = null,
    onOpenPolicy: (() -> Unit)? = null,
    policyEnabled: Boolean = enabled,
) {
    val haptic = LocalHapticFeedback.current
    val rowAction = when {
        scopeChoice != null -> Modifier.toggleable(
            value = scopeChoice.checked,
            enabled = enabled,
            role = Role.Checkbox,
            interactionSource = null,
            indication = edgeGlowIndication(),
            onValueChange = {
                MuseHaptics.light(haptic)
                scopeChoice.onToggle()
            },
        )
        !enabled -> Modifier.semantics {
            role = Role.Button
            disabled()
        }
        else -> Modifier
    }
    MuseListItem(
        onClick = onOpenPolicy.takeIf { scopeChoice == null && enabled },
        modifier = rowAction,
        headlineContent = { Text(title) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                if (description.isNotBlank()) Text(description)
                if (approval != null) Text(approval, style = MaterialTheme.typography.labelMedium)
            }
        },
        trailingContent = {
            if (scopeChoice == null) {
                ChevronRight()
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MuseCheckbox(checked = scopeChoice.checked, onCheckedChange = null, enabled = enabled)
                    if (onOpenPolicy != null) {
                        MuseTactileButton(
                            icon = MuseIcons.shield,
                            contentDescription = stringResource(R.string.ui107_assistant_open_tool_approval, title),
                            onClick = onOpenPolicy,
                            enabled = policyEnabled,
                            iconSize = MuseIconSizes.iconMedium,
                        )
                    }
                }
            }
        },
    )
}

private val ToolApprovalPolicy?.labelRes: Int
    get() = when (this) {
        null -> R.string.tools_policy_inherit
        ToolApprovalPolicy.ALWAYS_ALLOW -> R.string.tools_settings_policy_always_allow
        ToolApprovalPolicy.AUTO_REVIEW -> R.string.tools_settings_policy_auto_review
        ToolApprovalPolicy.ASK_EVERY_TIME -> R.string.tools_settings_policy_ask
        ToolApprovalPolicy.ALWAYS_DENY -> R.string.tools_settings_policy_always_deny
    }
