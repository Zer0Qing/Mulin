package io.zer0.muse.data.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.GenerationCheckpointEntity
import io.zer0.muse.data.session.MessageOutboxEntity
import kotlin.uuid.Uuid

data class ChatMessageAddress(
    val id: String,
    val role: String,
    val createdAt: Long,
    val seq: Long,
    val commitSeq: Long,
    val variantGroupId: String?,
    val variantIndex: Int,
    val parentGroupId: String?,
    val parentMessageId: String?,
)

internal data class ChatMessageDeletion(val ids: Set<String>, val previewId: String?)

internal fun pendingChatMessageAddresses(
    committed: List<ChatMessageAddress>,
    outbox: List<MessageOutboxEntity>,
    checkpoints: List<GenerationCheckpointEntity>,
): List<ChatMessageAddress> {
    val known = committed.mapTo(HashSet()) { it.id }
    var seq = committed.maxOfOrNull { maxOf(it.commitSeq, it.seq) } ?: 0L
    return buildList {
        fun addUncommitted(id: String, role: MessageRole, createdAt: Long, userId: String? = null) {
            if (id.isBlank() || !known.add(id)) return
            add(ChatMessageAddress(id, role.name, createdAt, ++seq, 0L, null, 0, userId, userId))
        }
        // Accepted sends without a message row occupy the end of the conversation in queue order.
        outbox.forEach { row ->
            addUncommitted(row.userMessageId, MessageRole.USER, row.createdAt)
            addUncommitted(row.assistantMessageId, MessageRole.ASSISTANT, row.createdAt, row.userMessageId)
        }
        checkpoints.forEach { row ->
            addUncommitted(row.assistantMessageId, MessageRole.ASSISTANT, row.createdAt, row.userMessageId)
        }
    }
}

internal fun planChatMessageDeletion(
    rows: List<ChatMessageAddress>,
    requested: Set<String>,
    includeFollowing: Boolean,
    previousTree: ConversationTree,
): ChatMessageDeletion {
    val messages = rows.mapNotNull { row ->
        val id = Uuid.parseOrNull(row.id) ?: return@mapNotNull null
        UIMessage(
            id = id,
            role = MessageRole.entries.firstOrNull { it.name == row.role } ?: MessageRole.USER,
            content = "",
            createdAt = row.createdAt,
            seq = row.seq,
            commitSeq = row.commitSeq,
            variantGroupId = row.variantGroupId,
            variantIndex = row.variantIndex,
            parentGroupId = row.parentGroupId,
            parentMessageId = row.parentMessageId,
        )
    }
    val tree = ConversationTree.build(messages, previousTree)
    val roots = rows.filter { it.id in requested }.mapTo(linkedSetOf()) { it.id }
    if (includeFollowing && roots.isNotEmpty()) {
        val anchor = roots.single()
        if (!collectFollowing(tree, anchor, roots)) {
            rows.dropWhile { it.id != anchor }.forEach { roots.add(it.id) }
        }
    }
    val exactChildren = rows.filter { it.parentMessageId != null }.groupBy { it.parentMessageId }
    val inferredReplies = tree.userNodes.flatMap { it.variants }.associate { variant ->
        variant.message.id.toString() to variant.assistantNodes.flatMap { it.variants }.filter { it.parentMessageId == null }
    }
    val placedReplies = inferredReplies.values.flatten().mapTo(HashSet()) { it.id.toString() }
    val otherChildren = rows.filter { it.parentMessageId == null && it.parentGroupId != null && it.id !in placedReplies }
        .groupBy { it.parentGroupId }
    val deleted = linkedSetOf<String>()
    val queue = ArrayDeque(roots)
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        if (!deleted.add(id)) continue
        exactChildren[id]?.forEach { queue.add(it.id) }
        inferredReplies[id]?.forEach { queue.add(it.id.toString()) }
        otherChildren[id]?.forEach { queue.add(it.id) }
    }
    val remaining = tree.removeMessages(deleted.mapNotNullTo(HashSet()) { Uuid.parseOrNull(it) })
    val previewId = remaining.displayMessages.lastOrNull()?.id?.toString() ?: rows.lastOrNull { it.id !in deleted }?.id
    return ChatMessageDeletion(deleted, previewId)
}

private fun collectFollowing(tree: ConversationTree, anchor: String, roots: MutableSet<String>): Boolean {
    val standaloneIndex = tree.standaloneAssistantNodes.indexOfFirst { node -> node.variants.any { it.id.toString() == anchor } }
    var found = standaloneIndex >= 0
    if (found) {
        tree.standaloneAssistantNodes.drop(standaloneIndex).forEach { node -> node.variants.forEach { roots.add(it.id.toString()) } }
    }
    for (user in tree.userNodes) {
        if (found || user.variants.any { it.message.id.toString() == anchor }) {
            // The full turn starts at the question, including its alternate versions.
            user.variants.forEach { roots.add(it.message.id.toString()) }
            found = true
            continue
        }
        for (variant in user.variants) {
            val index = variant.assistantNodes.indexOfFirst { node -> node.variants.any { it.id.toString() == anchor } }
            if (index < 0) continue
            variant.assistantNodes.drop(index).forEach { node -> node.variants.forEach { roots.add(it.id.toString()) } }
            found = true
            break
        }
    }
    return found
}
