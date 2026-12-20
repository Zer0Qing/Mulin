package io.zer0.muse.ui.chat

import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.VerificationPrivacy
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
internal data class ChatInputDraft(
    val text: String = "",
    val documents: List<PendingDocument> = emptyList(),
    val imageRefs: List<String> = emptyList(),
    val reply: ChatReplyDraft? = null,
    val revision: String? = null,
    val branchId: String? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val fromAgentPrediction: Boolean = false,
) {
    val hasContent: Boolean get() = text.isNotBlank() || documents.isNotEmpty() || imageRefs.isNotEmpty() || reply != null

    // Check only new submissions. Existing drafts must still decode and round-trip without edits.
    fun refusesSubmission(): Boolean =
        VerificationPrivacy.refuseInput(text) ||
            documents.any { VerificationPrivacy.sensitive(it.content) || VerificationPrivacy.sensitive(it.name) } ||
            VerificationPrivacy.sensitive(reply?.customText.orEmpty()) || VerificationPrivacy.sensitive(reply?.excerpt.orEmpty())

    fun encode(): String = if (revision == null && branchId == null && documents.isEmpty() && imageRefs.isEmpty() &&
        reply == null && !fromAgentPrediction && !text.startsWith(PREFIX)
    ) {
        text
    } else {
        PREFIX + AppJson.encodeToString(serializer(), this)
    }

    fun withRevision(): ChatInputDraft = copy(revision = Uuid.random().toString())

    fun forBranch(branch: String, visibleMessages: Set<Uuid>): ChatInputDraft =
        copy(branchId = branch, reply = reply?.takeIf { it.sourceId in visibleMessages }).withRevision()

    fun forRestore(pendingTexts: List<String>, lastSentText: String?): ChatInputDraft {
        if (revision != null || imageRefs.isNotEmpty()) return this
        if (reply != null) {
            val body = buildSendText(text.trim(), documents.map { it.content })
            if (body.isBlank()) return this
            val submittedText = composeReplyText(reply.toSourceMessage(), reply.customText, body)
            return if (dropAlreadySentDraft(submittedText, pendingTexts, lastSentText).isBlank()) ChatInputDraft() else this
        }
        if (documents.isEmpty()) return ChatInputDraft(dropAlreadySentDraft(text, pendingTexts, lastSentText))
        val submittedText = buildSendText(text.trim(), documents.map { it.content })
        return if (dropAlreadySentDraft(submittedText, pendingTexts, lastSentText).isEmpty()) ChatInputDraft() else this
    }

    companion object {
        private const val PREFIX = "\u001eMuseDraft:1\n"

        fun capture(text: String, documents: List<PendingDocument>, replySource: UIMessage? = null, quoteOverride: String? = null) =
            ChatInputDraft(
                text = text,
                documents = documents.filter(PendingDocument::persistWithDraft).map { it.copy(uri = null) },
                reply = replySource?.let { ChatReplyDraft(it.id, it.role, it.content, quoteOverride) },
            )

        fun capture(state: ChatUiState, text: String = state.inputHistoryDraft ?: state.input) =
            capture(text, state.pendingDocuments, state.replyingTo, state.replyQuoteOverride)

        fun decode(value: String): ChatInputDraft {
            if (!value.startsWith(PREFIX)) return ChatInputDraft(text = value)
            return runCatching { AppJson.decodeFromString(serializer(), value.removePrefix(PREFIX)) }
                .onFailure { Logger.w("ChatInputDraft", "无法解析会话草稿: ${it.javaClass.simpleName}") }
                .getOrElse { ChatInputDraft(text = value) }
        }
    }
}
