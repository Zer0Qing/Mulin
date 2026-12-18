package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.FavoriteAddress
import io.zer0.muse.data.session.FavoriteSourceLookup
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

private fun UIMessage.isVisibleInChatContext(): Boolean =
    role == MessageRole.USER || role == MessageRole.ASSISTANT

internal fun MessageContextPage?.containsVisibleChatContextTarget(displayId: String): Boolean =
    this?.messages?.any { it.id.toString() == displayId && it.isVisibleInChatContext() } == true

internal suspend fun SessionRepository.inspectVisibleFavoriteSource(
    displayId: String,
    address: FavoriteAddress?,
): FavoriteSourceLookup {
    val lookup = if (address != null) inspectDisplayedFavorite(displayId, address)
    else inspectFavoriteMessageSource(displayId)
    if (lookup is FavoriteSourceLookup.Available) {
        val source = lookup.source
        val page = readChatMessageContext(source.sessionId, source.messageId)
        if (!page.containsVisibleChatContextTarget(displayId)) return FavoriteSourceLookup.Missing
    }
    return lookup
}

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
    canReadSource: (suspend () -> Boolean)? = null,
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
                if (canReadSource?.invoke() == false) return@resultOf null
                val loaded = if (requestedStep == null) {
                    repository.readChatMessageContext(location.sessionId, location.messageId)
                } else {
                    repository.readChatContextPage(location.sessionId, requestedStep.cursor, requestedStep.earlier, location.messageId)
                }
                if (canReadSource != null && (!canReadSource() || requestedStep == null &&
                        !loaded.containsVisibleChatContextTarget(location.displayId))
                ) return@resultOf null
                loaded
            }.onError { _, error -> Logger.w("ChatHistory", "Could not load the message context", error) }
            value = when (result) {
                is Result.Success -> result.data?.let { ContextLoad.Ready(it) } ?: ContextLoad.Unavailable
                is Result.Error -> ContextLoad.Failed
            }
        }
    }
    val page = (load as? ContextLoad.Ready)?.page
    val messages = page?.messages.orEmpty().filter(UIMessage::isVisibleInChatContext)
    val targetIndex = messages.indexOfFirst { it.id.toString() == location.displayId }.takeIf { it >= 0 }
    val locationCue = rememberChatMessageLocationCue(location.displayId.takeIf { targetIndex != null && requestedStep == null })
    val older = page?.older
    val newer = page?.newer

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MessageContextStatusBar(MaterialTheme.colorScheme.background)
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
                            val target = message.id.toString() == location.displayId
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

@Composable
internal fun MessageContextStatusBar(background: Color) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    val backgroundArgb = background.toArgb()
    val darkIcons = ColorUtils.calculateContrast(android.graphics.Color.BLACK, backgroundArgb) >=
        ColorUtils.calculateContrast(android.graphics.Color.WHITE, backgroundArgb)
    DisposableEffect(window, darkIcons) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val originalAppearance = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = darkIcons
        onDispose { controller.isAppearanceLightStatusBars = originalAppearance }
    }
}
