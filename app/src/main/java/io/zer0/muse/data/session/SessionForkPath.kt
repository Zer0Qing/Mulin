package io.zer0.muse.data.session

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.delegationReceiptGroupId
import kotlin.uuid.Uuid

internal fun selectSessionForkMessages(prefix: List<MessageEntity>, anchorId: String): List<MessageEntity>? {
    val living = prefix.filter { it.deletedAt == null }
    val ids = living.associate { it.id to (Uuid.parseOrNull(it.id) ?: Uuid.random()) }
    val anchor = ids[anchorId] ?: return null
    fun mappedRef(ref: String?): String? = ref?.let { ids[it]?.toString() ?: it }

    // The tree only needs identity, ordering and role data to find the branch.
    val projection = living.mapIndexed { index, row ->
        val id = ids.getValue(row.id)
        UIMessage(
            id = id,
            role = MessageRole.entries.firstOrNull { it.name == row.role } ?: MessageRole.USER,
            content = row.content,
            createdAt = row.createdAt,
            // The database breaks legacy ties by its raw id, including ids that are not UUIDs.
            seq = index + 1L,
            commitSeq = index + 1L,
            variantGroupId = if (row.variantGroupId == delegationReceiptGroupId(row.id)) {
                delegationReceiptGroupId(id.toString())
            } else {
                mappedRef(row.variantGroupId)
            },
            variantIndex = row.variantIndex,
            variantCount = row.variantCount,
            parentGroupId = mappedRef(row.parentGroupId),
            parentMessageId = mappedRef(row.parentMessageId),
            toolCallInfo = row.toolCallInfoJson?.let { payload ->
                runCatching { AppJson.decodeFromString(ToolCallInfo.serializer(), payload) }
                    .onFailure { Logger.w("SessionFork", "Could not decode tool card metadata: ${it.javaClass.simpleName}") }
                    .getOrNull()
            },
            callReceipt = row.callReceiptJson?.decodeCallReceipt(),
        )
    }
    val tree = ConversationTree.build(projection).selectMessageVersion(anchor) ?: return null
    val selected = tree.displayMessages
    val end = selected.indexOfFirst { it.id == anchor }
    if (end < 0) return null
    val path = selected.take(end + 1)
    val selectedIds = path.mapTo(mutableSetOf()) { it.id }
    val pathMessageIds = selectedIds.mapTo(mutableSetOf(), Uuid::toString)
    val pathRefs = path.mapNotNullTo(pathMessageIds.toMutableSet(), UIMessage::variantGroupId)

    // A variant group can have the same key as a deleted predecessor.
    if (path.any { message ->
            message.parentMessageId?.let { it !in pathMessageIds } == true ||
                message.parentGroupId?.let { it !in pathRefs } == true
        }
    ) {
        return null
    }

    // The renderer places some receipts after their owner; the prefix still bounds their commits.
    val trailingReceipts = selected.drop(end + 1).takeWhile { message ->
        message.parentMessageId == anchor.toString() &&
            (message.variantGroupId == delegationReceiptGroupId(message.id.toString()) || message.toolCallInfo != null)
    }
    trailingReceipts.mapTo(selectedIds) { it.id }
    val leadingSystem = living.takeWhile { it.role == MessageRole.SYSTEM.name && it.parentMessageId == null && it.parentGroupId == null }
    leadingSystem.mapTo(selectedIds) { ids.getValue(it.id) }
    return living.filter { ids.getValue(it.id) in selectedIds }
}
