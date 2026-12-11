package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import io.zer0.muse.ui.chat.chatShareBody

internal fun PublishedMessage.hasAgentUserInput(): Boolean =
    role == Role.USER && (text.isNotBlank() || imageBase64List.any(String::isNotBlank))

internal fun agentMessageExcerpt(message: PublishedMessage): String =
    chatShareBody(message.text, isUser = message.role == Role.USER)
        .lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty().take(120)

internal fun agentMessageRetrySources(messages: List<PublishedMessage>): Map<String, PublishedMessage> = buildMap {
    var latestQuestion: PublishedMessage? = null
    for (message in messages) {
        when (message.role) {
            Role.USER -> {
                latestQuestion = message.takeIf(PublishedMessage::hasAgentUserInput)
                latestQuestion?.let { put(message.messageId, it) }
            }
            Role.BOT -> latestQuestion?.let { put(message.messageId, it) }
        }
    }
}
