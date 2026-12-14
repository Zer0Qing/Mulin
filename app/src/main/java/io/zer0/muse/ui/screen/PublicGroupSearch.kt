package io.zer0.muse.ui.screen

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageDao
import io.zer0.muse.data.groupchat.PublicGroupMessageMatch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.groupchat.groupMessageText
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.koin.compose.koinInject

internal data class PublicGroupSearchHit(
    val groupId: String,
    val messageId: String,
    val groupName: String,
    val senderName: String,
    val snippet: String,
    val timestamp: Long,
)

internal fun PublicGroupMessageMatch.asSearchHit(query: String): PublicGroupSearchHit? {
    if (query.isBlank()) return null
    val displayBody = groupMessageText(body, senderType, messageType).replace(GroupSearchWhitespace, " ")
    if (!ui106FindMatches(query, displayBody, senderName)) return null
    return PublicGroupSearchHit(chatId, id, groupName, senderName, searchHitSnippet(displayBody, query), timestamp)
}

@Composable
internal fun rememberPublicGroupSearch(
    dao: GroupChatMessageDao,
    query: String,
    retry: Int,
    submitSignal: Deferred<Unit>,
): Result<List<PublicGroupSearchHit>>? {
    val matches = remember(dao, query, retry, submitSignal) {
        dao.observePublicSearchMatches(query.trim())
            .onStart { awaitSearchSubmission(submitSignal) }
            .map { rows -> rows.mapNotNull { it.asSearchHit(query) } }
            .searchSource()
            .flowOn(Dispatchers.Default)
    }
    return key(query, retry) { matches.collectAsStateWithLifecycle(initialValue = null).value }
}

internal fun LazyListScope.publicGroupSearchRows(
    hits: List<PublicGroupSearchHit>,
    query: String,
    onOpen: (PublicGroupSearchHit) -> Unit,
) {
    if (hits.isEmpty()) return
    item("section_group_messages") {
        Ui106FindHeading(stringResource(R.string.ui107_search_group_messages), hits.size)
    }
    items(hits, key = { "search_group_message:${it.groupId}:${it.messageId}" }) { hit ->
        val highlight = MaterialTheme.statusColors.highlight
        Ui106FindRow(
            title = buildHighlightedText(hit.groupName, query, highlight),
            preview = buildHighlightedText(hit.snippet, query, highlight),
            metadata = ui106FindMetadata(hit.senderName, sessionHistoryTime(hit.timestamp)),
            icon = MuseIcons.users,
            onClick = { onOpen(hit) },
        )
    }
}

private val GroupSearchWhitespace = Regex("""\s+""")

internal fun searchHitSnippet(text: String, query: String): String {
    val term = query.trim()
    val exact = text.indexOf(term, ignoreCase = true)
    val offset = if (exact >= 0) exact else term.split(GroupSearchWhitespace).asSequence()
        .map { text.indexOf(it, ignoreCase = true) }
        .filter { it >= 0 }
        .minOrNull() ?: -1
    val start = (offset - 48).coerceAtLeast(0)
    val end = (start + 200).coerceAtMost(text.length)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < text.length) "…" else ""
    return prefix + text.substring(start, end).trim() + suffix
}
