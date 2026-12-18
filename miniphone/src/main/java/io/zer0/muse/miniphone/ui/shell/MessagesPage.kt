package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.ui.chat.MpSentinel
import io.zer0.muse.miniphone.ui.chat.sentinelText
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

@Composable
internal fun MessagesPage(
    threads: List<MiniPhoneThreadUi>,
    modifier: Modifier = Modifier,
    onOpenThread: (String) -> Unit = {},
    onGoContacts: () -> Unit = {},
    actions: ThreadMenuActions = ThreadMenuActions(),
) {
    var query by rememberSaveable { mutableStateOf("") }
    var menuThreadId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }
    val dimens = MiniPhoneTheme.dimens
    val listState = rememberLazyListState()
    val search = query.trim()
    val unknownName = stringResource(R.string.mp_shell_unknown_character)
    val untitledGroup = stringResource(R.string.mp_shell_untitled_group)
    val image = sentinelText(MpSentinel.IMAGE)
    val voice = sentinelText(MpSentinel.VOICE)
    val noReply = sentinelText(MpSentinel.NO_REPLY)
    val visible = remember(threads, search, unknownName, untitledGroup, image, voice, noReply) {
        if (search.isEmpty()) {
            threads
        } else {
            threads.filter { thread ->
                val name = thread.name.ifBlank { if (thread.isGroup) untitledGroup else unknownName }
                val preview = when (MpSentinel.normalize(thread.preview)) {
                    MpSentinel.IMAGE -> image
                    MpSentinel.VOICE -> voice
                    MpSentinel.NO_REPLY -> noReply
                    else -> thread.preview
                }
                name.contains(search, ignoreCase = true) || preview.contains(search, ignoreCase = true)
            }
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(dimens.pageMargin),
    ) {
        if (threads.isEmpty()) {
            item(key = "ui106-mini-no-threads") {
                Ui106MiniEmpty(
                    title = stringResource(R.string.mp_msgs_empty_title),
                    hint = stringResource(R.string.mp_msgs_empty_hint),
                    modifier = Modifier.testTag(MiniPhoneTags.EMPTY_THREADS),
                ) {
                    TextButton(
                        onClick = onGoContacts,
                        modifier = Modifier.heightIn(min = dimens.pageHeaderHeight)
                            .testTag(MiniPhoneTags.EMPTY_THREADS_ACTION),
                    ) {
                        Text(stringResource(R.string.mp_msgs_go_contacts))
                    }
                }
            }
        } else {
            item(key = "ui106-mini-messages-search") {
                Ui106MiniSearch(
                    query = query,
                    onQueryChange = {
                        query = it
                        menuThreadId = null
                        listState.requestScrollToItem(0)
                    },
                    labelRes = R.string.ui106_mini_search_messages,
                    tag = "ui106-mini-message-search",
                )
            }
            if (visible.isEmpty()) {
                item(key = "ui106-mini-no-message-matches") {
                    Ui106MiniEmpty(
                        title = stringResource(R.string.ui106_mini_no_message_matches),
                        modifier = Modifier.testTag("ui106-mini-no-message-matches")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            itemsIndexed(items = visible, key = { _, thread -> thread.id }) { index, thread ->
                val previousPinned = visible.getOrNull(index - 1)?.pinned
                if (index == 0 || previousPinned != thread.pinned) {
                    Ui106MiniSectionTitle(
                        text = stringResource(
                            if (thread.pinned) R.string.ui106_mini_pinned else R.string.ui106_mini_recent,
                        ),
                    )
                }
                Box {
                    ThreadRow(
                        thread = thread,
                        onOpen = { onOpenThread(thread.id) },
                        onLongPress = { menuThreadId = thread.id },
                    )
                    if (menuThreadId == thread.id) {
                        ThreadRowMenu(
                            thread = thread,
                            onDismiss = { menuThreadId = null },
                            onAction = { action ->
                                when (action) {
                                    ThreadMenuAction.PIN -> actions.onTogglePin(thread.id, true)
                                    ThreadMenuAction.UNPIN -> actions.onTogglePin(thread.id, false)
                                    ThreadMenuAction.MARK_READ -> actions.onMarkRead(thread.id)
                                    ThreadMenuAction.HIDE -> thread.chatOwner?.let(actions.onHide)
                                    ThreadMenuAction.DELETE -> pendingDeleteId = thread.id
                                }
                            },
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(start = dimens.avatarList + dimens.pageMargin),
                    thickness = dimens.settingsHairline,
                    color = MiniPhoneTheme.colors.divider,
                )
            }
        }
    }
    val deletingId = pendingDeleteId
    if (deletingId != null) {
        ThreadDeleteConfirmDialog(
            onDismiss = { pendingDeleteId = null },
            onConfirm = {
                actions.onDelete(deletingId)
                pendingDeleteId = null
            },
        )
    }
}

@Composable
internal fun ThreadRow(thread: MiniPhoneThreadUi, onOpen: () -> Unit, onLongPress: (() -> Unit)? = null) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    val name = thread.name.ifBlank {
        stringResource(if (thread.isGroup) R.string.mp_shell_untitled_group else R.string.mp_shell_unknown_character)
    }
    val body = sentinelText(thread.preview)
    val groupMark = if (thread.isGroup) stringResource(R.string.mp_shell_group_preview_mark) else ""
    val preview = when {
        groupMark.isEmpty() -> body
        body.isBlank() -> groupMark
        else -> "$groupMark ${body.trim()}"
    }.ifBlank { stringResource(R.string.mp_msgs_empty_preview) }
    val timestamp = relativeTimeOf(LocalContext.current, thread.lastMessageAt)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(MiniPhoneTags.thread(thread.id))
            .onPreviewKeyEvent { event ->
                if (onLongPress == null || (event.key != Key.Menu && !(event.key == Key.F10 && event.isShiftPressed))) {
                    return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) onLongPress()
                true
            }
            .clip(RoundedCornerShape(dimens.cardRadius))
            .combinedClickable(
                onClick = onOpen,
                onLongClickLabel = onLongPress?.let { stringResource(R.string.mp_access_conversation_menu) },
                onLongClick = onLongPress,
            )
            .heightIn(min = dimens.settingsRowHeight)
            .padding(vertical = dimens.pageMargin / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniPhoneAvatar(name = name, size = dimens.avatarList)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(dimens.hairline)) {
            Text(
                text = name,
                style = typography.title,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = preview,
                style = typography.caption,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (timestamp.isNotBlank()) {
                Text(timestamp, style = typography.timestamp, color = colors.textSecondary)
            }
        }
        if (thread.unreadCount > 0) {
            UnreadBadge(count = thread.unreadCount, threadId = thread.id)
        } else {
            Ui106MiniChevron()
        }
    }
}

@Composable
private fun UnreadBadge(count: Int, threadId: String) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = dimens.unreadBadge, minHeight = dimens.unreadBadge)
            .clip(CircleShape)
            .background(colors.unreadDot)
            .padding(horizontal = dimens.pageMargin / 4, vertical = dimens.hairline),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > MAX_BADGE_COUNT) FULL_BADGE_TEXT else count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = colors.unreadDotText,
            modifier = Modifier.testTag(MiniPhoneTags.unread(threadId)),
        )
    }
}

private const val MAX_BADGE_COUNT = 99
private const val FULL_BADGE_TEXT = "99+"
