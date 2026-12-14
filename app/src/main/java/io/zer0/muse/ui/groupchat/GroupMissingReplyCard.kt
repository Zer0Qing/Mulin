package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun GroupMissingReplyCard(
    memberName: String,
    whisper: Boolean,
    recoverable: Boolean,
    onRetry: () -> Unit,
    canRetry: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (whisper) GroupWhisperLabel(stringResource(R.string.groupchat_whisper))
            Text(
                text = stringResource(R.string.groupchat_reply_missing, memberName),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (recoverable) {
                MuseCapsuleButton(
                    text = stringResource(R.string.groupchat_reply_retry),
                    onClick = onRetry,
                    enabled = canRetry,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    labelMaxLines = 2,
                )
            }
        }
    }
}
