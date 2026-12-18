package io.zer0.muse.data.plugin

import io.zer0.muse.R
import io.zer0.muse.tools.ShellSandboxTool
import io.zer0.muse.tools.TerminalExecTool
import io.zer0.muse.tools.TermuxExecTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

internal fun ToolPkgHost.terminalEpoch(pluginId: String): ToolPkgTerminalEpoch {
    val grants = ledger.permissionView(pluginId).grants
    return ToolPkgTerminalEpoch(
        manager.revisionFlow.value,
        grants[ToolPkgTerminal.CAPABILITY],
        grants[PluginCapabilityGateway.UI_INTERACTIVE],
    )
}

private val hostTerminalTools = setOf(
    ShellSandboxTool.NAME, TerminalExecTool.NAME, TermuxExecTool.NAME, "device_shell",
    "terminal_job_start", "terminal_job_status", "terminal_job_kill", "terminal_job_list",
    "execute_python_script", "execute_node_script",
)

internal fun rejectToolPkgHostTerminal(name: String?) {
    if (name?.trim() in hostTerminalTools) ToolPkgTerminal.deny(ToolPkgTerminalDenial.UNSUPPORTED)
}

internal suspend fun ToolPkgHost.terminalCall(
    plugin: PluginManager.VerifiedPlugin,
    origin: ToolPkgTerminalOrigin?,
    params: JsonObject,
    callId: String,
) = withContext(Dispatchers.Main.immediate) {
    if (origin == null || origin.page.owner != ToolPkgIdentity(plugin.id, plugin.contentIdentity)) {
        ToolPkgTerminal.deny(ToolPkgTerminalDenial.FOREGROUND)
    }
    val initialEpoch = terminalEpoch(plugin.id)
    fun checkCurrentEpoch() {
        if (terminalEpoch(plugin.id) != initialEpoch || !currentPackage(plugin.id, plugin.contentIdentity) ||
            manager.trustedPublishers().none {
                it.publisherId == plugin.manifest.signature?.publisherId && it.fingerprint == plugin.publisherKeyFingerprint
            }
        ) {
            ToolPkgTerminal.deny(ToolPkgTerminalDenial.CHANGED)
        }
    }
    origin.page.handle(origin, initialEpoch, params, callId, ::checkCurrentEpoch) {
        withContext(Dispatchers.IO) {
            val installed = manager.findPlugin(plugin.id) ?: ToolPkgTerminal.deny(ToolPkgTerminalDenial.NOT_INSTALLED)
            if (!enabled() || !currentPackage(plugin.id, plugin.contentIdentity) ||
                manager.loadVerifiedPlugin(plugin.id)?.contentIdentity != plugin.contentIdentity
            ) {
                ToolPkgTerminal.deny(ToolPkgTerminalDenial.CHANGED)
            }
            val capability = ToolPkgTerminal.CAPABILITY
            val grant = ledger.permissionView(plugin.id).grants[capability]
            if (capability !in plugin.capabilities || grant?.allowed != true ||
                grant.decidedBy != PluginCapabilityGrant.DECIDED_BY_USER || grant.decidedAt < installed.installedAt ||
                !permitted(installed, capability)
            ) {
                ToolPkgTerminal.deny(ToolPkgTerminalDenial.PERMISSION)
            }
        }
        checkCurrentEpoch()
    }.also { checkCurrentEpoch() }
}

internal val ToolPkgTerminalDenial.messageResource: Int
    get() = when (this) {
        ToolPkgTerminalDenial.FOREGROUND -> R.string.toolpkg_terminal_foreground
        ToolPkgTerminalDenial.PERMISSION -> R.string.toolpkg_terminal_permission
        ToolPkgTerminalDenial.NOT_INSTALLED -> R.string.toolpkg_terminal_not_installed
        ToolPkgTerminalDenial.NOT_READY -> R.string.toolpkg_terminal_not_ready
        ToolPkgTerminalDenial.CHANGED, ToolPkgTerminalDenial.MISSING -> R.string.toolpkg_terminal_closed
        ToolPkgTerminalDenial.UNSUPPORTED -> R.string.toolpkg_terminal_manual
        ToolPkgTerminalDenial.INVALID -> R.string.toolpkg_terminal_invalid
        ToolPkgTerminalDenial.BUSY -> R.string.toolpkg_terminal_busy
        ToolPkgTerminalDenial.CANCELLED -> R.string.common_cancel
        ToolPkgTerminalDenial.EXPIRED -> R.string.toolpkg_terminal_expired
    }
