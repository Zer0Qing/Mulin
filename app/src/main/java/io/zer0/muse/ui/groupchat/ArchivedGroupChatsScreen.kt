package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupArchiveResult
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.screen.SearchNoResults
import io.zer0.muse.ui.screen.Ui106FindAction
import io.zer0.muse.ui.screen.Ui106FindHeading
import io.zer0.muse.ui.screen.Ui106FindMenu
import io.zer0.muse.ui.screen.Ui106FindRow
import io.zer0.muse.ui.screen.rememberSessionHistoryAssistantNames
import io.zer0.muse.ui.screen.sessionHistoryTime
import io.zer0.muse.ui.screen.ui106FindGroupPreview
import io.zer0.muse.ui.screen.ui106FindMatches
import io.zer0.muse.ui.screen.ui106FindMetadata
import io.zer0.muse.ui.theme.MusePaddings
import org.koin.compose.koinInject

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
    val repository = koinInject<GroupChatRepository>()
    val assistants = koinInject<AssistantRepository>()
    val assistantNames by rememberSessionHistoryAssistantNames(assistants)
    val memberIds = remember(repository, list.entries) {
        list.entries.associate { it.id to repository.parseMemberIds(it.memberIdsJson).distinct() }
    }
    val memberNames = remember(memberIds, assistantNames) {
        memberIds.mapValues { (_, ids) -> ids.mapNotNull(assistantNames::get).filter(String::isNotBlank) }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val matches = remember(list.entries, query, memberNames) {
        list.entries.filter { chat ->
            ui106FindMatches(query, chat.name, ui106FindGroupPreview(chat.preview), memberNames[chat.id]?.joinToString(" "))
        }
    }

    MusePageScaffold(
        modifier = Modifier.navigationBarsPadding().imePadding(),
        topBar = { MuseTopBar(title = stringResource(R.string.groupchat_archived_title), onBack = onBack) },
        snackbarHost = { SnackbarHost(archiveActions.snackbarHost) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val page = Modifier.fillMaxSize().padding(padding)
        when {
            list.loading -> MuseLoadingState(modifier = page)
            list.failed -> MuseEmptyState(
                icon = MuseIcons.alertCircle,
                title = stringResource(R.string.groupchat_list_load_failed),
                actionText = stringResource(R.string.common_retry),
                onAction = onRetry,
                modifier = page,
            )
            list.entries.isEmpty() -> MuseEmptyState(
                icon = MuseIcons.archive,
                title = stringResource(R.string.groupchat_empty_archived),
                modifier = page,
            )
            else -> Column(page) {
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.search_placeholder),
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                )
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(MusePaddings.screen),
                ) {
                    if (matches.isEmpty()) {
                        item("group_archive_no_matches") { SearchNoResults(Modifier.fillMaxWidth().padding(MusePaddings.screen)) }
                    }
                    items(matches, key = { it.id }) { chat ->
                        val busy = archiveActions.isUpdating(chat.id)
                        Ui106FindRow(
                            title = AnnotatedString(chat.name),
                            icon = MuseIcons.users,
                            preview = AnnotatedString(ui106FindGroupPreview(chat.preview)),
                            metadata = ui106FindMetadata(
                                stringResource(R.string.groupchat_members_title, memberIds[chat.id].orEmpty().size),
                                sessionHistoryTime(chat.activityAt),
                            ),
                            enabled = !busy,
                            onClick = { detailId = chat.id },
                            actions = {
                                Ui106FindMenu(
                                    title = chat.name,
                                    enabled = !busy,
                                    actions = listOf(
                                        Ui106FindAction(stringResource(R.string.ui106_find_open_group), { onOpenChat(chat.id) }),
                                        Ui106FindAction(stringResource(R.string.groupchat_unarchive), {
                                            archiveActions.change(chat.id, chat.name, archived = false)
                                        }),
                                        Ui106FindAction(stringResource(R.string.groupchat_delete_chat), { deleteId = chat.id }, destructive = true),
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    list.entries.firstOrNull { it.id == detailId && deleteId == null }?.let { chat ->
        val names = memberNames[chat.id].orEmpty()
        val preview = ui106FindGroupPreview(chat.preview)
        MuseDialog(
            title = chat.name,
            onDismissRequest = { detailId = null },
            dismissText = stringResource(R.string.common_close),
            confirmText = stringResource(R.string.ui106_find_open_group),
            onConfirm = {
                detailId = null
                onOpenChat(chat.id)
            },
            content = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        sessionHistoryTime(chat.activityAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Ui106FindHeading(stringResource(R.string.groupchat_members_title, memberIds[chat.id].orEmpty().size))
                    names.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    MuseTextAction(
                        text = stringResource(R.string.groupchat_unarchive),
                        enabled = !archiveActions.isUpdating(chat.id),
                        onClick = {
                            detailId = null
                            archiveActions.change(chat.id, chat.name, archived = false)
                        },
                    )
                }
            },
        )
    }
    list.entries.firstOrNull { it.id == deleteId }?.let { chat ->
        GroupChatRemovalDialog(
            title = stringResource(R.string.groupchat_delete_chat),
            body = stringResource(R.string.groupchat_delete_scope, chat.name),
            onDismiss = { deleteId = null },
            onRemove = {
                val removed = onDelete(chat.id)
                if (removed && detailId == chat.id) detailId = null
                removed
            },
        )
    }
}
