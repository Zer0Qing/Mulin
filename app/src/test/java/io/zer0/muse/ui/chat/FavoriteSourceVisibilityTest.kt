package io.zer0.muse.ui.chat

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.data.session.LEGACY_MINI_FAVORITE_PREFIX
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FavoriteSourceVisibilityTest {
    @Test
    fun findsTheExactDisplayableTargetAndRetainsEveryFavorite() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val imageDir = File(context.cacheDir, "favorite-source-visibility").apply { mkdirs() }
        val previousFts = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = true
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val repository = SessionRepository(db.sessionDao(), db.messageDao(), db, context, MessageImageStore(imageDir))
            val owner = SessionEntity(id = "fixture-chat", title = "Fixture", createdAt = 1, updatedAt = 1)
            val legacy = owner.copy(
                id = LEGACY_MINI_FAVORITE_PREFIX + "fixture",
                title = "",
                archived = true,
                ignoreMemory = true,
                folderId = CARD_FAVORITE_SESSION_MARKER,
            )
            db.sessionDao().insert(owner)
            db.sessionDao().insert(legacy)
            val question = MessageEntity(
                id = "11111111-1111-1111-1111-111111111111",
                sessionId = owner.id, role = MessageRole.USER.name, content = "Synthetic question",
                createdAt = 2, favorite = true,
            )
            val assistant = question.copy(
                id = "22222222-2222-2222-2222-222222222222",
                role = MessageRole.ASSISTANT.name,
                content = "Synthetic reply",
            )
            val rows = listOf(
                question,
                assistant,
                question.copy(id = "fixture-legacy-key-user"),
                assistant.copy(id = "fixture-retired-reply", parentMessageId = question.id, superseded = true),
                assistant.copy(id = "fixture-hidden-system", role = MessageRole.SYSTEM.name, parentMessageId = question.id),
                assistant.copy(id = "fixture-hidden-tool", role = MessageRole.TOOL.name),
                assistant.copy(id = "fixture-legacy-copy", sessionId = legacy.id),
            )
            db.messageDao().upsertAll(rows)

            val saved = repository.observeAllFavorites().first()
            assertEquals(rows.size, saved.messages.size)
            val outcomes = rows.associate { row ->
                val (display, address) = saved.originalIds.entries.single { it.value.messageId == row.id }
                row.id to repository.inspectVisibleFavoriteSource(display, address)
            }
            val retired = outcomes.getValue("fixture-retired-reply")
            assertTrue(retired is FavoriteSourceLookup.Available && retired.source.superseded)
            assertTrue(outcomes.getValue(question.id) is FavoriteSourceLookup.Available)
            assertTrue(outcomes.getValue(assistant.id) is FavoriteSourceLookup.Available)
            assertTrue(outcomes.getValue("fixture-legacy-key-user") is FavoriteSourceLookup.Available)
            assertEquals(FavoriteSourceLookup.LegacySnapshot, outcomes.getValue("fixture-legacy-copy"))
            val hiddenIds = listOf("fixture-hidden-system", "fixture-hidden-tool")
            assertEquals(
                hiddenIds.associateWith { FavoriteSourceLookup.Missing },
                hiddenIds.associateWith(outcomes::getValue),
            )
            assertEquals(saved.originalIds, repository.observeAllFavorites().first().originalIds)
        } finally {
            db.close()
            MessageFtsRuntime.useFts5 = previousFts
        }
    }
}
