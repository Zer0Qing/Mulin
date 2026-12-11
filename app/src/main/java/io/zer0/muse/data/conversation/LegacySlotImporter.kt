package io.zer0.muse.data.conversation

import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.session.MessageEntity
import kotlin.uuid.Uuid

data class ImportedSlot(
    val slotId: String,
    val messageId: String,
    val role: String,
    val logicalPosition: Long,
    val parentSlotId: String?,
)

/**
 * Builds stable logical slots from the existing message projection. It keeps
 * the selected variant of each user/assistant group and never rewrites message
 * content.
 */
object LegacySlotImporter {
    fun import(messages: List<MessageEntity>): List<ImportedSlot> {
        val projections = messages.associate { it.id to projectionId(it.id) }
        val originalIdByProjectionId = projections.entries.associate { (original, projection) -> projection.toString() to original }
        val tree = ConversationTree.build(messages.map { it.toUiProjection(projections) })
        var position = 0L
        val result = mutableListOf<ImportedSlot>()
        fun addAssistantSlot(selected: io.zer0.ai.core.UIMessage, parentSlotId: String?) {
            val originalId = originalIdByProjectionId[selected.id.toString()] ?: selected.id.toString()
            result += ImportedSlot("slot-$position", originalId, "ASSISTANT", ++position, parentSlotId)
        }
        tree.standaloneAssistantNodes.forEach { node ->
            node.currentVariant?.let { addAssistantSlot(it, parentSlotId = null) }
        }
        tree.userNodes.forEach { user ->
            val userVariant = user.currentVariant ?: return@forEach
            val userSlotId = "slot-$position"
            val userMessage = userVariant.message
            val originalUserId = originalIdByProjectionId[userMessage.id.toString()] ?: userMessage.id.toString()
            result += ImportedSlot(
                slotId = userSlotId,
                messageId = originalUserId,
                role = "USER",
                logicalPosition = ++position,
                parentSlotId = null,
            )
            userVariant.assistantNodes.forEach { assistant ->
                assistant.currentVariant?.let { addAssistantSlot(it, userSlotId) }
            }
        }
        return result
    }

    private fun MessageEntity.toUiProjection(projections: Map<String, Uuid>): io.zer0.ai.core.UIMessage {
        // Rewrite references with the same IDs as their targets so legacy branches can be attached.
        fun projectedReference(reference: String?): String? = reference?.let { projections[it]?.toString() ?: it }

        return io.zer0.ai.core.UIMessage(
            id = projections.getValue(id),
            role = io.zer0.ai.core.MessageRole.valueOf(role),
            content = content,
            createdAt = createdAt,
            parentGroupId = projectedReference(parentMessageId ?: parentGroupId),
            parentMessageId = projectedReference(parentMessageId),
            variantGroupId = variantGroupId,
            variantIndex = variantIndex,
            variantCount = variantCount,
        )
    }

    private fun projectionId(rawId: String): Uuid = runCatching { Uuid.parse(rawId) }.getOrElse {
        Uuid.parse(java.util.UUID.nameUUIDFromBytes("muse-legacy-message:$rawId".toByteArray(Charsets.UTF_8)).toString())
    }
}
