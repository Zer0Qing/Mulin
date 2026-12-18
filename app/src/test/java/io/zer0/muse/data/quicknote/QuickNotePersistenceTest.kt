package io.zer0.muse.data.quicknote

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.quicknotes.QuickNoteExportDto
import io.zer0.muse.ui.quicknotes.QuickNotesViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QuickNotePersistenceTest {
    @Test
    fun `save retries reuse the same id and cannot overwrite an existing note`() = withDao { dao, _ ->
        assertTrue(dao.insertMissing(listOf(note("draft", "First save"))).single() != -1L)
        assertEquals(-1L, dao.insertMissing(listOf(note("draft", "Second save"))).single())
        assertEquals("First save", dao.getById("draft")?.content)
    }

    @Test
    fun `an edit cannot revive a deleted note or replace a changed encryption state`() = withDao { dao, _ ->
        dao.upsert(note("trashed"))
        dao.moveToTrash("trashed", now = 3)
        assertEquals(0, dao.updateActiveContent("trashed", "Edit", "Text", "", "plain", false, 4))
        dao.upsert(note("locked").copy(encrypted = true, encryptedContent = "ciphertext", content = ""))
        assertEquals(0, dao.updateActiveContent("locked", "Edit", "Text", "", "plain", false, 5))
        assertEquals(1, dao.updateActiveContent("locked", "Title only", "", "tag", "plain", true, 6))
        assertEquals("ciphertext", dao.getById("locked")?.encryptedContent)
        assertEquals("", dao.getById("locked")?.content)
    }

    @Test
    fun `confirmation deletes only the trash versions that were reviewed`() = withDao { dao, _ ->
        val confirmed = listOf("remove", "restore", "moved-again").map { id -> note(id).copy(deleted = true, deletedAt = 2) }
        dao.insertMissing(confirmed)
        dao.restore("restore", now = 3)
        dao.restore("moved-again", now = 3)
        dao.moveToTrash("moved-again", now = 4)
        dao.upsert(note("later").copy(deleted = true, deletedAt = 6))

        assertEquals(listOf("remove"), dao.deleteConfirmedTrash(confirmed).map { it.id })
        assertNull(dao.getById("remove"))
        assertEquals(false, dao.getById("restore")?.deleted)
        assertEquals(4L, dao.getById("moved-again")?.deletedAt)
        assertEquals(true, dao.getById("later")?.deleted)
        assertTrue(dao.deleteConfirmedTrash(confirmed).isEmpty())
    }

    @Test
    fun `JSON imports keep local and trashed notes and omit device-local attachment paths`() = withDao { dao, context ->
        val model = QuickNotesViewModel(dao, context)
        dao.upsert(note("local", "Local edit"))
        dao.upsert(note("trash").copy(deleted = true, deletedAt = 2))
        val json = AppJson.encodeToString(
            listOf("local", "trash", "imported").map { id ->
                QuickNoteExportDto(
                    id,
                    id,
                    "Imported text",
                    listOf("tag"),
                    false,
                    attachmentsJson = "[\"local.png\"]",
                    createdAt = 1,
                    updatedAt = 1,
                )
            },
        )

        assertEquals(QuickNotesViewModel.ImportSummary(1, 2), model.importFromJson(json))
        assertEquals(QuickNotesViewModel.ImportSummary(0, 3), model.importFromJson(json))
        assertEquals("Local edit", dao.getById("local")?.content)
        assertEquals(true, dao.getById("trash")?.deleted)
        assertEquals("Imported text", dao.getById("imported")?.content)
        assertEquals("", dao.getById("imported")?.attachmentsJson)
    }

    private fun note(id: String, content: String = "Text") = QuickNoteEntity(id, id, content, emptyList(), createdAt = 1, updatedAt = 1)

    private fun withDao(test: suspend (QuickNoteDao, Context) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            test(db.quickNoteDao(), context)
        } finally {
            db.close()
        }
    }
}
