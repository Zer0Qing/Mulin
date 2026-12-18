package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.chat.ConversationTree
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnansweredReplyRoomDeviceTest {
    @Test
    fun oneOfTwoCompetingRetriesOwnsTheUnansweredSlot() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val useFts5 = MessageFtsRuntime.useFts5
                    db.execSQL(MessageFtsDdl.createSql(useFts5))
                    if (useFts5) MessageFtsDdl.fts5TriggerSqls.forEach(db::execSQL)
                }
            })
            .build()
        try {
            val repository = SessionRepository(
                database.sessionDao(),
                database.messageDao(),
                database,
                context,
                MessageImageStore(context.cacheDir),
            )
            val generation = ProcessWriteGate.generation
            val sessionId = "unanswered-retry-fixture"
            val question = UIMessage(role = MessageRole.USER, content = "Fixture question", createdAt = 1)
            val optimistic = UIMessage(role = MessageRole.ASSISTANT, content = "", createdAt = 2, parentGroupId = question.id.toString())
            val reply = requireNotNull(ConversationTree.build(listOf(question, optimistic)).retryLatestAssistant(question.id).newMessage)
            database.sessionDao().insert(SessionEntity(sessionId, "Fixture", 1, 1, messageCount = 1))
            database.messageDao().upsert(MessageEntity(question.id.toString(), sessionId, "USER", question.content, createdAt = 1, seq = 1))
            repository.upsertGenerationCheckpoint(sessionId, question.id.toString(), optimistic.id.toString(), "", 3)
            repository.recoverInterruptedGenerations()
            assertNull(repository.getMessageById(optimistic.id.toString()))

            val results = listOf(4L, 5L).map { startedAt ->
                async { repository.prepareRegeneratedReply(sessionId, reply, generation, startedAt, reuseFailedReply = true) }
            }.awaitAll()

            assertEquals(1, results.count { it })
            repository.upsertMessage(sessionId, reply.copy(content = "Fixture answer"), regeneratedReplyId = reply.id.toString())
            assertEquals(listOf(question.id, optimistic.id), repository.getAllMessagesForWarmup(sessionId).map { it.id })
            assertEquals(2, database.sessionDao().getById(sessionId)?.messageCount)
            assertTrue(database.generationCheckpointDao().getBySession(sessionId).isEmpty())
        } finally {
            database.close()
        }
    }
}
