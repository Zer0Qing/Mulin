package io.zer0.muse.data.quicknote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107NoteTaskSourceTest {
    private val note = QuickNoteEntity(
        id = "test-note",
        title = "Bench checks",
        content = "Before testing\r\n- [ ] Record the voltage\r\n- [x] Check the probe\r\n```md\r\n- [ ] Ignore this code example\r\n```",
        contentType = "markdown",
        tags = listOf("test"),
        createdAt = 10L,
        updatedAt = 12L,
    )

    @Test
    fun onlyConfirmedLinesAreMaterialized() {
        val items = Ui107NoteTaskSource.checklist(note.content, note.contentType)
        assertEquals(listOf(1, 2), items.map { it.line })
        assertFalse(items.first().checked)
        assertTrue(items.last().checked)

        val source = checkNotNull(Ui107NoteTaskSource.reference(note, setOf(1), assistantCreatedAt = 20L))
        val config = Ui107NoteTaskSource.encode(source)
        assertFalse(config.contains(note.title))
        assertFalse(config.contains("Record the voltage"))
        assertEquals(source, Ui107NoteTaskSource.decode(config))
        assertEquals("Bench checks\n\n- Record the voltage", Ui107NoteTaskSource.materialize(note, source))
        assertNull(Ui107NoteTaskSource.reference(note, setOf(4), assistantCreatedAt = 20L))
        assertNull(Ui107NoteTaskSource.reference(note, setOf(1, 4), assistantCreatedAt = 20L))
    }

    @Test
    fun changedOrRevokedSourceCannotRun() {
        val source = checkNotNull(Ui107NoteTaskSource.reference(note, setOf(1), assistantCreatedAt = 20L))
        val revoked = listOf(
            note.copy(deleted = true),
            note.copy(encrypted = true, content = "", encryptedContent = "test-cipher"),
            note.copy(content = "Changed"),
            note.copy(updatedAt = 14L),
            note.copy(createdAt = 11L),
            note.copy(id = "another-note"),
            note.copy(attachmentsJson = "[\"synthetic.jpg\"]"),
        )
        revoked.forEach { assertNull(Ui107NoteTaskSource.materialize(it, source)) }
    }

    @Test
    fun exactSelectionAndAssistantDefineTaskIdentity() {
        val first = checkNotNull(Ui107NoteTaskSource.reference(note, setOf(2, 1), assistantCreatedAt = 20L))
        val retry = checkNotNull(Ui107NoteTaskSource.reference(note, setOf(1, 2), assistantCreatedAt = 20L))
        val config = Ui107NoteTaskSource.encode(first)
        val id = Ui107NoteTaskSource.taskId(config, "assistant-a")
        assertEquals(id, Ui107NoteTaskSource.taskId(Ui107NoteTaskSource.encode(retry), "assistant-a"))
        assertNotEquals(id, Ui107NoteTaskSource.taskId(config, "assistant-b"))
        val newAssistant = Ui107NoteTaskSource.encode(first.copy(assistantCreatedAt = 21L))
        assertNotEquals(id, Ui107NoteTaskSource.taskId(newAssistant, "assistant-a"))
    }

    @Test
    fun plainNoteCanBeConfirmedAsOneUnit() {
        val plain = note.copy(content = "Measure again.", contentType = "plain")
        val source = checkNotNull(Ui107NoteTaskSource.reference(plain, emptySet(), assistantCreatedAt = 20L))
        assertEquals("Bench checks\n\nMeasure again.", Ui107NoteTaskSource.materialize(plain, source))
    }
}
