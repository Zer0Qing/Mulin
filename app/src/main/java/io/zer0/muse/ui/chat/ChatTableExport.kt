package io.zer0.muse.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.markdown.MarkdownTableCsv
import io.zer0.muse.util.launchSafely
import io.zer0.muse.util.writeCreatedDocument
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private data class TableExportSource(
    val sessionId: String,
    val message: UIMessage,
    val generation: Long,
    val table: MarkdownTableCsv,
)

internal fun canExportChatTable(message: UIMessage, streamingMessage: UIMessage?): Boolean =
    message.id != streamingMessage?.id && message.callReceipt == null &&
        (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT) &&
        !canContinueGeneration(false, message)

@Composable
internal fun rememberChatTableExport(sessionId: String?, canExport: (UIMessage) -> Boolean): (UIMessage, MarkdownTableCsv) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val repository: SessionRepository = koinInject()
    val scope = rememberCoroutineScope()
    val activeSession = rememberUpdatedState(sessionId)
    val allowed = rememberUpdatedState(canExport)
    // Rotation drops the request because the original in-memory selection can no longer be verified.
    val pending = remember { androidx.compose.runtime.mutableStateOf<TableExportSource?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val source = pending.value
        pending.value = null
        if (uri == null || source == null) return@rememberLauncherForActivityResult
        scope.launch {
            fun stillCurrent(): Boolean = activeSession.value == source.sessionId &&
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == source.generation &&
                allowed.value(source.message)

            val verified = stillCurrent() && when (
                val read = resultOf {
                    val id = source.message.id.toString()
                    val session = repository.getSearchConversation(source.sessionId, id)
                    val stored = repository.getMessagesForConversationWindow(listOf(id)).singleOrNull()
                    session?.isAgentSession == false && stored != null &&
                        stored.content == source.message.content && stored.role == source.message.role
                }
            ) {
                is Result.Success -> read.data
                is Result.Error -> false
            }
            if (!verified || !stillCurrent()) {
                MuseToast.show(resources.getString(R.string.chat_table_csv_source_changed))
                return@launch
            }
            val failure = writeCreatedDocument(context, uri, R.string.common_save_failed) { output ->
                check(stillCurrent()) { "Table export source changed" }
                val writer = output.bufferedWriter(Charsets.UTF_8)
                source.table.writeTo(writer)
                writer.flush()
            }
            if (failure != null) MuseToast.show(resources.getString(failure))
        }
    }
    return save@{ message, table ->
        val id = activeSession.value ?: return@save
        if (pending.value != null || ProcessWriteGate.restoring || !allowed.value(message)) return@save
        pending.value = TableExportSource(id, message, ProcessWriteGate.generation, table)
        if (!launcher.launchSafely("table.csv", context)) pending.value = null
    }
}
