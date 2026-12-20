package io.zer0.muse.ui.settings

import io.zer0.muse.mcp.McpConnectionState
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolExposurePolicy
import io.zer0.muse.tools.ToolSchemaRules

internal sealed interface McpToolConnectionAccess {
    data object Connected : McpToolConnectionAccess
    data object ToolUnavailable : McpToolConnectionAccess
    data object Disabled : McpToolConnectionAccess
    data object Connecting : McpToolConnectionAccess
    data object NeedsAuthorization : McpToolConnectionAccess
    data object Unavailable : McpToolConnectionAccess
}

internal sealed interface McpToolAssistantAccess {
    data object ConnectionRequired : McpToolAssistantAccess
    data object AssistantDisabled : McpToolAssistantAccess
    data object PoliciesLoading : McpToolAssistantAccess
    data object PoliciesUnreadable : McpToolAssistantAccess
    data object Denied : McpToolAssistantAccess
    data object NotBound : McpToolAssistantAccess
    data object NotSelected : McpToolAssistantAccess
    data object VisibleDefault : McpToolAssistantAccess
    data object VisibleSelected : McpToolAssistantAccess
    data object Unavailable : McpToolAssistantAccess
}

internal object McpToolAccessModel {
    fun connection(
        server: McpServerConfig,
        status: McpRegistry.ServerStatus,
        toolName: String,
        registered: Boolean = true,
    ): McpToolConnectionAccess {
        if (!server.enabled) return McpToolConnectionAccess.Disabled
        return when (status.connection) {
            McpConnectionState.CONNECTING, McpConnectionState.RECONNECTING ->
                McpToolConnectionAccess.Connecting
            McpConnectionState.NEEDS_AUTH -> McpToolConnectionAccess.NeedsAuthorization
            McpConnectionState.CONNECTED -> {
                val discovered = status.issue == null &&
                    status.tools?.any { tool -> tool.name == toolName } == true
                if (discovered && registered) McpToolConnectionAccess.Connected else McpToolConnectionAccess.ToolUnavailable
            }
            McpConnectionState.DISCONNECTED, McpConnectionState.FAILED ->
                McpToolConnectionAccess.Unavailable
        }
    }

    fun assistant(
        connection: McpToolConnectionAccess,
        assistantEnabled: Boolean,
        serverId: String,
        mcpServerIds: Collection<String>,
        configuredToolIds: Collection<String>,
        policies: Map<String, ToolApprovalPolicy>?,
        registeredName: String,
    ): McpToolAssistantAccess {
        val denied = policies.orEmpty().filterValues { it == ToolApprovalPolicy.ALWAYS_DENY }.keys
        val customSelection = configuredToolIds.isNotEmpty()
        val criteria = ToolSchemaRules.Criteria(
            configuredToolIds = configuredToolIds.toSet(),
            mcpServerIds = mcpServerIds.toSet(),
            deniedToolNames = denied,
        )
        return when {
            connection !is McpToolConnectionAccess.Connected -> McpToolAssistantAccess.ConnectionRequired
            !assistantEnabled -> McpToolAssistantAccess.AssistantDisabled
            ToolConfigStore.UNREADABLE in configuredToolIds -> McpToolAssistantAccess.Unavailable
            policies == null -> McpToolAssistantAccess.PoliciesLoading
            ToolConfigStore.UNREADABLE in denied -> McpToolAssistantAccess.PoliciesUnreadable
            registeredName in denied -> McpToolAssistantAccess.Denied
            serverId !in mcpServerIds -> McpToolAssistantAccess.NotBound
            customSelection && registeredName !in configuredToolIds -> McpToolAssistantAccess.NotSelected
            !ToolSchemaRules.localSelected(registeredName, criteria) -> McpToolAssistantAccess.Unavailable
            customSelection -> McpToolAssistantAccess.VisibleSelected
            else -> McpToolAssistantAccess.VisibleDefault
        }
    }

    fun repairedToolIds(currentToolIds: Collection<String>, registeredName: String): Set<String> {
        if (currentToolIds.isEmpty()) return emptySet()
        return (currentToolIds + registeredName).toSet()
    }

    /**
     * 把一个 MCP 工具在某助手下的实际能力状态归到四档，与聊天里的工具清单同口径。
     *
     * 不可用优先（未连接/未绑定/未选中/被禁用）；需确认看审批策略，未配置时按保守口径
     * （第三方工具风险至少 NORMAL，会话 ASK/STRICT 下仍需确认）；用时加载看大目录是否已检索装载。
     */
    fun capability(
        access: McpToolAssistantAccess,
        policy: ToolApprovalPolicy?,
        onDemand: Boolean = false,
        loaded: Boolean = false,
    ): ToolExposurePolicy.ToolAccessLevel = when {
        !access.isVisible || policy == ToolApprovalPolicy.ALWAYS_DENY -> ToolExposurePolicy.ToolAccessLevel.UNAVAILABLE
        policy == ToolApprovalPolicy.ASK_EVERY_TIME || policy == ToolApprovalPolicy.AUTO_REVIEW || policy == null ->
            ToolExposurePolicy.ToolAccessLevel.NEEDS_CONFIRMATION
        onDemand && !loaded -> ToolExposurePolicy.ToolAccessLevel.ON_DEMAND
        else -> ToolExposurePolicy.ToolAccessLevel.DIRECT
    }
}

internal val McpToolAssistantAccess.isVisible: Boolean
    get() = when (this) {
        McpToolAssistantAccess.VisibleDefault, McpToolAssistantAccess.VisibleSelected -> true
        McpToolAssistantAccess.ConnectionRequired,
        McpToolAssistantAccess.AssistantDisabled,
        McpToolAssistantAccess.PoliciesLoading,
        McpToolAssistantAccess.PoliciesUnreadable,
        McpToolAssistantAccess.Denied,
        McpToolAssistantAccess.NotBound,
        McpToolAssistantAccess.NotSelected,
        McpToolAssistantAccess.Unavailable -> false
    }
