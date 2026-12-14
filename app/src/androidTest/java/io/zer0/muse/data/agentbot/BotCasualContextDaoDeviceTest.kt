package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotCasualContextDaoDeviceTest {
    @Test
    fun acceptsAnchoredCommittedChatTextAndExcludesTaskAndForeignSpaceRecords() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            db.sessionDao().insert(
                SessionEntity(
                    id = "session",
                    title = "Conversation",
                    createdAt = 1L,
                    updatedAt = 1L,
                    assistantId = "bot",
                    isAgentSession = true,
                ),
            )
            suspend fun input(id: String) {
                db.messageDao().upsert(MessageEntity(id, "session", "USER", "Question", createdAt = 1L))
                db.botEventDao().upsert(
                    BotEventEntity(
                        eventId = "event:$id",
                        botId = "bot",
                        originSessionId = "session",
                        kind = BotEventKind.USER_INPUT_RECEIVED,
                        dedupeKey = "input:$id",
                    ),
                )
            }
            suspend fun answer(
                id: String,
                anchor: String,
                source: String = anchor,
                status: String = PublicationStatus.COMMITTED,
                kind: String = PublicationKind.TEXT,
                modelId: String? = "model",
                deletedAt: Long? = null,
            ) {
                db.messageDao().upsert(
                    MessageEntity(
                        id,
                        "session",
                        "ASSISTANT",
                        "Reply",
                        createdAt = 2L,
                        modelId = modelId,
                        parentMessageId = anchor,
                        deletedAt = deletedAt,
                    ),
                )
                db.publicationOutboxDao().upsert(
                    PublicationOutboxEntity(
                        id = id, publicationId = "publication:$id", botId = "bot", originSessionId = "session",
                        causeEventIds = source, requestRevision = 1L, kind = kind, status = status, messageId = id,
                    ),
                )
            }
            input("chat")
            input("foreign")
            input("task")
            db.botLiveLedgerDao().insertInput(BotLiveInput("foreign", "bot", "session", "other", 1L, 1L, 1L, "fixture"))
            db.botTaskDao().upsert(BotTaskEntity("task-id", "bot", "session", "task"))
            answer("reply", "chat")
            answer("status", "chat", modelId = null)
            answer("relay", "chat", source = "relay:event")
            answer("approval", "chat", kind = PublicationKind.APPROVAL_NOTICE)
            answer("pending", "chat", status = PublicationStatus.PENDING)
            answer("deleted", "chat", deletedAt = 3L)
            answer("foreign-reply", "foreign")
            answer("task-reply", "task")
            db.messageDao().upsert(MessageEntity("draft", "session", "ASSISTANT", "Draft", createdAt = 2L))

            val ids = listOf(
                "chat", "foreign", "task", "reply", "status", "relay", "approval", "pending", "deleted",
                "foreign-reply", "task-reply", "draft",
            )
            assertEquals(setOf("chat", "reply"), db.publicationOutboxDao().casualContextMessageIds("bot", "session", "home", ids).toSet())
            assertEquals(emptyList<String>(), db.publicationOutboxDao().casualContextMessageIds("other", "session", "home", ids))
        } finally {
            db.close()
        }
    }
}
