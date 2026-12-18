package io.zer0.muse.data.session

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TaskerSessionBindingTest {
    @Test
    fun `same title never changes destination and revoked commit rolls back both messages`() = runBlocking {
        withFixture { database, repo ->
            val sessions = database.sessionDao()
            val messages = database.messageDao()
            sessions.insert(SessionEntity("other-session", title, 1, 1))
            val generation = ProcessWriteGate.generation

            assertTrue(repo.saveTaskerTurn("stable-session", title, user, reply, generation) { true })
            assertTrue(repo.hasTaskerTurn("stable-session", user.id.toString(), reply.id.toString()))
            assertEquals(0, sessions.getById("other-session")?.messageCount)
            assertNull(messages.getById("other-session", user.id.toString()))
            assertEquals(title, sessions.getById("stable-session")?.title)

            var reads = 0
            val rejected = runCatching {
                repo.saveTaskerTurn("revoked-session", title, user.copy(id = kotlin.uuid.Uuid.random()), reply, generation) {
                    ++reads == 1
                }
            }
            assertTrue(rejected.isFailure)
            assertNull(sessions.getById("revoked-session"))
            assertFalse(repo.hasTaskerTurn("revoked-session", user.id.toString(), reply.id.toString()))
            assertTrue(repo.hasTaskerTurn("stable-session", user.id.toString(), reply.id.toString()))
        }
    }

    @Test
    fun `rollback caused by a missing index cannot be reported as a committed turn`() = runBlocking {
        withFixture(createFts = false) { database, repo ->
            assertFalse(repo.saveTaskerTurn("broken-session", title, user, reply, ProcessWriteGate.generation) { true })
            assertEquals(0, database.messageDao().countBySession("broken-session"))
            assertNull(database.sessionDao().getById("broken-session"))
        }
    }

    private suspend fun withFixture(createFts: Boolean = true, test: suspend (MuseDb, SessionRepository) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previousFtsMode = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    if (createFts) db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }

                override fun onOpen(db: SupportSQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                }
            })
            .allowMainThreadQueries()
            .build()
        try {
            test(
                database,
                SessionRepository(database.sessionDao(), database.messageDao(), database, context, MessageImageStore(context.cacheDir)),
            )
        } finally {
            database.close()
            MessageFtsRuntime.useFts5 = previousFtsMode
        }
    }

    private val title = "Tasker 触发"
    private val user = UIMessage(role = MessageRole.USER, content = "sample input")
    private val reply = UIMessage(role = MessageRole.ASSISTANT, content = "sample output")
}
