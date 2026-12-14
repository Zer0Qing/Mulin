package io.zer0.muse.ui.chat

import io.zer0.muse.automation.AutomationInitializer
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.StreamRoundParams
import io.zer0.muse.tools.StreamRoundResult
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolChannelPreflight
import io.zer0.muse.tools.ToolLoopHost
import io.zer0.muse.tools.ToolPermissionResolver
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRequirements
import io.zer0.muse.tools.ToolRetryOrigin
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.flow.first

internal class ChatToolRetryHost(
    private val origin: ToolRetryOrigin,
    private val settings: SettingsRepository,
    private val approvals: ChatToolApprovalCoordinator,
    private val registry: ToolRegistry,
) : ToolLoopHost {
    suspend fun contextCurrent(snapshot: () -> ChatUiState, cardId: String): Boolean {
        if (settings.chatPreferencesFlow.first().pauseToolExecution ||
            settings.currentSpaceIdFlow.first().ifBlank { "default" } != origin.context.spaceId
        ) {
            return false
        }
        val state = snapshot()
        return effectiveChatSessionId(state) == origin.sessionId &&
            !state.isSwitchingSession && !state.isStreaming && !state.chatPreferences.pauseToolExecution &&
            state.taskCards[cardId]?.retryOrigin === origin &&
            (state.currentAssistant?.id ?: "default") == (origin.context.assistantId ?: "default") && origin.storageCurrent()
    }

    override suspend fun requestToolApproval(toolName: String, toolCallId: String, argsPreview: String, args: Map<String, Any?>) =
        requestToolApproval(toolName, toolCallId, argsPreview, args) {}

    override suspend fun requestToolApproval(
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        onWaitingForUser: suspend () -> Unit,
    ): ToolApprovalState = approvals.requestToolApprovalForSession(
        origin.sessionId,
        toolName,
        toolCallId,
        argsPreview,
        args,
        confirmRetry = registry.getToolRiskLevel(toolName) == ToolRiskLevel.HIGH ||
            ToolPermissionResolver.riskLevelFor(toolName) == ToolRiskLevel.HIGH,
        onWaitingForUser = onWaitingForUser,
    )

    override suspend fun mayDispatchDeviceTool(toolName: String, args: Map<String, Any?>, approval: ToolApprovalState) =
        approvals.mayDispatchDeviceTool(origin.sessionId, toolName, args, approval)

    override suspend fun automationEnabled() = settings.automationEnabled()

    override suspend fun availableDeviceChannels(): Set<ToolRequirements.Channel>? =
        AutomationInitializer.managerOrNull?.let { ToolChannelPreflight.channelsOf(it) }

    override suspend fun streamRound(params: StreamRoundParams): StreamRoundResult = error("Retry cannot generate a new reply")

    override fun onToolLoopError(type: ChatErrorType, message: String, recoverable: Boolean) {
        io.zer0.common.Logger.w("TaskCard", "Retry failed: $type")
    }
}
