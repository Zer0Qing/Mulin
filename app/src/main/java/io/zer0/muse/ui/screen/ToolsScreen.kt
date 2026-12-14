package io.zer0.muse.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginManifest
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.tools.CodeExecutionTool
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyMediumEmphasis
import io.zer0.muse.ui.theme.labelMediumStrong
import org.koin.compose.koinInject

@Composable
fun ToolsScreen(
    onBack: () -> Unit,
    onOpenMediaStudio: (() -> Unit)? = null,
    onOpenArtifactCenter: (() -> Unit)? = null,
    onOpenApprovals: (() -> Unit)? = null,
    onOpenMcp: ((String) -> Unit)? = null,
    toolRegistry: ToolRegistry = koinInject(),
    onOpenKnowledge: (() -> Unit)? = null,
    onOpenAssistants: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val tools = rememberToolCatalog(toolRegistry)
    val pins = remember(context.applicationContext) {
        Ui106StoredIds(context.applicationContext, "resource_pins")
    }
    val recents = remember(context.applicationContext) {
        Ui106StoredIds(context.applicationContext, "recent_resources")
    }
    var query by rememberSaveable { mutableStateOf("") }
    var filterIndex by rememberSaveable { mutableStateOf(0) }
    var selectedName by rememberSaveable { mutableStateOf<String?>(null) }
    var catalogExpanded by rememberSaveable { mutableStateOf(false) }
    val groups = Ui106ToolsGroup.entries
    val filter = groups.getOrElse(filterIndex) { Ui106ToolsGroup.ALL }
    val resources = ui106ResourceLinks(
        onOpenInbox = { QuickTaskActivity.openInbox(context) },
        onOpenQuickTask = { QuickTaskActivity.open(context) },
        onOpenMediaStudio = onOpenMediaStudio,
        onOpenArtifactCenter = onOpenArtifactCenter,
        onOpenApprovals = onOpenApprovals,
        onOpenKnowledge = onOpenKnowledge,
        onOpenAssistants = onOpenAssistants,
    )
    val searching = query.isNotBlank()
    val resourceGroups = resources.directoryGroups(filter, query, pins.ids, recents.ids)
    val defaultView = filter == Ui106ToolsGroup.ALL && !searching
    val showBrowseRow = defaultView && (tools.isNotEmpty() || PluginManifest.BUILT_IN.isNotEmpty())
    val showCatalog = filter == Ui106ToolsGroup.EXTENSIONS ||
        (filter == Ui106ToolsGroup.ALL && (searching || catalogExpanded))
    val grouped = remember(tools, query, showCatalog) {
        if (showCatalog) tools.filterTools(query).groupBy { it.tool.category }.toSortedMap() else emptyMap()
    }
    val plugins = remember(query, showCatalog) {
        if (showCatalog) {
            PluginManifest.BUILT_IN.filter { ui106ResourceMatches(query, it.name, it.description, it.id) }
        } else {
            emptyList()
        }
    }

    fun clearSearchFocus() {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    fun openResource(link: Ui106ResourceLink) {
        clearSearchFocus()
        link.open()
        recents.promote(link.id)
    }

    BackHandler(enabled = selectedName == null && query.isNotEmpty()) {
        clearSearchFocus()
        query = ""
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.ui106_workspace_tools_title),
        onBack = onBack,
        itemSpacing = MuseElevation.none,
    ) {
        item(key = "catalog_search") {
            MuseSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.ui106_workspace_tools_search),
                onSearch = ::clearSearchFocus,
                modifier = Modifier.padding(bottom = MuseSpacing.xs),
            )
        }
        item(key = "catalog_filter") {
            MusePageTabs(
                tabs = groups.map { stringResource(it.label) },
                selectedIndex = filter.ordinal,
                onSelect = {
                    clearSearchFocus()
                    filterIndex = it
                },
            )
        }
        resourceGroups.forEach { (title, links) ->
            resourceGroup(title, links, pins.ids, pins::toggle, ::openResource)
        }
        if (showBrowseRow) {
            item(key = "catalog_browse") {
                CatalogBrowseRow(expanded = catalogExpanded, onToggle = { catalogExpanded = !catalogExpanded })
            }
        }
        catalogItems(grouped, plugins) { name ->
            clearSearchFocus()
            selectedName = name
        }
        if (!showBrowseRow && resourceGroups.isEmpty() && grouped.isEmpty() && plugins.isEmpty()) {
            item(key = "tools_empty") {
                MuseEmptyState(
                    title = stringResource(if (searching) R.string.tools_settings_empty else R.string.tools_empty_title),
                )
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

private fun LazyListScope.resourceGroup(
    @StringRes title: Int,
    links: List<Ui106ResourceLink>,
    pinnedIds: List<String>,
    onPin: (String) -> Unit,
    onOpen: (Ui106ResourceLink) -> Unit,
) {
    item(key = "resource_group:$title") { ResourceDirectoryHeading(stringResource(title)) }
    itemsIndexed(links, key = { _, link -> "resource:${link.id}" }) { index, link ->
        ResourceLinkRow(
            link = link,
            pinned = link.id in pinnedIds,
            onPin = { onPin(link.id) },
            onOpen = { onOpen(link) },
        )
        if (index < links.lastIndex) MuseDivider()
    }
}

@Composable
private fun CatalogBrowseRow(expanded: Boolean, onToggle: () -> Unit) {
    ResourceDirectoryRow(
        title = stringResource(R.string.tools_screen_title),
        icon = MuseIcons.stack,
        onClick = onToggle,
        endIcon = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
        modifier = Modifier.padding(top = MuseSpacing.md).catalogDisclosure(expanded, onToggle),
    )
}

internal fun Modifier.catalogDisclosure(expanded: Boolean, onToggle: () -> Unit) = semantics {
    val toggle = {
        onToggle()
        true
    }
    if (expanded) collapse(action = toggle) else expand(action = toggle)
}

private fun LazyListScope.catalogItems(
    grouped: Map<String, List<ToolCatalogEntry>>,
    plugins: List<PluginManifest>,
    onOpenTool: (String) -> Unit,
) {
    grouped.forEach { (category, entries) ->
        item(key = "catalog_section:$category") { ResourceDirectoryHeading(entries.first().category) }
        itemsIndexed(entries, key = { _, entry -> "catalog_tool:${entry.tool.name}" }) { index, entry ->
            Ui106CatalogToolRow(entry) { onOpenTool(entry.tool.name) }
            if (index < entries.lastIndex) MuseDivider()
        }
    }
    if (plugins.isNotEmpty()) {
        item(key = "plugins_section") { ResourceDirectoryHeading(stringResource(R.string.tools_plugins_section)) }
        itemsIndexed(plugins, key = { _, plugin -> "catalog_plugin:${plugin.id}" }) { index, plugin ->
            CatalogPluginRow(plugin)
            if (index < plugins.lastIndex) MuseDivider()
        }
    }
}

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
        } else {
            null
        },
    )
}

@Composable
private fun ToolDetailDialog(entry: ToolCatalogEntry, onDismiss: () -> Unit, onOpenServer: (() -> Unit)?) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = entry.title,
        dismissText = null,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                ToolDetailSummary(entry)
                ToolTechnicalDetails(entry)
                if (onOpenServer != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.mcp_settings_action),
                        onClick = onOpenServer,
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
    )
}

@Composable
internal fun ToolTechnicalDetails(entry: ToolCatalogEntry) {
    val tool = entry.tool
    var expanded by rememberSaveable(tool.name) { mutableStateOf(false) }
    val toggle = { expanded = !expanded }
    MuseListItem(
        modifier = Modifier.catalogDisclosure(expanded, toggle),
        onClick = toggle,
        minHeight = MuseIconSizes.touchTarget,
        settingsRow = true,
        contentHorizontalPadding = MuseSpacing.xs,
        headlineContent = { Text(stringResource(R.string.tools_detail_technical_details)) },
        trailingContent = { CatalogDisclosureChevron(expanded) },
    )
    ResourceDetails(expanded) {
        Column(
            modifier = Modifier.padding(top = MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            ToolDetailIdentifier(tool.name, canCopy = expanded)
            Text(
                text = stringResource(R.string.tools_detail_category_label, entry.category),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (tool.parameters.isNotEmpty()) {
                Text(stringResource(R.string.tools_detail_params), style = MaterialTheme.typography.labelMediumStrong)
            }
            tool.parameters.entries.forEachIndexed { index, (name, description) ->
                if (index > 0) MuseDivider(startIndent = MuseElevation.none)
                ToolParameterRow(
                    name = name,
                    type = tool.parameterTypes[name] ?: "string",
                    required = name in tool.required,
                    description = description,
                )
            }
            if (tool.name == CodeExecutionTool.TOOL_NAME) ToolSandboxNotice()
        }
    }
}

@Composable
private fun ToolDetailIdentifier(name: String, canCopy: Boolean) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val idLabel = stringResource(R.string.schedule_action_tool_id)
    val identifier: @Composable () -> Unit = {
        Text(name, style = MaterialTheme.typography.bodySmall, fontFamily = MuseMonoFontFamily)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(idLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (canCopy) {
                SelectionContainer(content = identifier)
            } else {
                identifier()
            }
        }
        if (canCopy) {
            MuseTactileButton(
                icon = MuseIcons.copy,
                contentDescription = stringResource(R.string.tools_detail_copy_id),
                onClick = { clipboard?.setPrimaryClip(ClipData.newPlainText(idLabel, name)) },
                enabled = clipboard != null,
            )
        }
    }
}

@Composable
private fun CatalogDisclosureChevron(expanded: Boolean) {
    val target = if (expanded) 180f else 0f
    val reduced = MuseMotion.isReducedMotion()
    val rotation = if (reduced) null else animateFloatAsState(
        target,
        MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
        label = "catalog-chevron",
    )
    Icon(
        MuseIcons.chevronDown,
        contentDescription = null,
        modifier = Modifier.size(MuseIconSizes.iconSmall).graphicsLayer { rotationZ = rotation?.value ?: target },
    )
}

@Composable
internal fun ResourceDetails(expanded: Boolean, content: @Composable () -> Unit) {
    if (MuseMotion.isReducedMotion()) {
        if (expanded) content()
        return
    }
    AnimatedVisibility(
        visible = expanded,
        modifier = if (expanded) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() },
        enter = expandVertically(
            animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS),
            expandFrom = Alignment.Top,
        ) + fadeIn(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)),
        exit = shrinkVertically(
            animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(MuseMotion.tween(MuseAnimation.FAST_MS)),
    ) {
        content()
    }
}

@Composable
private fun ToolDetailSummary(entry: ToolCatalogEntry) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val description = if (entry.tool.name == CodeExecutionTool.TOOL_NAME) {
        stringResource(R.string.tools_detail_javascript_summary)
    } else {
        entry.description
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        if (description.isNotBlank()) Text(description, style = type.bodyMedium, color = colors.onSurface)
        entry.source?.let { Text(it, style = type.labelMedium, color = colors.onSurfaceVariant) }
        Ui106ToolRiskBadge(level = entry.tool.riskLevel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolParameterRow(name: String, type: String, required: Boolean, description: String) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = typography.bodyMediumEmphasis, fontFamily = MuseMonoFontFamily)
            Text(type, style = typography.labelSmall, color = colors.onSurfaceVariant)
            if (required) {
                Text(
                    stringResource(R.string.tools_param_required),
                    style = typography.labelSmall,
                    color = colors.error,
                )
            }
        }
        if (description.isNotBlank()) {
            Text(description, style = typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ToolSandboxNotice() {
    Surface(
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = MuseAlpha.statusTint),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.itemGap),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.tools_detail_sandbox_title),
                style = MaterialTheme.typography.labelMediumStrong,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.tools_detail_javascript_implementation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CatalogPluginRow(plugin: PluginManifest) {
    val colors = MaterialTheme.colorScheme
    val fullAccess = plugin.trust == "full-access"
    val trustColor = if (fullAccess) colors.error else colors.onSurfaceVariant
    var expanded by rememberSaveable(plugin.id) { mutableStateOf(false) }
    val toggle = { expanded = !expanded }
    MuseListItem(
        modifier = Modifier.catalogDisclosure(expanded, toggle),
        onClick = toggle,
        minHeight = MuseIconSizes.touchTarget,
        settingsRow = true,
        contentHorizontalPadding = MuseSpacing.xs,
        leadingContent = {
            Icon(
                if (fullAccess) MuseIcons.shield else MuseIcons.puzzle,
                contentDescription = if (fullAccess) stringResource(R.string.tools_risk_high) else null,
                tint = trustColor,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        },
        headlineContent = { Text(plugin.name) },
        trailingContent = { CatalogDisclosureChevron(expanded) },
    )
    ResourceDetails(expanded) {
        Column(
            Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            if (plugin.description.isNotBlank()) Text(plugin.description, style = MaterialTheme.typography.bodyMedium)
            if (plugin.capabilities.isNotEmpty()) {
                Text(
                    stringResource(R.string.tools_permissions_label) + plugin.capabilities.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (plugin.activationEvents.isNotEmpty() && plugin.activationEvents != listOf("onStartup")) {
                Text(
                    stringResource(R.string.tools_activation_label) + plugin.activationEvents.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(plugin.trust, color = trustColor, style = MaterialTheme.typography.labelMedium)
        }
    }
}
