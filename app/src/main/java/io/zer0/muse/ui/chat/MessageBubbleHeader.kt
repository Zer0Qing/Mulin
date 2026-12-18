package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun MessageBubbleHeader(
    message: UIMessage,
    showAvatar: Boolean,
    showTimestamp: Boolean,
    chatPreferences: ChatPreferences,
    assistant: AssistantEntity?,
    showDateSeparator: Boolean,
    showContextDivider: Boolean,
    contextCheckpointTotalCovered: Int,
    contextDividerExpanded: Boolean,
    onToggleContextDivider: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
        modifier
            .fillMaxWidth(),
    ) {
        if (showDateSeparator) {
            DateSeparator(timestamp = message.createdAt)
        }
        if (showContextDivider) {
            ChatContextDivider(
                totalCovered = contextCheckpointTotalCovered,
                expanded = contextDividerExpanded,
                onToggle = onToggleContextDivider,
            )
        }
        Box(Modifier.fillMaxWidth().testTag(MessageBubbleHeader.IDENTITY_TEST_TAG)) {
            if (showAvatar && message.role != MessageRole.USER) {
                Ui106AssistantMessageIdentity(
                    assistant = assistant,
                    showName = chatPreferences.showAssistantName,
                    timestamp = if (showTimestamp && chatPreferences.showTimestamp) {
                        formatMessageTime(message.createdAt, use24Hour = chatPreferences.use24Hour)
                    } else {
                        null
                    },
                    modifier = Modifier.padding(
                        start = MusePaddings.screen,
                        end = MusePaddings.screen,
                        bottom = MusePaddings.tinyGap,
                    ),
                )
            }
        }
    }
}

internal object MessageBubbleHeader {
    const val IDENTITY_TEST_TAG = "message-header-identity"
}
