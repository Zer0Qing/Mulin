package io.zer0.muse.ui.chat

import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.data.session.SessionRepository
import kotlin.uuid.Uuid

internal suspend fun PendingMessage.toStoredQueueEntry(repository: SessionRepository): MessageOutboxEntity {
    val owner = requireNotNull(sessionId)
    val draft = ComposerDraftSnapshot(text, images, documents, replySource, replyOverride).toDraft()
        .copy(imageRefs = repository.persistQueueImages(owner, images))
    return MessageOutboxEntity(
        id = id.toString(),
        sessionId = owner,
        text = text,
        userMessageId = id.toString(),
        assistantMessageId = "",
        createdAt = System.currentTimeMillis(),
        replyToMessageId = replySource?.id?.toString(),
        payloadJson = AppJson.encodeToString(ChatOutboxPayload(composer = draft)),
        queueOrder = queueOrder,
    )
}

internal suspend fun MessageOutboxEntity.toPendingComposerMessage(
    repository: SessionRepository,
    generation: Long,
): PendingMessage {
    val order = requireNotNull(queueOrder)
    val draft = requireNotNull(AppJson.decodeFromString<ChatOutboxPayload>(requireNotNull(payloadJson)).composer)
    reservePendingQueueOrder(order)
    return PendingMessage(
        id = Uuid.parse(id),
        sessionId = sessionId,
        text = draft.text,
        images = repository.readDraftImages(draft.imageRefs),
        documents = draft.documents,
        replySource = draft.reply?.toSourceMessage(),
        replyOverride = draft.reply?.customText,
        // The generation this message originally followed may have ended before restart.
        autoSteer = false,
        storageGeneration = generation,
        queueOrder = order,
    )
}
