package io.zer0.muse.ui.groupchat

import java.util.UUID

internal data class GroupWhisperDraft(
    val chatId: String,
    val recipientId: String,
    val text: String = "",
    val messageId: String? = null,
) {
    fun edit(newText: String): GroupWhisperDraft = if (newText == text) this else copy(text = newText, messageId = null)

    fun canSend(recipientAvailable: Boolean): Boolean = recipientAvailable && text.isNotBlank()

    fun messageIdForSend(): String = messageId ?: UUID.randomUUID().toString()

    fun save(): ArrayList<String> = arrayListOf(chatId, recipientId, text, messageId.orEmpty())

    companion object {
        fun restore(chatId: String, saved: List<String>): GroupWhisperDraft? {
            if (saved.size != 4 || saved[0] != chatId || saved[1].isBlank()) return null
            val (_, recipientId, text, messageId) = saved
            return GroupWhisperDraft(chatId, recipientId, text, messageId.takeIf { it.isNotEmpty() })
        }
    }
}
