package io.zer0.muse.data.session

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlin.uuid.Uuid

// Tree membership only needs ordering and parent relations.
data class DailyBriefingTreeRow(
    val id: String,
    val role: String,
    val createdAt: Long,
    val seq: Long,
    val commitSeq: Long,
    val variantGroupId: String?,
    val variantIndex: Int,
    val variantCount: Int,
    val parentGroupId: String?,
    val parentMessageId: String?,
    val toolCallInfoJson: String?,
    val callReceiptJson: String?,
) {
    internal fun toTreeMessage(): UIMessage? {
        val messageId = Uuid.parseOrNull(id) ?: return null
        return UIMessage(
            id = messageId,
            role = runCatching { MessageRole.valueOf(role) }.getOrDefault(MessageRole.USER),
            content = "",
            createdAt = createdAt,
            seq = seq,
            commitSeq = commitSeq,
            variantGroupId = variantGroupId,
            variantIndex = variantIndex,
            variantCount = variantCount,
            parentGroupId = parentGroupId,
            parentMessageId = parentMessageId,
            toolCallInfo = toolCallInfoJson?.let { raw ->
                runCatching { AppJson.decodeFromString(ToolCallInfo.serializer(), raw) }.onFailure {
                    Logger.w("DailyBriefingTreeRow", "Could not recover the tool message relationship", it)
                }.getOrNull()
            },
            callReceipt = callReceiptJson?.decodeCallReceipt(),
        )
    }
}
