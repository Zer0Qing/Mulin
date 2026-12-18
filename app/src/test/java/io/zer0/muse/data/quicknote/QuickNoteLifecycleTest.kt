package io.zer0.muse.data.quicknote

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.QuickNoteToolsImpl
import io.zer0.muse.tools.quicknote.QuickNoteStore
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.ui.quicknotes.NoteExportConflict
import io.zer0.muse.ui.quicknotes.QuickNotesViewModel
import io.zer0.muse.ui.quicknotes.decryptedBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class QuickNoteLifecycleTest {
    private fun withNotes(test: suspend (QuickNoteDao, Context) -> Unit) = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            test(db.quickNoteDao(), context)
        } finally {
            db.close()
        }
    }

    private fun note(id: String) = QuickNoteEntity(id, "title", "body", emptyList(), createdAt = 1, updatedAt = 1)

    @Test
    fun lastOf501IsReachableAcrossFiltersPagesAndReordering() = withNotes { dao, context ->
        val last = note("old").copy(content = "Unique %_", tags = listOf("Été"), folder = "rare")
        dao.insertMissing(List(500) { note("row-$it").copy(updatedAt = it + 2L, tags = listOf("Été-long")) } + last)
        assertEquals(501, dao.positionOfActive("old"))
        assertEquals(last, dao.activePage(null, 50, 500).single())
        assertEquals(last, dao.search("unique %_", null, 51, rank = true).single())
        assertEquals(last, dao.search(null, "été", 1).single())
        assertEquals(last, dao.search(null, null, 51, folder = "rare").single())
        assertTrue(dao.observeActiveTags().first().contains("Été"))
        assertTrue(dao.search(null, "%").isEmpty())
        val tools = QuickNoteToolsImpl(context, dao)
        assertTrue(tools.list(mapOf("tag" to "été")).contains(last.id))
        assertTrue(tools.list(mapOf("keyword" to "ÉTÉ-long")).contains("row-"))
        assertEquals(501, dao.getActiveForExport().size)
        dao.setPinned(last.id, true)
        assertEquals(1, dao.positionOfActive("old"))
        dao.moveToTrash(last.id)
        assertEquals(0, dao.positionOfActive("old"))
        assertTrue(dao.search("unique", null).isEmpty())
    }

    @Test
    fun encryptedToolAndTrashOperationsNeverExposeOrRewriteBodies() = withNotes { dao, context ->
        val tools = QuickNoteToolsImpl(context, dao)
        val mixed = note("mixed").copy(content = "new text", encrypted = true, encryptedContent = "cipher")
        dao.upsert(mixed)
        val args = mapOf("id" to mixed.id, "content" to "replacement")
        assertEquals(context.getString(R.string.quick_notes_edit_encrypted), tools.update(args))
        assertFalse(tools.get(args).contains("new text"))
        assertTrue(dao.search("new text", null).isEmpty())
        assertEquals(mixed, dao.getById(mixed.id))
        assertEquals(0, dao.updateActiveContent(mixed.id, "title", "wrong", "", "plain", true, 3))
        val model = QuickNotesViewModel(dao, context)
        assertFalse(model.exportToMarkdown().contains("new text"))
        assertTrue(runCatching { model.exportToJson() }.exceptionOrNull() is NoteExportConflict)
        assertTrue(runCatching { mixed.decryptedBody { error("missing key") } }.isFailure)
        assertEquals(mixed, dao.getById(mixed.id))
        val merged = mixed.decryptedBody { "old text" }
        assertEquals("old text\n\nnew text", merged)
        ReminderStore(context, dao).commitEncryption(mixed, false, merged)
        val unlocked = checkNotNull(dao.getById(mixed.id))
        assertEquals(merged, unlocked.content)
        assertEquals("", unlocked.encryptedContent)
        tools.update(args)
        assertEquals("replacement", dao.getById(mixed.id)?.content)
        dao.moveToTrash(mixed.id)
        val unavailable = context.getString(R.string.tool_quick_note_not_found, mixed.id)
        assertEquals(unavailable, tools.get(args))
        assertEquals(unavailable, tools.update(args))
        assertEquals(unavailable, tools.pin(args))
        assertEquals(unavailable, tools.delete(args))
    }

    @Test
    fun concurrentAttachmentsPreserveEditsAndCannotReviveOrOverwrite() = withNotes { dao, _ ->
        val first = note("active")
        dao.upsert(first)
        coroutineScope {
            (1..8).map { i -> async { dao.changeAttachment(first.id, "item-$i", add = true) } }.awaitAll()
        }
        assertTrue(dao.editIfUnchanged(first, "renamed", "latest", listOf("t"), "markdown"))
        assertFalse(dao.editIfUnchanged(first, "stale", "stale", emptyList(), "plain"))
        assertEquals(0, dao.changeEncryption(first.id, true, first.content, "", "old cipher", 4))
        assertEquals(1, dao.changeEncryption(first.id, true, "latest", "", "latest cipher", 5))
        assertTrue(dao.changeAttachment(first.id, "item-1", add = false))
        val current = checkNotNull(dao.getById(first.id))
        assertEquals((2..8).map { "item-$it" }.toSet(), decodeNoteAttachments(current.attachmentsJson).toSet())
        assertEquals("renamed", current.title)
        assertEquals("latest cipher", current.encryptedContent)
        assertEquals("", current.content)
        dao.moveToTrash(first.id, 6)
        assertFalse(dao.changeAttachment(first.id, "item-9", add = true))
        dao.deleteTrashVersion(first.id, 6)
        assertFalse(dao.changeAttachment(first.id, "item-2", add = false))
        assertNull(dao.getById(first.id))
    }

    @Test
    fun invalidAttachmentManifestIsNotTreatedAsAnEmptyArray() = withNotes { dao, context ->
        val original = note("bad").copy(attachmentsJson = "[invalid")
        dao.upsert(original)
        assertTrue(runCatching { dao.changeAttachment(original.id, "path", add = true) }.isFailure)
        assertEquals(original, dao.getById(original.id))
        val store = NoteAttachmentStore(context)
        val outside = File(context.cacheDir, "img_external.jpg").apply { writeText("outside") }
        val uri = Uri.fromFile(outside).toString()
        assertEquals(listOf(uri), store.deleteAll(listOf(uri)))
        assertTrue(outside.exists())
        outside.delete()
    }

    @Test
    fun interruptedCopyAndMissingTargetsLeaveNoFileBehind() = withNotes { dao, context ->
        val store = NoteAttachmentStore(context)
        val partial = File(context.cacheDir, "partial.jpg")
        val failing = object : java.io.InputStream() {
            var sent = false
            override fun read(): Int {
                if (sent) throw java.io.IOException("interrupted")
                sent = true
                return 1
            }
        }
        assertTrue(runCatching { store.copyAttachment(failing, partial) }.isFailure)
        assertFalse(partial.exists())
        val model = QuickNotesViewModel(dao, context)
        val source = File(context.cacheDir, "source.jpg").apply { writeText("bytes") }
        val files = File(context.filesDir, "note_attachments")
        val before = files.listFiles().orEmpty().toSet()
        assertTrue(runCatching { model.importAttachment("missing", Uri.fromFile(source)) }.isFailure)
        assertEquals(before, files.listFiles().orEmpty().toSet())
        dao.upsert(note("exists"))
        model.importAttachment("exists", Uri.fromFile(source))
        val paths = decodeNoteAttachments(checkNotNull(dao.getById("exists")).attachmentsJson)
        assertEquals(1, paths.size)
        assertTrue(store.deleteAll(paths).isEmpty())
        assertEquals(before, files.listFiles().orEmpty().toSet())
        source.delete()
    }

    @Test
    fun legacyMigrationIsInsertOnlyAndCorruptionBlocksWriters() = withNotes { dao, context ->
        val file = File(context.filesDir, "quicknotes/notes.json")
        val legacy = QuickNoteStore(context)
        val id = legacy.add("legacy", "text", emptyList())
        val current = note(id).copy(content = "", encrypted = true, encryptedContent = "kept")
        dao.upsert(current)
        assertEquals(0, legacy.migrateToRoom(dao))
        assertEquals(current, dao.getById(id))
        file.writeText("{broken")
        assertTrue(runCatching { legacy.migrateToRoom(dao) }.isFailure)
        assertTrue(runCatching { legacy.add("new", "body", emptyList()) }.isFailure)
        assertEquals("{broken", file.readText())
        assertEquals(current, dao.getById(id))
    }
}
