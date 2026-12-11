package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.schedule.GroupWhisperIssue
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MusePaddings
import java.util.UUID

@Composable
internal fun GroupWhisperDialog(
    chatId: String,
    recipientId: String,
    recipientName: String,
    recipientAvailable: Boolean,
    onDismiss: () -> Unit,
    onSend: suspend (String, String) -> GroupWhisperIssue?,
) {
    var draft by rememberSaveable(chatId, recipientId) { mutableStateOf("") }
    var messageId by rememberSaveable(chatId, recipientId) { mutableStateOf<String?>(null) }
    var issue by rememberSaveable(chatId, recipientId) { mutableStateOf<GroupWhisperIssue?>(null) }
    GroupChatManagementDialog(
        title = stringResource(R.string.groupchat_whisper_to, recipientName),
        confirmText = stringResource(R.string.groupchat_send),
        busyText = R.string.groupchat_sending,
        canSubmit = draft.isNotBlank() && recipientAvailable,
        onDismiss = onDismiss,
        onSubmit = {
            val id = messageId ?: UUID.randomUUID().toString().also { messageId = it }
            val rejection = onSend(draft.trim(), id)
            issue = rejection
            if (rejection == null) GroupChatFormResult.SAVED else GroupChatFormResult.INVALID
        },
        content = { sending ->
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                MuseTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        messageId = null
                    },
                    enabled = !sending,
                    label = { Text(stringResource(R.string.groupchat_whisper_content)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val feedback = if (recipientAvailable) issue else GroupWhisperIssue.RECIPIENT_UNAVAILABLE
                if (feedback != null) {
                    Text(
                        text = stringResource(feedback.messageRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
    )
}
