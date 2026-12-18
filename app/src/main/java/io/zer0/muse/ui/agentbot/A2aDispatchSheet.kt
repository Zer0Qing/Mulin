package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.a2a.A2aDispatchScope
import io.zer0.muse.web.a2a.A2aOutboundClient
import io.zer0.muse.web.a2a.A2aOutboundException
import io.zer0.muse.web.a2a.A2aOutboundJournal
import io.zer0.muse.web.a2a.A2aOutboundPeer
import io.zer0.muse.web.a2a.A2aOutboundService
import io.zer0.muse.web.a2a.A2aOutboundState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun A2aDispatchSheet(botId: String, originSessionId: String, onDismiss: () -> Unit) {
    val service = koinInject<A2aOutboundService>()
    val origin = remember(botId, originSessionId) { A2aDispatchScope(botId, originSessionId) }
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var journal by remember(origin) { mutableStateOf<A2aOutboundJournal?>(null) }
    var selectedId by rememberSaveable(origin.key) { mutableStateOf("") }
    var prompt by rememberSaveable(origin.key) { mutableStateOf("") }
    var busy by remember(origin) { mutableStateOf(false) }
    var error by remember(origin) { mutableStateOf<Int?>(null) }
    var editPeer by rememberSaveable(origin.key) { mutableStateOf(false) }
    var disconnect by rememberSaveable(origin.key) { mutableStateOf(false) }
    var forgetId by rememberSaveable(origin.key) { mutableStateOf<String?>(null) }

    suspend fun readJournal() {
        journal = service.snapshot(origin)
    }

    fun operate(failureMessage: Int = R.string.a2a_outbound_failed, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
                readJournal()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("A2aDispatch", "A2A action failed: ${failure.javaClass.simpleName}")
                error = if ((failure as? A2aOutboundException)?.status in setOf(401, 403)) {
                    R.string.a2a_outbound_auth_required
                } else {
                    failureMessage
                }
                try {
                    readJournal()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (readFailure: Exception) {
                    Logger.w("A2aDispatch", "A2A journal could not be read: ${readFailure.javaClass.simpleName}")
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(origin) {
        try {
            readJournal()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("A2aDispatch", "A2A journal could not be read: ${failure.javaClass.simpleName}")
            error = R.string.a2a_outbound_failed
        }
    }

    val current = journal
    val peer = current?.peer
    val tasks = current?.tasks.orEmpty()
    val task = tasks.firstOrNull { it.id == selectedId } ?: tasks.firstOrNull()
    val result = task?.result
    var recoveryId by rememberSaveable(task?.id) { mutableStateOf("") }
    MuseSelectionSheet(title = stringResource(R.string.a2a_outbound_title), onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (current == null && error == null) Text(stringResource(R.string.a2a_outbound_loading))
            if (peer != null) {
                Text(peer.title, style = MaterialTheme.typography.titleSmall)
                Text(peer.endpoint, style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                A2aAction(if (peer == null) R.string.a2a_outbound_connect else R.string.a2a_outbound_edit, !busy) { editPeer = true }
                if (peer != null) A2aAction(R.string.a2a_outbound_disconnect, !busy) { disconnect = true }
            }
            if (peer != null && tasks.size < A2aOutboundService.MAX_TASKS) {
                MuseTextField(
                    value = prompt,
                    onValueChange = { prompt = it.take(A2aOutboundClient.MAX_PROMPT_CHARS) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.a2a_outbound_prompt)) },
                    enabled = !busy,
                    minLines = 2,
                    maxLines = 5,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.a2a_outbound_send),
                    enabled = !busy && prompt.isNotBlank(),
                    onClick = {
                        val outgoing = prompt.trim()
                        selectedId = ""
                        operate(R.string.a2a_outbound_uncertain) {
                            selectedId = service.send(origin, outgoing).id
                            prompt = ""
                        }
                    },
                )
            } else if (tasks.size >= A2aOutboundService.MAX_TASKS) {
                Text(stringResource(R.string.a2a_outbound_limit), style = MaterialTheme.typography.bodySmall)
            }
            if (task != null) {
                MuseDropdown(
                    value = task.id,
                    onValueChange = { if (!busy) selectedId = it },
                    label = stringResource(R.string.a2a_outbound_records),
                    options = tasks.map { receipt ->
                        receipt.id to receipt.prompt.lineSequence().first().take(72)
                    },
                )
                Text(stringResource(task.state.label()), style = MaterialTheme.typography.titleSmall)
                result?.taskId?.let { remoteId ->
                    val label = stringResource(R.string.a2a_outbound_remote_task)
                    SelectionContainer { Text("$label · $remoteId", style = MaterialTheme.typography.bodySmall) }
                }
                val eligible = peer?.id == task.peerId
                if (!eligible && !task.state.terminal) {
                    Text(stringResource(R.string.a2a_outbound_peer_changed), style = MaterialTheme.typography.bodySmall)
                }
                val statusText = result?.statusText.orEmpty()
                if (statusText.isNotBlank()) SelectionContainer { Text(statusText) }
                val needsRecovery = result == null
                if (eligible && !task.state.terminal) {
                    if (needsRecovery) {
                        Text(stringResource(R.string.a2a_outbound_uncertain), style = MaterialTheme.typography.bodySmall)
                        SelectionContainer { Text(stringResource(R.string.a2a_outbound_message_id, task.id)) }
                        MuseTextField(
                            value = recoveryId,
                            onValueChange = { recoveryId = it.take(256) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            singleLine = true,
                            label = { Text(stringResource(R.string.a2a_outbound_remote_task)) },
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        A2aAction(R.string.a2a_outbound_query, !busy && (!needsRecovery || recoveryId.isNotBlank())) {
                            operate(R.string.a2a_outbound_query_failed) {
                                service.refresh(origin, task.id, recoveryId.trim().takeIf { needsRecovery })
                            }
                        }
                        if (result?.taskId != null) {
                            A2aAction(R.string.acp_console_cancel, !busy) {
                                operate(R.string.a2a_outbound_cancel_failed) { service.cancel(origin, task.id) }
                            }
                        }
                    }
                }
                result?.artifacts?.forEach { artifact ->
                    if (artifact.title.isNotBlank()) Text(artifact.title, style = MaterialTheme.typography.titleSmall)
                    SelectionContainer { Text(artifact.text) }
                }
                if ((result?.unavailableParts ?: 0) > 0) {
                    Text(stringResource(R.string.a2a_outbound_artifact_unavailable), style = MaterialTheme.typography.bodySmall)
                }
                if (task.publishedMessageId != null) {
                    Text(stringResource(R.string.acp_console_saved))
                } else if (task.state == A2aOutboundState.COMPLETED && !result?.artifacts.isNullOrEmpty()) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.acp_console_save),
                        enabled = !busy,
                        onClick = {
                            val generation = ProcessWriteGate.generation
                            operate(R.string.acp_console_save_failed) {
                                service.publish(
                                    origin,
                                    task.id,
                                    resources.getString(R.string.a2a_outbound_chat_notice, task.peerTitle),
                                    resources.getString(R.string.a2a_outbound_artifact),
                                    generation,
                                )
                            }
                        },
                    )
                }
                A2aAction(R.string.a2a_outbound_forget, !busy) { forgetId = task.id }
            }
        }
    }
    if (editPeer) {
        A2aPeerForm(peer, busy, onDismiss = { editPeer = false }) { title, endpoint, bearer ->
            operate {
                service.configure(origin, title, endpoint, bearer)
                editPeer = false
            }
        }
    }
    if (disconnect) {
        MuseDialog(
            title = stringResource(R.string.a2a_outbound_disconnect),
            onDismissRequest = { disconnect = false },
            confirmText = stringResource(R.string.a2a_outbound_disconnect),
            confirmEnabled = !busy,
            onConfirm = {
                operate {
                    service.disconnect(origin)
                    disconnect = false
                }
            },
            content = { Text(stringResource(R.string.a2a_outbound_disconnect_detail)) },
        )
    }
    forgetId?.let { id ->
        MuseDialog(
            title = stringResource(R.string.a2a_outbound_forget),
            onDismissRequest = { forgetId = null },
            confirmText = stringResource(R.string.a2a_outbound_forget),
            confirmEnabled = !busy,
            onConfirm = {
                operate {
                    service.forget(origin, id)
                    forgetId = null
                }
            },
            content = { Text(stringResource(R.string.a2a_outbound_forget_detail)) },
        )
    }
}

@Composable
private fun A2aAction(label: Int, enabled: Boolean, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(label),
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun A2aPeerForm(peer: A2aOutboundPeer?, busy: Boolean, onDismiss: () -> Unit, onSave: (String, String, String?) -> Unit) {
    var title by rememberSaveable(peer?.id) { mutableStateOf(peer?.title.orEmpty()) }
    var endpoint by rememberSaveable(peer?.id) { mutableStateOf(peer?.endpoint.orEmpty()) }
    var token by remember(peer?.id) { mutableStateOf("") }
    val uri = A2aOutboundClient.address(endpoint)
    val validToken = A2aOutboundClient.validToken(token.trim())
    MuseDialog(
        title = stringResource(R.string.a2a_outbound_connect),
        onDismissRequest = { if (!busy) onDismiss() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !busy && title.isNotBlank() && uri != null && validToken,
        onConfirm = { onSave(title, endpoint, token.trim().takeIf(String::isNotEmpty)) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = title,
                    onValueChange = { title = it.take(100) },
                    enabled = !busy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.a2a_outbound_peer_name)) },
                )
                MuseTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it.take(2048) },
                    enabled = !busy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    isError = endpoint.isNotBlank() && uri == null,
                    label = { Text(stringResource(R.string.a2a_outbound_endpoint)) },
                )
                MuseTextField(
                    value = token, onValueChange = { token = it.take(4096) }, enabled = !busy, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    isError = !validToken,
                    label = { Text(stringResource(R.string.a2a_outbound_token)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (peer?.encryptedToken?.isNotEmpty() == true && uri?.toString() == peer.endpoint) {
                    Text(stringResource(R.string.a2a_outbound_token_retained), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
    )
}

private fun A2aOutboundState.label(): Int = when (this) {
    A2aOutboundState.UNCONFIRMED -> R.string.a2a_outbound_unconfirmed
    A2aOutboundState.SUBMITTED, A2aOutboundState.WORKING -> R.string.acp_console_running
    A2aOutboundState.INPUT_REQUIRED -> R.string.a2a_outbound_input_required
    A2aOutboundState.AUTH_REQUIRED -> R.string.a2a_outbound_auth_required
    A2aOutboundState.COMPLETED -> R.string.acp_console_complete
    A2aOutboundState.CANCELED -> R.string.acp_console_cancelled
    A2aOutboundState.REJECTED, A2aOutboundState.FAILED -> R.string.a2a_outbound_failed
    A2aOutboundState.UNKNOWN -> R.string.a2a_outbound_unconfirmed
}
