package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.tools.AssistantToolPolicy
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolSchemaRules
import io.zer0.muse.tools.assistantToolPolicyOf
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.screen.filterTools
import io.zer0.muse.ui.screen.rememberToolCatalog
import io.zer0.muse.ui.settings.Ui106PermissionsChoice
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun AssistantToolPoliciesPage(assistant: AssistantEntity, registry: ToolRegistry, onBack: () -> Unit) {
    val config: ToolConfigStore = koinInject()
    val store = config.assistantPolicies
    val changes = remember(store, assistant.id, assistant.createdAt) { store.observe(assistant) }
    val policies by changes.collectAsStateWithLifecycle(initialValue = null)
    val configured = policies
    val globalPolicies by config.policiesFlow.collectAsStateWithLifecycle(initialValue = null)
    val globalSnapshot = globalPolicies
    val catalog = rememberToolCatalog(registry)
    val catalogNames = remember(catalog) { catalog.mapTo(mutableSetOf()) { it.tool.name } }
    val criteria = remember(assistant.toolIdsJson, assistant.mcpServerIdsJson) { ToolSchemaRules.criteriaFor(assistant) }
    val generation = remember(assistant.id, assistant.createdAt) { ProcessWriteGate.generation }
    var query by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf("") }
    var activeTool by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf<String?>(null) }
    var dialogNonce by rememberSaveable(assistant.id, assistant.createdAt) { mutableStateOf(0) }
    activeTool?.let { name ->
        val entry = catalog.firstOrNull { it.tool.name == name }
        if (configured != null && ToolConfigStore.UNREADABLE !in configured && (entry != null || name in configured)) {
            val current = assistantToolPolicyOf(configured, name)
            val globalConfigured = globalPolicies
            val globalUnreadable = globalConfigured?.containsKey(ToolConfigStore.UNREADABLE) == true
            val globalPolicy = globalConfigured?.takeUnless { ToolConfigStore.UNREADABLE in it }?.get(name)
            val identity = entry?.let { it.source?.takeIf { source -> source.isNotBlank() } ?: it.tool.name } ?: name
            AssistantToolPolicyDialog(
                title = entry?.title ?: name,
                identity = identity,
                stateKey = "${assistant.id}:${assistant.createdAt}:$name:$dialogNonce",
                available = entry != null,
                current = current,
                globalPolicy = globalPolicy,
                globalUnreadable = globalUnreadable,
                onDismiss = { activeTool = null },
            ) { expected, choice ->
                if (entry == null) {
                    choice == AssistantToolPolicy.INHERIT && store.set(assistant, name, expected, choice, generation)
                } else {
                    val matching = registry.findCatalogTool(name)
                    if (matching == null || matching !== entry.tool) false
                    else store.set(assistant, name, expected, choice, generation)
                }
            }
        }
    }
    MusePageScaffold(
        modifier = Modifier.imePadding().museBottomBarInsets(),
        topBar = { MuseTopBar(stringResource(R.string.ui107_toolpolicy_title), onBack) },
    ) { padding ->
        val focus = LocalFocusManager.current
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(stringResource(R.string.ui107_toolpolicy_scope, assistant.name), style = MaterialTheme.typography.bodySmall)
            Text(
                text = stringResource(R.string.hana_policy_runtime_timing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                configured == null -> MuseLoadingState()
                globalSnapshot == null -> MuseLoadingState()
                ToolConfigStore.UNREADABLE in configured -> MuseEmptyState(title = stringResource(R.string.tools_policy_unreadable))
                else -> {
                    val assistantPolicies = configured
                    val globalPolicyMap = globalSnapshot
                    val globalUnreadable = ToolConfigStore.UNREADABLE in globalPolicyMap
                    if (globalUnreadable) {
                        Text(
                            text = stringResource(R.string.tools_policy_unreadable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    MuseSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = stringResource(R.string.tools_settings_search_hint),
                        onSearch = { focus.clearFocus() },
                    )
                    val visibleTools = catalog.filterTools(query).filter {
                        ToolSchemaRules.localSelected(it.tool.name, criteria) || it.tool.name in assistantPolicies
                    }
                    val visibleUnavailable = assistantPolicies.keys
                        .asSequence()
                        .filter { it != ToolConfigStore.UNREADABLE && it !in catalogNames }
                        .filter { it.contains(query.trim(), ignoreCase = true) }
                        .sorted()
                        .toList()
                    if (visibleTools.isEmpty() && visibleUnavailable.isEmpty()) {
                        MuseEmptyState(title = stringResource(R.string.tools_settings_empty))
                    } else {
                        LazyColumn(contentPadding = PaddingValues(bottom = MuseSpacing.lg)) {
                            items(visibleTools, key = { "tool:${it.tool.name}" }) { entry ->
                                val name = entry.tool.name
                                val assistantPolicy = assistantToolPolicyOf(assistantPolicies, name)
                                MuseListItem(
                                    minHeight = MusePaddings.touchTarget,
                                    headlineContent = { Text(entry.title) },
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                            val identity = entry.source?.takeIf { it.isNotBlank() } ?: entry.tool.name
                                            if (identity != entry.title) {
                                                Text(
                                                    text = identity,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Text(
                                                text = assistantPolicyLabel(assistantPolicy),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                text = effectiveSourceText(
                                                    assistantPolicy = assistantPolicy,
                                                    globalPolicy = globalPolicyMap[name],
                                                    globalUnreadable = globalUnreadable,
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    trailingContent = { ChevronRight() },
                                    onClick = {
                                        focus.clearFocus()
                                        dialogNonce += 1
                                        activeTool = name
                                    },
                                )
                            }
                            items(visibleUnavailable, key = { "unavailable:$it" }) { name ->
                                val assistantPolicy = assistantToolPolicyOf(assistantPolicies, name)
                                MuseListItem(
                                    minHeight = MusePaddings.touchTarget,
                                    headlineContent = { Text(name) },
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                            Text(
                                                text = stringResource(R.string.tools_catalog_unavailable),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                text = stringResource(R.string.hana_policy_assistant_unavailable),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = effectiveSourceText(
                                                    assistantPolicy = assistantPolicy,
                                                    globalPolicy = globalPolicyMap[name],
                                                    globalUnreadable = globalUnreadable,
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    trailingContent = { ChevronRight() },
                                    onClick = {
                                        focus.clearFocus()
                                        dialogNonce += 1
                                        activeTool = name
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantToolPolicyDialog(
    title: String,
    identity: String,
    stateKey: String,
    available: Boolean,
    current: AssistantToolPolicy,
    globalPolicy: ToolApprovalPolicy?,
    globalUnreadable: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (AssistantToolPolicy, AssistantToolPolicy) -> Boolean,
) {
    var expected by rememberSaveable(stateKey) { mutableStateOf(current) }
    var choice by rememberSaveable(stateKey) { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val conflict = current != expected
    val globalDenied = !globalUnreadable && globalPolicy == ToolApprovalPolicy.ALWAYS_DENY
    val options = if (available) AssistantToolPolicy.entries else listOf(AssistantToolPolicy.INHERIT)
    val canSave = !saving && !conflict && choice != expected && (available || choice == AssistantToolPolicy.INHERIT)
    fun submit(target: AssistantToolPolicy) {
        if (saving || conflict) return
        saving = true
        failed = false
        scope.launch {
            val saved = try {
                when (val result = resultOf { onSave(expected, target) }) {
                    is Result.Success -> result.data
                    is Result.Error -> {
                        Logger.w("AssistantToolPolicy", "Could not save assistant policy", result.throwable)
                        false
                    }
                }
            } finally {
                saving = false
            }
            if (saved) onDismiss() else failed = true
        }
    }
    MuseDialog(
        title = title,
        onDismissRequest = { if (!saving) onDismiss() },
        onDismiss = { if (!saving) onDismiss() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = canSave,
        onConfirm = {
            if (canSave) submit(choice)
        },
        content = {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                if (conflict) {
                    Text(
                        text = stringResource(R.string.hana_policy_conflict),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (globalUnreadable) {
                    Text(
                        text = stringResource(R.string.tools_policy_unreadable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (globalDenied) {
                    Text(
                        text = stringResource(R.string.hana_policy_effective_global_deny),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (!available) {
                    Text(
                        text = stringResource(R.string.hana_policy_assistant_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (identity != title) {
                    Text(
                        text = identity,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(R.string.hana_policy_saved_current, assistantPolicyLabel(current)),
                    style = MaterialTheme.typography.labelLarge,
                )
                options.forEach { option ->
                    Ui106PermissionsChoice(
                        title = assistantPolicyLabel(option),
                        selected = option == choice,
                        detail = stringResource(option.detailRes),
                        onClick = {
                            if (!saving && !conflict) {
                                choice = option
                                failed = false
                            }
                        },
                    )
                }
                if (!conflict && !globalUnreadable && !globalDenied) {
                    val summary = when (choice) {
                        AssistantToolPolicy.INHERIT -> globalPolicy?.let {
                            stringResource(R.string.hana_policy_source_global, stringResource(it.globalLabelRes))
                        } ?: stringResource(R.string.hana_policy_source_default)
                        AssistantToolPolicy.ASK -> stringResource(R.string.hana_policy_effective_assistant_ask)
                        AssistantToolPolicy.DENY -> stringResource(R.string.hana_policy_effective_assistant_deny)
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (current != AssistantToolPolicy.INHERIT) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.hana_policy_undo_assistant),
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = true,
                        enabled = !saving && !conflict,
                        onClick = { submit(AssistantToolPolicy.INHERIT) },
                    )
                }
                Text(
                    text = stringResource(R.string.hana_policy_runtime_timing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (failed) {
                    Text(
                        text = stringResource(R.string.tools_policy_save_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    )
}

@Composable
private fun assistantPolicyLabel(policy: AssistantToolPolicy): String = stringResource(
    when (policy) {
        AssistantToolPolicy.INHERIT -> R.string.hana_policy_assistant_inherit
        AssistantToolPolicy.ASK -> R.string.ui107_toolpolicy_ask
        AssistantToolPolicy.DENY -> R.string.ui107_toolpolicy_deny
    },
)

private val AssistantToolPolicy.detailRes: Int
    get() = when (this) {
        AssistantToolPolicy.INHERIT -> R.string.ui107_toolpolicy_allow_detail
        AssistantToolPolicy.ASK -> R.string.tools_settings_policy_ask_desc
        AssistantToolPolicy.DENY -> R.string.tools_settings_policy_always_deny_desc
    }

@Composable
private fun effectiveSourceText(
    assistantPolicy: AssistantToolPolicy,
    globalPolicy: ToolApprovalPolicy?,
    globalUnreadable: Boolean,
): String = when {
    globalUnreadable -> stringResource(R.string.tools_policy_unreadable)
    globalPolicy == ToolApprovalPolicy.ALWAYS_DENY -> stringResource(R.string.hana_policy_effective_global_deny)
    assistantPolicy == AssistantToolPolicy.DENY -> stringResource(R.string.hana_policy_effective_assistant_deny)
    assistantPolicy == AssistantToolPolicy.ASK -> stringResource(R.string.hana_policy_effective_assistant_ask)
    globalPolicy != null -> stringResource(R.string.hana_policy_source_global, stringResource(globalPolicy.globalLabelRes))
    else -> stringResource(R.string.hana_policy_effective_default)
}

private val ToolApprovalPolicy?.globalLabelRes: Int
    get() = when (this) {
        null -> R.string.tools_policy_inherit
        ToolApprovalPolicy.ALWAYS_ALLOW -> R.string.tools_settings_policy_always_allow
        ToolApprovalPolicy.AUTO_REVIEW -> R.string.tools_settings_policy_auto_review
        ToolApprovalPolicy.ASK_EVERY_TIME -> R.string.tools_settings_policy_ask
        ToolApprovalPolicy.ALWAYS_DENY -> R.string.tools_settings_policy_always_deny
    }
