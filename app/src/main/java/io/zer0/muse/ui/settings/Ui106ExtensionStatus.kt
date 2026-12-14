package io.zer0.muse.ui.settings

import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.market.MarketVersionAdvice
import io.zer0.muse.data.plugin.market.PluginCatalogEntry
import io.zer0.muse.data.plugin.market.PluginMarketVersions
import io.zer0.muse.mcp.McpConnectionState
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig

internal enum class Ui106ExtensionMcpState(val title: Int) {
    Issue(R.string.ui106_extension_issues),
    Setup(R.string.ui106_extension_setup),
    Available(R.string.ui106_extension_available),
    Busy(R.string.mcp_status_connecting),
    Disabled(R.string.mcp_status_disabled),
}

internal fun ui106ExtensionMcpState(
    server: McpServerConfig,
    status: McpRegistry.ServerStatus?,
): Ui106ExtensionMcpState {
    if (!server.enabled) return Ui106ExtensionMcpState.Disabled
    return when (status?.connection) {
        McpConnectionState.DISCONNECTED, null -> Ui106ExtensionMcpState.Setup
        McpConnectionState.CONNECTING, McpConnectionState.RECONNECTING -> Ui106ExtensionMcpState.Busy
        McpConnectionState.NEEDS_AUTH -> Ui106ExtensionMcpState.Setup
        McpConnectionState.FAILED -> Ui106ExtensionMcpState.Issue
        McpConnectionState.CONNECTED -> when {
            status.issue != null -> Ui106ExtensionMcpState.Issue
            status.tools == null -> Ui106ExtensionMcpState.Busy
            else -> Ui106ExtensionMcpState.Available
        }
    }
}

internal fun ui106ExtensionPluginUpdates(
    entries: List<PluginCatalogEntry>,
    plugins: List<PluginManager.InstalledPlugin>,
): List<PluginCatalogEntry> {
    val installed = plugins.associateBy { it.id }
    return entries.filter { entry ->
        val current = installed[entry.id]?.version ?: return@filter false
        PluginMarketVersions.view(
            catalogVersion = entry.version,
            installedVersion = current,
            appVersion = BuildConfig.VERSION_NAME,
        ).advice == MarketVersionAdvice.UpgradeAvailable
    }
}
