package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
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

@Composable
internal fun rememberGroupWhisperDraft(chatId: String): MutableState<GroupWhisperDraft?> = key(chatId) {
    // Keep the recipient, text, and retry ID together across configuration changes.
    rememberSaveable(
        stateSaver = Saver<GroupWhisperDraft?, ArrayList<String>>(
            save = { it?.save() },
            restore = { GroupWhisperDraft.restore(chatId, it) },
        ),
    ) { mutableStateOf(null) }
}

@Composable
internal fun GroupWhisperDialog(
    draft: GroupWhisperDraft,
    recipientName: String,
    recipientAvailable: Boolean,
    onDismiss: () -> Unit,
    onTextChange: (String) -> Unit,
    onSend: suspend () -> GroupWhisperIssue?,
) {
    var issue by rememberSaveable { mutableStateOf<GroupWhisperIssue?>(null) }
    GroupChatManagementDialog(
        title = stringResource(R.string.groupchat_whisper_to, recipientName),
        confirmText = stringResource(R.string.groupchat_send),
        busyText = R.string.groupchat_sending,
        canSubmit = draft.canSend(recipientAvailable),
        onDismiss = onDismiss,
        onSubmit = {
            val rejection = onSend()
            issue = rejection
            if (rejection == null) GroupChatFormResult.SAVED else GroupChatFormResult.INVALID
        },
        content = { sending ->
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                Text(
                    text = stringResource(R.string.ux89_group_whisper_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = draft.text,
                    onValueChange = {
                        onTextChange(it)
                        issue = null
                    },
                    enabled = !sending,
                    label = { Text(stringResource(R.string.groupchat_whisper_content)) },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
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
