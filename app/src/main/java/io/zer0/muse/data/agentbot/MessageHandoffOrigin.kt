package io.zer0.muse.data.agentbot

import io.zer0.ai.core.MessageRole
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.data.session.MessageEntity
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
internal data class MessageHandoffOrigin(
    val sourceAssistantId: String,
    val sourceSessionId: String,
    val sourceMessageId: String,
    val sourceVersion: String,
    val targetAssistantId: String,
    val targetSessionId: String,
    val spaceId: String,
    val materialVersion: String,
) {
    // 预留独立的请求编号空间，避免来源账本丢失时退化成普通计划。
    val requestId: String
        get() {
            val hex = goalLedgerKey(
                "message-handoff-v1", sourceAssistantId, sourceSessionId, sourceMessageId, sourceVersion,
                targetAssistantId, targetSessionId, spaceId, materialVersion,
            )
            return "b07a${hex.substring(4, 8)}-${hex.substring(8, 12)}-8${hex.substring(13, 16)}-" +
                "a${hex.substring(17, 20)}-${hex.substring(20, 32)}"
        }

    val eventKey: String get() = handoffPrefix(sourceSessionId) + requestId
    val taskKey: String get() = "handoff-task:$requestId"

    fun targets(scope: BotGoalScope): Boolean =
        targetAssistantId == scope.botId && targetSessionId == scope.sessionId && spaceId == scope.spaceId

    fun matches(row: MessageEntity, owner: String): Boolean =
        sourceAssistantId == owner && row.sessionId == sourceSessionId && row.id == sourceMessageId &&
            row.activeHandoffMessage() && row.handoffVersion() == sourceVersion
}

internal fun handoffPrefix(sessionId: String): String = "handoff-source:" + Hashing.sha256Hex(sessionId) + ":"

internal fun isHandoffRequest(id: String): Boolean = id.startsWith("b07a") && id.length == 36 && id[14] == '8' && id[19] == 'a' &&
    runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

internal fun MessageEntity.activeHandoffMessage(): Boolean =
    id.isNotBlank() && sessionId.isNotBlank() && deletedAt == null && !superseded &&
        role in setOf(MessageRole.USER.name, MessageRole.ASSISTANT.name) &&
        variantCount > 0 && variantIndex in 0 until variantCount && content.isNotBlank()

internal fun MessageEntity.handoffVersion(): String = goalLedgerKey(
    sessionId, id, role, createdAt.toString(), seq.toString(), commitSeq.toString(),
    variantGroupId.orEmpty(), variantIndex.toString(), variantCount.toString(),
    parentMessageId.orEmpty(), parentGroupId.orEmpty(), replyToMessageId.orEmpty(),
    Hashing.sha256Hex(content), Hashing.sha256Hex(attachmentsJson),
    Hashing.sha256Hex(imageBase64Json), Hashing.sha256Hex(imageUrlsJson),
)

@Serializable
internal data class StoredMessageHandoff(val origin: MessageHandoffOrigin, val requestVersion: String) {
    fun encoded(): String = AppJson.encodeToString(serializer(), this)

    fun matchesRequest(row: MessageEntity): Boolean =
        row.sessionId == origin.targetSessionId && row.id == origin.requestId && row.role == MessageRole.USER.name &&
            row.activeHandoffMessage() && row.handoffVersion() == requestVersion

    companion object {
        fun read(event: BotEventEntity): StoredMessageHandoff? {
            if (event.kind != BotEventKind.HANDOFF_REQUEST || event.consumedAt <= 0) return null
            val saved = runCatching { AppJson.decodeFromString(serializer(), event.payloadRef) }.getOrNull() ?: return null
            val origin = saved.origin
            return saved.takeIf {
                event.eventId == origin.requestId && event.dedupeKey == origin.eventKey &&
                    event.botId == origin.targetAssistantId && event.originSessionId == origin.targetSessionId
            }
        }
    }
}

internal data class HandoffDestination(
    val origin: MessageHandoffOrigin,
    val assistantName: String,
    val proposalId: String?,
    val taskId: String?,
    val taskRevision: Int?,
    val runId: String?,
    val status: String?,
    val generation: Long,
    val approvedReceiptId: String? = null,
) {
    fun permitsResult(task: BotTaskEntity, run: TaskRunEntity?, decision: ReviewDecision): Boolean {
        if (task.status != BotTaskStatus.SUCCEEDED || run == null || !ownsAttempt(task, run, generation)) return false
        return decision.publicationAllowed && decision.disposition == ReviewDisposition.ACCEPT &&
            decision.finalState == BotTaskStatus.SUCCEEDED && decision.taskRevision == task.revision &&
            decision.publicationKey == PublicationService.publicationKeyFor(task.taskId, run.runId, task.revision)
    }

    fun ownsAttempt(task: BotTaskEntity, latest: TaskRunEntity?, currentGeneration: Long): Boolean =
        generation == currentGeneration && taskId == task.taskId && taskRevision == task.revision &&
            task.originSessionId == origin.targetSessionId && task.botId == origin.targetAssistantId &&
            runId == latest?.runId && (latest == null || latest.taskId == taskId && latest.taskRevision == taskRevision)
}
