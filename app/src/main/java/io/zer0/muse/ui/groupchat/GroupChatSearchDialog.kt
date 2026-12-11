package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupMessageContext
import io.zer0.muse.data.groupchat.decodeGroupAttachments
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import java.util.Date

@Composable
internal fun GroupChatSearchDialog(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<GroupChatMessageEntity>,
    searching: Boolean,
    failed: Boolean,
    openingResult: Boolean,
    scrollState: ScrollState,
    onRetry: () -> Unit,
    onOpen: (GroupChatMessageEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseDialog(
        title = stringResource(R.string.groupchat_search),
        onDismissRequest = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                MuseTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.groupchat_search_hint)) },
                    singleLine = true,
                )
                when {
                    searching || openingResult -> MuseSpinner()
                    failed -> {
                        Text(stringResource(R.string.groupchat_search_failed))
                        MuseCapsuleButton(
                            text = stringResource(R.string.common_retry),
                            onClick = onRetry,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                    query.isNotBlank() && results.isEmpty() -> Text(stringResource(R.string.groupchat_search_empty))
                    else -> {
                        Column(
                            modifier = Modifier.heightIn(max = MuseDialogSizes.contentMaxHeight / 2)
                                .verticalScroll(scrollState),
                        ) {
                            results.forEach { result ->
                                val snippet = remember(result, query) { groupSearchSnippet(groupMessageText(result), query) }
                                MuseListItem(
                                    onClick = { onOpen(result) },
                                    headlineContent = {
                                        Text(result.senderName.ifBlank { stringResource(R.string.groupchat_sender_user) })
                                    },
                                    supportingContent = {
                                        Text(snippet, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        dismissText = null,
    )
}

internal fun groupSearchSnippet(text: String, query: String): String {
    val match = text.indexOf(query.trim(), ignoreCase = true)
    val start = (match - 36).coerceAtLeast(0)
    val snippet = text.substring(start).take(180).replace('\n', ' ')
    return if (start == 0) snippet else "…$snippet"
}

private sealed interface SearchContextLoad {
    data object Loading : SearchContextLoad
    data object Unavailable : SearchContextLoad
    data class Ready(val context: GroupMessageContext) : SearchContextLoad
}

@Composable
internal fun GroupChatSearchContextDialog(
    chatId: String,
    messageId: String,
    viewModel: GroupChatViewModel,
    onDismiss: () -> Unit,
) {
    val contextLoad by produceState<SearchContextLoad>(SearchContextLoad.Loading, chatId, messageId) {
        value = viewModel.readSearchContext(chatId, messageId)?.let { SearchContextLoad.Ready(it) }
            ?: SearchContextLoad.Unavailable
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val load = contextLoad
        SettingsSubPageScaffold(
            title = stringResource(R.string.groupchat_search_context),
            onBack = onDismiss,
            focusItemIndex = (load as? SearchContextLoad.Ready)?.context?.targetIndex,
        ) {
            when (load) {
                SearchContextLoad.Loading -> item { MuseSpinner() }
                SearchContextLoad.Unavailable -> item { Text(stringResource(R.string.quote_source_unavailable)) }
                is SearchContextLoad.Ready -> itemsIndexed(load.context.messages, key = { _, message -> message.id }) { index, message ->
                    val focused = index == load.context.targetIndex
                    val container = if (focused) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
                    val foreground = if (focused) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
                    Surface(color = container, contentColor = foreground, shape = MuseShapes.medium) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                        ) {
                            val date = remember(message.timestamp) { MuseDateFormats.dateTimeShort().format(Date(message.timestamp)) }
                            Text("${message.senderName} · $date", style = MaterialTheme.typography.labelMedium)
                            GroupWhisperLabel(message)
                            Text(remember(message) { groupMessageText(message) }, style = MaterialTheme.typography.bodyMedium)
                            val attachments = remember(message.fileAttachmentsJson) { decodeGroupAttachments(message.fileAttachmentsJson) }
                            if (attachments.isNotEmpty()) GroupAttachmentRows(attachments, onOpen = null)
                        }
                    }
                }
            }
        }
    }
}
