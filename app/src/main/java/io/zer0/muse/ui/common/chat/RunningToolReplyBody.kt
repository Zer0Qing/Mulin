
package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.rememberBubbleColors

@Composable
internal fun RunningToolReplyBody(preferences: ChatPreferences) {
    val bubbleless = preferences.assistantBubbleless
    val colors = rememberBubbleColors(preferences, BubbleRole.ASSISTANT)
    val width = if (bubbleless || preferences.bubbleFullWidth) Modifier.fillMaxWidth()
    else Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
    AssistantMessageSurface(
        bubbleless = bubbleless,
        shape = MuseBubbleStyles.assistantBubbleShape(preferences.bubbleRadius.coerceIn(0, 28).toFloat()),
        color = colors.surface,
        contentColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content,
        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap).then(width),
    ) {
        Text(
            text = stringResource(R.string.chat_running_tool_reply),
            modifier = if (bubbleless) Modifier else Modifier.padding(MusePaddings.bubbleInner),
            style = ChatBodyTypography.style(
                MaterialTheme.typography.bodyMedium, preferences.messageFontScale, preferences.messageLetterSpacingEm,
            ),
        )
    }
}
