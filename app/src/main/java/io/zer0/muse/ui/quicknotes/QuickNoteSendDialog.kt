package io.zer0.muse.ui.quicknotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun QuickNoteSendDialog(confirmation: QuickNoteSendConfirmation, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    MuseDialog(
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.ux89_notes_send_now),
        onConfirm = onConfirm,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.ux89_notes_recipient, confirmation.recipient.name),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (confirmation.text.title.isNotBlank()) {
                    QuickNoteSendPreviewField(stringResource(R.string.quick_notes_title_label), confirmation.text.title)
                }
                if (confirmation.text.body.isNotBlank()) {
                    QuickNoteSendPreviewField(stringResource(R.string.ux89_notes_body_label), confirmation.text.body)
                }
            }
        },
    )
}

@Composable
private fun QuickNoteSendPreviewField(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
