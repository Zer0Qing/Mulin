package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState.ApprovalRow
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.ApprovalStatus

data class AgentApprovalFeedback(
    val submissions: Map<String, Submission> = emptyMap(),
    val receipt: Receipt? = null,
) {
    enum class Submission { SAVING, FAILED, RECORDED }
    enum class Decision { ALLOWED, DENIED, EXPIRED, INVALIDATED, CANCELLED, ALREADY_DECIDED }

    data class Receipt(
        val approvalId: String,
        val toolName: String,
        val decision: Decision,
        val taskId: String = "",
    )

    internal fun start(approvalId: String): AgentApprovalFeedback? = when (submissions[approvalId]) {
        Submission.SAVING, Submission.RECORDED -> null
        Submission.FAILED, null -> copy(submissions = submissions + (approvalId to Submission.SAVING))
    }

    internal fun finish(row: ApprovalRow, outcome: ApprovalService.Outcome?, stillVisible: Boolean): AgentApprovalFeedback {
        val approvalId = row.approvalId
        val decision = when (outcome) {
            is ApprovalService.Outcome.Expired -> Decision.EXPIRED
            is ApprovalService.Outcome.Stale -> Decision.INVALIDATED
            is ApprovalService.Outcome.Settled -> decisionForStatus(outcome.status)
            is ApprovalService.Outcome.AlreadySettled -> decisionForStatus(outcome.status)
            null -> return if (stillVisible) {
                copy(submissions = submissions + (approvalId to Submission.FAILED))
            } else {
                remove(approvalId)
            }
        }
        val saved = if (stillVisible) submissions + (approvalId to Submission.RECORDED) else submissions - approvalId
        return copy(submissions = saved, receipt = Receipt(approvalId, row.toolName, decision, row.taskId))
    }

    internal fun retainVisibleSubmissions(rows: List<ApprovalRow>): AgentApprovalFeedback {
        if (submissions.isEmpty()) return this
        val visibleIds = rows.mapTo(hashSetOf()) { it.approvalId }
        return copy(submissions = submissions.filter { (id, state) -> id in visibleIds || state == Submission.SAVING })
    }

    internal fun remove(approvalId: String) = copy(submissions = submissions - approvalId)

    internal fun receiptFor(row: ApprovalRow, status: String?): Receipt =
        Receipt(row.approvalId, row.toolName, decisionForStatus(status), row.taskId)

    internal fun decisionForStatus(status: String?): Decision = when (status) {
        ApprovalStatus.APPROVED -> Decision.ALLOWED
        ApprovalStatus.DENIED -> Decision.DENIED
        ApprovalStatus.EXPIRED -> Decision.EXPIRED
        ApprovalStatus.INVALIDATED -> Decision.INVALIDATED
        ApprovalStatus.CANCELLED -> Decision.CANCELLED
        else -> Decision.ALREADY_DECIDED
    }
}
