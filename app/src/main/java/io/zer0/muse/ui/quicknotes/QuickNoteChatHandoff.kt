package io.zer0.muse.ui.quicknotes

import io.zer0.muse.data.quicknote.QuickNoteEntity

internal data class QuickNoteChatText(
    val title: String,
    val body: String,
    val canSendTextAlone: Boolean,
) {
    val text: String = listOf(title, body).filter(String::isNotBlank).joinToString("\n")
    val supportsDirectSend: Boolean = canSendTextAlone && text == text.trim()
}

internal fun QuickNoteEntity.chatHandoffText(): QuickNoteChatText? {
    if (deleted) return null
    val body = if (encrypted) "" else content
    if (title.isBlank() && body.isBlank()) return null
    val attachments = attachmentsJson.trim()
    val canSendTextAlone = !encrypted && (attachments.isEmpty() || attachments == "[]")
    return QuickNoteChatText(title, body, canSendTextAlone)
}

internal data class QuickNoteChatRecipient(val id: String, val name: String)

internal data class QuickNoteSendConfirmation(
    val noteId: String,
    val text: QuickNoteChatText,
    val recipient: QuickNoteChatRecipient,
) {
    fun recipientFor(current: QuickNoteChatText): QuickNoteChatRecipient? = recipient.takeIf { current == text }
}

internal data class QuickNoteChatActions(
    val recipient: QuickNoteChatRecipient?,
    val opening: Boolean,
    val open: (QuickNoteChatText, QuickNoteChatRecipient?) -> Unit,
)

internal suspend fun finishQuickNoteChatHandoff(
    text: QuickNoteChatText,
    confirmedRecipient: QuickNoteChatRecipient?,
    showingDraft: () -> Boolean,
    canSendTo: suspend (QuickNoteChatRecipient) -> Boolean,
    send: () -> Unit,
    open: (keptAsDraft: Boolean) -> Unit,
) {
    if (!showingDraft()) return
    val sendConfirmed = confirmedRecipient != null && text.supportsDirectSend && canSendTo(confirmedRecipient)
    if (!showingDraft()) return
    if (sendConfirmed) send()
    open(confirmedRecipient != null && !sendConfirmed)
}
