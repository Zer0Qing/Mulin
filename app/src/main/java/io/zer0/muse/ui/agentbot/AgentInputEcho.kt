package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MusePaddings

internal data class AgentInputEcho(
    val id: String,
    val botId: String,
    val sessionId: String,
    val spaceId: String,
    val generation: Long,
    val body: String,
    val retry: Boolean = false,
)

@Composable
internal fun AgentInputEchoBubble(input: AgentInputEcho, preferences: ChatPreferences, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("bot_input_row:${input.id}"),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        val width = if (preferences.bubbleFullWidth) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
        }
        Text(
            input.body,
            modifier = width.background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.large)
                .padding(MusePaddings.bubbleInner),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = if (input.retry) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (input.retry) {
            MuseTextAction(text = stringResource(R.string.common_retry), onClick = onRetry)
        } else {
            Text(stringResource(R.string.groupchat_sending), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun AgentPendingInputDock(input: AgentInputEcho?, preferences: ChatPreferences) {
    if (input == null) return
    Box(Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen).testTag("bot_input_dock")) {
        AgentInputEchoBubble(input, preferences, onRetry = {})
    }
}
