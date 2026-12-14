package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.market.CatalogSnapshot
import io.zer0.muse.data.plugin.market.PluginCatalogRepository
import io.zer0.muse.data.plugin.market.PluginMarketTrustRoots
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

@Composable
fun ConnectionCenterScreen(
    onBack: () -> Unit,
    onOpenChannels: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenPlugins: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenToolPermissions: () -> Unit,
    onOpenMcpDetails: ((String) -> Unit)? = null,
) {
    val channelManager: ChannelManager = koinInject()
    val registry: McpRegistry = koinInject()
    val skillRepository: SkillRepository = koinInject()
    val pluginManager: PluginManager = koinInject()
    val catalog: PluginCatalogRepository = koinInject()
    val trustRoots: PluginMarketTrustRoots = koinInject()
    val channels by channelManager.channels.collectAsStateWithLifecycle()
    val servers by registry.servers.collectAsStateWithLifecycle()
    val statuses by registry.serverStatuses.collectAsStateWithLifecycle()
    val readFailed by registry.readFailed.collectAsStateWithLifecycle()
    val skills by skillRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val pluginRevision by pluginManager.revisionFlow.collectAsStateWithLifecycle()
    val plugins = remember(pluginManager, pluginRevision) { pluginManager.list() }
    val mcpHistory by registry.runHistory.state.collectAsStateWithLifecycle()
    var catalogSnapshot by remember { mutableStateOf<CatalogSnapshot?>(null) }
    LaunchedEffect(catalog, trustRoots) {
        trustRoots.reload()
        catalogSnapshot = catalog.loadCache()
    }
    val updates = connectionPluginUpdateCount(catalogSnapshot, plugins)
    val fault = servers.firstOrNull { it.enabled && ui106ExtensionMcpState(it, statuses[it.id]) == Ui106ExtensionMcpState.Issue }
    val runFaults = servers.filter { server ->
        if (!server.enabled) return@filter false
        mcpHistory.recentMcpIssue(ExtensionRunHistory.key(server.id)) != null
    }
    val affected = fault ?: runFaults.firstOrNull()
    val states = servers.map { server ->
        if (server in runFaults) Ui106ExtensionMcpState.Issue else ui106ExtensionMcpState(server, statuses[server.id])
    }
    val ready = states.count { it == Ui106ExtensionMcpState.Available }
    val (skillCount, packageCount) = skillAndPackageCounts(skills)
    val entries = listOf(
        ConnectionEntry(
            "mcp", R.string.connection_mcp_title,
            stringResource(R.string.mcp_connection_summary, ready, servers.size), MuseIcons.share, onOpenMcp,
            issues = if (readFailed) 1 else states.count { it == Ui106ExtensionMcpState.Issue },
            setup = if (readFailed) 0 else if (servers.isEmpty()) 1 else states.count { it == Ui106ExtensionMcpState.Setup },
            available = ready,
        ),
        ConnectionEntry(
            "channels", R.string.connection_channels_title,
            stringResource(R.string.connection_channels_subtitle, channels.size), MuseIcons.chat, onOpenChannels,
            issues = if (channelManager.configReadFailed) 1 else 0,
            setup = if (channels.isEmpty() && !channelManager.configReadFailed) 1 else 0,
        ),
        ConnectionEntry(
            "plugins",
            if (updates == null) R.string.connection_plugins_view else R.string.connection_plugins_title,
            if (updates == null) stringResource(R.string.connection_plugins_updates_unknown, plugins.size)
            else stringResource(R.string.connection_plugins_subtitle, plugins.size),
            MuseIcons.puzzle,
            onOpenPlugins,
            updates = updates ?: 0,
        ),
        ConnectionEntry(
            "skills", R.string.connection_skills_title,
            stringResource(R.string.connection_skills_subtitle, skillCount, packageCount), MuseIcons.bolt, onOpenSkills,
        ),
    )
    var savedFilter by rememberSaveable { mutableStateOf(ConnectionFilter.ALL) }
    val filters = ConnectionFilter.available(updates)
    val filter = savedFilter.takeIf { it in filters } ?: ConnectionFilter.ALL
    val shown = entries.filter { it.countFor(filter) > 0 }
    val title = stringResource(R.string.connection_center_title)
    SettingsSubPageScaffold(title = title, onBack = onBack) {
        item(key = "connection_center_overview") {
            CardGroup {
                content(key = "overview") {
                    Column(
                        modifier = Modifier.padding(MuseSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        val overview = stringResource(R.string.ui106_extension_overview)
                        Text(overview, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                        MusePropertyOptions(
                            title = overview,
                            options = filters.map { option ->
                                when (option) {
                                    ConnectionFilter.ALL -> stringResource(R.string.common_all)
                                    ConnectionFilter.ISSUES ->
                                        stringResource(R.string.ui106_extension_issues_count, entries.sumOf { it.issues })
                                    ConnectionFilter.SETUP ->
                                        stringResource(R.string.ui106_extension_setup_count, entries.sumOf { it.setup })
                                    ConnectionFilter.AVAILABLE ->
                                        stringResource(R.string.ui106_extension_available_count, entries.sumOf { it.available })
                                    ConnectionFilter.UPDATES ->
                                        stringResource(R.string.ui106_extension_update_count, entries.sumOf { it.updates })
                                }
                            },
                            selectedIndex = filters.indexOf(filter),
                            onSelect = { savedFilter = filters[it] },
                        )
                    }
                }
            }
        }
        if (affected != null && (filter == ConnectionFilter.ALL || filter == ConnectionFilter.ISSUES)) {
            item(key = "connection_center_mcp_fault") {
                CardGroup {
                    val recentFailure = mcpHistory.recentMcpIssue(ExtensionRunHistory.key(affected.id))
                    navigationItem(
                        key = "mcp_check",
                        title = affected.name.ifBlank { affected.id },
                        subtitle = recentFailure?.let { stringResource(it.label()) }
                            ?: stringResource(R.string.ui106_extension_check_connection),
                        onClick = { if (onOpenMcpDetails == null) onOpenMcp() else onOpenMcpDetails(affected.id) },
                        leadingContent = { ConnectionEntryIcon(MuseIcons.alertCircle) },
                    )
                }
            }
        }
        item(key = "connection_center_entries") {
            CardGroup {
                if (shown.isEmpty()) {
                    content(key = "status_empty") {
                        Text(
                            stringResource(R.string.ui106_extension_no_status_matches),
                            modifier = Modifier.padding(MuseSpacing.lg),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                shown.sortedByDescending { it.issues > 0 }.forEach { entry ->
                    val status = when {
                        filter == ConnectionFilter.ISSUES || filter == ConnectionFilter.ALL && entry.issues > 0 ->
                            stringResource(R.string.ui106_extension_issues_count, entry.issues)
                        filter == ConnectionFilter.SETUP -> stringResource(R.string.ui106_extension_setup_count, entry.setup)
                        filter == ConnectionFilter.AVAILABLE -> stringResource(R.string.ui106_extension_available_count, entry.available)
                        filter == ConnectionFilter.UPDATES || filter == ConnectionFilter.ALL && entry.updates > 0 ->
                            stringResource(R.string.ui106_extension_update_count, entry.updates)
                        else -> entry.summary
                    }
                    navigationItem(
                        key = entry.key,
                        title = stringResource(entry.title),
                        subtitle = status,
                        titleMaxLines = 2,
                        onClick = entry.onOpen,
                        leadingContent = { ConnectionEntryIcon(entry.icon) },
                    )
                }
            }
        }
        if (filter == ConnectionFilter.ALL) {
            item(key = "connection_center_access") {
                CardGroup {
                    navigationItem(
                        key = "tools",
                        title = stringResource(R.string.connection_tools_title),
                        onClick = onOpenToolPermissions,
                        leadingContent = { ConnectionEntryIcon(MuseIcons.shield) },
                    )
                }
            }
        }
    }
}

internal fun connectionPluginUpdateCount(
    catalog: CatalogSnapshot?,
    plugins: List<PluginManager.InstalledPlugin>,
): Int? = catalog?.takeIf { it.signedCatalog != null }?.let { ui106ExtensionPluginUpdates(it.entries, plugins).size }

internal enum class ConnectionFilter {
    ALL,
    ISSUES,
    SETUP,
    AVAILABLE,
    UPDATES;

    companion object {
        fun available(updateCount: Int?): List<ConnectionFilter> =
            if (updateCount == null) entries.filterNot { it == UPDATES } else entries
    }
}

private data class ConnectionEntry(
    val key: String,
    val title: Int,
    val summary: String,
    val icon: ImageVector,
    val onOpen: () -> Unit,
    val issues: Int = 0,
    val setup: Int = 0,
    val available: Int = 0,
    val updates: Int = 0,
) {
    fun countFor(filter: ConnectionFilter): Int = when (filter) {
        ConnectionFilter.ALL -> 1
        ConnectionFilter.ISSUES -> issues
        ConnectionFilter.SETUP -> setup
        ConnectionFilter.AVAILABLE -> available
        ConnectionFilter.UPDATES -> updates
    }
}

@Composable
private fun ConnectionEntryIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(MuseIconSizes.iconMedium),
    )
}

/**
 * 技能数与技能包数的统计。
 *
 * 技能包的判据只有一处：`implementationKotlin` 的 `prompt_file:` 前缀
 * （由 [io.zer0.muse.tools.SkillImporter.promptFilePath] 判）。不再新造一份前缀判断 ——
 * 两处判"什么算技能包"，早晚有一处认、另一处不认。
 *
 * 内置技能不计：中枢页要反映的是"用户自己加了什么"，内置的再多也不是用户资产。
 */
internal fun skillAndPackageCounts(skills: List<io.zer0.muse.data.skill.SkillEntity>): Pair<Int, Int> {
    val builtInIds = io.zer0.muse.tools.SkillExecutor.BUILT_IN_SKILLS.map { it.id }.toSet()
    val custom = skills.filterNot { it.id in builtInIds }
    return custom.size to custom.count {
        io.zer0.muse.tools.SkillImporter.promptFilePath(it.implementationKotlin) != null
    }
}

/**
 * 已安装插件数（以插件工具在技能表里的 `plugin_` 前缀为准）。
 *
 * 这里刻意不做更精确的口径：中枢页的职责是"让人知道有多少、点进去看细节"，
 * 为了一个数字把 PluginManager 的注册表加载逻辑复制进来，只会多一处会过期的真相。
 */
internal fun pluginInstalledCount(skills: List<io.zer0.muse.data.skill.SkillEntity>): Int = skills.count { it.id.startsWith("plugin_") }
