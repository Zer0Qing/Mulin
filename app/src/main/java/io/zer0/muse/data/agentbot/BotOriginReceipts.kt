package io.zer0.muse.data.agentbot

import io.zer0.muse.data.session.MuseDb

internal fun BotTaskReceiptIdentity.noticeKey(): String = listOf(assistantId, originSessionId, taskId, runId, deliveryTarget.stableKey)
    .joinToString(separator = "", prefix = "task-receipt:") { "${it.length}:$it" }

internal fun BotTaskReceiptIdentity.publicationKey(revision: Int): String = PublicationService.publicationKeyFor(taskId, runId, revision)

internal fun BotTaskReceiptIdentity.failureKey(revision: Int): String = publicationKey(revision) + ":failure"

internal fun BotLiveProgressEvent.terminalOutcome(): BotTaskReceiptOutcome? = when (kind) {
    BotLiveProgressKind.COMPLETED -> if (milestone == BotTaskStatus.PARTIAL) {
        BotTaskReceiptOutcome.NEEDS_VERIFICATION
    } else {
        BotTaskReceiptOutcome.DONE
    }
    BotLiveProgressKind.FAILED -> BotTaskReceiptOutcome.FAILED
    BotLiveProgressKind.CANCELLED -> if (milestone == "cancelled-with-unresolved") {
        BotTaskReceiptOutcome.NEEDS_VERIFICATION
    } else {
        BotTaskReceiptOutcome.STOPPED
    }
    BotLiveProgressKind.UNKNOWN -> BotTaskReceiptOutcome.NEEDS_VERIFICATION
    BotLiveProgressKind.ACCEPTED, BotLiveProgressKind.MILESTONE, BotLiveProgressKind.CHECKPOINT,
    BotLiveProgressKind.NEEDS_USER, BotLiveProgressKind.CONTROL_APPLIED, BotLiveProgressKind.BLOCKED,
    BotLiveProgressKind.RISK, BotLiveProgressKind.PAUSED, BotLiveProgressKind.TAKEN_OVER,
    BotLiveProgressKind.RETURNED,
    -> null
}

/** 与实际写入共用事务。只从已提交的记录恢复身份，失败或回滚不会提前占用回执。 */
internal suspend fun MuseDb.previousOriginReceipt(
    identity: BotTaskReceiptIdentity,
    revision: Int,
    outcome: BotTaskReceiptOutcome,
): String? {
    check(identity.deliveryTarget == BotReceiptDeliveryTarget.OriginConversation)
    val messageId = publicationOutboxDao().terminalReceiptId(
        identity.assistantId,
        identity.originSessionId,
        identity.taskId,
        identity.runId,
        listOf("pk:${identity.publicationKey(revision)}", "pk:${identity.failureKey(revision)}"),
    )
    val candidate = BotTaskReceipt(identity, outcome, summary = "")
    val committed = if (messageId == null) emptyList() else listOf(candidate)
    return when (BotTaskReceiptDeduplicator(committed).record(candidate)) {
        is ReceiptRecordResult.DuplicateSuppressed -> messageId
        is ReceiptRecordResult.Accepted -> null
    }
}
