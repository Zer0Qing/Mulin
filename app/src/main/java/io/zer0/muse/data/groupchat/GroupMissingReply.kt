package io.zer0.muse.data.groupchat

import io.zer0.ai.core.ModelReference
import java.util.UUID

// This row keeps the retry route and source link in the existing message schema.
internal const val GROUP_MISSING_REPLY = "missing_reply"

internal data class GroupMissingReply(
    val status: GroupChatMessageEntity,
    val source: GroupChatMessageEntity,
    val route: ModelReference,
)

internal fun GroupChatMessageEntity.isMissingReply() = messageType == GROUP_MISSING_REPLY

internal fun GroupChatMessageEntity.isSourceForMissingReply(status: GroupChatMessageEntity): Boolean =
    status.isMissingReply() && status.senderType == "assistant" && status.replyToId == id &&
        status.chatId == chatId && senderType == "user" && messageType == "normal" &&
        if (status.whisperTargetId == null) {
            whisperTargetId == null
        } else {
            status.whisperTargetId == "local_user" && whisperTargetId == status.senderId
        }

internal fun groupMissingReplyId(checkpoint: GroupChatGenerationLedgerEntity, memberId: String, sourceId: String): String =
    UUID.nameUUIDFromBytes(
        "group-missing:${groupPartialReplyId(checkpoint, memberId, sourceId)}".encodeToByteArray(),
    ).toString()
