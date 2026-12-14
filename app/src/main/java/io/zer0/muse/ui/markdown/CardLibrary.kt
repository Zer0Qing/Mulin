package io.zer0.muse.ui.markdown

import android.content.Context
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.artifact.RichCardArtifacts
import io.zer0.muse.ui.common.feedback.MuseToast

/** 群聊和独立小应用没有普通会话外键，快照由已有的卡片容器保管。 */
class CardLibrary(
    private val context: Context,
    private val sessions: SessionRepository,
    private val artifacts: ArtifactRepository,
) {
    suspend fun store(sourceId: String, action: CardAction) {
        val feedback = resultOf {
            when (action) {
                is CardAction.Favorite -> {
                    sessions.favoriteCard(action.cardId ?: sourceId, action.language, action.content)
                    R.string.card_favorite_done
                }
                is CardAction.Save -> {
                    require(action.content.isNotBlank())
                    artifacts.upsert(
                        ArtifactEntity(
                            id = RichCardArtifacts.id(sourceId, action.language, action.content),
                            sessionId = sessions.ensureCardFavoriteSession(),
                            messageId = sourceId,
                            title = RichCardArtifacts.deriveTitle(action.language, action.content, context),
                            type = "rich_card",
                            content = action.content,
                            language = action.language,
                        ),
                    )
                    R.string.artifact_saved_to_library
                }
                is CardAction.Send -> error("Send requires a conversation")
            }
        }.onError { _, error -> Logger.w("CardLibrary", "Card write failed", error) }
            .getOrNull() ?: R.string.common_save_failed
        MuseToast.show(context.getString(feedback))
    }
}
