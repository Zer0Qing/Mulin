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
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolSchemaRules
import io.zer0.muse.tools.assistantToolPolicyOf
import io.zer0.muse.ui.common.feedback.MuseDialog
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
    val catalog = rememberToolCatalog(registry)
    val criteria = remember(assistant.toolIdsJson, assistant.mcpServerIdsJson) { ToolSchemaRules.criteriaFor(assistant) }
    val generation = remember(assistant.id, assistant.createdAt) { ProcessWriteGate.generation }
    var query by rememberSaveable(assistant.id) { mutableStateOf("") }
    var activeTool by rememberSaveable(assistant.id) { mutableStateOf<String?>(null) }
    activeTool?.let { name ->
        val entry = catalog.firstOrNull { it.tool.name == name }
        if (entry != null && configured != null && ToolConfigStore.UNREADABLE !in configured) {
            val current = assistantToolPolicyOf(configured, name)
            AssistantToolPolicyDialog(entry.title, current, onDismiss = { activeTool = null }) { expected, choice ->
                val matching = registry.findCatalogTool(name)
                if (matching == null || matching !== entry.tool) false
                else store.set(assistant, name, expected, choice, generation)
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
            when {
                configured == null -> MuseLoadingState()
                ToolConfigStore.UNREADABLE in configured -> MuseEmptyState(title = stringResource(R.string.tools_policy_unreadable))
                else -> {
                    MuseSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = stringResource(R.string.tools_settings_search_hint),
                        onSearch = { focus.clearFocus() },
                    )
                    val visible = catalog.filterTools(query).filter {
                        ToolSchemaRules.localSelected(it.tool.name, criteria) || it.tool.name in configured
                    }
                    if (visible.isEmpty()) {
                        MuseEmptyState(title = stringResource(R.string.tools_settings_empty))
                    } else {
                        LazyColumn(contentPadding = PaddingValues(bottom = MuseSpacing.lg)) {
                            items(visible, key = { it.tool.name }) { entry ->
                                MuseListItem(
                                    minHeight = MusePaddings.touchTarget,
                                    headlineContent = { Text(entry.title) },
                                    supportingContent = {
                                        Text(stringResource(assistantToolPolicyOf(configured, entry.tool.name).titleRes))
                                    },
                                    trailingContent = { ChevronRight() },
                                    onClick = {
                                        focus.clearFocus()
                                        activeTool = entry.tool.name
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
    current: AssistantToolPolicy,
    onDismiss: () -> Unit,
    onSave: suspend (AssistantToolPolicy, AssistantToolPolicy) -> Boolean,
) {
    var expected by rememberSaveable(title) { mutableStateOf(current) }
    var choice by rememberSaveable(title) { mutableStateOf(current) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    MuseDialog(
        title = title,
        onDismissRequest = { if (!saving) onDismiss() },
        onDismiss = { if (!saving) onDismiss() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && current == expected && choice != expected,
        onConfirm = {
            saving = true
            failed = false
            scope.launch {
                when (val result = resultOf { onSave(expected, choice) }) {
                    is Result.Success -> if (result.data) onDismiss() else failed = true
                    is Result.Error -> {
                        Logger.w("AssistantToolPolicy", "Could not save assistant policy", result.throwable)
                        failed = true
                    }
                }
                saving = false
            }
        },
        content = {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                AssistantToolPolicy.entries.forEach { option ->
                    Ui106PermissionsChoice(
                        title = stringResource(option.titleRes),
                        selected = option == choice,
                        detail = if (option == AssistantToolPolicy.INHERIT) stringResource(R.string.ui107_toolpolicy_allow_detail) else null,
                        onClick = {
                            if (!saving) {
                                expected = current
                                choice = option
                                failed = false
                            }
                        },
                    )
                }
                if (failed || current != expected) {
                    Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}

private val AssistantToolPolicy.titleRes: Int
    get() = when (this) {
        AssistantToolPolicy.INHERIT -> R.string.ui107_toolpolicy_inherit
        AssistantToolPolicy.ASK -> R.string.ui107_toolpolicy_ask
        AssistantToolPolicy.DENY -> R.string.ui107_toolpolicy_deny
    }
