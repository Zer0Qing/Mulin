package io.zer0.muse.data.session

import androidx.room.Embedded
import io.zer0.ai.core.UIMessage
import kotlin.uuid.Uuid

data class MessageFavoriteState(val id: String, val sessionId: String, val favorite: Boolean, val favoriteTag: String?)

data class MessageFavoriteRow(@Embedded val entity: MessageEntity, val hasNewerVersion: Boolean)

internal data class MessageFavorites(val messages: List<UIMessage>, val olderVersionIds: Set<Uuid>)

internal sealed interface MessageFavoriteChange {
    data class SetFavorite(val value: Boolean) : MessageFavoriteChange
    data class SetTag(val tag: String?) : MessageFavoriteChange
}

internal data class MessageFavoriteResult(val messages: List<MessageFavoriteState>, val changed: Int)

data class FavoriteMessageSource(val sessionId: String, val messageId: String, val isAgentSession: Boolean)

data class FavoriteMessageSourceRow(
    val sessionId: String,
    val messageId: String,
    val isAgentSession: Boolean,
    val folderId: String?,
    val externalA2aSession: Boolean,
    val isMiniPhone: Boolean,
)

internal sealed interface FavoriteSourceLookup {
    data class Available(val source: FavoriteMessageSource) : FavoriteSourceLookup
    data object Missing : FavoriteSourceLookup
    data object CardSnapshot : FavoriteSourceLookup
    data object OtherConversation : FavoriteSourceLookup
    data object ReadFailed : FavoriteSourceLookup
}

internal enum class FavoriteSourceOpenResult { OPENED, UNAVAILABLE, FAILED }
