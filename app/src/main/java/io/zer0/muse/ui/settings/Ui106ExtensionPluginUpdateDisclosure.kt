package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginCapabilityLedgers
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgMemoryPolicy
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106ExtensionPluginUpdateDisclosure(
    installed: PluginManager.InstalledPlugin,
    preview: PluginSecurityGate.InstallPreview,
) {
    val previous = (PluginCapabilityGateway.canonicalCapabilities(installed.capabilities + installed.permissions) - PluginCapabilityGateway.RUNTIME_PYTHON) +
        listOfNotNull(PluginCapabilityGateway.RUNTIME_PYTHON.takeIf { installed.entry.endsWith(".py", ignoreCase = true) })
    PluginUpdatePermissions(preview, previous)
}

@Composable
internal fun PluginUpdatePermissions(
    preview: PluginSecurityGate.InstallPreview,
    previous: Set<String>,
    showRetained: Boolean = true,
) {
    val requested = (PluginCapabilityGateway.canonicalCapabilities(preview.capabilities + preview.permissions) - PluginCapabilityGateway.RUNTIME_PYTHON) +
        listOfNotNull(PluginCapabilityGateway.RUNTIME_PYTHON.takeIf { preview.runtime.equals("python", ignoreCase = true) })
    val context = LocalContext.current
    val gateway = PluginCapabilityLedgers.shared(context)
    val revision by gateway.changes.collectAsStateWithLifecycle()
    val grants = remember(preview.id, revision) { gateway.permissionView(preview.id).grants }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        val retained = previous.intersect(requested).sorted()
        val added = (requested - previous).sorted()
        val removed = (previous - requested).sorted()
        if (showRetained && retained.isNotEmpty()) {
            PermissionHeading(R.string.ui107_mcp_permissions_existing)
            retained.forEach { capability ->
                val grant = grants[capability]
                val state = when {
                    capability in ToolPkgMemoryPolicy.capabilities && grant?.allowed == true -> R.string.ui107_mcp_permission_version
                    grant?.allowed == true -> R.string.ui107_mcp_permission_allowed
                    grant?.allowed == false -> R.string.ui107_mcp_permission_off
                    else -> R.string.ui107_mcp_permission_unreviewed
                }
                Text(
                    stringResource(R.string.ui107_mcp_step_status, PluginCapabilityCopy.text(context, capability), stringResource(state)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        PermissionHeading(R.string.ui106_extension_update_new_permissions)
        if (added.isEmpty()) {
            Text(stringResource(R.string.ui106_extension_update_no_new_permissions), style = MaterialTheme.typography.bodySmall)
        } else {
            added.forEach { capability ->
                Text(
                    stringResource(
                        R.string.ui107_mcp_step_status,
                        PluginCapabilityCopy.text(context, capability),
                        stringResource(R.string.ui107_mcp_permission_off),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (removed.isNotEmpty()) {
            PermissionHeading(R.string.ui107_mcp_permissions_removed)
            removed.forEach { Text(PluginCapabilityCopy.text(context, it), style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun PermissionHeading(label: Int) {
    Text(
        stringResource(label),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
    )
}
