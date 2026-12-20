package io.zer0.muse.ui.chat

import io.zer0.common.Logger
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.agentbot.ApprovalAnswerDevice
import io.zer0.muse.tools.DenySource
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.denialAuditNote
import kotlinx.coroutines.CancellationException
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
    /**
     * 把已生效的拒绝/回答终态写入既有恢复存储，供协调器的通知回读读取。
     * 批准仍需协调器复核作用域与权限，不在此提前落盘。
     */
    private val persistDecision: suspend (PendingToolApproval, ToolApprovalState) -> Unit =
        ::persistChatApprovalDecision,
    /** 结算后按真实请求身份校正系统通知；在审批锁外调用。 */
    private val reconcileApprovalNotification: suspend (ResolvedToolApproval) -> Unit = {},
    /** 仅由首个生效的决定触发；记录不含参数、拒绝理由或参数覆盖值。 */
    private val onApprovalResolved: (ResolvedToolApproval) -> Unit = {},
    private val settleInCoordinator: Boolean = false,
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
        val pending: PendingToolApproval
        val outcome: ToolApprovalState
        synchronized(approvalResults) {
            pending = currentRequest(id) ?: return
            outcome = decision(pending)
            // 唤醒等待协程前登记设备，避免终态复核撤销后再写回本机。
            val userAnswered = outcome.isUserAnswer()
            if (userAnswered) ApprovalAnswerDevice.record(pending.requestId, ApprovalAnswerDevice.localLabel())
            if (approvalResults[id]?.complete(outcome) != true) {
                if (userAnswered) ApprovalAnswerDevice.forget(pending.requestId)
                return
            }
            records?.remove(id)
            accessor.update { state ->
                state.copy(pendingToolApprovals = state.pendingToolApprovals.filterNot { it.requestId == id })
            }
        }
        if (settleInCoordinator) return
        // 审批锁内只完成等待结果和清理待审批项；持久化与通知可能挂起或回调宿主，移到锁外执行。
        val resolved = ResolvedToolApproval(
            sessionId = pending.sessionId,
            requestId = pending.requestId,
            assistantId = pending.assistantId,
            toolCallId = pending.toolCallId,
            toolName = pending.toolName,
            state = outcome.toResolvedCardState(),
            resolvedAtEpochMs = System.currentTimeMillis(),
        )
        try {
            onApprovalResolved(resolved)
        } catch (error: Exception) {
            Logger.w("ChatToolController", "Unable to publish the resolved approval", error)
        }
        accessor.coroutineScope.launch {
            try {
                persistDecision(pending, outcome)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ChatToolController", "Unable to persist the approval decision", error)
            }
            try {
                reconcileApprovalNotification(resolved)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ChatToolController", "Unable to reconcile the approval notification", error)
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

    fun dismissResolvedToolApproval(sessionId: String?, requestId: String) {
        accessor.update { state ->
            val filtered = state.resolvedToolApprovals.filterNot {
                if (sessionId != null) it.sessionId == sessionId else it.requestId == requestId
            }
            if (filtered.size == state.resolvedToolApprovals.size) state else state.copy(resolvedToolApprovals = filtered)
        }
    }

    companion object {
        /** 支持在审批卡片中选取本地参考图的工具名集合。 */
        private val REFERENCE_IMAGE_TOOL_NAMES: Set<String> = setOf("generate_image", "generate_video")
    }
}

/**
 * 一次已结算的普通聊天工具审批。
 *
 * [state] 记录本次生效的决定；批准仍需协调器在确认后复核会话、作用域和权限，
 * 复核拒绝时必须用最终终态更新同一请求的展示记录。
 * 只保留定位和结果字段，不携带参数预览、完整参数、拒绝理由或参数覆盖值。
 */
data class ResolvedToolApproval(
    val sessionId: String?,
    val requestId: String,
    val toolCallId: String,
    val toolName: String,
    val state: ToolApprovalCardState,
    val resolvedAtEpochMs: Long,
    val assistantId: String? = null,
)

internal fun ToolApprovalState.isUserAnswer(): Boolean = when (this) {
    is ToolApprovalState.Approved, is ToolApprovalState.Answered -> true
    is ToolApprovalState.Denied -> source == DenySource.USER
    ToolApprovalState.Auto, ToolApprovalState.Pending -> false
}

internal fun ToolApprovalState.toResolvedCardState(): ToolApprovalCardState = when (this) {
    is ToolApprovalState.Approved -> ToolApprovalCardState.APPROVED
    is ToolApprovalState.Denied -> when (source) {
        DenySource.USER -> ToolApprovalCardState.DENIED
        DenySource.TIMEOUT -> ToolApprovalCardState.EXPIRED
        DenySource.POLICY -> ToolApprovalCardState.INVALIDATED
        DenySource.CANCELLED -> ToolApprovalCardState.CANCELLED
        DenySource.SYSTEM -> ToolApprovalCardState.ALREADY_DECIDED
    }
    is ToolApprovalState.Answered -> ToolApprovalCardState.ALREADY_DECIDED
    ToolApprovalState.Auto -> ToolApprovalCardState.APPROVED
    ToolApprovalState.Pending -> ToolApprovalCardState.PENDING
}

/**
 * 把用户拒绝或替代回答写入既有待恢复记录，让协调器的通知回读能读到真实终态。
 *
 * 批准不在此时写 EXECUTING：协调器仍会在确认后复核会话、作用域和权限，
 * 插件安装也需要记录保持 APPROVAL_PENDING 才能被 claimPluginApproval 领取。
 * 只有不可被后续复核翻转的终态才在这里落盘，且仅当记录仍处于等待审批时写入，
 * 避免迟到或重复回执覆盖已经写入的终态。
 */
internal suspend fun persistChatApprovalDecision(
    pending: PendingToolApproval,
    decision: ToolApprovalState,
) {
    val sessionId = pending.sessionId ?: return
    if (sessionId.isBlank() || pending.toolCallId.isBlank()) return
    val abortReason = when (decision) {
        is ToolApprovalState.Denied -> denialAuditNote(decision.source)
        is ToolApprovalState.Answered -> "user_answered"
        is ToolApprovalState.Approved,
        ToolApprovalState.Auto,
        ToolApprovalState.Pending,
        -> return
    }
    try {
        PendingToolCallStore.updateState(
            pending.toolCallId,
            PendingToolCallStore.ABORTED,
            abortReason,
            chatId = sessionId,
            expectedState = PendingToolCallStore.APPROVAL_PENDING,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("ChatToolController", "Unable to persist the chat approval decision", error)
    }
}