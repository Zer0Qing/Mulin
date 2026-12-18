package io.zer0.muse.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatListPreview
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.isFavoriteSnapshotContainer
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.MessageDao
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.data.session.FolderRepository
import io.zer0.muse.ui.groupchat.groupMessageText
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

internal data class Ui106FindFavoriteSources(
    val byId: Map<String, Boolean> = emptyMap(),
    val loading: Boolean = true,
    val failed: Boolean = false,
)

@Composable
internal fun rememberUi106FindFavoriteSources(ids: List<String>, retry: Int): Ui106FindFavoriteSources {
    val sessions = koinInject<SessionDao>()
    val messages = koinInject<MessageDao>()
    val revision = ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle().value
    return produceState(Ui106FindFavoriteSources(), ids, sessions, messages to retry, revision) {
        value = Ui106FindFavoriteSources()
        if (ProcessWriteGate.restoring) return@produceState
        val sources = resultOf {
            val rows = ids.chunked(500).flatMap { messages.getFavoriteMessageStates(it) }
            val containers = rows.map { it.sessionId }.distinct().chunked(500)
                .flatMap { sessions.getByIds(it) }
                .filter { it.isFavoriteSnapshotContainer() }
                .mapTo(hashSetOf()) { it.id }
            rows.associate { it.id to (it.sessionId in containers) }
        }.onError { _, error ->
            Logger.w("Ui106Find", "Could not classify favorite sources", error)
        }.getOrNull()
        value = Ui106FindFavoriteSources(byId = sources.orEmpty(), loading = false, failed = sources == null)
    }.value
}

@Composable
internal fun rememberUi106FindFolders(): State<Map<String, FolderEntity>> {
    val repository = koinInject<FolderRepository>()
    val paths = remember(repository) {
        repository.observeAll()
            .map { folders -> folders.associateBy { it.id } }
            .catch { error ->
                Logger.w("Ui106Find", "Could not read conversation folder names", error)
                emit(emptyMap())
            }
    }
    return paths.collectAsStateWithLifecycle(initialValue = emptyMap())
}

internal data class Ui106FindGroupHits(
    val entries: List<GroupChatListEntry> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

@Composable
internal fun rememberUi106FindGroupHits(query: String, retry: Int): Ui106FindGroupHits {
    val repository = koinInject<GroupChatRepository>()
    val groups = remember(repository, retry) {
        repository.observeListEntries(archived = false)
            .map { entries -> Ui106FindGroupHits(entries = entries) }
            .catch { error ->
                Logger.w("Ui106Find", "Could not search group conversations", error)
                emit(Ui106FindGroupHits(failed = true))
            }
    }.collectAsStateWithLifecycle(initialValue = Ui106FindGroupHits(loading = true)).value
    return remember(groups, query) {
        groups.copy(entries = groups.entries.filter { chat ->
            ui106FindMatches(query, chat.name, ui106FindGroupPreview(chat.preview), chat.preview?.senderName)
        })
    }
}

internal fun ui106FindGroupPreview(preview: GroupChatListPreview?): String {
    if (preview == null) return ""
    return groupMessageText(preview.body, preview.senderType, preview.messageType)
        .lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ")
}
