package io.zer0.muse.ui.chat

import io.zer0.common.Logger
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolConfigStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.x: 从 ChatViewModel 抽离的工具审批/权限 Controller。
 *
 * 职责:待审批工具调用的参考图覆盖、"始终允许/本次运行全部放行"勾选态、
 * 会话级工具权限模式、以及批准/拒绝(经共享的 [approvalResults] 完成等待中的 deferred)。
 */
class ChatToolController(
    private val accessor: ChatStateAccessor,
    private val sessionPermissionStore: SessionPermissionStore,
    /** 与生成侧 requestToolApproval 共享的等待结果表(键 = requestId)。 */
    private val approvalResults: ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>,
    private val toolConfigStore: ToolConfigStore?,
    private val records: MutableMap<String, PendingToolApproval>? = null,
    private val onPolicySaveFailed: () -> Unit = {},
) {
    private fun currentRequest(id: String): PendingToolApproval? {
        val state = accessor.snapshot
        if (state.isSwitchingSession || approvalResults[id]?.isActive != true) return null
        return state.pendingToolApprovals.singleOrNull {
            it.requestId == id && it.sessionId == effectiveChatSessionId(state) &&
                (records == null || records[id]?.requestId == id)
        }
    }

    private fun edit(id: String, transform: (PendingToolApproval) -> PendingToolApproval) {
        synchronized(approvalResults) {
            val pending = currentRequest(id) ?: return
            val updated = transform(pending)
            records?.set(id, updated)
            accessor.update { state ->
                if (effectiveChatSessionId(state) != pending.sessionId) {
                    state
                } else {
                    state.copy(
                        pendingToolApprovals = state.pendingToolApprovals.map { if (it.requestId == id) updated else it },
                        appRunAllowAllTools = if (pending.appRunAllowAll != updated.appRunAllowAll) updated.appRunAllowAll else state.appRunAllowAllTools,
                    )
                }
            }
        }
    }

    fun setToolApprovalReferenceImage(toolCallId: String, dataUri: String?) = edit(toolCallId) { it.copy(referenceImageOverride = dataUri) }

    fun setToolApprovalAlwaysAllow(toolCallId: String, alwaysAllow: Boolean) = edit(toolCallId) { it.copy(alwaysAllow = alwaysAllow) }

    fun setToolApprovalAppRunAllowAll(toolCallId: String, allowAll: Boolean) = edit(toolCallId) { it.copy(appRunAllowAll = allowAll) }

    /** P3: 设置当前会话的工具权限模式(内存态 + 持久化)。 */
    fun setSessionPermissionMode(mode: SessionPermissionMode) {
        val sessionId = if (accessor.snapshot.isAgentMode) {
            accessor.snapshot.agentSessionId
        } else {
            accessor.snapshot.currentSessionId
        } ?: return
        accessor.update { it.copy(sessionPermissionMode = mode) }
        accessor.coroutineScope.launch {
            sessionPermissionStore.setMode(sessionId, mode)
        }
    }

    private fun complete(id: String, decision: (PendingToolApproval) -> ToolApprovalState) {
        synchronized(approvalResults) {
            val pending = currentRequest(id) ?: return
            if (approvalResults[id]?.complete(decision(pending)) != true) return
            accessor.update { state ->
                state.copy(pendingToolApprovals = state.pendingToolApprovals.filterNot { it.requestId == id })
            }
        }
    }

    fun approveToolCall(toolCallId: String) = complete(toolCallId) { pending ->
        val reference = pending.referenceImageOverride
        val overrides = if (!reference.isNullOrBlank() && pending.toolName in REFERENCE_IMAGE_TOOL_NAMES) {
            mapOf("reference_image" to reference)
        } else {
            emptyMap()
        }
        ToolApprovalState.Approved(overrides)
    }

    fun approveToolCallWithOverrides(toolCallId: String, argOverrides: Map<String, String>) =
        complete(toolCallId) { ToolApprovalState.Approved(argOverrides) }

    fun denyToolCall(toolCallId: String, reason: String) = complete(toolCallId) { ToolApprovalState.Denied(reason) }

    fun persistToolPolicy(toolCallId: String, policy: ToolApprovalPolicy) {
        val pending = synchronized(approvalResults) { currentRequest(toolCallId) } ?: return
        val store = toolConfigStore ?: return
        accessor.coroutineScope.launch {
            try {
                store.setPolicy(pending.toolName, policy)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ChatVM", "Unable to save approval policy", error)
                onPolicySaveFailed()
            }
        }
    }

    fun allowToolForSession(toolCallId: String) {
        synchronized(approvalResults) {
            val pending = currentRequest(toolCallId) ?: return
            val sessionId = pending.sessionId ?: return
            sessionPermissionStore.allowToolForSession(sessionId, pending.toolName)
        }
    }

    companion object {
        /** 支持在审批卡片中选取本地参考图的工具名集合。 */
        private val REFERENCE_IMAGE_TOOL_NAMES: Set<String> = setOf("generate_image", "generate_video")
    }
}
