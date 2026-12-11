package io.zer0.muse.ui.groupchat

import io.zer0.muse.ui.theme.bodyLargeStrong
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupArchiveResult
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

/**
 * 已归档群聊列表页。
 *
 * 2026-11-20 真机反馈补齐:此前群聊归档后从列表消失,整机找不到任何恢复入口
 * (群聊 Tab 三点菜单只有搜索/工作区,首页已归档页与数据备份归档页都只列会话)。
 * 数据其实一直在 DB 里(group_chats.isArchived=1),只是没有 UI 暴露。
 *
 * 本页与会话的 ArchivedChatsScreen 对齐:列表 + 取消归档 + 撤销。
 */
@Composable
internal fun ArchivedGroupChatsScreen(
    list: GroupChatListState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onSetArchived: suspend (String, Boolean) -> GroupArchiveResult,
    onDelete: suspend (String) -> Boolean,
    onOpenChat: (String) -> Unit,
) {
    val archiveActions = rememberGroupArchiveActions(onSetArchived)

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.groupchat_archived_title),
                onBack = onBack,
            )
        },
        snackbarHost = { SnackbarHost(archiveActions.snackbarHost) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        if (list.loading) {
            MuseLoadingState(modifier = Modifier.fillMaxSize().padding(innerPadding))
            return@MusePageScaffold
        }
        if (list.failed) {
            MuseEmptyState(
                icon = MuseIcons.alertCircle,
                title = stringResource(R.string.groupchat_list_load_failed),
                actionText = stringResource(R.string.common_retry),
                onAction = onRetry,
                modifier = Modifier.fillMaxSize().padding(innerPadding),
            )
            return@MusePageScaffold
        }
        if (list.entries.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                MuseEmptyState(
                    icon = MuseIcons.archive,
                    title = stringResource(R.string.groupchat_empty_archived),
                )
            }
            return@MusePageScaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(
                horizontal = MusePaddings.screen,
                vertical = MusePaddings.screen,
            ),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            items(list.entries, key = { it.id }) { chat ->
                var confirmingDelete by rememberSaveable(chat.id) { mutableStateOf(false) }
                ArchivedGroupChatRow(
                    chat = chat,
                    onOpen = { onOpenChat(chat.id) },
                    unarchiveEnabled = !archiveActions.isUpdating(chat.id),
                    onDelete = { confirmingDelete = true },
                    onUnarchive = { archiveActions.change(chat.id, chat.name, archived = false) },
                )
                if (confirmingDelete) {
                    GroupChatRemovalDialog(
                        title = stringResource(R.string.groupchat_delete_chat),
                        body = stringResource(R.string.groupchat_delete_scope, chat.name),
                        onDismiss = { confirmingDelete = false },
                        onRemove = { onDelete(chat.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ArchivedGroupChatRow(
    chat: GroupChatListEntry,
    onOpen: () -> Unit,
    unarchiveEnabled: Boolean,
    onUnarchive: () -> Unit,
    onDelete: () -> Unit,
) {
    MuseSurface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusePaddings.itemGap, vertical = MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.iconPadding),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = chat.name,
                    style = MaterialTheme.typography.bodyLargeStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = MuseDateFormats.dateTimeShort().format(java.util.Date(chat.activityAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MuseCapsuleButton(
                text = stringResource(R.string.groupchat_unarchive),
                onClick = onUnarchive,
                enabled = unarchiveEnabled,
                variant = IosCapsuleButtonVariant.Text,
                size = MuseButtonSize.Compact,
                fillWidth = false,
            )
            MuseTactileButton(
                icon = MuseIcons.trash,
                onClick = onDelete,
                enabled = unarchiveEnabled,
                tint = MaterialTheme.colorScheme.error,
                contentDescription = stringResource(R.string.groupchat_delete_named, chat.name),
            )
        }
    }
}
