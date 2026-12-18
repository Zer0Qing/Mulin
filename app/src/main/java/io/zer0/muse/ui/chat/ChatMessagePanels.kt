package io.zer0.muse.ui.chat

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.ui.common.feedback.MuseDialog
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

@Stable
internal class ChatMessagePanelsState {
    var replyVersionAnchor by mutableStateOf<Uuid?>(null)
    var replySourceId by mutableStateOf<String?>(null)
    var quickMessageRecipient by mutableStateOf<String?>(null)
}

@Composable
internal fun ChatMessagePanels(
    panels: ChatMessagePanelsState,
    viewModel: ChatViewModel,
    state: ChatUiState,
    sessionId: String,
    conversationTree: ConversationTree,
    canUseQuickMessages: Boolean,
    onLocate: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val restoreRevision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val initialRevision = remember(panels) { restoreRevision }
    LaunchedEffect(restoreRevision, panels) {
        if (restoreRevision != initialRevision) {
            panels.replyVersionAnchor = null
            panels.replySourceId = null
            panels.quickMessageRecipient = null
        }
    }

    panels.replyVersionAnchor?.let { anchor ->
        val comparison = remember(conversationTree, anchor, restoreRevision) {
            if (ProcessWriteGate.restoring) null else conversationTree.replyVersionsFor(anchor)
        }
        if (comparison == null) {
            LaunchedEffect(anchor) { panels.replyVersionAnchor = null }
        } else {
            var switching by remember(anchor) { mutableStateOf(false) }
            var failed by remember(anchor) { mutableStateOf(false) }
            ChatReplyVersionsSheet(
                comparison = comparison,
                canSwitch = !state.isStreaming && !state.selectionMode,
                switching = switching,
                switchFailed = failed,
                onDismiss = { if (!switching) panels.replyVersionAnchor = null },
                onSelect = select@{ target ->
                    if (switching) return@select
                    switching = true
                    failed = false
                    scope.launch {
                        try {
                            val switched = resultOf { viewModel.selectReplyVersion(sessionId, anchor, target) }
                                .onError { _, cause -> Logger.w("ChatScreen", "Could not switch the reply version", cause) }
                                .getOrNull() == true
                            if (switched) {
                                onLocate()
                                panels.replyVersionAnchor = null
                            } else {
                                failed = true
                            }
                        } finally {
                            switching = false
                        }
                    }
                },
            )
        }
    }

    panels.replySourceId?.let { sourceId ->
        var preview by remember(sourceId, restoreRevision) { mutableStateOf<ReplySourcePreview?>(null) }
        LaunchedEffect(sourceId, restoreRevision) {
            preview = viewModel.loadReplySourcePreview(sourceId)
            if (preview == null) panels.replySourceId = null
        }
        preview?.takeIf(viewModel::isReplySourcePreviewCurrent)?.let { source ->
            val close = { panels.replySourceId = null }
            MuseDialog(
                title = stringResource(R.string.quote_source_title),
                content = { Text(source.body.ifBlank { stringResource(R.string.ui107_chat_no_message_text) }) },
                onDismissRequest = close,
                dismissText = stringResource(R.string.common_close),
                confirmText = stringResource(R.string.ui107_chat_locate_source),
                onConfirm = {
                    close()
                    onLocate()
                    viewModel.locateReplySource(source)
                },
            )
        }
    }

    panels.quickMessageRecipient?.let { recipient ->
        if (canUseQuickMessages && recipient == viewModel.composerRecipient()) {
            val context = LocalContext.current
            val assistantId = state.currentAssistant?.id ?: "default"
            val eligibleIds = remember(state.quickMessages) { state.quickMessages.mapTo(HashSet()) { it.id } }
            ChatQuickMessageDialog(
                assistantId = assistantId,
                eligibleIds = eligibleIds,
                assistants = state.assistants.filter { it.id == assistantId },
                onDismiss = { panels.quickMessageRecipient = null },
                onFill = { entry ->
                    viewModel.insertCurrentQuickMessage(entry, recipient) { readQuickMessageClipboard(context) }
                },
            )
        } else {
            LaunchedEffect(recipient) { panels.quickMessageRecipient = null }
        }
    }
}
