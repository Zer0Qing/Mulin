package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.settings.PluginCapabilityCopy
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun PluginInstallApprovalCard(
    preview: PluginSecurityGate.InstallPreview,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    modifier: Modifier = Modifier,
    secondsLeft: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    countdownPaused: Boolean = false,
    actionsEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val remainingSeconds = secondsLeft?.collectAsStateWithLifecycle()?.value
    val noneLabel = stringResource(R.string.muse_plugins_none)
    val capabilities = (preview.capabilities + preview.permissions).distinct()
    val capabilityText = capabilities.joinToString(" · ") { PluginCapabilityCopy.text(context, it) }
        .ifBlank { stringResource(R.string.muse_plugins_none) }
    var showDetails by remember(preview) { mutableStateOf(false) }
    val canReview = preview.marketInstalledVersion == null || preview.installedCapabilities != null
    MuseSurface(
        modifier = modifier.fillMaxWidth().padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                stringResource(R.string.muse_plugins_install_confirm_title, preview.name),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (countdownPaused) {
                Text(
                    text = stringResource(R.string.tool_approval_countdown_paused),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (remainingSeconds != null) {
                Text(
                    text = stringResource(R.string.tool_approval_countdown, remainingSeconds),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (remainingSeconds <= 10) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.plugin_chat_install_identity, preview.version, preview.publisherId, preview.runtime),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            preview.marketInstalledVersion?.let { version ->
                Text(
                    text = stringResource(R.string.plugin_market_installed_version, version),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (preview.description.isNotBlank()) {
                Text(preview.description, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val previous = preview.installedCapabilities
            if (previous != null) {
                io.zer0.muse.ui.settings.PluginUpdatePermissions(preview, previous, showRetained = false)
            } else if (!canReview) {
                Text(stringResource(R.string.plugin_market_install_baseline_changed))
            } else {
                Text(
                    stringResource(R.string.muse_plugins_install_confirm_capabilities, capabilityText),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                stringResource(
                    R.string.plugin_chat_install_tools,
                    preview.tools.joinToString(", ") { it.name }.ifBlank { noneLabel },
                ),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.plugin_chat_install_target),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.plugin_chat_install_review_more),
                variant = IosCapsuleButtonVariant.Text,
                onClick = { showDetails = true },
            )
            if (preview.requiresPublisherTrust) {
                Text(
                    stringResource(R.string.plugin_chat_install_trust_effect, preview.publisherKeyFingerprint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MuseCapsuleButton(
                text = stringResource(
                    if (preview.requiresPublisherTrust) {
                        R.string.muse_plugins_install_trust_publisher_action
                    } else {
                        R.string.muse_plugins_install_confirm_action
                    },
                ),
                enabled = canReview && actionsEnabled,
                onClick = onApprove,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.tool_approval_deny),
                variant = IosCapsuleButtonVariant.Text,
                enabled = actionsEnabled,
                onClick = onDeny,
            )
        }
    }
    if (showDetails) {
        MuseDialog(
            onDismissRequest = { showDetails = false },
            title = preview.name,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    preview.installedCapabilities?.let { io.zer0.muse.ui.settings.PluginUpdatePermissions(preview, it) }
                    io.zer0.muse.ui.settings.PluginInstallPreviewContent(preview)
                }
            },
        )
    }
}
