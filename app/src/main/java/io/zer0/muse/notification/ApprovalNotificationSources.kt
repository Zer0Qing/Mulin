package io.zer0.muse.notification

import io.zer0.common.Logger
import io.zer0.muse.chat.PendingToolCallStore
import kotlinx.coroutines.CancellationException
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.ApprovalAnswerDevice
import io.zer0.muse.data.agentbot.ApprovalRequestEntity
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.ApprovalStatus
import io.zer0.muse.data.session.SessionRepository

/**
 * 从持久审批记录读取终态，再把当前会话作用域与实时等待状态合并成可点击结论。
 * 这里只读，不结算审批，也不把旧通知重新登记为待处理。
 */
class AgentApprovalNotificationStateSource(
    private val approvals: AgentBotRepository,
    private val sessions: SessionRepository,
    private val canDecide: suspend (ApprovalRequestEntity) -> Boolean = { true },
) : ApprovalNotificationStateSource {
    override suspend fun read(identity: ApprovalNotificationIdentity): ApprovalNotificationState {
        if (identity.taskId.isEmpty()) return ApprovalNotificationState.Missing
        val approval = approvals.getApproval(identity.approvalId) ?: return ApprovalNotificationState.Missing
        if (!approval.matches(identity)) return ApprovalNotificationState.ScopeChanged
        val session = sessions.getSessionById(identity.sessionId) ?: return ApprovalNotificationState.Missing
        if (session.deletedAt != null || session.archived || session.assistantId != identity.assistantId) {
            return ApprovalNotificationState.ScopeChanged
        }
        val task = approvals.getTask(identity.taskId)
            ?: return ApprovalNotificationState.Closed(ApprovalClosedStatus.UNKNOWN)
        val receipt = ApprovalReceiptLocation.AgentTask(identity.sessionId, identity.taskId)
        val stillCurrent = approvals.ownsBoardTask(task, identity.assistantId, identity.sessionId) &&
            task.botId == approval.botId &&
            task.originSessionId == approval.originSessionId &&
            task.revision == approval.taskRevision
        val allowed = approval.status == ApprovalStatus.PENDING && stillCurrent && canDecide(approval)
        return mapAgentApprovalState(approval, stillCurrent, allowed, receipt)
    }
}

internal fun mapAgentApprovalState(
    approval: ApprovalRequestEntity,
    stillCurrent: Boolean,
    canDecide: Boolean,
    receipt: ApprovalReceiptLocation?,
): ApprovalNotificationState {
    if (approval.status == ApprovalStatus.PENDING) {
        if (!stillCurrent) {
            return ApprovalNotificationState.Closed(ApprovalClosedStatus.INVALIDATED, receipt)
        }
        if (!canDecide) {
            return ApprovalNotificationState.Closed(ApprovalClosedStatus.WITHDRAWN, receipt)
        }
        return ApprovalNotificationState.Pending(approval.expiresAt, receipt)
    }
    return ApprovalNotificationState.Closed(
        status = approval.status.toClosedStatus(),
        receipt = receipt,
        answeredDevice = approval.answeredDeviceLabel(),
        expiredReason = approval.expiredReasonLabel(),
    )
}

/**
 * 答复设备：只认调用方明确登记的设备标识。
 *
 * `decisionActor == user` 不能证明是哪台设备（远端批准与本机点卡同值），
 * 因此未登记时返回 [ANSWERED_DEVICE_UNKNOWN] 表示“已答复但未知”，绝不冒充本机。
 */
private fun ApprovalRequestEntity.answeredDeviceLabel(): String {
    if (status !in setOf(ApprovalStatus.APPROVED, ApprovalStatus.DENIED) ||
        decisionActor != ApprovalService.ACTOR_USER
    ) {
        return ""
    }
    return ApprovalAnswerDevice.labelFor(approvalId) ?: ANSWERED_DEVICE_UNKNOWN
}

private fun ApprovalRequestEntity.expiredReasonLabel(): String =
    if (status == ApprovalStatus.EXPIRED) decisionReason.ifBlank { "timeout" } else ""

private fun ApprovalRequestEntity.matches(identity: ApprovalNotificationIdentity): Boolean =
    botId == identity.assistantId &&
        originSessionId == identity.sessionId &&
        taskId == identity.taskId &&
        (identity.actionId.isEmpty() || toolCallId == identity.actionId)

private fun String.toClosedStatus(): ApprovalClosedStatus = when (this) {
    ApprovalStatus.APPROVED -> ApprovalClosedStatus.APPROVED
    ApprovalStatus.DENIED -> ApprovalClosedStatus.DENIED
    ApprovalStatus.EXPIRED -> ApprovalClosedStatus.EXPIRED
    ApprovalStatus.INVALIDATED -> ApprovalClosedStatus.INVALIDATED
    ApprovalStatus.CANCELLED -> ApprovalClosedStatus.CANCELLED
    else -> ApprovalClosedStatus.UNKNOWN
}

class ChatApprovalNotificationStateSource(
    private val sessions: SessionRepository,
    private val liveApproval: suspend (ApprovalNotificationIdentity) -> Boolean,
    private val canDecide: suspend (ApprovalNotificationIdentity, PendingToolCallStore.PendingToolCall) -> Boolean =
        { _, _ -> true },
    private val expiresAt: suspend (ApprovalNotificationIdentity) -> Long = { 0L },
    private val loadCalls: suspend (String) -> List<PendingToolCallStore.PendingToolCall> = { sessionId ->
        PendingToolCallStore.getForChat(sessionId)
    },
    private val requireRequestBinding: Boolean = false,
    private val terminalJournal: WorkflowJournal? = null,
) : ApprovalNotificationStateSource {
    override suspend fun read(identity: ApprovalNotificationIdentity): ApprovalNotificationState {
        if (identity.taskId.isNotEmpty() || identity.actionId.isEmpty()) return ApprovalNotificationState.Missing
        val session = sessions.getSessionById(identity.sessionId) ?: return ApprovalNotificationState.Missing
        if (session.deletedAt != null || session.archived || session.assistantId != identity.assistantId) {
            return ApprovalNotificationState.ScopeChanged
        }
        var journalReadable = true
        val storedDecision = try {
            terminalJournal?.readChatApprovalDecision(identity)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ApprovalNotification", "Could not read the approval journal", error)
            journalReadable = false
            null
        }
        val record = try {
            loadCalls(identity.sessionId).singleOrNull { it.chatId == identity.sessionId && it.toolCallId == identity.actionId }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (storedDecision == null) throw error
            Logger.w("ApprovalNotification", "Could not read the recovery record for a closed approval", error)
            null
        }
        if (storedDecision != null) {
            val exact = record?.takeIf {
                it.approvalRequestId == identity.approvalId && it.approvalAssistantId == identity.assistantId
            }
            val approvalDecision = exact?.approvalDecision ?: record?.approvalDecision
            return ApprovalNotificationState.Closed(
                status = storedDecision.toApprovalStatus(),
                receipt = exact?.receiptLocation(identity.sessionId)
                    ?: ApprovalReceiptLocation.ChatConversation(identity.sessionId),
                answeredDevice = decisionAnsweredDevice(approvalDecision ?: storedDecision, identity.approvalId),
                expiredReason = decisionExpiredReason(storedDecision),
            )
        }
        if (record == null) {
            if (requireRequestBinding) return ApprovalNotificationState.Missing
            // 回合结束后工具回执会被清理；原会话仍在时只回到会话核实，不重新登记审批。
            return ApprovalNotificationState.Closed(
                ApprovalClosedStatus.NO_LONGER_ACTIONABLE,
                ApprovalReceiptLocation.ChatConversation(identity.sessionId),
            )
        }
        val requestId = record.approvalRequestId
        if (requestId != null &&
            (requestId != identity.approvalId || record.approvalAssistantId != identity.assistantId)
        ) return ApprovalNotificationState.ScopeChanged
        if (requireRequestBinding && requestId == null) {
            return ApprovalNotificationState.Closed(
                ApprovalClosedStatus.NO_LONGER_ACTIONABLE,
                record.receiptLocation(identity.sessionId),
            )
        }
        record.approvalDecision?.let { decision ->
            return ApprovalNotificationState.Closed(
                status = decision.toApprovalStatus(),
                receipt = record.receiptLocation(identity.sessionId),
                answeredDevice = decisionAnsweredDevice(decision, identity.approvalId),
            )
        }
        val live = journalReadable && record.executionState == PendingToolCallStore.APPROVAL_PENDING && liveApproval(identity)
        val allowed = live &&
            record.executionState == PendingToolCallStore.APPROVAL_PENDING &&
            canDecide(identity, record)
        val deadline = if (live && allowed) expiresAt(identity) else 0L
        return mapChatApprovalState(identity.sessionId, record, live, allowed, deadline)
    }
}

private const val CHAT_APPROVAL_JOURNAL_STATUS = "chat_approval_decision"
private val chatApprovalDecisions = setOf(
    PendingToolCallStore.APPROVAL_GRANTED, "user_denied", "policy_denied", "approval_timed_out",
    "approval_cancelled", "approval_unresolved", "user_answered", "generation_stopped",
)

private val ApprovalNotificationIdentity.chatApprovalJournalId: String
    get() = "chat-" + requestKey.replace(':', '-')

internal suspend fun WorkflowJournal.recordChatApprovalDecision(identity: ApprovalNotificationIdentity, decision: String): String {
    require(identity.taskId.isEmpty() && identity.actionId.isNotEmpty() && decision in chatApprovalDecisions)
    val runId = identity.chatApprovalJournalId
    return withDecisionLock {
        val existing = load(runId)[0]
        if (existing == null) {
            recordRequired(runId, 0, identity.requestKey, decision, CHAT_APPROVAL_JOURNAL_STATUS, WorkflowJournal.NODE_KIND_TOOL_ONLY)
            decision
        } else {
            check(existing.key == identity.requestKey && existing.status == CHAT_APPROVAL_JOURNAL_STATUS &&
                existing.result in chatApprovalDecisions
            )
            existing.result
        }
    }
}

internal suspend fun WorkflowJournal.readChatApprovalDecision(identity: ApprovalNotificationIdentity): String? {
    val entry = withDecisionLock { load(identity.chatApprovalJournalId)[0] } ?: return null
    return entry.result.takeIf {
        entry.key == identity.requestKey && entry.status == CHAT_APPROVAL_JOURNAL_STATUS && it in chatApprovalDecisions
    }
}

private fun String.toApprovalStatus(): ApprovalClosedStatus =
    if (this == PendingToolCallStore.APPROVAL_GRANTED) ApprovalClosedStatus.APPROVED else toAbortedStatus()

/**
 * 日志里的审批终态：用户做出的决定已答复，但日志本身不携带设备，归为未知。
 * 系统超时/取消没有答复设备。
 */
private fun decisionAnsweredDevice(decision: String, approvalId: String): String =
    if (decision in USER_ANSWERED_DECISIONS) ApprovalAnswerDevice.labelFor(approvalId) ?: ANSWERED_DEVICE_UNKNOWN else ""

private fun decisionExpiredReason(decision: String): String =
    if (decision == "approval_timed_out") "timeout" else ""

internal fun mapChatApprovalState(
    sessionId: String,
    record: PendingToolCallStore.PendingToolCall,
    live: Boolean,
    canDecide: Boolean,
    expiresAtEpochMs: Long = 0L,
): ApprovalNotificationState {
    val receipt = record.receiptLocation(sessionId)
    return when (record.executionState) {
        PendingToolCallStore.APPROVAL_PENDING -> when {
            !live -> ApprovalNotificationState.Closed(ApprovalClosedStatus.NO_LONGER_ACTIONABLE, receipt)
            !canDecide -> ApprovalNotificationState.Closed(ApprovalClosedStatus.WITHDRAWN, receipt)
            else -> ApprovalNotificationState.Pending(expiresAtEpochMs = expiresAtEpochMs, receipt = receipt)
        }
        PendingToolCallStore.COMPLETED -> ApprovalNotificationState.Closed(ApprovalClosedStatus.COMPLETED, receipt)
        PendingToolCallStore.EXECUTING ->
            ApprovalNotificationState.Closed(ApprovalClosedStatus.NO_LONGER_ACTIONABLE, receipt)
        PendingToolCallStore.ABORTED ->
            ApprovalNotificationState.Closed(
                status = record.abortReason.toAbortedStatus(),
                receipt = receipt,
                answeredDevice = record.answeredDeviceLabel(),
                expiredReason = record.expiredReasonLabel(),
            )
        else -> ApprovalNotificationState.Closed(ApprovalClosedStatus.UNKNOWN, receipt)
    }
}

/**
 * 聊天审批的终态由用户点卡产生时，取本机登记的真实设备名；未登记时归为未知。
 * 系统超时只给原因，不算答复设备。
 */
private fun PendingToolCallStore.PendingToolCall.answeredDeviceLabel(): String {
    val decision = approvalDecision ?: abortReason
    if (decision !in USER_ANSWERED_DECISIONS) return ""
    return approvalRequestId?.let(ApprovalAnswerDevice::labelFor) ?: ANSWERED_DEVICE_UNKNOWN
}

private fun PendingToolCallStore.PendingToolCall.expiredReasonLabel(): String =
    if (abortReason == "approval_timed_out") "timeout" else ""

private val USER_ANSWERED_DECISIONS = setOf(
    PendingToolCallStore.APPROVAL_GRANTED, "user_denied", "user_answered",
)

private fun PendingToolCallStore.PendingToolCall.receiptLocation(sessionId: String): ApprovalReceiptLocation {
    val assistantMessage = assistantMessageId
    val questionMessage = questionMessageId
    val messageId = when {
        !assistantMessage.isNullOrBlank() -> assistantMessage
        !questionMessage.isNullOrBlank() -> questionMessage
        else -> ""
    }
    return if (messageId.isNotEmpty()) {
        ApprovalReceiptLocation.ChatMessage(sessionId, messageId)
    } else {
        ApprovalReceiptLocation.ChatConversation(sessionId)
    }
}

private fun String?.toAbortedStatus(): ApprovalClosedStatus {
    val reason = this.orEmpty()
    return when (reason) {
        "approval_timed_out" -> ApprovalClosedStatus.EXPIRED
        "user_denied" -> ApprovalClosedStatus.DENIED
        "policy_denied" -> ApprovalClosedStatus.WITHDRAWN
        "approval_cancelled", "generation_stopped" -> ApprovalClosedStatus.CANCELLED
        else -> ApprovalClosedStatus.ABORTED
    }
}

class CompositeApprovalNotificationStateSource(
    private val chat: ApprovalNotificationStateSource? = null,
    private val agent: ApprovalNotificationStateSource? = null,
) : ApprovalNotificationStateSource {
    override suspend fun read(identity: ApprovalNotificationIdentity): ApprovalNotificationState {
        val source = if (identity.taskId.isNotEmpty()) agent else chat
        return source?.read(identity) ?: ApprovalNotificationState.Missing
    }
}
