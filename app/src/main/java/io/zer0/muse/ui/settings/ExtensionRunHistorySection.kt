package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.extension.ExtensionFailure
import io.zer0.muse.extension.ExtensionOperation
import io.zer0.muse.extension.ExtensionRun
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.extension.ExtensionStage
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ExtensionRunHistorySection(
    history: ExtensionRunHistory,
    owner: String,
    version: String = "",
    target: String? = null,
    operations: Set<ExtensionOperation>? = null,
    startExpanded: Boolean = false,
) {
    val snapshot by history.state.collectAsStateWithLifecycle()
    val runs = snapshot.forOwner(owner, version, target)
        .filter { operations == null || it.operation in operations }
    var expanded by rememberSaveable(owner, version, target) { mutableStateOf(startExpanded) }
    var selected by rememberSaveable(owner, version, target) { mutableStateOf<String?>(null) }
    val title = if (operations == MCP_CHECK_OPERATIONS) R.string.ui107_mcp_checks else R.string.ui107_mcp_history
    MuseActionSheetRow(
        text = stringResource(title),
        icon = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
        onClick = { expanded = !expanded },
    )
    if (!expanded) return
    Column(
        modifier = Modifier.padding(horizontal = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        when {
            snapshot.loading -> MuseSpinner(size = MuseIconSizes.iconMedium)
            snapshot.unavailable -> Text(stringResource(R.string.ui107_mcp_history_unavailable))
            runs.isEmpty() -> Text(stringResource(R.string.ui107_mcp_history_empty))
        }
        runs.forEach { run ->
            val operation = stringResource(run.operation.title())
            val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(run.finishedAt))
            val outcome = stringResource(run.failure?.label() ?: R.string.ui107_mcp_completed)
            MuseActionSheetRow(
                text = stringResource(R.string.ui107_mcp_run_summary, operation, outcome, date),
                icon = if (selected == run.id) MuseIcons.chevronUp else MuseIcons.chevronDown,
                onClick = { selected = if (selected == run.id) null else run.id },
            )
            if (selected == run.id) ExtensionRunDetails(run)
        }
    }
}

internal val MCP_CHECK_OPERATIONS = setOf(ExtensionOperation.CONNECTION, ExtensionOperation.TOOLS)
internal val MCP_REQUEST_OPERATIONS = ExtensionOperation.entries.toSet() - MCP_CHECK_OPERATIONS

@Composable
private fun ExtensionRunDetails(run: ExtensionRun) {
    Column(
        modifier = Modifier.padding(start = MuseSpacing.md, bottom = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Text(
            stringResource(R.string.ui107_mcp_steps),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        run.steps.forEachIndexed { index, stage ->
            val failure = run.failure.takeIf { index == run.steps.lastIndex }
            Text(
                stringResource(
                    R.string.ui107_mcp_step_status,
                    stringResource(stage.label()),
                    stringResource(failure?.label() ?: R.string.ui107_mcp_completed),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (failure == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }
    }
}

internal fun ExtensionFailure.label(): Int = when (this) {
    ExtensionFailure.CONFIGURATION -> R.string.ui107_mcp_configuration
    ExtensionFailure.ADDRESS_BLOCKED -> R.string.ui107_mcp_address_blocked
    ExtensionFailure.DNS -> R.string.ui107_mcp_dns
    ExtensionFailure.RUNTIME -> R.string.ui107_mcp_runtime
    ExtensionFailure.HANDSHAKE -> R.string.ui107_mcp_handshake
    ExtensionFailure.PROTOCOL -> R.string.ui107_mcp_protocol
    ExtensionFailure.AUTHORIZATION -> R.string.mcp_status_auth
    ExtensionFailure.TIMEOUT -> R.string.ui107_mcp_timeout
    ExtensionFailure.DISCOVERY -> R.string.ui107_mcp_discovery_failed
    ExtensionFailure.DISCONNECTED -> R.string.mcp_status_disconnected
    ExtensionFailure.UNSUPPORTED -> R.string.ui107_mcp_unsupported
    ExtensionFailure.DENIED -> R.string.ui107_mcp_denied
    ExtensionFailure.COOLDOWN -> R.string.ui107_mcp_cooldown
    ExtensionFailure.NOT_CLAIMED -> R.string.ui107_mcp_not_claimed
    ExtensionFailure.REMOTE_ERROR -> R.string.ui107_mcp_remote_error
    ExtensionFailure.EXECUTION -> R.string.ui107_mcp_execution_error
    ExtensionFailure.CANCELLED -> R.string.ui107_mcp_cancelled
}

private fun ExtensionOperation.title(): Int = when (this) {
    ExtensionOperation.CONNECTION -> R.string.ui106_extension_check_connection
    ExtensionOperation.TOOLS -> R.string.mcp_details_tools
    ExtensionOperation.RESOURCE_LIST -> R.string.mcp_resource_browser
    ExtensionOperation.RESOURCE_READ -> R.string.ui107_mcp_resource_read
    ExtensionOperation.PROMPT_LIST -> R.string.mcp_prompt_browser
    ExtensionOperation.PROMPT_READ -> R.string.ui107_mcp_prompt_read
    ExtensionOperation.MCP_CALL -> R.string.ui107_mcp_tool_call
    ExtensionOperation.PLUGIN_CALL -> R.string.ui107_mcp_plugin_call
    ExtensionOperation.SKILL_CALL -> R.string.ui107_mcp_skill_call
}

private fun ExtensionStage.label(): Int = when (this) {
    ExtensionStage.CONFIGURATION -> R.string.ui107_mcp_check_config
    ExtensionStage.CONNECTION -> R.string.ui107_mcp_negotiate
    ExtensionStage.DISCOVERY -> R.string.ui107_mcp_load_tools
    ExtensionStage.ACCESS -> R.string.ui107_mcp_check_access
    ExtensionStage.DISPATCH -> R.string.ui107_mcp_dispatch
    ExtensionStage.RESPONSE -> R.string.ui107_mcp_response
}
