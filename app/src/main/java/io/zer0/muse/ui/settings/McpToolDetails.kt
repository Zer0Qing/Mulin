package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.extension.ExtensionOperation
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.mcp.McpToolName
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolExposurePolicy
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.AssistantToolPolicy
import io.zer0.muse.tools.assistantToolPolicyOf
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.koin.compose.koinInject

@Composable
internal fun McpToolsList(
    server: McpServerConfig,
    status: McpRegistry.ServerStatus,
    assistants: List<AssistantEntity>,
    assistantsLoaded: Boolean,
    assistantRepository: AssistantRepository,
    policies: Map<String, ToolApprovalPolicy>?,
    onOpenTool: (String) -> Unit,
) {
    val toolRegistry: ToolRegistry = koinInject()
    val toolConfig: ToolConfigStore = koinInject()
    val revision by toolRegistry.revision.collectAsStateWithLifecycle()
    val availableNames = remember(toolRegistry, revision, server.id) { toolRegistry.availableMcpNames(server.id) }
    val onDemandNames = remember(toolRegistry, revision) {
        ToolExposurePolicy.onDemandMcpNames(toolRegistry.listTools().map { it.name })
    }
    val currentPolicies = rememberMcpAssistantPolicies(assistants, toolConfig)
    status.tools?.takeIf { it.isNotEmpty() }?.let { tools ->
        Text(stringResource(R.string.mcp_details_tools), style = MaterialTheme.typography.titleSmall)
        tools.forEach { tool ->
            val registeredName = McpToolName.registeredName(server.id, tool.name)
            val connection = McpToolAccessModel.connection(server, status, tool.name, registeredName in availableNames)
            val visibleCount = assistants.count { assistant ->
                McpToolAccessModel.assistant(
                    connection = connection,
                    assistantEnabled = assistant.enabled,
                    serverId = server.id,
                    mcpServerIds = assistantRepository.parseMcpServerIds(assistant),
                    configuredToolIds = assistantRepository.parseToolIds(assistant),
                    policies = policies.withMcpAssistantPolicy(currentPolicies[assistant.id], registeredName),
                    registeredName = registeredName,
                ).isVisible
            }
            val policyText = mcpToolPolicyText(policies, registeredName)
            val summary = when {
                !assistantsLoaded -> stringResource(R.string.assistant_detail_loading)
                policies == null || currentPolicies.values.any { it == null } ->
                    stringResource(R.string.mcp_tool_access_policies_loading)
                connection is McpToolConnectionAccess.Connected ->
                    stringResource(R.string.mcp_tool_access_connected_summary, visibleCount, policyText)
                connection is McpToolConnectionAccess.ToolUnavailable ->
                    stringResource(R.string.mcp_tool_access_catalog_summary, policyText)
                connection is McpToolConnectionAccess.NeedsAuthorization ->
                    stringResource(R.string.mcp_tool_access_auth_summary, policyText)
                else -> stringResource(R.string.mcp_tool_access_offline_summary, policyText)
            }
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                MuseActionSheetRow(
                    text = tool.name,
                    icon = MuseIcons.chevronRight,
                    onClick = { onOpenTool(tool.name) },
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = MuseSpacing.xs),
                )
                val capabilities = assistants.map { assistant ->
                    McpToolAccessModel.capability(
                        access = McpToolAccessModel.assistant(
                            connection = connection,
                            assistantEnabled = assistant.enabled,
                            serverId = server.id,
                            mcpServerIds = assistantRepository.parseMcpServerIds(assistant),
                            configuredToolIds = assistantRepository.parseToolIds(assistant),
                            policies = policies.withMcpAssistantPolicy(currentPolicies[assistant.id], registeredName),
                            registeredName = registeredName,
                        ),
                        policy = policies?.get(registeredName),
                        onDemand = registeredName in onDemandNames,
                    )
                }
                val capability = capabilities.firstOrNull { it != ToolExposurePolicy.ToolAccessLevel.UNAVAILABLE }
                    ?: ToolExposurePolicy.ToolAccessLevel.UNAVAILABLE
                Text(
                    text = stringResource(mcpCapabilityTextRes(capability)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = MuseSpacing.xs),
                )
            }
        }
    }
}

@Composable
internal fun McpToolDetailsDialog(
    server: McpServerConfig,
    status: McpRegistry.ServerStatus,
    toolName: String,
    assistants: List<AssistantEntity>,
    assistantRepository: AssistantRepository,
    registry: McpRegistry,
    policies: Map<String, ToolApprovalPolicy>?,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var enabling by remember(toolName) { mutableStateOf(false) }
    var repairingAssistantId by remember(toolName) { mutableStateOf<String?>(null) }
    val authorize = rememberMcpAuthorize(server.id, registry)
    val registeredName = McpToolName.registeredName(server.id, toolName)
    val toolRegistry: ToolRegistry = koinInject()
    val revision by toolRegistry.revision.collectAsStateWithLifecycle()
    val availableNames = remember(toolRegistry, revision, server.id) { toolRegistry.availableMcpNames(server.id) }
    val onDemand = remember(toolRegistry, revision, registeredName) {
        registeredName in ToolExposurePolicy.onDemandMcpNames(toolRegistry.listTools().map { it.name })
    }
    val connection = McpToolAccessModel.connection(server, status, toolName, registeredName in availableNames)
    val tool = status.tools?.firstOrNull { it.name == toolName }

    fun enableAndConnect() {
        if (enabling) return
        enabling = true
        scope.launch {
            resultOf { registry.setEnabled(server.id, true) }
                .onError { _, _ -> MuseToast.show(context.getString(R.string.mcp_save_failed)) }
            enabling = false
        }
    }

    fun reconnect() {
        if (!registry.reconnect(server.id)) {
            MuseToast.show(context.getString(R.string.mcp_status_failed))
        }
    }

    fun allowAssistant(assistant: AssistantEntity) {
        if (repairingAssistantId != null) return
        repairingAssistantId = assistant.id
        scope.launch {
            val serverIds = assistantRepository.parseMcpServerIds(assistant).toSet()
            val toolIds = McpToolAccessModel.repairedToolIds(
                assistantRepository.parseToolIds(assistant),
                registeredName,
            )
            resultOf {
                assistantRepository.updateMcpTrialAccess(
                    assistant = assistant,
                    serverIds = serverIds + server.id,
                    toolIds = toolIds,
                )
            }.onSuccess { saved ->
                if (!saved) MuseToast.show(context.getString(R.string.mcp_save_failed))
            }.onError { _, _ ->
                MuseToast.show(context.getString(R.string.mcp_save_failed))
            }
            repairingAssistantId = null
        }
    }

    MuseDialog(
        onDismissRequest = onBack,
        title = toolName,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(server.name.ifBlank { server.id }, style = MaterialTheme.typography.bodySmall)
                tool?.description?.takeIf(String::isNotBlank)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                McpToolConnectionSection(
                    connection = connection,
                    operationPending = enabling,
                    canReconnect = server.isConnectable(),
                    onEnableConnect = ::enableAndConnect,
                    onAuthorize = authorize,
                    onReconnect = ::reconnect,
                )
                McpToolAssistantSection(
                    serverId = server.id,
                    connection = connection,
                    registeredName = registeredName,
                    onDemand = onDemand,
                    assistants = assistants,
                    assistantRepository = assistantRepository,
                    policies = policies,
                    repairingAssistantId = repairingAssistantId,
                    onAllow = ::allowAssistant,
                )
                McpToolSessionSection(policies, registeredName)
                McpToolSchemaAndHistory(
                    server = server,
                    status = status,
                    toolName = toolName,
                    registry = registry,
                )
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onBack,
        dismissText = null,
        onDismiss = onBack,
    )
}

@Composable
private fun McpToolConnectionSection(
    connection: McpToolConnectionAccess,
    operationPending: Boolean,
    canReconnect: Boolean,
    onEnableConnect: () -> Unit,
    onAuthorize: () -> Unit,
    onReconnect: () -> Unit,
) {
    Text(
        text = stringResource(R.string.mcp_tool_access_connection),
        style = MaterialTheme.typography.titleSmall,
    )
    Text(
        stringResource(
            when (connection) {
                McpToolConnectionAccess.Connected -> R.string.mcp_tool_access_connected
                McpToolConnectionAccess.Disabled -> R.string.mcp_tool_access_disabled
                McpToolConnectionAccess.Connecting -> R.string.mcp_tool_access_connecting
                McpToolConnectionAccess.NeedsAuthorization -> R.string.mcp_tool_access_needs_auth
                McpToolConnectionAccess.ToolUnavailable -> R.string.mcp_tool_access_catalog_unavailable
                McpToolConnectionAccess.Unavailable -> R.string.mcp_tool_access_unavailable
            },
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
    when (connection) {
        McpToolConnectionAccess.Disabled -> MuseCapsuleButton(
            text = stringResource(R.string.mcp_tool_access_enable_connect),
            onClick = onEnableConnect,
            enabled = !operationPending,
            loading = operationPending,
            fillWidth = false,
        )
        McpToolConnectionAccess.NeedsAuthorization -> MuseCapsuleButton(
            text = stringResource(R.string.mcp_tool_access_authorize),
            onClick = onAuthorize,
            enabled = !operationPending,
            fillWidth = false,
        )
        McpToolConnectionAccess.ToolUnavailable,
        McpToolConnectionAccess.Unavailable -> if (canReconnect) {
            MuseCapsuleButton(
                text = stringResource(R.string.mcp_tool_access_reconnect),
                onClick = onReconnect,
                enabled = !operationPending,
                fillWidth = false,
            )
        }
        McpToolConnectionAccess.Connected,
        McpToolConnectionAccess.Connecting,
        -> Unit
    }
}

@Composable
private fun McpToolAssistantSection(
    serverId: String,
    connection: McpToolConnectionAccess,
    registeredName: String,
    onDemand: Boolean,
    assistants: List<AssistantEntity>,
    assistantRepository: AssistantRepository,
    policies: Map<String, ToolApprovalPolicy>?,
    repairingAssistantId: String?,
    onAllow: (AssistantEntity) -> Unit,
) {
    Text(
        text = stringResource(R.string.mcp_tool_access_assistants),
        style = MaterialTheme.typography.titleSmall,
    )
    if (connection !is McpToolConnectionAccess.Connected) {
        Text(
            stringResource(
                if (connection is McpToolConnectionAccess.ToolUnavailable) R.string.mcp_tool_access_assistant_unavailable
                else R.string.mcp_tool_access_connect_first,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val candidates = assistants.filter { assistant ->
        assistant.enabled || serverId in assistantRepository.parseMcpServerIds(assistant)
    }
    if (candidates.isEmpty()) {
        Text(
            stringResource(R.string.mcp_tool_access_no_assistants),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val toolConfig: ToolConfigStore = koinInject()
    val assistantPolicies = rememberMcpAssistantPolicies(candidates, toolConfig)
    candidates.forEach { assistant ->
        val effective = policies.withMcpAssistantPolicy(assistantPolicies[assistant.id], registeredName)
        val access = McpToolAccessModel.assistant(
            connection = connection,
            assistantEnabled = assistant.enabled,
            serverId = serverId,
            mcpServerIds = assistantRepository.parseMcpServerIds(assistant),
            configuredToolIds = assistantRepository.parseToolIds(assistant),
            policies = effective,
            registeredName = registeredName,
        )
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Text(assistant.name, style = MaterialTheme.typography.labelLarge)
            Text(
                stringResource(
                    R.string.mcp_tool_access_assistant_summary,
                    mcpToolAssistantText(access),
                    mcpToolPolicyText(effective, registeredName),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (access.isVisible) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            val capability = McpToolAccessModel.capability(
                access = access,
                policy = effective?.get(registeredName),
                onDemand = onDemand,
            )
            Text(
                text = stringResource(mcpCapabilityTextRes(capability)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (access is McpToolAssistantAccess.NotBound ||
                access is McpToolAssistantAccess.NotSelected
            ) {
                val defaultScope = assistantRepository.parseToolIds(assistant).isEmpty()
                MuseCapsuleButton(
                    text = stringResource(
                        if (access is McpToolAssistantAccess.NotSelected || !defaultScope) {
                            R.string.mcp_tool_access_add_selected
                        } else {
                            R.string.mcp_tool_access_bind_default
                        },
                    ),
                    onClick = { onAllow(assistant) },
                    enabled = repairingAssistantId == null,
                    loading = repairingAssistantId == assistant.id,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                )
            }
        }
    }
}

@Composable
private fun McpToolSessionSection(
    policies: Map<String, ToolApprovalPolicy>?,
    registeredName: String,
) {
    Text(
        text = stringResource(R.string.mcp_tool_access_session),
        style = MaterialTheme.typography.titleSmall,
    )
    Text(
        stringResource(R.string.mcp_tool_access_session_unknown),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(
            R.string.mcp_tool_access_policy_detail,
            mcpToolPolicyText(policies, registeredName),
        ),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun McpToolSchemaAndHistory(
    server: McpServerConfig,
    status: McpRegistry.ServerStatus,
    toolName: String,
    registry: McpRegistry,
) {
    val tool = status.tools?.firstOrNull { it.name == toolName }
    tool?.inputSchema?.let { schema ->
        val names = ((schema as? JsonObject)?.get("properties") as? JsonObject)?.keys.orEmpty()
        if (names.isNotEmpty()) {
            Text(
                stringResource(R.string.ui107_mcp_tool_inputs, names.joinToString()),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    ExtensionRunHistorySection(
        registry.runHistory,
        ExtensionRunHistory.key(server.id),
        target = ExtensionRunHistory.key(toolName),
        operations = setOf(ExtensionOperation.MCP_CALL),
    )
}

private fun ToolRegistry.availableMcpNames(serverId: String): Set<String> =
    listTools().filter { it.mcpOrigin?.serverId == serverId }.mapTo(mutableSetOf()) { it.name }

@Composable
private fun rememberMcpAssistantPolicies(
    assistants: List<AssistantEntity>,
    config: ToolConfigStore,
): Map<String, Map<String, ToolApprovalPolicy>?> {
    val policies = linkedMapOf<String, Map<String, ToolApprovalPolicy>?>()
    assistants.forEach { assistant ->
        key(assistant.id, assistant.createdAt) {
            val flow = remember(config, assistant.id, assistant.createdAt) { config.assistantPolicies.observe(assistant) }
            val value by flow.collectAsStateWithLifecycle(initialValue = null)
            policies[assistant.id] = value
        }
    }
    return policies
}

private fun Map<String, ToolApprovalPolicy>?.withMcpAssistantPolicy(
    assistant: Map<String, ToolApprovalPolicy>?,
    name: String,
): Map<String, ToolApprovalPolicy>? {
    if (this == null || assistant == null) return null
    if (ToolConfigStore.UNREADABLE in assistant) return this + (ToolConfigStore.UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY)
    if (this[name] == ToolApprovalPolicy.ALWAYS_DENY) return this
    return when (assistantToolPolicyOf(assistant, name)) {
        AssistantToolPolicy.DENY -> this + (name to ToolApprovalPolicy.ALWAYS_DENY)
        AssistantToolPolicy.ASK -> this + (name to ToolApprovalPolicy.ASK_EVERY_TIME)
        AssistantToolPolicy.INHERIT -> this
    }
}

@Composable
private fun mcpToolPolicyText(
    policies: Map<String, ToolApprovalPolicy>?,
    registeredName: String,
): String {
    if (policies == null) return stringResource(R.string.mcp_tool_access_policies_loading)
    if (ToolConfigStore.UNREADABLE in policies) {
        return stringResource(R.string.mcp_tool_access_policies_unreadable_short)
    }
    return when (val policy = policies[registeredName]) {
        ToolApprovalPolicy.ALWAYS_ALLOW -> stringResource(R.string.tools_settings_policy_always_allow_short)
        ToolApprovalPolicy.ASK_EVERY_TIME -> stringResource(R.string.tools_settings_policy_ask_short)
        ToolApprovalPolicy.AUTO_REVIEW -> stringResource(R.string.tools_settings_policy_auto_review_short)
        ToolApprovalPolicy.ALWAYS_DENY -> stringResource(R.string.tools_settings_policy_always_deny_short)
        null -> stringResource(R.string.mcp_tool_access_policy_session_short)
    }
}

private fun mcpCapabilityTextRes(level: io.zer0.muse.tools.ToolExposurePolicy.ToolAccessLevel): Int = when (level) {
    io.zer0.muse.tools.ToolExposurePolicy.ToolAccessLevel.DIRECT -> R.string.audit04_mcp_access_direct
    io.zer0.muse.tools.ToolExposurePolicy.ToolAccessLevel.ON_DEMAND -> R.string.audit04_mcp_access_on_demand
    io.zer0.muse.tools.ToolExposurePolicy.ToolAccessLevel.NEEDS_CONFIRMATION -> R.string.audit04_mcp_access_needs_confirmation
    io.zer0.muse.tools.ToolExposurePolicy.ToolAccessLevel.UNAVAILABLE -> R.string.audit04_mcp_access_unavailable
}

@Composable
private fun mcpToolAssistantText(access: McpToolAssistantAccess): String = stringResource(
    when (access) {
        McpToolAssistantAccess.ConnectionRequired -> R.string.mcp_tool_access_connect_first
        McpToolAssistantAccess.AssistantDisabled -> R.string.mcp_tool_access_assistant_disabled
        McpToolAssistantAccess.PoliciesLoading -> R.string.mcp_tool_access_policies_loading
        McpToolAssistantAccess.PoliciesUnreadable -> R.string.mcp_tool_access_policies_unreadable
        McpToolAssistantAccess.Denied -> R.string.mcp_tool_access_denied
        McpToolAssistantAccess.NotBound -> R.string.mcp_tool_access_not_bound
        McpToolAssistantAccess.NotSelected -> R.string.mcp_tool_access_not_selected
        McpToolAssistantAccess.VisibleDefault -> R.string.mcp_tool_access_visible_default
        McpToolAssistantAccess.VisibleSelected -> R.string.mcp_tool_access_visible_selected
        McpToolAssistantAccess.Unavailable -> R.string.mcp_tool_access_assistant_unavailable
    },
)
