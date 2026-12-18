package io.zer0.muse.ui.chat

import io.zer0.ai.core.ChatStopReason
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.muse.data.agentbot.BodyFollowUpInput
import io.zer0.muse.data.agentbot.BotConversationRecoveryContract
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.privacy.PiiGuard
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.transformer.InternalMarkupSanitizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class MainChatReplyRecovery {
    private var requested = false

    suspend fun <T> supplement(safelyCompleted: Boolean, sourceIsCurrent: () -> Boolean, request: suspend () -> T?): T? {
        currentCoroutineContext().ensureActive()
        if (!safelyCompleted || requested || !sourceIsCurrent()) return null
        requested = true
        val answer = request()
        currentCoroutineContext().ensureActive()
        return answer.takeIf { sourceIsCurrent() }
    }
}

internal fun acceptsReplyRecoveryStop(receivedDone: Boolean, finishReason: String?, completedReactionOnly: Boolean): Boolean {
    return receivedDone && !finishReason.isNullOrBlank() && (
        ChatStopReason.isNormalCompletion(finishReason) ||
            completedReactionOnly && ChatStopReason.isToolCallStop(finishReason)
        )
}

internal fun mainChatNeedsVisibleReply(
    body: String,
    userText: String,
    hasReaction: Boolean = false,
    hasVisiblePayload: Boolean = false,
): Boolean = mainChatNeedsBodyAfterStop(body, userText, hasReaction, hasVisiblePayload, streamInterrupted = false)

internal fun mainChatNeedsBodyAfterStop(
    body: String,
    userText: String,
    hasReaction: Boolean = false,
    hasVisiblePayload: Boolean = false,
    streamInterrupted: Boolean,
    hasCompletedToolResults: Boolean = false,
): Boolean = BotConversationRecoveryContract.missingBody(
    BodyFollowUpInput(
        rawAssistantText = body.takeUnless { MessageMarkers.isMissingVisibleReply(it) }.orEmpty(),
        userText = userText,
        hasVisiblePayload = hasVisiblePayload,
        streamInterrupted = streamInterrupted,
        hasCompletedToolResults = hasCompletedToolResults || hasReaction,
    ),
).shouldRunFollowUp

internal fun UIMessage.hasMainChatReplyPayload(): Boolean = imageUrls.any(String::isNotBlank) || imageBase64List.any(String::isNotBlank) ||
    !voiceUri.isNullOrBlank() || !videoFileUri.isNullOrBlank() ||
    attachments.isNotEmpty() || artifactIds.isNotEmpty() || callReceipt != null

internal fun List<UIMessage>.forVisibleReplyRecovery(reasoningRequiredForToolCalls: Boolean): List<UIMessage>? {
    val calls = flatMap { it.toolCalls.orEmpty() }.associateBy { it.id }
    return mapNotNull { message ->
        val content = if (message.role == MessageRole.ASSISTANT) {
            InternalMarkupSanitizer.exportContent(message.content)
        } else {
            message.content
        }
        val toolName = message.toolCallId?.let(calls::get)?.name.orEmpty()
        val sensitiveContent = ToolDataPrivacy.redactText(content) != content || PiiGuard.detect(content).isNotEmpty()
        val sensitiveToolResults = message.role == MessageRole.TOOL &&
            ToolDataPrivacy.safeResultForPersistence(toolName, content) != content
        val sensitiveCalls = message.toolCalls.orEmpty().any { call ->
            val canonical = runCatching { AppJson.parseToJsonElement(call.arguments).toString() }.getOrNull()
            canonical != ToolDataPrivacy.safeArgumentsForPersistence(call.name, call.arguments) ||
                PiiGuard.detect(call.arguments).isNotEmpty() ||
                ToolDataPrivacy.redactText(call.arguments) != call.arguments
        }
        val cannotStripReasoning = !message.toolCalls.isNullOrEmpty() &&
            (reasoningRequiredForToolCalls || message.thinkingSignature != null || message.thinkingEncryptedContent != null)
        if (sensitiveContent || sensitiveToolResults || sensitiveCalls || cannotStripReasoning) return null
        if (message.role == MessageRole.ASSISTANT && content.isBlank() && message.toolCalls.isNullOrEmpty() &&
            !message.hasMainChatReplyPayload()
        ) {
            return@mapNotNull null
        }
        message.copy(
            content = content.removeSuffix(MessageMarkers.NO_VISIBLE_REPLY),
            reasoning = null,
            thinkingSignature = null,
            thinkingEncryptedContent = null,
            reasoningOrigin = null,
            mood = null,
            reflection = null,
        )
    }
}

internal fun List<UIMessage>.withVisibleReplyInstruction(): List<UIMessage> {
    val instruction = "Give a concise visible answer to the user's original request. Use the results already available."
    val system = firstOrNull()?.takeIf { it.role == MessageRole.SYSTEM }
    return if (system == null) {
        listOf(UIMessage(role = MessageRole.SYSTEM, content = instruction)) + this
    } else {
        listOf(system.copy(content = "${system.content}\n\n$instruction")) + drop(1)
    }
}
