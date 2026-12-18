package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.AcceptedExplicitDelegation
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.tools.TeamRetryClaim
import io.zer0.muse.tools.TeamRetryScope
import io.zer0.muse.tools.TeamRetrySelection

/** 可证明为同一次团队请求的恢复许可；只有拿到它才允许设置 resumeFromJournal。 */
internal data class TeamRecoveryGrant(
    val sourceRequestId: String,
    val journalRunId: String,
    val selection: TeamRetrySelection,
    val scope: TeamRetryScope,
)

/** 团队恢复判定所需的全部事实；由仓储读取数据库与日志后一次性传入。 */
internal data class TeamRecoveryFacts(
    val retryTaskId: String,
    val expectedRetryTaskId: String,
    val retryAccepted: AcceptedExplicitDelegation?,
    val sourceAccepted: AcceptedExplicitDelegation?,
    val retryGoal: String,
    val sourceGoal: String?,
    val retryPermissionScope: String,
    val sourcePermissionScope: String,
    val retryResourceScope: String,
    val sourceResourceScope: String,
    val retryMessageId: String,
    val sourceMessageId: String?,
    val storedScope: TeamRetryScope?,
    val expectedScope: TeamRetryScope?,
    val sourceJournalRunId: String?,
    val claim: TeamRetryClaim?,
    val attemptId: String,
    val selectionValid: Boolean,
)

internal object TeamRecoveryPolicy {
    private val JOURNAL_RUN_ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,119}$")

    fun grant(facts: TeamRecoveryFacts): TeamRecoveryGrant? {
        val retry = facts.retryAccepted ?: return null
        val selection = retry.retrySelection ?: return null
        if (retry.target.type != DelegationContract.DelegationRequest.TargetType.TEAM) return null
        if (selection.sourceRequestId.isBlank() || selection.nodeId.isBlank()) return null
        if (selection.takeoverToAssistantId?.isBlank() == true) return null
        val source = facts.sourceAccepted ?: return null
        if (source.retrySelection != null) return null
        // 同一请求/目标/来源/引用材料；仅允许重试选择不同。
        if (source != retry.copy(retrySelection = null)) return null
        if (facts.retryTaskId != facts.expectedRetryTaskId) return null
        if (facts.retryGoal != facts.sourceGoal) return null
        if (facts.retryPermissionScope != facts.sourcePermissionScope) return null
        if (facts.retryResourceScope != facts.sourceResourceScope) return null
        if (facts.retryMessageId != facts.sourceMessageId) return null
        if (!facts.selectionValid) return null
        val stored = facts.storedScope ?: return null
        val expected = facts.expectedScope ?: return null
        if (stored != expected) return null
        val journalRunId = facts.sourceJournalRunId?.takeIf(JOURNAL_RUN_ID::matches) ?: return null
        facts.claim?.let { claim ->
            if (claim.attemptId != facts.attemptId || claim.nodeId != selection.nodeId) return null
        }
        return TeamRecoveryGrant(selection.sourceRequestId, journalRunId, selection, stored)
    }
}
