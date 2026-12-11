package io.zer0.muse.ui.screen

import io.zer0.muse.ui.theme.bodyMediumEmphasis
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.titleSmallStrong
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginManifest
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.chat.ToolCallVisuals
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.ui.theme.tiny
import org.koin.compose.koinInject

@Composable
fun ToolsScreen(
    onBack: () -> Unit,
    onOpenMediaStudio: (() -> Unit)? = null,
    onOpenArtifactCenter: (() -> Unit)? = null,
    onOpenApprovals: (() -> Unit)? = null,
    onOpenMcp: ((String) -> Unit)? = null,
    toolRegistry: ToolRegistry = koinInject(),
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val tools = rememberToolCatalog(toolRegistry)
    var query by rememberSaveable { mutableStateOf("") }
    var selectedName by rememberSaveable { mutableStateOf<String?>(null) }
    val grouped = remember(tools, query) {
        tools.filterTools(query).groupBy { it.tool.category }.toSortedMap()
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.tools_screen_title),
        onBack = onBack,
        itemSpacing = MuseSpacing.sm,
    ) {
        item(key = "catalog_search") {
            MuseSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.tools_settings_search_hint),
                onSearch = { focusManager.clearFocus() },
            )
        }
        if (query.isBlank()) {
            item(key = "quick_tasks") {
                CardGroup {
                    onOpenApprovals?.let { open ->
                        navigationItem(
                            key = "tool_approvals",
                            title = stringResource(R.string.tools_settings_title),
                            onClick = open,
                        )
                    }
                    navigationItem(
                        key = "quick_task_inbox",
                        title = stringResource(R.string.quick_task_inbox_title),
                        onClick = { io.zer0.muse.quicktask.QuickTaskActivity.openInbox(context) },
                    )
                    navigationItem(
                        key = "quick_tasks",
                        title = stringResource(R.string.quick_task_title),
                        onClick = { io.zer0.muse.quicktask.QuickTaskActivity.open(context) },
                    )
                }
            }
            if (onOpenMediaStudio != null || onOpenArtifactCenter != null) {
                item(key = "tools_media_studio") {
                    Box(museAnimateItem()) {
                        CardGroup(
                            title = { Text(text = stringResource(R.string.media_studio_title)) },
                        ) {
                            if (onOpenMediaStudio != null) {
                                navigationItem(
                                    key = "open_media_studio",
                                    title = stringResource(R.string.media_studio_title),
                                    subtitle = stringResource(R.string.media_studio_tools_subtitle),
                                    leadingContent = {
                                        Icon(
                                            imageVector = MuseIcons.wand,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                                        )
                                    },
                                    onClick = onOpenMediaStudio,
                                )
                            }
                            if (onOpenArtifactCenter != null) {
                                navigationItem(
                                    key = "open_artifact_center",
                                    title = stringResource(R.string.artifact_center_title),
                                    subtitle = stringResource(R.string.artifact_center_subtitle),
                                    leadingContent = {
                                        Icon(
                                            imageVector = MuseIcons.fileText,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                                        )
                                    },
                                    onClick = onOpenArtifactCenter,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (grouped.isEmpty()) {
            item(key = "tools_empty") {
                MuseEmptyState(
                    title = stringResource(if (query.isBlank()) R.string.tools_empty_title else R.string.tools_settings_empty),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        grouped.forEach { (category, entries) ->
            item(key = "catalog_section:$category") {
                Text(
                    text = entries.first().category,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = MuseSpacing.md, start = MuseSpacing.xs),
                )
            }
            items(entries, key = { "catalog_tool:${it.tool.name}" }) { entry ->
                CardGroup {
                    toolRow(entry) {
                        focusManager.clearFocus()
                        selectedName = entry.tool.name
                    }
                }
            }
        }

        if (query.isBlank()) item(key = "plugins_group") {
            Box(museAnimateItem()) {
                CardGroup(
                    title = {
                        Text(text = stringResource(R.string.tools_plugins_section))
                    },
                ) {
                    PluginManifest.BUILT_IN.forEach { plugin ->
                        pluginRow(plugin = plugin)
                    }
                }
            }
        }
    }

    selectedName?.let { name ->
        CatalogToolDialog(
            registry = toolRegistry,
            name = name,
            onDismiss = { selectedName = null },
            onOpenMcp = onOpenMcp,
        )
    }
}

private fun CardGroupScope.toolRow(entry: ToolCatalogEntry, onClick: () -> Unit) {
    item(
        key = entry.tool.name,
        onClick = onClick,
        leadingContent = {
            Icon(
                imageVector = ToolCallVisuals.iconFor(entry.tool.name),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        },
        headlineContent = {
            Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            val summary = entry.source ?: entry.description
            if (summary.isNotBlank()) Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = {
            if (entry.tool.riskLevel == ToolRiskLevel.HIGH) RiskBadge(entry.tool.riskLevel)
            else Icon(MuseIcons.chevronRight, null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        },
    )
}

/**
 * 风险等级徽章 — 颜色:SAFE 绿 / NORMAL 橙 / HIGH 红,软胶囊样式。
 */
@Composable
private fun RiskBadge(level: ToolRiskLevel) {
    // v1.0.52: 风险色接入语义状态色,深色模式自动切换亮档保证对比度
    val statusColors = MaterialTheme.statusColors
    val (label, color) = when (level) {
        ToolRiskLevel.SAFE -> stringResource(R.string.tools_risk_safe) to statusColors.success
        ToolRiskLevel.NORMAL -> stringResource(R.string.tools_risk_normal) to statusColors.warning
        ToolRiskLevel.HIGH -> stringResource(R.string.tools_risk_high) to statusColors.error
    }
    Surface(
        shape = MuseShapes.pill,
        color = color.copy(alpha = MuseAlpha.statusTint),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmallStrong,
            color = color,
            modifier = Modifier.padding(horizontal = MuseSpacing.mdTight, vertical = MuseSpacing.xs),
        )
    }
}

/**
 * 工具详情弹窗 — 展示参数 Schema + 风险等级 + 安全说明。
 */
@Composable
internal fun CatalogToolDialog(
    registry: ToolRegistry,
    name: String,
    onDismiss: () -> Unit,
    onOpenMcp: ((String) -> Unit)? = null,
) {
    val revision by registry.revision.collectAsStateWithLifecycle()
    val current = remember(registry, name, revision) { registry.findCatalogTool(name) }
    if (current == null) {
        MuseDialog(
            title = stringResource(R.string.tools_catalog_unavailable),
            onDismissRequest = onDismiss,
            content = {},
            dismissText = null,
            confirmText = stringResource(R.string.common_close),
            onConfirm = onDismiss,
        )
        return
    }
    val entry = current.catalogEntry(LocalResources.current, rememberToolServerNames())
    val serverId = entry.configuredServerId
    ToolDetailDialog(
        entry = entry,
        onDismiss = onDismiss,
        onOpenServer = if (serverId != null && onOpenMcp != null) {
            {
                onDismiss()
                onOpenMcp(serverId)
            }
        } else null,
    )
}

@Composable
private fun ToolDetailDialog(entry: ToolCatalogEntry, onDismiss: () -> Unit, onOpenServer: (() -> Unit)?) {
    val tool = entry.tool
    MuseDialog(
        onDismissRequest = onDismiss,
        title = entry.title,
        // v1.0.86: 只留"关闭"一个按钮 — 工具详情是只读展示,
        // "取消"与"关闭"语义重复(脱裤子放屁),去掉默认的取消按钮。
        dismissText = null,
        content = {
            // v1.0.7 修复崩溃:MuseDialog 的 content 区已自带 verticalScroll(heightIn(max=420dp)),
            // 此处再嵌套 verticalScroll 会导致"Vertically scrollable component was measured
            // with an infinity maximum height constraints"崩溃。去掉内层 verticalScroll。
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                entry.source?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                if (entry.title != tool.name) {
                    SelectionContainer {
                        Text(
                            text = tool.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = MuseMonoFontFamily,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(MuseSpacing.xs))
                }
                if (entry.description.isNotBlank()) {
                    Text(
                        text = entry.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(MuseSpacing.md))
                }

                // 元信息行:分类 + 风险等级
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.tools_detail_category_label, entry.category),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        // LAYOUT-01: Row 内文本取宽 + 限行，防放大字号下逐字换行
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RiskBadge(level = tool.riskLevel)
                }
                Spacer(Modifier.height(MuseSpacing.lg))

                // 参数 Schema
                if (tool.parameters.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.tools_detail_params),
                        style = MaterialTheme.typography.titleSmallStrong,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(MuseSpacing.sm))
                    tool.parameters.forEach { (paramName, paramDesc) ->
                        val required = paramName in tool.required
                        val type = tool.parameterTypes[paramName] ?: "string"
                        ParamRow(
                            name = paramName,
                            type = type,
                            required = required,
                            description = paramDesc,
                        )
                        Spacer(Modifier.height(MuseSpacing.smTight))
                    }
                }

                // execute_javascript 专属安全说明
                if (tool.name == "execute_javascript") {
                    Spacer(Modifier.height(MuseSpacing.md))
                    Surface(
                        shape = MuseShapes.small,
                        color = MaterialTheme.colorScheme.errorContainer.copy(
                            alpha = MuseAlpha.statusTint,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(MusePaddings.itemGap)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = MuseIcons.code,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                                )
                                Spacer(Modifier.size(MuseSpacing.smTight))
                                Text(
                                    text = stringResource(R.string.tools_detail_sandbox_title),
                                    style = MaterialTheme.typography.labelMediumStrong,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Spacer(Modifier.height(MuseSpacing.smTight))
                            Text(
                                text = stringResource(R.string.tools_detail_sandbox_content),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (onOpenServer != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.mcp_settings_action),
                        onClick = onOpenServer,
                        variant = IosCapsuleButtonVariant.Secondary,
                        modifier = Modifier.padding(top = MuseSpacing.md),
                    )
                }
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
    )
}

/**
 * 参数行 — 名称(等宽)+ 类型 + 必填标记 + 描述。
 */
@Composable
private fun ParamRow(name: String, type: String, required: Boolean, description: String) {
    Surface(
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(
            alpha = MuseAlpha.mutedSurface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(MusePaddings.auxGap)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMediumEmphasis,
                    fontFamily = MuseMonoFontFamily,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.size(MuseSpacing.sm))
                Surface(
                    shape = MuseShapes.tiny,
                    color = MaterialTheme.colorScheme.primary.copy(
                        alpha = MuseAlpha.statusTint,
                    ),
                ) {
                    Text(
                        text = type,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(
                            horizontal = MuseSpacing.smTight,
                            vertical = MuseSpacing.xxs,
                        ),
                    )
                }
                if (required) {
                    Spacer(Modifier.size(MuseSpacing.smTight))
                    Surface(
                        shape = MuseShapes.tiny,
                        color = MaterialTheme.colorScheme.error.copy(
                            alpha = MuseAlpha.statusTint,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.tools_param_required),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(
                                horizontal = MuseSpacing.smTight,
                                vertical = MuseSpacing.xxs,
                            ),
                        )
                    }
                }
            }
            if (description.isNotBlank()) {
                Spacer(Modifier.height(MuseSpacing.xs))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * v1.0.4 (P3-6): 内置插件行 — 展示 PluginManifest 的 name/description/trust/capabilities。
 *
 * 只读展示(不带开关):插件的实际启用由代码内部决定,这里仅向用户透出能力边界。
 * trust=full-access 用红色徽章高亮,sandboxed 用中性色,让用户一眼识别高风险插件。
 */
private fun CardGroupScope.pluginRow(plugin: PluginManifest) {
    item(key = plugin.id) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.puzzle,
                contentDescription = null,
                tint = if (plugin.trust == "full-access") {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Spacer(Modifier.size(MuseSpacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = plugin.name,
                    style = MaterialTheme.typography.bodyLargeStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (plugin.description.isNotEmpty()) {
                    Text(
                        text = plugin.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                // 能力 + 激活事件小字
                val permissionsLabel = stringResource(R.string.tools_permissions_label)
                val activationLabel = stringResource(R.string.tools_activation_label)
                val capsText = buildString {
                    if (plugin.capabilities.isNotEmpty()) {
                        append(permissionsLabel)
                        append(plugin.capabilities.joinToString(", "))
                    }
                    if (plugin.activationEvents.isNotEmpty() && plugin.activationEvents != listOf("onStartup")) {
                        if (isNotEmpty()) append(" · ")
                        append(activationLabel)
                        append(plugin.activationEvents.joinToString(", "))
                    }
                }
                if (capsText.isNotEmpty()) {
                    Text(
                        text = capsText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MuseMonoFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = MuseSpacing.xxs),
                    )
                }
            }
            // trust 徽章
            Surface(
                color = if (plugin.trust == "full-access") {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                shape = MuseShapes.small,
                modifier = Modifier.padding(start = MuseSpacing.sm),
            ) {
                Text(
                    text = plugin.trust,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (plugin.trust == "full-access") {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    modifier = Modifier.padding(
                        horizontal = MuseSpacing.sm,
                        vertical = MuseSpacing.xxs,
                    ),
                )
            }
        }
    }
}
