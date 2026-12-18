package io.zer0.muse.widget

import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.WidgetConversationRow
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Date

private sealed interface WidgetChatListState {
    data object Loading : WidgetChatListState
    data object Unavailable : WidgetChatListState
    data object Failed : WidgetChatListState
    data class Ready(val name: String, val conversations: List<WidgetConversationRow>) : WidgetChatListState
}

@Composable
internal fun WidgetChatConversationList(assistantId: String, onDismiss: () -> Unit, onOpen: suspend (String) -> Boolean) {
    key(assistantId) {
        val context = LocalContext.current
        val localizedResources by rememberUpdatedState(LocalResources.current)
        val scope = rememberCoroutineScope()
        var isOpening by remember { mutableStateOf(false) }
        val state by produceState<WidgetChatListState>(WidgetChatListState.Loading, assistantId) {
            try {
                val db = MuseDb.get(context)
                db.assistantDao().observeById(assistantId).combine(db.messageDao().observeWidgetConversations(assistantId)) {
                        assistant, conversations ->
                    if (assistant?.enabled == true) {
                        WidgetChatListState.Ready(assistant.name, conversations)
                    } else {
                        WidgetChatListState.Unavailable
                    }
                }.collect { value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("WidgetChatConversationList", "读取助手会话列表失败", error)
                value = WidgetChatListState.Failed
            }
        }
        val ready = state as? WidgetChatListState.Ready
        val title = if (ready == null) {
            stringResource(R.string.widget_recent_sessions)
        } else {
            val name = ready.name.ifBlank { stringResource(R.string.chat_delegate_unnamed_assistant) }
            stringResource(R.string.ux89_widget_conversations, name)
        }
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            SettingsSubPageScaffold(title = title, onBack = onDismiss) {
                when (val current = state) {
                    WidgetChatListState.Loading -> item { MuseSpinner() }
                    WidgetChatListState.Unavailable -> item { WidgetChatListMessage(R.string.ux89_widget_unavailable) }
                    WidgetChatListState.Failed -> item { WidgetChatListMessage(R.string.common_load_failed) }
                    is WidgetChatListState.Ready -> {
                        if (current.conversations.isEmpty()) item { WidgetChatListMessage(R.string.ux89_widget_empty) }
                        items(current.conversations, key = WidgetConversationRow::id) { row ->
                            CardGroup {
                                navigationItem(
                                    key = row.id,
                                    title = row.title.ifBlank { stringResource(R.string.widget_new_session) },
                                    subtitle = MuseDateFormats.dateTimeShort().format(Date(row.updatedAt)),
                                    onClick = {
                                        if (!isOpening) {
                                            isOpening = true
                                            scope.launch {
                                                try {
                                                    if (onOpen(row.id)) {
                                                        onDismiss()
                                                    } else {
                                                        MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
                                                    }
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (error: Exception) {
                                                    Logger.w("WidgetChatConversationList", "打开助手会话失败", error)
                                                    MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
                                                } finally {
                                                    isOpening = false
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetChatListMessage(@androidx.annotation.StringRes message: Int) {
    Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
}
