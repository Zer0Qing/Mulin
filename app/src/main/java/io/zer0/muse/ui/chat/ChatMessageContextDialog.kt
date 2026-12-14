package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.MessageRole
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageContextPage
import io.zer0.muse.data.session.MessageHistoryCursor
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.agentbot.ReadOnlyHistoryMessageBubble
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

private data class ContextStep(val cursor: MessageHistoryCursor, val earlier: Boolean)
private sealed interface ContextLoad {
    data object Loading : ContextLoad
    data object Failed : ContextLoad
    data object Unavailable : ContextLoad
    data class Ready(val page: MessageContextPage) : ContextLoad
}

@Composable
internal fun ChatMessageContextDialog(
    location: ChatMessageLocation,
    onDismiss: () -> Unit,
    onPreviousMatch: (() -> Unit)? = null,
    onNextMatch: (() -> Unit)? = null,
) = key(location) {
    val repository = koinInject<SessionRepository>()
    val settings = koinInject<SettingsRepository>()
    val preferences by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = ChatPreferences())
    var step by remember { mutableStateOf<ContextStep?>(null) }
    var retry by remember { mutableStateOf(0) }
    var media by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    val requestedStep = step
    val load by key(requestedStep, retry) {
        produceState<ContextLoad>(ContextLoad.Loading) {
            val result = resultOf {
                if (requestedStep == null) {
                    repository.readChatMessageContext(location.sessionId, location.messageId)
                } else {
                    repository.readChatContextPage(location.sessionId, requestedStep.cursor, requestedStep.earlier, location.messageId)
                }
            }.onError { _, error -> Logger.w("ChatHistory", "Could not load the message context", error) }
            value = when (result) {
                is Result.Success -> result.data?.let { ContextLoad.Ready(it) } ?: ContextLoad.Unavailable
                is Result.Error -> ContextLoad.Failed
            }
        }
    }
    val page = (load as? ContextLoad.Ready)?.page
    val messages = page?.messages.orEmpty().filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
    val targetIndex = messages.indexOfFirst { it.id.toString() == location.messageId }.takeIf { it >= 0 }
    val locationCue = rememberChatMessageLocationCue(location.messageId.takeIf { targetIndex != null && requestedStep == null })
    val older = page?.older
    val newer = page?.newer

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        key(requestedStep) {
            SettingsSubPageScaffold(
                title = stringResource(R.string.chat_message_context_title),
                onBack = onDismiss,
                focusItemIndex = targetIndex?.plus(if (older == null) 0 else 1),
                headerActions = {
                    onPreviousMatch?.let {
                        MuseTactileButton(
                            MuseIcons.chevronUp,
                            onClick = it,
                            contentDescription = stringResource(R.string.chat_find_prev),
                        )
                    }
                    onNextMatch?.let {
                        MuseTactileButton(
                            MuseIcons.chevronDown,
                            onClick = it,
                            contentDescription = stringResource(R.string.chat_find_next),
                        )
                    }
                },
            ) {
                when (load) {
                    ContextLoad.Loading -> item { MuseSpinner() }
                    ContextLoad.Failed -> {
                        item { Text(stringResource(R.string.common_load_failed), color = MaterialTheme.colorScheme.error) }
                        item { MuseTextAction(text = stringResource(R.string.common_retry), onClick = { retry++ }) }
                    }
                    ContextLoad.Unavailable -> item { Text(stringResource(R.string.quote_source_unavailable)) }
                    is ContextLoad.Ready -> {
                        if (older != null) {
                            item(key = "earlier") {
                                MuseTextAction(
                                    text = stringResource(R.string.agent_chat_history_older),
                                    onClick = { step = ContextStep(older, true) },
                                )
                            }
                        }
                        items(messages, key = { it.id.toString() }) { message ->
                            val target = message.id.toString() == location.messageId
                            val outline = if (target) locationCue.padding(MuseSpacing.xs) else Modifier
                            Box(Modifier.fillMaxWidth().then(outline)) {
                                CompositionLocalProvider(LocalChatMessageCanvas provides MaterialTheme.colorScheme.background) {
                                    ReadOnlyHistoryMessageBubble(
                                        message = message,
                                        chatPreferences = preferences.copy(showTimestamp = true),
                                        onOpenMediaViewer = { images, index -> media = images to index },
                                    )
                                }
                            }
                        }
                        if (newer != null) {
                            item(key = "later") {
                                MuseTextAction(
                                    text = stringResource(R.string.agent_chat_history_newer),
                                    onClick = { step = ContextStep(newer, false) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    media?.let { (images, index) -> FullScreenMediaViewer(images, initialIndex = index, onDismiss = { media = null }) }
    Unit
}
