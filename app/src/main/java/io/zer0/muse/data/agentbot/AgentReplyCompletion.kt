package io.zer0.muse.data.agentbot

import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.ChatStopReason
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.UIMessage
import io.zer0.muse.privacy.PiiGuard
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.chat.VisibleReplyPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class AgentReplyFailure {
    MISSING,
    INCOMPLETE,
    RATE_LIMITED,
    BLOCKED;

    val canRetry: Boolean get() = this != BLOCKED
}

@Serializable
internal data class AgentReplyRecoveryRoute(val providerId: String, val modelId: String)

internal fun agentReplyFailure(code: String): AgentReplyFailure? = AgentReplyFailure.entries.firstOrNull { it.name == code }

internal object AgentReplyCompletion {
    private const val ANSWER_ONLY_PROMPT =
        "Answer the latest user message directly in the requested language and format. " +
            "Respect explicit instructions about when to stay silent. Return only the visible answer. " +
            "Do not call tools, repeat actions, or include internal notes. " +
            "If an answer would require an action or information you do not have, explain that without claiming it happened."

    private val imageMimeTypes = setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/bmp", "image/avif")
    private val identityText = Regex(
        """(?i)\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}\b|(?<!\d)\+?\d[\d ()-]{7,}\d(?!\d)|-----BEGIN [^-\r\n]+PRIVATE KEY-----|身份证(?:号)?\s*[:：=]|住址\s*[:：=]""",
    )
    fun failureFor(reason: String?, error: String?): AgentReplyFailure? {
        if (ChatStopReason.isSafetyStop(reason) || ChatStopReason.isSafetyError(error)) return AgentReplyFailure.BLOCKED
        val message = error.orEmpty().lowercase()
        if (listOf("429", "rate_limit", "rate limit", "too many requests").any { it in message }) {
            return AgentReplyFailure.RATE_LIMITED
        }
        return if (error != null || ChatStopReason.isLengthLimited(reason)) AgentReplyFailure.INCOMPLETE else null
    }

    fun errorMessage(message: String, cause: Throwable?): String =
        if ((cause as? ProviderException)?.httpCode == 429) "429" else message

    fun hasCompleted(reason: String?, reactionOnlyToolRound: Boolean = false): Boolean =
        ChatStopReason.isNormalCompletion(reason) || reactionOnlyToolRound && ChatStopReason.isToolCallStop(reason)

    fun isSafeText(text: String): Boolean =
        ToolDataPrivacy.redactText(text) == text && !identityText.containsMatchIn(text) && PiiGuard.detect(text).isEmpty()

    fun isSafeContext(messages: List<UIMessage>): Boolean = messages.all { message ->
        message.role != MessageRole.TOOL && message.toolCalls.isNullOrEmpty() &&
            message.attachments.isEmpty() && message.quotedContent.isNullOrBlank() &&
            message.imageUrls.isEmpty() && message.imageBase64List.isEmpty() && message.voiceUri == null &&
            message.videoFileUri == null && isSafeText(message.content)
    }

    fun displayText(text: String): String = InternalMarkupSanitizer.stripForDisplay(text)
        .takeIf(VisibleReplyPolicy::hasText).orEmpty()

    data class StatusFollowUp(val taskId: String, val status: String)

    fun statusForFollowUp(round: List<UIMessage>, sentResults: List<UIMessage>): StatusFollowUp? {
        val call = round.singleOrNull { it.role == MessageRole.ASSISTANT }?.toolCalls?.singleOrNull() ?: return null
        val result = round.singleOrNull { it.role == MessageRole.TOOL } ?: return null
        if (call.name != AgentStreamCoordinator.TOOL_MISSION_STATUS || call.id.isBlank() || call.id != result.toolCallId ||
            sentResults.singleOrNull()?.let { it.toolCallId == call.id && it.content == result.content } != true
        ) {
            return null
        }
        // 只传枚举状态，不把任务描述、工具参数、时间戳或旧摘要重新发送给模型。
        val fields = runCatching { io.zer0.common.AppJson.parseToJsonElement(result.content) as? JsonObject }.getOrNull()
            ?: return null
        val status = (fields["current_task_status"] as? JsonPrimitive)?.content ?: return null
        val taskId = (fields["task_id"] as? JsonPrimitive)?.content ?: return null
        if (taskId.isBlank() || status !in BotTaskStatus.ALL) return null
        return StatusFollowUp(taskId, status)
    }

    fun answerMessages(messages: List<UIMessage>): List<UIMessage> {
        val visibleContext = messages.map { message ->
            val content = if (message.role == MessageRole.ASSISTANT) displayText(message.content) else message.content
            UIMessage(role = message.role, content = content, imageBase64List = message.imageBase64List)
        }.toMutableList()
        val instructionIndex = visibleContext.indexOfFirst { it.role != MessageRole.SYSTEM }.takeIf { it >= 0 } ?: visibleContext.size
        visibleContext.add(instructionIndex, UIMessage(role = MessageRole.SYSTEM, content = ANSWER_ONLY_PROMPT))
        return visibleContext
    }

    fun imageUrl(event: ChatStreamEvent.ImageDelta): String? {
        val mime = event.mimeType.lowercase()
        val encoded = event.imageBase64.trim()
        if (mime !in imageMimeTypes || encoded.length < 12) return null
        val header = try {
            java.util.Base64.getMimeDecoder().decode(encoded.take(24)).toString(Charsets.ISO_8859_1)
        } catch (malformed: IllegalArgumentException) {
            return null // An invalid image fragment has no visible payload to publish.
        }
        val recognizable = when (mime) {
            "image/png" -> header.startsWith("\u0089PNG\r\n\u001a\n")
            "image/jpeg" -> header.startsWith("\u00ff\u00d8\u00ff")
            "image/webp" -> header.startsWith("RIFF") && header.startsWith("WEBP", 8)
            "image/gif" -> header.startsWith("GIF89a") || header.startsWith("GIF87a")
            "image/bmp" -> header.startsWith("BM")
            "image/avif" -> header.startsWith("ftypavif", 4) || header.startsWith("ftypavis", 4)
            else -> false
        }
        return if (recognizable) "data:$mime;base64,$encoded" else null
    }

    data class Answer(
        val text: String = "",
        val images: List<String> = emptyList(),
        val failure: AgentReplyFailure? = null,
    )

    suspend fun readAnswer(events: Flow<ChatStreamEvent>, userText: String): Answer {
        val text = StringBuilder()
        val images = linkedSetOf<String>()
        var finishReason: String? = null
        var done = false
        var error: String? = null
        var invalidAnswer = false
        events.collect { event ->
            when (event) {
                is ChatStreamEvent.ContentDelta -> if (done) invalidAnswer = true else text.append(event.delta)
                is ChatStreamEvent.ImageDelta -> if (done) invalidAnswer = true else imageUrl(event)?.let(images::add)
                is ChatStreamEvent.Done -> {
                    if (done) invalidAnswer = true
                    done = true
                    finishReason = event.finishReason
                }
                is ChatStreamEvent.Error -> error = errorMessage(event.message, event.throwable)
                is ChatStreamEvent.StreamInterrupted -> error = errorMessage(event.message, event.throwable)
                is ChatStreamEvent.ToolCallDelta, is ChatStreamEvent.FallbackNotice -> invalidAnswer = true
                is ChatStreamEvent.ReasoningDelta, is ChatStreamEvent.CitationDelta, is ChatStreamEvent.UsageDelta -> Unit
            }
        }
        val failure = failureFor(finishReason, error)
        if (failure != null) return Answer(failure = failure)
        if (invalidAnswer || !done || !hasCompleted(finishReason)) return Answer(failure = AgentReplyFailure.INCOMPLETE)
        val raw = text.toString()
        if (VisibleReplyPolicy.needsAnswer(raw, userText, hasVisiblePayload = images.isNotEmpty())) {
            return Answer(failure = AgentReplyFailure.MISSING)
        }
        val displayed = displayText(raw)
        if (displayed.isBlank() && images.isEmpty()) return Answer(failure = AgentReplyFailure.MISSING)
        return Answer(displayed, images.toList())
    }
}
