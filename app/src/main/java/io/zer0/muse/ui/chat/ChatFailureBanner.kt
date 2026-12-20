package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatFailureBanner(
    error: ChatError,
    onRetry: (() -> Unit)?,
    onOpenMcpSettings: ((String) -> Unit)?,
    onOpenProviderSettings: (() -> Unit)?,
    onCopyDiagnostics: (String) -> Unit,
    onClose: () -> Unit,
) {
    var expanded by remember(error.id) { mutableStateOf(false) }
    val summaryRes = when (error.type) {
        ChatErrorType.NETWORK -> R.string.chat_failure_network
        ChatErrorType.API_KEY -> R.string.chat_failure_provider
        ChatErrorType.RateLimit -> R.string.chat_failure_rate_limit
        ChatErrorType.MODEL_ERROR -> R.string.chat_failure_model
        ChatErrorType.TOOL_ERROR -> R.string.chat_failure_tool
        ChatErrorType.MCP_UNAVAILABLE -> R.string.chat_failure_mcp
        ChatErrorType.UNKNOWN -> R.string.chat_failure_generic
    }
    val summary = error.message.takeIf { error.showMessageAsSummary && it.isNotBlank() } ?: stringResource(summaryRes)
    val hasDiagnostics = !error.showMessageAsSummary && error.message.isNotBlank() && error.message != summary
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MuseShapes.medium,
        modifier = Modifier.fillMaxWidth().testTag("chatFailureBanner"),
    ) {
        Column(Modifier.padding(MusePaddings.itemGap)) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                if (onRetry != null) {
                    ChatFailureAction(stringResource(R.string.common_retry), onRetry)
                }
                if (error.type == ChatErrorType.MCP_UNAVAILABLE && error.mcpServerId != null && onOpenMcpSettings != null) {
                    ChatFailureAction(stringResource(R.string.mcp_settings_action)) { onOpenMcpSettings(error.mcpServerId) }
                }
                if (error.type == ChatErrorType.API_KEY && onOpenProviderSettings != null) {
                    ChatFailureAction(stringResource(R.string.agent_screen_provider_settings), onOpenProviderSettings)
                }
                if (hasDiagnostics) {
                    val detailsLabel = if (expanded) R.string.chat_failure_hide_details else R.string.ux91_traceui_details
                    ChatFailureAction(stringResource(detailsLabel)) { expanded = !expanded }
                }
                ChatFailureAction(stringResource(R.string.common_close), onClose)
            }
            if (expanded && hasDiagnostics) {
                if (error.message != summary) {
                    Text(
                        text = error.message,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .heightIn(max = MusePaddings.maxMessageFieldHeight)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                ChatFailureAction(stringResource(R.string.migration_copy_diagnostics)) { onCopyDiagnostics(error.message) }
            }
        }
    }
}

@Composable
private fun ChatFailureAction(label: String, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = label,
        onClick = onClick,
        modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        size = MuseButtonSize.Compact,
        labelMaxLines = Int.MAX_VALUE,
    )
}
