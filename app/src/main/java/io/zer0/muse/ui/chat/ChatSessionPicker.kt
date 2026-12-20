package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun ChatSessionPicker(
    sessions: List<SessionEntity>,
    folders: List<FolderEntity>,
    currentId: String?,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: suspend (String) -> Boolean,
) {
    val action = rememberListAction()
    var query by rememberSaveable { mutableStateOf("") }
    val search = query.trim()
    val fallback = stringResource(R.string.chat_new_session)
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val matches = remember(sessions, search, fallback) {
        sessions.filter {
            displaySessionTitle(it.title, fallback).contains(search, ignoreCase = true) ||
                it.lastMessagePreview.contains(search, ignoreCase = true)
        }
    }
    val close = { if (!action.pending) onDismiss() }
    MuseDialog(
        title = stringResource(R.string.chat_switch_session_title),
        onDismissRequest = close,
        dismissText = stringResource(R.string.common_close),
        scrollContent = false,
        content = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                if (sessions.isNotEmpty()) {
                    val focus = androidx.compose.ui.platform.LocalFocusManager.current
                    MuseSearchField(
                        query = query,
                        onSearch = { focus.clearFocus() },
                        onQueryChange = { if (!action.pending) query = it },
                        placeholder = stringResource(R.string.search_placeholder),
                    )
                }
                ListActionFeedback(action, R.string.chat_open_session_failed)
                when {
                    error != null -> MuseErrorStateBox(message = error, onRetry = onRetry)
                    loading && sessions.isEmpty() -> MuseSpinner()
                    sessions.isEmpty() -> Text(stringResource(R.string.chat_no_sessions))
                    matches.isEmpty() -> Text(stringResource(R.string.search_no_result))
                    else -> LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                        items(matches, key = { it.id }) { session ->
                            val isCurrent = session.id == currentId
                            val draft = remember(session.inputDraft) { ChatInputDraft.decode(session.inputDraft) }
                            val draftSummary = listOfNotNull(
                                if (draft.text.isNotBlank() || draft.reply != null) stringResource(R.string.composer_text_draft) else null,
                                if (draft.documents.isNotEmpty() || draft.imageRefs.isNotEmpty()) {
                                    stringResource(R.string.composer_pending_attachments)
                                } else {
                                    null
                                },
                            ).joinToString(" · ")
                            val interruptedText = stringResource(R.string.msg_interrupted_note)
                            val truncatedText = stringResource(R.string.err_reply_truncated)
                            val missingReplyText = stringResource(R.string.chat_reply_missing)
                            val details = listOfNotNull(
                                draftSummary.takeIf(String::isNotBlank),
                                folderDisplayPath(session.folderId, foldersById),
                                sessionPreviewText(session.lastMessagePreview, interruptedText, truncatedText, missingReplyText)
                                    .takeIf(String::isNotBlank),
                            ).joinToString(" · ")
                            MuseListItem(
                                headlineContent = {
                                    Text(
                                        displaySessionTitle(session.title, fallback),
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = if (details.isEmpty()) {
                                    null
                                } else {
                                    { Text(details, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier = Modifier.selectable(
                                    selected = isCurrent,
                                    enabled = !action.pending,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (isCurrent) close() else action.submit(onDismiss) { onOpen(session.id) }
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        },
    )
}
