package io.zer0.muse.ui.settings

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.asr.local.RecordingSpeakerResource
import io.zer0.muse.asr.local.RecordingSpeakerResource.Operation
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun RecordingSpeakerResourceCard(allowRemoval: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val status by RecordingSpeakerResource.status.collectAsStateWithLifecycle()
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(context) { RecordingSpeakerResource.refresh(context) }
    val modelName = stringResource(R.string.recording_speaker_model)
    val total = Formatter.formatShortFileSize(context, RecordingSpeakerResource.BYTES)
    val removeLabel = if (status.ready) R.string.recording_speaker_remove_model else R.string.recording_speaker_clear_download
    val operation = status.operation
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(modelName, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.recording_speaker_model_hint), style = MaterialTheme.typography.bodySmall)
        when (operation) {
            is Operation.Downloading -> {
                MuseProgressBar(operation.bytes.toFloat() / RecordingSpeakerResource.BYTES)
                SpeakerDownloadProgress(operation.bytes, total)
                MuseCapsuleButton(
                    text = stringResource(R.string.local_text_pause_download),
                    onClick = RecordingSpeakerResource::pause,
                    variant = IosCapsuleButtonVariant.Secondary,
                )
            }
            Operation.Pausing -> SpeakerResourceBusy(R.string.local_text_pausing)
            Operation.Verifying -> SpeakerResourceBusy(R.string.asr_local_download_verifying)
            Operation.Removing -> SpeakerResourceBusy(R.string.recording_speaker_removing)
            Operation.Idle, Operation.DownloadFailed, Operation.RemoveFailed -> {
                if (operation == Operation.DownloadFailed) {
                    Text(stringResource(R.string.recording_speaker_download_failed), color = MaterialTheme.colorScheme.error)
                } else if (operation == Operation.RemoveFailed) {
                    Text(stringResource(R.string.recording_speaker_remove_failed), color = MaterialTheme.colorScheme.error)
                }
                if (status.ready) {
                    Text(stringResource(R.string.recording_speaker_downloaded, total), style = MaterialTheme.typography.bodySmall)
                } else {
                    if (status.partialBytes > 0L) SpeakerDownloadProgress(status.partialBytes, total)
                    val downloadLabel = when {
                        operation == Operation.DownloadFailed -> stringResource(R.string.common_retry)
                        status.partialBytes > 0L -> stringResource(R.string.asr_local_download_resume)
                        else -> stringResource(R.string.recording_speaker_download, total)
                    }
                    MuseCapsuleButton(
                        text = downloadLabel,
                        onClick = { RecordingSpeakerResource.install(context) },
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
                if (allowRemoval && status.hasFiles) {
                    MuseCapsuleButton(
                        text = stringResource(removeLabel),
                        onClick = { confirmRemoval = true },
                        variant = IosCapsuleButtonVariant.Text,
                    )
                }
            }
        }
    }
    if (allowRemoval && confirmRemoval && status.hasFiles) {
        ConfirmDeleteDialog(
            title = stringResource(removeLabel),
            itemName = modelName,
            consequence = stringResource(R.string.recording_speaker_remove_consequence),
            onDismiss = { confirmRemoval = false },
            onConfirm = {
                confirmRemoval = false
                RecordingSpeakerResource.remove(context)
            },
        )
    }
}

@Composable
private fun SpeakerDownloadProgress(bytes: Long, total: String) {
    val received = Formatter.formatShortFileSize(LocalContext.current, bytes)
    Text(
        stringResource(R.string.recording_speaker_download_progress, received, total),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SpeakerResourceBusy(@StringRes label: Int) {
    MuseIndeterminateProgressBar()
    Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
}
