package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupMessageContext
import io.zer0.muse.data.groupchat.decodeGroupAttachments
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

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
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        SettingsSubPageScaffold(
            title = stringResource(R.string.groupchat_search_hint),
            onBack = onDismiss,
            body = {
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = MusePaddings.screen),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                ) {
                    val focus = androidx.compose.ui.platform.LocalFocusManager.current
                    val keywordLabel = stringResource(R.string.ui106_group_search_keyword)
                    MuseSearchField(
                        query = query,
                        onQueryChange = onQueryChange,
                        placeholder = keywordLabel,
                        modifier = Modifier
                            .testTag("ui106-group-search-query"),
                    )
                    when {
                        searching || openingResult -> Row(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.itemGap)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        ) {
                            MuseSpinner()
                            Text(
                                text = stringResource(if (openingResult) R.string.ui106_group_opening_message else R.string.search_searching),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        failed -> Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                            Text(
                                text = stringResource(R.string.groupchat_search_failed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_retry),
                                onClick = onRetry,
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                        query.isBlank() -> Unit
                        results.isEmpty() -> Text(
                            text = stringResource(R.string.groupchat_search_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        else -> Column(
                            modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(scrollState),
                        ) {
                            Surface(
                                modifier = Modifier.fillMaxWidth().padding(bottom = MusePaddings.sectionGap),
                                color = MaterialTheme.colorScheme.surface,
                                shape = MuseShapes.large,
                            ) {
                                Column {
                                    results.forEachIndexed { index, result ->
                                        key(result.id) {
                                            if (index > 0) HorizontalDivider(thickness = MuseBorderWidth.hairline)
                                            val snippet = remember(result, query) {
                                                groupSearchSnippet(groupMessageText(result), query)
                                            }
                                            MuseListItem(
                                                modifier = Modifier.testTag("ui106-group-search-result-${result.id}"),
                                                onClick = {
                                                    focus.clearFocus()
                                                    onOpen(result)
                                                },
                                                headlineContent = {
                                                    Text(
                                                        text = snippet.ifBlank { stringResource(R.string.quote_no_text) },
                                                        maxLines = 3,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                                supportingContent = { Ui106GroupMessageIdentity(result) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
        )
    }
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
    publicOnly: Boolean = false,
    onDismiss: () -> Unit,
) {
    val contextLoad by produceState<SearchContextLoad>(SearchContextLoad.Loading, chatId, messageId, publicOnly) {
        value = SearchContextLoad.Loading
        val loaded = viewModel.readSearchContext(chatId, messageId)
        val messages = loaded?.messages.orEmpty().filter { !publicOnly || it.whisperTargetId == null }
        val targetIndex = messages.indexOfFirst { it.id == messageId }
        value = if (targetIndex >= 0) SearchContextLoad.Ready(GroupMessageContext(targetIndex, messages)) else SearchContextLoad.Unavailable
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        val load = contextLoad
        SettingsSubPageScaffold(
            title = stringResource(R.string.groupchat_search_context),
            onBack = onDismiss,
            focusItemIndex = (load as? SearchContextLoad.Ready)?.context?.targetIndex,
            itemSpacing = MusePaddings.tightGap,
        ) {
            when (load) {
                SearchContextLoad.Loading -> item { MuseSpinner() }
                SearchContextLoad.Unavailable -> item { Text(stringResource(R.string.quote_source_unavailable)) }
                is SearchContextLoad.Ready -> itemsIndexed(load.context.messages, key = { _, message -> message.id }) { index, message ->
                    val focused = index == load.context.targetIndex
                    val scheme = MaterialTheme.colorScheme
                    Surface(
                        color = if (focused) scheme.surfaceContainer else scheme.surface,
                        border = if (focused) androidx.compose.foundation.BorderStroke(MuseBorderWidth.hairline, scheme.outline) else null,
                        shape = MuseShapes.medium,
                        modifier = if (focused) Modifier.testTag("ui106-group-context-target") else Modifier,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                        ) {
                            Ui106GroupMessageIdentity(message)
                            GroupWhisperLabel(message)
                            SelectionContainer {
                                Text(remember(message) { groupMessageText(message) }, style = MaterialTheme.typography.bodyMedium)
                            }
                            val attachments = remember(message.fileAttachmentsJson) { decodeGroupAttachments(message.fileAttachmentsJson) }
                            if (attachments.isNotEmpty()) GroupAttachmentRows(attachments, onOpen = null)
                        }
                    }
                }
            }
        }
    }
}
