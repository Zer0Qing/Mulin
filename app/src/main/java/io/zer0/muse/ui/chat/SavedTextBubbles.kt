package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.zer0.ai.core.UserBubblePart
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
data class SavedTextBubble(val text: String, val id: Uuid = Uuid.random())

internal fun List<SavedTextBubble>.select(ids: List<Uuid>): List<SavedTextBubble> {
    if (ids.isEmpty() || ids.size != ids.toSet().size) return emptyList()
    return filter { it.id in ids }.takeIf { it.size == ids.size }.orEmpty()
}

internal fun List<SavedTextBubble>.edit(id: Uuid, text: String): List<SavedTextBubble> =
    map { if (it.id == id) it.copy(text = text.trim()) else it }

internal fun List<SavedTextBubble>.outgoingBody(): String = joinToString("\n\n", transform = SavedTextBubble::text)

internal fun List<SavedTextBubble>.asUserBubbleParts(): List<UserBubblePart> =
    if (size < 2) emptyList() else map { UserBubblePart(it.text, imageCount = 0, attachmentCount = 0) }

internal fun textDraftSplitPreview(recipient: String, text: String): ChatDraftSplitPreview? {
    val parts = splitChatBubbleText(text.trim()).map(String::trim).filter(String::isNotEmpty)
    if (parts.size < 2) return null
    val limited = if (parts.size <= MAX_PENDING_SEND_QUEUE) {
        parts
    } else {
        parts.take(MAX_PENDING_SEND_QUEUE - 1) + parts.drop(MAX_PENDING_SEND_QUEUE - 1).joinToString("\n\n")
    }
    return ChatDraftSplitPreview(recipient, ComposerDraftSnapshot(text, emptyList(), emptyList(), null, null), limited)
}

internal data class SavedTextQueueControls(
    val sessionId: String,
    val items: List<SavedTextBubble>,
    val canSend: Boolean,
    val saving: Boolean,
    val onSend: (List<Uuid>) -> Unit,
    val onEdit: suspend (Uuid, String) -> Boolean,
    val onRemove: (Uuid) -> Unit,
    val onClear: () -> Unit,
)

@Composable
internal fun SavedTextQueue(controls: SavedTextQueueControls) {
    if (controls.items.isEmpty()) return
    val preview = remember(controls.items, controls.sessionId) {
        controls.items.map {
            PendingMessage(text = it.text, id = it.id, sessionId = controls.sessionId, autoSteer = false, queueOrder = 0)
        }
    }
    PendingQueueBar(
        queue = preview,
        canSend = controls.canSend,
        canEdit = true,
        saving = controls.saving,
        onSend = { controls.onSend(listOf(it)) },
        onSendGroup = controls.onSend,
        onEdit = controls.onEdit,
        onRemove = controls.onRemove,
        onClear = controls.onClear,
    )
}
