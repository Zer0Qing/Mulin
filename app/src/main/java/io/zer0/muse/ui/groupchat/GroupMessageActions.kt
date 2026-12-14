package io.zer0.muse.ui.groupchat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.artifact.RichCardArtifacts
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.markdown.CardAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal class GroupMessageActions(
    val favorite: (List<GroupChatMessageEntity>) -> Unit,
    val favoriteCard: (String, CardAction.Favorite) -> Unit,
    val saveCard: (CardAction.Save) -> Unit,
)

internal fun groupFavoriteTexts(messages: List<GroupChatMessageEntity>): Map<String, String> =
    messages.filter { it.whisperTargetId == null }.mapNotNull { message ->
        groupMessageText(message).takeIf { it.isNotBlank() }?.let { message.id to "${message.senderName}: $it" }
    }.toMap()

@Composable
internal fun rememberGroupMessageActions(chatId: String): GroupMessageActions {
    val resources = LocalResources.current
    val resolver = LocalContext.current.contentResolver
    val sessions: SessionRepository = koinInject()
    val scope = rememberCoroutineScope()
    var pending by remember(chatId) { mutableStateOf<Pair<Long, CardAction.Save>?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val request = pending
        val card = request?.second
        pending = null
        when {
            uri == null -> MuseToast.show(resources.getString(R.string.groupchat_card_cancelled))
            card == null || ProcessWriteGate.restoring || request?.first != ProcessWriteGate.generation ->
                MuseToast.show(resources.getString(R.string.common_save_failed))
            else -> scope.launch {
                val saved = resultOf {
                    withContext(Dispatchers.IO) {
                        checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(card.content.encodeToByteArray()) }
                    }
                }.getOrNull() != null
                MuseToast.show(resources.getString(if (saved) R.string.groupchat_card_saved else R.string.common_save_failed))
            }
        }
    }
    fun favorite(texts: Map<String, String>, key: String? = null) {
        val generation = ProcessWriteGate.generation
        scope.launch {
            val saved = resultOf { sessions.favoriteGroupText(chatId, texts, generation, key) }.getOrNull() == true
            val result = when {
                !saved -> resources.getString(R.string.common_save_failed)
                key != null -> resources.getString(R.string.card_favorite_done)
                else -> resources.getString(R.string.chat_favorite_selected_ok, texts.size)
            }
            MuseToast.show(result)
        }
    }
    return GroupMessageActions(
        favorite = { messages ->
            val texts = groupFavoriteTexts(messages)
            if (texts.size != messages.size || texts.isEmpty()) {
                MuseToast.show(resources.getString(R.string.groupchat_favorite_public_only))
            } else {
                favorite(texts)
            }
        },
        favoriteCard = { sourceId, card ->
            val key = RichCardArtifacts.id(sourceId, card.language, card.content)
            favorite(mapOf(sourceId to "```${card.language}\n${card.content}\n```"), key)
        },
        saveCard = { card ->
            if (pending == null && !ProcessWriteGate.restoring) {
                pending = ProcessWriteGate.generation to card
                val suffix = when (card.language.lowercase()) {
                    "html" -> "html"
                    "svg" -> "svg"
                    "mermaid" -> "mmd"
                    "chart" -> "json"
                    else -> "txt"
                }
                resultOf { export.launch("card.$suffix") }.onError { _, _ ->
                    pending = null
                    MuseToast.show(resources.getString(R.string.common_save_failed))
                }
            } else {
                MuseToast.show(resources.getString(R.string.common_save_failed))
            }
        },
    )
}
