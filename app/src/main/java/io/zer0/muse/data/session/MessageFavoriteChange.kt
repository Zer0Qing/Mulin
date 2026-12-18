package io.zer0.muse.data.session

import androidx.room.Embedded
import io.zer0.ai.core.UIMessage
import kotlin.uuid.Uuid

/** 非标准主键只在展示层映射，其他会话、未收藏及已删除消息占用的 UUID 也不得借用。 */
internal suspend fun MessageDao.projectMessageId(raw: String): Uuid {
    Uuid.parseOrNull(raw)?.takeIf { it.toString() == raw }?.let { return it }
    var attempt = 0
    while (true) {
        val bytes = "saved:${attempt++}:$raw".encodeToByteArray()
        val id = java.util.UUID.nameUUIDFromBytes(bytes).toString()
        if (!containsMessageId(id)) return Uuid.parse(id)
    }
}

data class FavoriteAddress(
    val messageId: String,
    val sessionId: String,
    val createdAt: Long,
    val generation: Long,
)

data class RetainedFavorite(
    val id: String,
    val sessionId: String,
    val createdAt: Long,
    val preview: String,
    val hasDependents: Boolean = false,
)

data class MessageFavoriteState(
    val id: String,
    val sessionId: String,
    val favorite: Boolean,
    val favoriteTag: String?,
    val createdAt: Long = 0,
)

data class MessageFavoriteRow(@Embedded val entity: MessageEntity, val hasNewerVersion: Boolean)

internal data class MessageFavorites(
    val messages: List<UIMessage>,
    val olderVersionIds: Set<Uuid>,
    val originalIds: Map<String, FavoriteAddress> = emptyMap(),
)

internal sealed interface MessageFavoriteChange {
    data class SetFavorite(val value: Boolean) : MessageFavoriteChange
    data class SetTag(val tag: String?) : MessageFavoriteChange
}

internal data class MessageFavoriteResult(val messages: List<MessageFavoriteState>, val changed: Int)

data class FavoriteMessageSource(
    val sessionId: String,
    val messageId: String,
    val isAgentSession: Boolean,
    val superseded: Boolean = false,
)

data class FavoriteMessageSourceRow(
    val sessionId: String,
    val messageId: String,
    val isAgentSession: Boolean,
    val folderId: String?,
    val externalA2aSession: Boolean,
    val isMiniPhone: Boolean,
    val superseded: Boolean = false,
)

internal sealed interface FavoriteSourceLookup {
    data class Available(val source: FavoriteMessageSource) : FavoriteSourceLookup
    data object Missing : FavoriteSourceLookup
    data object CardSnapshot : FavoriteSourceLookup
    data object LegacySnapshot : FavoriteSourceLookup
    data object OtherConversation : FavoriteSourceLookup
    data object ReadFailed : FavoriteSourceLookup
}

internal enum class FavoriteSourceOpenResult { OPENED, UNAVAILABLE, FAILED }
