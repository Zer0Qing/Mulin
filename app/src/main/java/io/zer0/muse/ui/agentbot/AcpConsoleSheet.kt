package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.computenode.AcpConsoleJournal
import io.zer0.muse.computenode.AcpConsoleService
import io.zer0.muse.computenode.AcpConversationScope
import io.zer0.muse.computenode.AcpSessionReceipt
import io.zer0.muse.computenode.AcpSessionState
import io.zer0.muse.computenode.AcpTurnReceipt
import io.zer0.muse.computenode.AcpTurnState
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun AcpConsoleSheet(node: RemoteComputeNodeEntity, botId: String, originSessionId: String, onDismiss: () -> Unit) {
    val service = koinInject<AcpConsoleService>()
    val scope = remember(node, botId, originSessionId) { AcpConversationScope(node, botId, originSessionId) }
    val coroutine = rememberCoroutineScope()
    var journal by remember(scope.key) { mutableStateOf<AcpConsoleJournal?>(null) }
    var session by remember(scope.key) { mutableStateOf<AcpSessionReceipt?>(null) }
    var turn by remember(scope.key) { mutableStateOf<AcpTurnReceipt?>(null) }
    var prompt by rememberSaveable(scope.key) { mutableStateOf("") }
    var busy by remember(scope.key) { mutableStateOf(false) }
    var reload by remember(scope.key) { mutableIntStateOf(0) }
    var missingTurn by remember(scope.key) { mutableStateOf(false) }
    var error by remember(scope.key) { mutableStateOf<Int?>(null) }

    fun operate(onSuccess: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        coroutine.launch {
            try {
                onSuccess()
                journal = service.local(scope)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("AcpConsole", "ACP action failed: ${failure.javaClass.simpleName}")
                error = acpIssue((failure as? MuseNodeException)?.serverCode)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(scope.key, busy, reload) {
        if (busy) return@LaunchedEffect
        try {
            val current = service.local(scope)
            journal = current
            turn = current?.result ?: turn
            if (current == null || current.ended) return@LaunchedEffect
            do {
                session = service.refresh(scope)
                missingTurn = false
                if (current.turn != null && current.result == null) {
                    turn = try {
                        service.refreshTurn(scope)
                    } catch (failure: MuseNodeException) {
                        if (failure.serverCode != "ACP_TURN_NOT_FOUND") throw failure
                        missingTurn = true
                        null
                    }
                }
                if (turn?.state?.terminal == true) journal = service.local(scope)
                val keepPolling = !missingTurn && (session?.state == AcpSessionState.CONNECTING || turn?.state?.terminal == false)
                if (keepPolling) delay(850)
            } while (keepPolling)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("AcpConsole", "ACP status read failed: ${failure.javaClass.simpleName}")
            error = acpIssue((failure as? MuseNodeException)?.serverCode)
        }
    }

    val current = journal
    val selected = session
    val result = turn
    val unfinished = current?.takeUnless { it.ended }?.turn != null && current?.result == null
    val connected = selected?.state == AcpSessionState.READY
    val pendingText = current?.turn?.prompt.orEmpty()
    MuseSelectionSheet(
        title = stringResource(R.string.acp_console_title),
        subtitle = node.name.ifBlank { node.host },
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            val protocolMessage = selected?.issue?.let(::acpIssue)
            val connectionLabel = when (selected?.state) {
                AcpSessionState.CONNECTING -> R.string.acp_console_connecting
                AcpSessionState.READY -> R.string.acp_console_ready
                AcpSessionState.FAILED -> protocolMessage ?: R.string.acp_console_failed
                AcpSessionState.CLOSED, null -> R.string.acp_console_setup
            }
            Text(stringResource(connectionLabel), style = MaterialTheme.typography.bodySmall)
            selected?.agent?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
            error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (current == null || current.ended || (selected == null && current.turn == null)) {
                MuseCapsuleButton(
                    text = stringResource(R.string.acp_console_connect),
                    enabled = !busy,
                    onClick = {
                        operate {
                            val opened = service.open(scope)
                            if (opened.id != current?.id) {
                                turn = null
                                prompt = ""
                            }
                            session = opened
                        }
                    },
                )
            } else if (result?.state?.terminal != false || error != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_retry),
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        enabled = !busy,
                        onClick = {
                            error = null
                            reload++
                        },
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.acp_console_end),
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        enabled = !busy,
                        onClick = { operate { session = service.end(scope) } },
                    )
                }
            }
            if (connected && !unfinished) {
                MuseTextField(
                    value = prompt,
                    onValueChange = { prompt = it.take(AcpConsoleService.MAX_PROMPT_CHARS) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.acp_console_prompt)) },
                    enabled = !busy,
                    minLines = 2,
                    maxLines = 5,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.acp_console_send),
                    enabled = !busy && prompt.isNotBlank(),
                    onClick = {
                        operate {
                            turn = service.submit(scope, prompt)
                            prompt = ""
                        }
                    },
                )
            }
            if (missingTurn && unfinished && connected) {
                MuseCapsuleButton(
                    text = stringResource(R.string.acp_console_send_again),
                    enabled = !busy && pendingText.isNotBlank(),
                    onClick = { operate { turn = service.submit(scope, pendingText) } },
                )
            }
            result?.let { receipt ->
                val label = when (receipt.state) {
                    AcpTurnState.RUNNING -> R.string.acp_console_running
                    AcpTurnState.CANCELLING -> R.string.acp_console_cancelling
                    AcpTurnState.CANCELLED -> R.string.acp_console_cancelled
                    AcpTurnState.COMPLETED -> R.string.acp_console_complete
                    AcpTurnState.FAILED -> acpIssue(receipt.issue)
                }
                Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
                if (receipt.text.isNotBlank()) SelectionContainer { Text(receipt.text) }
                if (receipt.state == AcpTurnState.RUNNING) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.acp_console_cancel),
                        enabled = !busy,
                        onClick = { operate { turn = service.cancel(scope) } },
                    )
                }
                if (receipt.state == AcpTurnState.COMPLETED && receipt.text.isNotBlank()) {
                    if (current?.savedToChat == true) {
                        Text(stringResource(R.string.acp_console_saved))
                    } else {
                        MuseCapsuleButton(
                            text = stringResource(R.string.acp_console_save),
                            enabled = !busy,
                            onClick = {
                                val generation = ProcessWriteGate.generation
                                operate {
                                    if (!service.publish(scope, generation)) error = R.string.acp_console_save_failed
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun acpIssue(code: String?): Int = when (code) {
    "ACP_NOT_CONFIGURED", "ACP_INVALID_CONFIG", "NOT_FOUND" -> R.string.acp_console_setup
    "ACP_AUTH_REQUIRED" -> R.string.acp_console_auth_required
    "ACP_PROTOCOL_VERSION" -> R.string.acp_console_unsupported
    "ACP_SESSION_NOT_FOUND", "ACP_PAIRING_CHANGED" -> R.string.acp_console_session_lost
    "ACP_CANCEL_UNCONFIRMED" -> R.string.acp_console_cancel_unconfirmed
    else -> R.string.acp_console_failed
}
