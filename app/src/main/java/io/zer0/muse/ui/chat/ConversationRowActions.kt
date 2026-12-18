package io.zer0.muse.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.flattenFolderTree
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MusePaddings

internal class ConversationListActions(
    val rename: suspend (id: String, title: String) -> Boolean,
    val setPinned: suspend (id: String, pinned: Boolean) -> Boolean,
    val move: suspend (id: String, sourceFolder: String, destinationFolder: String?) -> Boolean,
    val edit: suspend (operation: ChatListEditOperation, id: String) -> Boolean,
    val reorder: suspend (List<String>) -> Boolean,
)

private enum class ConversationActionPage { Menu, Rename, Move, Delete }

@Composable
internal fun ConversationRowActions(
    session: SessionEntity,
    title: String,
    folders: List<FolderEntity>,
    actions: ConversationListActions,
    pinnedIds: List<String> = emptyList(),
    visiblePinnedIds: List<String> = pinnedIds,
    row: @Composable (openMenu: () -> Unit) -> Unit,
) {
    // A successful action can remove this row before its completion callback reaches Compose.
    var page by remember(session.id) { mutableStateOf<ConversationActionPage?>(null) }
    var moveSourceFolder by remember(session.id) { mutableStateOf("") }
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val close = { page = null }
    Box {
        row { page = ConversationActionPage.Menu }

        when (page) {
            null -> Unit // The row is visible and no action is open.
            ConversationActionPage.Menu -> {
                val action = rememberListAction()
                val enabled = !action.pending
                val pinnedIndex = visiblePinnedIds.indexOf(session.id)
                fun movePinned(to: Int) {
                    val ids = swapVisiblePins(pinnedIds, session.id, visiblePinnedIds[to])
                    action.submit(close) { actions.reorder(ids) }
                }
                MuseAnchoredMenu(
                    expanded = true,
                    onDismissRequest = { if (!action.pending) close() },
                    alignEnd = true,
                ) {
                    ListActionFeedback(action, R.string.chat_list_session_action_failed)
                    MuseActionSheetRow(
                        icon = MuseIcons.pin,
                        text = stringResource(if (session.pinned) R.string.chat_list_unpin else R.string.chat_list_pin),
                        enabled = enabled,
                        onClick = { action.submit(close) { actions.setPinned(session.id, !session.pinned) } },
                    )
                    if (pinnedIndex > 0) {
                        MuseActionSheetRow(
                            icon = MuseIcons.arrowUp,
                            text = stringResource(R.string.assistant_move_up),
                            enabled = enabled,
                            onClick = { movePinned(pinnedIndex - 1) },
                        )
                    }
                    if (pinnedIndex >= 0 && pinnedIndex < visiblePinnedIds.lastIndex) {
                        MuseActionSheetRow(
                            icon = MuseIcons.arrowDown,
                            text = stringResource(R.string.assistant_move_down),
                            enabled = enabled,
                            onClick = { movePinned(pinnedIndex + 1) },
                        )
                    }
                    MuseActionSheetRow(
                        icon = MuseIcons.edit,
                        text = stringResource(R.string.chat_list_rename),
                        enabled = enabled,
                        onClick = { page = ConversationActionPage.Rename },
                    )
                    if (session.folderId.orEmpty().isNotEmpty() || folders.isNotEmpty()) {
                        MuseActionSheetRow(
                            icon = MuseIcons.folder,
                            text = stringResource(R.string.chat_list_move_to_folder),
                            enabled = enabled,
                            onClick = {
                                moveSourceFolder = session.folderId.orEmpty()
                                page = ConversationActionPage.Move
                            },
                        )
                    }
                    MuseActionSheetRow(
                        icon = MuseIcons.copy,
                        text = stringResource(R.string.chat_list_copy_session_id),
                        enabled = enabled,
                        onClick = {
                            val copied = resultOf {
                                requireNotNull(context.getSystemService(ClipboardManager::class.java))
                                    .setPrimaryClip(ClipData.newPlainText("session_id", session.id))
                            }.onError { _, error -> Logger.w("ChatList", "Could not copy conversation ID", error) }.isSuccess
                            MuseToast.show(
                                localizedResources.getString(if (copied) R.string.quick_notes_copied else R.string.chat_copy_failed),
                            )
                            if (copied) close()
                        },
                    )
                    MuseActionSheetRow(
                        icon = MuseIcons.archive,
                        text = stringResource(R.string.chat_list_archive),
                        enabled = enabled,
                        onClick = {
                            action.submit(close) {
                                actions.edit(ChatListEditOperation.Archive, session.id).also { applied ->
                                    if (applied) MuseToast.show(localizedResources.getString(R.string.chat_list_archived_toast))
                                }
                            }
                        },
                    )
                    MuseActionSheetRow(
                        icon = MuseIcons.trash,
                        text = stringResource(R.string.common_delete),
                        contentColor = MaterialTheme.colorScheme.error,
                        enabled = enabled,
                        onClick = { page = ConversationActionPage.Delete },
                    )
                }
            }
            ConversationActionPage.Rename -> {
                ListNameDialog(
                    title = stringResource(R.string.chat_list_rename_session_title),
                    initialName = session.title,
                    actionLabel = stringResource(R.string.common_save),
                    fieldLabel = stringResource(R.string.common_name),
                    onDismiss = close,
                    onSave = { actions.rename(session.id, it) },
                )
            }
            ConversationActionPage.Move -> {
                val destinations = remember(folders, moveSourceFolder) {
                    flattenFolderTree(folders).map { it.folder }.filter { it.id != moveSourceFolder }
                }
                FolderDestinationSheet(
                    title = stringResource(R.string.chat_list_move_to_folder),
                    folders = folders,
                    destinations = destinations,
                    rootAction = stringResource(R.string.chat_list_move_ungrouped).takeIf { moveSourceFolder.isNotEmpty() },
                    failure = R.string.chat_list_move_session_failed,
                    onDismiss = close,
                    onSelect = { actions.move(session.id, moveSourceFolder, it) },
                )
            }
            ConversationActionPage.Delete -> {
                val action = rememberListAction()
                val dismiss = { if (!action.pending) close() }
                MuseDialog(
                    onDismissRequest = dismiss,
                    title = stringResource(R.string.chat_list_delete_session_title),
                    content = {
                        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                            Text(title, style = MaterialTheme.typography.titleSmall)
                            Text(pluralStringResource(R.plurals.chat_list_edit_delete_confirm, 1, 1))
                            ListActionFeedback(action, R.string.chat_list_session_action_failed)
                        }
                    },
                    confirmText = stringResource(R.string.common_delete),
                    confirmEnabled = !action.pending,
                    onConfirm = {
                        action.submit(close) {
                            actions.edit(ChatListEditOperation.Delete, session.id).also { applied ->
                                if (applied) MuseToast.show(localizedResources.getString(R.string.chat_list_deleted_toast))
                            }
                        }
                    },
                    onDismiss = dismiss,
                    destructive = true,
                )
            }
        }
    }
}

internal fun swapVisiblePins(all: List<String>, current: String, neighbor: String): List<String> = all.map { id ->
    when (id) {
        current -> neighbor
        neighbor -> current
        else -> id
    }
}
