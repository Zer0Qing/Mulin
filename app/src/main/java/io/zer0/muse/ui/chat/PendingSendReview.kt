package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PendingSendReview(
    retry: ChatRetryTarget,
    sessions: SessionRepository,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    onResend: () -> Unit,
    outboxCopy: OutboxCopyEntry? = null,
) {
    val id = retry.pendingSendId ?: return
    val revision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val initial = androidx.compose.runtime.remember(retry) { revision }
    if (initial != revision || ProcessWriteGate.restoring) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val checked by produceState<OutboxRecoveryResult?>(null, retry) {
        value = try {
            withContext(Dispatchers.IO) {
                val rows = sessions.getPendingOutbox(retry.sessionId).filter { it.userMessageId == retry.questionId.toString() }
                recoverOutboxMessage(retry.sessionId, rows, OutboxRecoveryAction.Verify(id), "")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ChatVM", "Could not verify pending message (${error.javaClass.simpleName})")
            OutboxRecoveryResult.NotRecoverable
        }
    }
    val send = (checked as? OutboxRecoveryResult.Verified)?.send
    fun current() = !ProcessWriteGate.restoring && ProcessWriteGate.restoreChanges.value == initial
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copyGuard by remember(retry, outboxCopy) { mutableStateOf<OutboxCopyTarget?>(null) }
    var copying by remember(retry) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(retry, send, outboxCopy) {
        val entry = outboxCopy
        val verified = send
        copyGuard = if (entry == null || verified == null || !current()) null else try {
            entry.capture(retry.sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ChatVM", "Could not capture the composer for outbox copy (${error.javaClass.simpleName})")
            null
        }
    }
    MuseDialog(
        title = stringResource(R.string.chat_outbox_check),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (send != null) {
                    Text(send.row.text)
                    Text(stringResource(R.string.chat_outbox_attachments, send.images.size, send.payload?.attachments.orEmpty().size))
                    Text(stringResource(R.string.chat_outbox_resend_hint), style = MaterialTheme.typography.bodySmall)
                    if (send.row.text.isNotBlank()) {
                        MuseTextAction(stringResource(R.string.chat_outbox_copy), onClick = {
                            if (current()) onCopy(send.row.text)
                            onDismiss()
                        })
                    }
                    val guard = copyGuard
                    if (outboxCopy != null && guard != null) {
                        MuseTextAction(
                            text = stringResource(R.string.chat_outbox_restore_copy),
                            enabled = !copying,
                            onClick = {
                                if (!copying && current()) {
                                    copying = true
                                    scope.launch {
                                        try {
                                            val entry = outboxCopy
                                            val outcome = if (entry == null || !current()) {
                                                OutboxCopyOutcome.Stale
                                            } else {
                                                try {
                                                    entry.restore(guard, id)
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (error: Exception) {
                                                    Logger.w("ChatVM", "Could not restore the pending message as a copy (${error.javaClass.simpleName})")
                                                    OutboxCopyOutcome.WriteFailed
                                                }
                                            }
                                            val message = when (outcome) {
                                                is OutboxCopyOutcome.Restored -> R.string.chat_outbox_copy_restored
                                                OutboxCopyOutcome.InputOccupied -> R.string.chat_outbox_copy_occupied
                                                OutboxCopyOutcome.Stale -> R.string.chat_outbox_copy_stale
                                                OutboxCopyOutcome.AttachmentsUnavailable, OutboxCopyOutcome.NotRecoverable -> R.string.chat_outbox_copy_unavailable
                                                OutboxCopyOutcome.WriteFailed -> R.string.chat_outbox_copy_failed
                                            }
                                            MuseToast.show(context.getString(message))
                                            if (outcome is OutboxCopyOutcome.Restored) onDismiss()
                                        } finally {
                                            copying = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                } else if (checked != null) {
                    Text(stringResource(R.string.chat_pending_send_unreadable))
                }
            }
        },
        confirmText = stringResource(R.string.agent_message_resend),
        onConfirm = if (send == null) null else ({ if (current()) onResend() }),
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
        onDismissRequest = onDismiss,
    )
}
