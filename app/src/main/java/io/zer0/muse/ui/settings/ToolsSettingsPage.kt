package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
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
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.museDividerStartIndent
import io.zer0.muse.ui.screen.ToolCatalogEntry
import io.zer0.muse.ui.screen.filterTools
import io.zer0.muse.ui.screen.rememberToolCatalog
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private enum class Ui106ToolPanel { DEFAULT, RISK, TOOL }

@Composable
fun ToolsSettingsPage(
    onBack: () -> Unit,
    toolRegistry: ToolRegistry = koinInject(),
    initialToolName: String? = null,
) {
    val settings: SettingsRepository = koinInject()
    val toolConfigStore: ToolConfigStore = koinInject()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val permissionMode by settings.defaultSessionPermissionModeFlow
        .collectAsStateWithLifecycle(initialValue = SessionPermissionMode.ASK)
    val tools = rememberToolCatalog(toolRegistry)
    val policies by toolConfigStore.policiesFlow.collectAsStateWithLifecycle(initialValue = null)
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var risk by rememberSaveable { mutableStateOf<ToolRiskLevel?>(null) }
    var panel by rememberSaveable(initialToolName) {
        mutableStateOf(if (initialToolName == null) null else Ui106ToolPanel.TOOL)
    }
    var selectedName by rememberSaveable(initialToolName) { mutableStateOf(initialToolName) }
    var saving by remember { mutableStateOf(false) }
    val grouped = remember(searchQuery, tools, risk) {
        tools.filterTools(searchQuery)
            .filter { risk == null || it.tool.riskLevel == risk }
            .groupBy { it.tool.riskLevel }
            .toSortedMap(compareBy { it.ordinal })
    }
    val configured = policies
    val unreadable = configured?.containsKey(ToolConfigStore.UNREADABLE) == true
    val saveError = stringResource(R.string.tools_policy_save_failed)
    val missingTool = stringResource(R.string.tools_catalog_unavailable)
    fun closePanel() {
        if (!saving) {
            panel = null
            selectedName = null
        }
    }
    fun openPanel(next: Ui106ToolPanel) {
        focus.clearFocus()
        panel = next
    }
    fun savePolicy(save: suspend () -> Unit) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                resultOf { save() }
                    .onSuccess {
                        panel = null
                        selectedName = null
                    }
                    .onError { _, error ->
                        Logger.w("ToolsSettings", "Could not save tool approval settings", error)
                        MuseToast.show(saveError)
                    }
            } finally {
                saving = false
            }
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.tools_settings_title),
        onBack = onBack,
        itemSpacing = MuseSpacing.sm,
    ) {
        item(key = "tool_approval_mode") {
            CardGroup {
                item(
                    leadingContent = { Icon(MuseIcons.shieldCheck, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.ui106_permissions_default_policy)) },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            Text(stringResource(permissionMode.titleRes))
                            Text(
                                text = stringResource(permissionMode.scopeRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingContent = { Icon(MuseIcons.chevronRight, contentDescription = null) },
                    onClick = { openPanel(Ui106ToolPanel.DEFAULT) },
                )
            }
        }
        item(key = "search") {
            MuseSearchField(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.tools_settings_search_hint),
                onSearch = { focus.clearFocus() },
            )
        }
        item(key = "policy_risk") {
            Ui106PermissionsAction(
                title = risk?.let { stringResource(it.titleRes) } ?: stringResource(R.string.ui106_permissions_all_risks),
                icon = MuseIcons.chevronDown,
                onClick = { openPanel(Ui106ToolPanel.RISK) },
            )
        }
        when {
            unreadable -> item(key = "policy_unreadable") {
                Ui106PermissionsStatus(stringResource(R.string.tools_policy_unreadable), hasError = true)
            }
            configured == null -> item(key = "policy_loading") { MuseLoadingState() }
            grouped.isEmpty() -> item(key = "no_matching_tools") {
                MuseEmptyState(title = stringResource(R.string.tools_settings_empty))
                if (searchQuery.isNotEmpty() || risk != null) {
                    Ui106PermissionsAction(stringResource(R.string.ux89_notify_reset_filters), MuseIcons.x) {
                        searchQuery = ""
                        risk = null
                    }
                }
            }
            else -> grouped.forEach { (level, entries) ->
                item(key = "policy_section:$level") {
                    Column(Modifier.padding(top = MuseSpacing.sm)) {
                        Ui106PermissionsHeading(stringResource(level.titleRes))
                    }
                }
                itemsIndexed(entries, key = { _, entry -> "policy_tool:${entry.tool.name}" }) { index, entry ->
                    Ui106ToolPolicyRow(entry, configured[entry.tool.name]) {
                        selectedName = entry.tool.name
                        openPanel(Ui106ToolPanel.TOOL)
                    }
                    if (index < entries.lastIndex) MuseDivider(startIndent = museDividerStartIndent(hasLeading = false))
                }
            }
        }
    }

    when (panel) {
        Ui106ToolPanel.DEFAULT -> MuseDialog(
            title = stringResource(R.string.ui106_permissions_default_policy),
            onDismissRequest = ::closePanel,
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    if (saving) {
                        MuseLoadingState()
                    } else {
                        listOf(SessionPermissionMode.TRUSTED, SessionPermissionMode.ASK, SessionPermissionMode.STRICT).forEach { mode ->
                            Ui106PermissionsChoice(
                                title = stringResource(mode.titleRes),
                                selected = mode == permissionMode,
                                detail = stringResource(mode.defaultRuleRes),
                                onClick = {
                                    if (mode == permissionMode) closePanel()
                                    else savePolicy { settings.setDefaultSessionPermissionMode(mode) }
                                },
                            )
                        }
                        Text(
                            text = stringResource(permissionMode.scopeRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MuseSpacing.sm),
                        )
                        Text(
                            text = stringResource(R.string.hana_policy_default_mode_timing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MuseSpacing.sm),
                        )
                        if (!unreadable && configured != null && tools.isNotEmpty()) {
                            val counts = tools.groupingBy { configured[it.tool.name] }.eachCount()
                            Text(
                                text = stringResource(
                                    R.string.tools_policy_counts,
                                    tools.size,
                                    counts[null] ?: 0,
                                    counts[ToolApprovalPolicy.ALWAYS_ALLOW] ?: 0,
                                    counts[ToolApprovalPolicy.AUTO_REVIEW] ?: 0,
                                    counts[ToolApprovalPolicy.ASK_EVERY_TIME] ?: 0,
                                    counts[ToolApprovalPolicy.ALWAYS_DENY] ?: 0,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(MusePaddings.cardInner),
                            )
                        }
                    }
                }
            },
        )
        Ui106ToolPanel.RISK -> MuseDialog(
            title = stringResource(R.string.ui106_permissions_all_risks),
            onDismissRequest = ::closePanel,
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    (listOf(null) + ToolRiskLevel.entries).forEach { level ->
                        Ui106PermissionsChoice(
                            title = stringResource(level?.titleRes ?: R.string.common_all),
                            selected = risk == level,
                            onClick = {
                                risk = level
                                closePanel()
                            },
                        )
                    }
                }
            },
        )
        Ui106ToolPanel.TOOL -> {
            val entry = tools.firstOrNull { it.tool.name == selectedName }
            MuseDialog(
                title = entry?.title ?: stringResource(R.string.tools_settings_title),
                onDismissRequest = ::closePanel,
                content = {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        when {
                            entry == null -> Text(missingTool)
                            unreadable -> Text(stringResource(R.string.tools_policy_unreadable))
                            saving || configured == null -> MuseLoadingState()
                            else -> {
                                if (initialToolName != null) {
                                    Text(
                                        stringResource(R.string.ui106_assistant_global_permissions),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                                Text(stringResource(entry.tool.riskLevel.titleRes), style = MaterialTheme.typography.labelLarge)
                                if (entry.description.isNotBlank()) Text(entry.description, style = MaterialTheme.typography.bodyMedium)
                                val policy = configured[entry.tool.name]
                                val identity = entry.source?.takeIf { it.isNotBlank() } ?: entry.tool.name
                                if (identity != entry.title) {
                                    Text(
                                        text = identity,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (policy == null) {
                                        stringResource(R.string.hana_policy_source_default)
                                    } else {
                                        stringResource(
                                            R.string.hana_policy_source_global,
                                            stringResource(policy.titleRes),
                                        )
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = stringResource(policy.effectNoteRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Column(
                                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                                ) {
                                    (listOf(null) + ToolApprovalPolicy.entries).forEach { choice ->
                                        Ui106PermissionsChoice(
                                            title = stringResource(choice.titleRes),
                                            selected = choice == policy,
                                            detail = choice.descriptionRes?.let { stringResource(it) },
                                            onClick = {
                                                val name = entry.tool.name
                                                when {
                                                    toolRegistry.findCatalogTool(name) == null -> {
                                                        MuseToast.show(missingTool)
                                                        closePanel()
                                                    }
                                                    choice == policy -> closePanel()
                                                    else -> savePolicy { toolConfigStore.setPolicy(name, choice) }
                                                }
                                            },
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(R.string.hana_policy_runtime_timing),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (policy != null) {
                                    MuseCapsuleButton(
                                        text = stringResource(R.string.hana_policy_undo_global),
                                        variant = IosCapsuleButtonVariant.Secondary,
                                        fillWidth = true,
                                        enabled = !saving,
                                        onClick = {
                                            val name = entry.tool.name
                                            if (toolRegistry.findCatalogTool(name) == null) {
                                                MuseToast.show(missingTool)
                                                closePanel()
                                            } else {
                                                savePolicy { toolConfigStore.setPolicy(name, null) }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        }
        null -> Unit
    }
}

@Composable
private fun Ui106ToolPolicyRow(entry: ToolCatalogEntry, policy: ToolApprovalPolicy?, onClick: () -> Unit) {
    MuseListItem(
        minHeight = MusePaddings.touchTarget,
        settingsRow = true,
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
                Text(stringResource(policy.titleRes), style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = stringResource(policy.effectNoteRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingContent = { Icon(MuseIcons.chevronRight, contentDescription = null) },
        onClick = onClick,
    )
}

private val SessionPermissionMode.titleRes: Int
    get() = when (this) {
        SessionPermissionMode.TRUSTED -> R.string.settings_chat_tool_approval_trusted
        SessionPermissionMode.ASK -> R.string.settings_chat_tool_approval_ask
        SessionPermissionMode.STRICT -> R.string.settings_chat_tool_approval_strict
    }

private val SessionPermissionMode.defaultRuleRes: Int
    get() = when (this) {
        SessionPermissionMode.TRUSTED -> R.string.tools_settings_default_approval_trusted_rule
        SessionPermissionMode.ASK -> R.string.tools_settings_default_approval_ask_rule
        SessionPermissionMode.STRICT -> R.string.tools_settings_default_approval_strict_rule
    }

private val SessionPermissionMode.scopeRes: Int
    get() = when (this) {
        SessionPermissionMode.TRUSTED -> R.string.hana_policy_mode_trusted_scope
        SessionPermissionMode.ASK -> R.string.hana_policy_mode_ask_scope
        SessionPermissionMode.STRICT -> R.string.hana_policy_mode_strict_scope
    }

private val ToolApprovalPolicy?.titleRes: Int
    get() = when (this) {
        null -> R.string.tools_policy_inherit
        ToolApprovalPolicy.ALWAYS_ALLOW -> R.string.tools_settings_policy_always_allow
        ToolApprovalPolicy.AUTO_REVIEW -> R.string.tools_settings_policy_auto_review
        ToolApprovalPolicy.ASK_EVERY_TIME -> R.string.tools_settings_policy_ask
        ToolApprovalPolicy.ALWAYS_DENY -> R.string.tools_settings_policy_always_deny
    }

private val ToolApprovalPolicy?.descriptionRes: Int?
    get() = when (this) {
        null -> null
        ToolApprovalPolicy.ALWAYS_ALLOW -> R.string.tools_settings_policy_always_allow_desc
        ToolApprovalPolicy.AUTO_REVIEW -> R.string.tools_settings_policy_auto_review_desc
        ToolApprovalPolicy.ASK_EVERY_TIME -> R.string.tools_settings_policy_ask_desc
        ToolApprovalPolicy.ALWAYS_DENY -> R.string.tools_settings_policy_always_deny_desc
    }

private val ToolApprovalPolicy?.effectNoteRes: Int
    get() = when (this) {
        null -> R.string.hana_policy_effective_default
        ToolApprovalPolicy.ALWAYS_ALLOW -> R.string.hana_policy_global_policy_allow_note
        ToolApprovalPolicy.AUTO_REVIEW -> R.string.tools_settings_policy_auto_review_desc
        ToolApprovalPolicy.ASK_EVERY_TIME -> R.string.hana_policy_global_policy_ask_note
        ToolApprovalPolicy.ALWAYS_DENY -> R.string.hana_policy_global_policy_deny_note
    }

private val ToolRiskLevel.titleRes: Int
    get() = when (this) {
        ToolRiskLevel.SAFE -> R.string.tools_settings_section_safe
        ToolRiskLevel.NORMAL -> R.string.tools_settings_section_normal
        ToolRiskLevel.HIGH -> R.string.tools_settings_section_high
    }
