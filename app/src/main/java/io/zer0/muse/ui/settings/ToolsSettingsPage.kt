package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.screen.ToolCatalogEntry
import io.zer0.muse.ui.screen.filterTools
import io.zer0.muse.ui.screen.rememberToolCatalog
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun ToolsSettingsPage(onBack: () -> Unit, toolRegistry: ToolRegistry = koinInject()) {
    val settings: io.zer0.muse.data.SettingsRepository = koinInject()
    val toolConfigStore: ToolConfigStore = koinInject()
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current
    val focusManager = LocalFocusManager.current
    // 全局默认审批策略（从聊天页归位到工具页）
    val permissionMode by settings.defaultSessionPermissionModeFlow
        .collectAsStateWithLifecycle(initialValue = SessionPermissionMode.ASK)

    val tools = rememberToolCatalog(toolRegistry)
    val policies by toolConfigStore.policiesFlow.collectAsStateWithLifecycle(initialValue = null)
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val grouped = remember(searchQuery, tools) {
        tools.filterTools(searchQuery).groupBy { it.tool.riskLevel }.toSortedMap(compareBy { it.ordinal })
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.tools_settings_title),
        onBack = onBack,
        itemSpacing = MuseSpacing.sm,
    ) {
        // ── 全局默认审批策略 ──
        // 单个工具的覆盖在下方列表里；这里管的是默认值。
        item {
            CardGroup(title = { Text(stringResource(R.string.settings_chat_tool_approval_section)) }) {
                content(key = "tool_approval_mode") {
                    val modeOptions =
                        listOf(
                            stringResource(R.string.settings_chat_tool_approval_trusted),
                            stringResource(R.string.settings_chat_tool_approval_ask),
                            stringResource(R.string.settings_chat_tool_approval_strict),
                        )
                    val modeIndex =
                        when (permissionMode) {
                            SessionPermissionMode.TRUSTED -> 0
                            SessionPermissionMode.ASK -> 1
                            SessionPermissionMode.STRICT -> 2
                        }
                    SettingsSegmentedRow(
                        icon = MuseIcons.shieldCheck,
                        title = stringResource(R.string.settings_chat_tool_approval_title),
                        options = modeOptions,
                        selectedIndex = modeIndex,
                        onSelectedChange = { idx ->
                            val newMode =
                                when (idx) {
                                    0 -> SessionPermissionMode.TRUSTED
                                    2 -> SessionPermissionMode.STRICT
                                    else -> SessionPermissionMode.ASK
                                }
                            scope.launch { settings.setDefaultSessionPermissionMode(newMode) }
                        },
                    )
                }
                content(key = "tool_approval_desc") {
                    // 当前模式说明（动态显示）
                    val modeDescRes =
                        when (permissionMode) {
                            SessionPermissionMode.TRUSTED -> R.string.settings_chat_tool_approval_trusted_desc
                            SessionPermissionMode.ASK -> R.string.settings_chat_tool_approval_ask_desc
                            SessionPermissionMode.STRICT -> R.string.settings_chat_tool_approval_strict_desc
                        }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        Icon(
                            imageVector = MuseIcons.lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                        Text(
                            text = stringResource(modeDescRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // ── 顶部搜索框 ────────────────────────────────────────────────
        item(key = "search") {
            MuseSearchField(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.tools_settings_search_hint),
                onSearch = { focusManager.clearFocus() },
            )
        }

        val configured = policies
        if (configured != null && searchQuery.isBlank() && tools.isNotEmpty()) {
            item(key = "policy_summary") {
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
                )
            }
        }
        when {
            configured == null -> item(key = "policy_loading") { MuseLoadingState() }
            grouped.isEmpty() -> item(key = "no_matching_tools") {
                MuseEmptyState(title = stringResource(R.string.tools_settings_empty))
            }
            else -> grouped.forEach { (riskLevel, toolsInGroup) ->
                item(key = "policy_section:$riskLevel") {
                    Text(
                        text = stringResource(riskLevelSectionTitle(riskLevel)),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = MuseSpacing.md),
                    )
                }
                items(toolsInGroup, key = { "policy_tool:${it.tool.name}" }) { entry ->
                    CardGroup {
                        content {
                            ToolPolicyRow(entry, configured[entry.tool.name]) { newPolicy ->
                                scope.launch {
                                    val name = entry.tool.name
                                    if (toolRegistry.findCatalogTool(name) == null) {
                                        MuseToast.show(localizedResources.getString(R.string.tools_catalog_unavailable))
                                        return@launch
                                    }
                                    resultOf { toolConfigStore.setPolicy(name, newPolicy) }.onError { _, error ->
                                        Logger.w("ToolsSettings", "Could not save tool policy", error)
                                        MuseToast.show(localizedResources.getString(R.string.tools_policy_save_failed))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (searchQuery.isBlank()) item(key = "footer") {
            // v1.0.52: 语义状态色,深色模式自动切亮档
            val statusColors = MaterialTheme.statusColors
            CardGroup(title = { Text(stringResource(R.string.tools_settings_footer_section)) }) {
                content(key = "policy_allow") {
                    PolicyExplanationRow(
                        icon = MuseIcons.check,
                        iconTint = statusColors.success,
                        title = stringResource(R.string.tools_settings_policy_always_allow),
                        description = stringResource(R.string.tools_settings_policy_always_allow_desc),
                    )
                }
                content(key = "policy_auto_review") {
                    PolicyExplanationRow(
                        icon = MuseIcons.sparkle,
                        iconTint = MaterialTheme.colorScheme.primary,
                        title = stringResource(R.string.tools_settings_policy_auto_review),
                        description = stringResource(R.string.tools_settings_policy_auto_review_desc),
                    )
                }
                content(key = "policy_ask") {
                    PolicyExplanationRow(
                        icon = MuseIcons.help,
                        iconTint = statusColors.warning,
                        title = stringResource(R.string.tools_settings_policy_ask),
                        description = stringResource(R.string.tools_settings_policy_ask_desc),
                    )
                }
                content(key = "policy_deny") {
                    PolicyExplanationRow(
                        icon = MuseIcons.ban,
                        iconTint = statusColors.error,
                        title = stringResource(R.string.tools_settings_policy_always_deny),
                        description = stringResource(R.string.tools_settings_policy_always_deny_desc),
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolPolicyRow(
    entry: ToolCatalogEntry,
    currentPolicy: ToolApprovalPolicy?,
    onPolicyChange: (ToolApprovalPolicy?) -> Unit,
) {
    val statusColors = MaterialTheme.statusColors
    val (icon, iconTint) = when (entry.tool.riskLevel) {
        ToolRiskLevel.SAFE -> MuseIcons.shieldCheck to statusColors.success
        ToolRiskLevel.NORMAL -> MuseIcons.wrench to statusColors.warning
        ToolRiskLevel.HIGH -> MuseIcons.alertTriangle to statusColors.error
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(MuseIconSizes.iconMedium))
            Text(entry.title, style = MaterialTheme.typography.bodyLargeStrong)
        }
        val summary = entry.source ?: entry.description
        if (summary.isNotBlank()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
        MuseDropdown(
            value = currentPolicy?.name.orEmpty(),
            onValueChange = { key -> onPolicyChange(ToolApprovalPolicy.entries.firstOrNull { it.name == key }) },
            label = stringResource(R.string.tools_settings_title),
            options = listOf(
                "" to stringResource(R.string.tools_policy_inherit),
                ToolApprovalPolicy.ALWAYS_ALLOW.name to stringResource(R.string.tools_settings_policy_always_allow),
                ToolApprovalPolicy.AUTO_REVIEW.name to stringResource(R.string.tools_settings_policy_auto_review),
                ToolApprovalPolicy.ASK_EVERY_TIME.name to stringResource(R.string.tools_settings_policy_ask),
                ToolApprovalPolicy.ALWAYS_DENY.name to stringResource(R.string.tools_settings_policy_always_deny),
            ),
        )
    }
}

/**
 * 策略说明行 — 图标 + 标题 + 描述(底部说明卡片用)。
 */
@Composable
private fun PolicyExplanationRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    title: String,
    description: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLargeStrong,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 把风险等级映射为分组标题资源 ID。 */
private fun riskLevelSectionTitle(level: ToolRiskLevel): Int = when (level) {
    ToolRiskLevel.SAFE -> R.string.tools_settings_section_safe
    ToolRiskLevel.NORMAL -> R.string.tools_settings_section_normal
    ToolRiskLevel.HIGH -> R.string.tools_settings_section_high
}
