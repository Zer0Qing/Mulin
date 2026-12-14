package io.zer0.muse.backup

import io.zer0.muse.data.agentbot.ApprovalRequestEntity
import io.zer0.muse.data.agentbot.ApprovalService
import io.zer0.muse.data.agentbot.ApprovalStatus
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.ROUTINE_WORKFLOW_STEP_PREFIX

internal fun normalizeBotTaskForRestore(task: BotTaskEntity, now: Long): BotTaskEntity {
    val restoreNeedsReview = task.status == BotTaskStatus.RUNNING ||
        task.status == BotTaskStatus.CANCEL_REQUESTED ||
        (
            (task.nativeLive || task.requestMessageId.startsWith(ROUTINE_WORKFLOW_STEP_PREFIX)) &&
                !BotTaskStatus.isTerminal(task.status)
            )
    if (restoreNeedsReview) {
        return task.copy(status = BotTaskStatus.UNKNOWN, nativeLive = false, updatedAt = now)
    }
    return if (task.nativeLive) task.copy(nativeLive = false) else task
}

internal fun normalizeBotApprovalForRestore(approval: ApprovalRequestEntity, now: Long): ApprovalRequestEntity {
    // The portable backup cannot restore a live approval's process and execution fence.
    if (approval.nativeLiveStateVersion == null ||
        approval.status != ApprovalStatus.PENDING && approval.status != ApprovalStatus.APPROVED
    ) {
        return approval
    }
    return approval.copy(
        status = ApprovalStatus.INVALIDATED,
        resolvedAt = now,
        decisionActor = ApprovalService.ACTOR_SYSTEM,
        decisionReason = "restore_requires_user_review",
    )
}
