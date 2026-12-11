package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskConversationOrderingTest {
    @Test
    fun `a saved pin order takes precedence over newer activity but recent chats remain chronological`() = withRepository { db, repo ->
        db.sessionDao().insert(SessionEntity("a", "Notes", 1, 100, pinned = true))
        db.sessionDao().insert(SessionEntity("b", "Ideas", 1, 200, pinned = true))
        db.sessionDao().insert(SessionEntity("old", "Older chat", 1, 20, sortOrder = 0))
        db.sessionDao().insert(SessionEntity("new", "Recent chat", 1, 50, sortOrder = 4))
        assertEquals(listOf("b", "a", "new", "old"), repo.observeSessions().first().map { it.id })

        assertTrue(repo.reorderPinnedSessions(listOf("a", "b")))
        assertTrue(repo.renameTaskConversation("b", "  New title  "))

        val visible = repo.observeSessions().first()
        assertEquals(listOf("a", "b", "new", "old"), visible.map { it.id })
        assertEquals("New title", visible[1].title)
    }

    @Test
    fun `a stale or rejected reorder leaves the entire pin list unchanged`() = withRepository { db, repo ->
        db.sessionDao().insert(SessionEntity("a", "Notes", 1, 100, pinned = true, sortOrder = 0))
        db.sessionDao().insert(SessionEntity("b", "Ideas", 1, 200, pinned = true, sortOrder = 1))
        db.sessionDao().insert(SessionEntity("c", "Third chat", 1, 300, pinned = true, sortOrder = 2))
        val before = repo.observeSessions().first().associate { it.id to it.sortOrder }
        assertFalse(repo.reorderPinnedSessions(listOf("b", "a")))
        assertFalse(repo.reorderPinnedSessions(listOf("b", "a", "a")))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_order BEFORE UPDATE OF sortOrder ON sessions " +
                "WHEN OLD.id = 'a' BEGIN SELECT RAISE(IGNORE); END",
        )

        assertTrue(runCatching { repo.reorderPinnedSessions(listOf("c", "b", "a")) }.isFailure)
        assertEquals(before, repo.observeSessions().first().associate { it.id to it.sortOrder })
    }

    @Test
    fun `only active local task chats accept list edits`() = withRepository { db, repo ->
        db.sessionDao().insert(SessionEntity("active", "Notes", 1, 100))
        db.sessionDao().insert(SessionEntity("archived", "History", 1, 200, archived = true))
        db.sessionDao().insert(SessionEntity("remote", "Remote chat", 1, 300, externalA2aSession = true))
        db.sessionDao().insert(SessionEntity("trash", "Deleted chat", 1, 400, deletedAt = 500L))
        assertEquals(listOf("active"), repo.observeSessions().first().map { it.id })

        for (id in listOf("archived", "remote", "trash", "missing")) {
            assertFalse(repo.renameTaskConversation(id, "New title"))
            assertFalse(repo.setSessionPinned(id, true))
        }
        assertFalse(repo.renameTaskConversation("active", "   "))
        assertTrue(repo.setSessionPinned("active", true))
        assertTrue(repo.observeSessions().first().single().pinned)
    }

    @Test
    fun `rebinding reports a rejected write and cannot apply a disabled assistant`() = withRepository { db, repo ->
        val generation = ProcessWriteGate.generation
        db.assistantDao().upsert(AssistantEntity("enabled", "Available assistant"))
        db.assistantDao().upsert(AssistantEntity("disabled", "Unavailable assistant", enabled = false))
        db.sessionDao().insert(SessionEntity("task", "Notes", 1, 100))
        db.sessionDao().insert(SessionEntity("other", "Unrelated chat", 1, 200))

        assertFalse(repo.setSessionAssistant("task", "disabled", generation))
        assertFalse(repo.setSessionAssistant("task", "enabled", generation + 1))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER ignore_assistant BEFORE UPDATE OF assistantId ON sessions BEGIN SELECT RAISE(IGNORE); END",
        )
        assertFalse(repo.setSessionAssistant("task", "enabled", generation))
        assertEquals("default", repo.getAssistantId("task"))
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER ignore_assistant")

        assertTrue(repo.setSessionAssistant("task", "enabled", generation))
        assertEquals("enabled", repo.getAssistantId("task"))
        assertEquals("default", repo.getAssistantId("other"))
    }

    private fun withRepository(test: suspend (MuseDb, SessionRepository) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val repository = SessionRepository(
                sessionDao = db.sessionDao(),
                messageDao = db.messageDao(),
                database = db,
                context = context,
                messageImageStore = MessageImageStore(File(context.cacheDir, "task-order-test")),
            )
            test(db, repository)
        } finally {
            db.close()
        }
    }
}
