package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FolderRepositoryMoveTest {
    @Test
    fun `stale session destinations leave membership and counts unchanged`() = withDatabase { db, repository ->
        val source = repository.createFolder("Work")
        val destination = repository.createFolder("Personal")
        db.sessionDao().insert(SessionEntity("chat", "Notes", 1L, 1L))
        repository.moveSessionToFolder("chat", source)

        val staleDestination = runCatching { repository.moveSessionToFolder("chat", "missing") }
        assertTrue(staleDestination.exceptionOrNull() is IllegalArgumentException)
        val staleChat = runCatching { repository.moveSessionToFolder("missing-chat", destination) }
        assertTrue(staleChat.exceptionOrNull() is IllegalArgumentException)
        assertEquals(source, db.sessionDao().getById("chat")?.folderId)
        assertEquals(1, repository.getById(source)?.sessionCount)
        assertEquals(0, repository.getById(destination)?.sessionCount)

        repeat(2) { repository.moveSessionToFolder("chat", destination) }
        assertEquals(destination, db.sessionDao().getById("chat")?.folderId)
        assertEquals(0, repository.getById(source)?.sessionCount)
        assertEquals(1, repository.getById(destination)?.sessionCount)
        repository.moveSessionToFolder("chat", null)
        assertNull(db.sessionDao().getById("chat")?.folderId)
        assertEquals(0, repository.getById(destination)?.sessionCount)
    }

    @Test
    fun `folder moves reject a deleted destination and preserve descendant links`() = withDatabase { _, repository ->
        val source = repository.createFolder("Work")
        val destination = repository.createFolder("Personal")
        val child = repository.createFolder("Projects", parentId = source)
        val grandchild = repository.createFolder("Notes", parentId = child)
        val removed = repository.createFolder("Removed")
        repository.deleteFolder(removed)

        val staleDestination = runCatching { repository.moveFolder(child, removed) }
        assertTrue(staleDestination.exceptionOrNull() is IllegalArgumentException)
        val descendant = runCatching { repository.moveFolder(child, grandchild) }
        assertTrue(descendant.exceptionOrNull() is IllegalArgumentException)
        assertEquals(source, repository.getById(child)?.parentId)

        repository.moveFolder(child, destination)
        assertEquals(destination, repository.getById(child)?.parentId)
        assertEquals(child, repository.getById(grandchild)?.parentId)
    }

    @Test
    fun `adding a legacy ungrouped chat cannot overwrite a subsequent move`() = withDatabase { db, repository ->
        val work = repository.createFolder("Work")
        val personal = repository.createFolder("Personal")
        db.sessionDao().insert(SessionEntity("legacy", "Notes", 1L, 1L, folderId = ""))
        repository.moveSessionToFolder("legacy", work, expectedFolderId = "")

        val staleAdd = runCatching { repository.moveSessionToFolder("legacy", personal, expectedFolderId = "") }
        assertTrue(staleAdd.exceptionOrNull() is IllegalArgumentException)
        val staleRemove = runCatching { repository.moveSessionToFolder("legacy", null, expectedFolderId = personal) }
        assertTrue(staleRemove.exceptionOrNull() is IllegalArgumentException)
        assertEquals(work, db.sessionDao().getById("legacy")?.folderId)
        repository.moveSessionToFolder("legacy", null, expectedFolderId = work)
        assertNull(db.sessionDao().getById("legacy")?.folderId)
    }

    @Test
    fun `a rejected conversation move leaves both folder counts intact`() = withDatabase { db, repository ->
        val source = repository.createFolder("Work")
        val destination = repository.createFolder("Personal")
        db.sessionDao().insert(SessionEntity("chat", "Notes", 1L, 1L))
        repository.moveSessionToFolder("chat", source)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_move BEFORE UPDATE OF folderId ON sessions BEGIN SELECT RAISE(IGNORE); END",
        )

        assertTrue(runCatching { repository.moveSessionToFolder("chat", destination, source) }.isFailure)
        assertEquals(source, db.sessionDao().getById("chat")?.folderId)
        assertEquals(1, repository.getById(source)?.sessionCount)
        assertEquals(0, repository.getById(destination)?.sessionCount)

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER block_move")
        repository.moveSessionToFolder("chat", destination, source)
        assertEquals(destination, db.sessionDao().getById("chat")?.folderId)
        assertEquals(0, repository.getById(source)?.sessionCount)
        assertEquals(1, repository.getById(destination)?.sessionCount)
    }

    @Test
    fun `folder deletion rolls back child and chat moves when deletion is rejected`() = withDatabase { db, repository ->
        val parent = repository.createFolder("Work")
        val folder = repository.createFolder("Projects", parentId = parent)
        val child = repository.createFolder("Notes", parentId = folder)
        db.sessionDao().insert(SessionEntity("chat", "Plans", 1L, 1L))
        repository.moveSessionToFolder("chat", folder)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_delete BEFORE DELETE ON folders BEGIN SELECT RAISE(IGNORE); END",
        )

        assertTrue(runCatching { repository.deleteFolder(folder) }.isFailure)
        assertEquals(1, repository.getById(folder)?.sessionCount)
        assertEquals(folder, repository.getById(child)?.parentId)
        assertEquals(folder, db.sessionDao().getById("chat")?.folderId)

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER block_delete")
        repository.deleteFolder(folder)
        assertNull(repository.getById(folder))
        assertEquals(parent, repository.getById(child)?.parentId)
        assertNull(db.sessionDao().getById("chat")?.folderId)
    }

    @Test
    fun `creating in a folder counts the chat and leaves no orphan when the folder disappears`() = withDatabase { db, repository ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(File(context.cacheDir, "folder-chat-test")),
        )
        val folder = repository.createFolder("Work")
        val id = sessions.createSession(folderId = folder)
        assertEquals(folder, db.sessionDao().getById(id)?.folderId)
        assertEquals(1, repository.getById(folder)?.sessionCount)
        assertNull(sessions.findReusableEmptySession("default"))

        repository.deleteFolder(folder)
        val missing = runCatching { sessions.createSession(folderId = folder) }
        assertTrue(missing.exceptionOrNull() is IllegalArgumentException)
        assertEquals(listOf(id), db.sessionDao().listIdsByAssistant("default"))
        assertEquals(id, sessions.findReusableEmptySession("default"))
    }

    @Test
    fun `an empty conversation with a saved composer or custom mode is not available for reuse`() = withDatabase { db, _ ->
        val dao = db.sessionDao()
        dao.insert(SessionEntity("blank", "New chat", 1L, 1L))
        dao.insert(SessionEntity("draft", "New chat", 2L, 2L, inputDraft = "Unsent note"))
        dao.insert(SessionEntity("mode", "New chat", 3L, 3L, promptInjectionMode = "focused"))

        assertEquals("blank", dao.findReusableEmptySession("default")?.id)
        assertEquals("Unsent note", dao.getById("draft")?.inputDraft)
        assertEquals("focused", dao.getById("mode")?.promptInjectionMode)
    }

    private fun withDatabase(test: suspend (MuseDb, FolderRepository) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            test(database, FolderRepository(database.folderDao(), database.sessionDao(), database, context))
        } finally {
            database.close()
        }
    }
}
