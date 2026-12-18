package io.zer0.muse.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.state.MuseSpinner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ComposerPasteDialog(
    paste: ComposerTextChange,
    onAttach: suspend (String) -> Boolean,
    onPasteInline: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var attaching by remember(paste) { mutableStateOf(false) }
    var failed by remember(paste) { mutableStateOf(false) }
    val inlineAction = when {
        attaching -> null
        paste.inlineInsertedLength == 0 -> stringResource(R.string.common_cancel)
        paste.inlineInsertedLength < paste.insertedLength -> stringResource(R.string.chat_paste_as_file_partial)
        else -> stringResource(R.string.chat_paste_as_file_paste)
    }
    MuseDialog(
        onDismissRequest = { if (!attaching) onClose() },
        title = stringResource(R.string.chat_paste_as_file_title),
        content = {
            if (attaching) {
                MuseSpinner()
            } else {
                Text(
                    text = if (failed) {
                        stringResource(R.string.chat_paste_as_file_failed)
                    } else {
                        stringResource(R.string.chat_paste_as_file_msg, paste.insertedLength)
                    },
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmText = stringResource(if (failed) R.string.common_retry else R.string.chat_paste_as_file_attach),
        confirmEnabled = !attaching,
        onConfirm = {
            if (!attaching) {
                attaching = true
                failed = false
                scope.launch {
                    try {
                        if (onAttach(paste.insertedText)) onClose() else failed = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Logger.w("ComposerPaste", "Could not attach the pasted text", error)
                        failed = true
                    } finally {
                        attaching = false
                    }
                }
            }
        },
        dismissText = inlineAction,
        onDismiss = if (paste.inlineInsertedLength == 0) onClose else onPasteInline,
    )
}
