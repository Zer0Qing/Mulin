package io.zer0.muse.data.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AssistantExtensionSelectionTest {
    private lateinit var db: MuseDb
    private lateinit var repo: AssistantRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        repo = AssistantRepository(db.assistantDao(), context, database = db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun differentExtensionsSaveIndependentlyAndAnOlderEditCannotReplaceTheSameField() = runBlocking {
        val assistant = AssistantEntity(id = "fixture", name = "Initial")
        repo.upsert(assistant)
        val generation = ProcessWriteGate.generation
        val choices = mapOf(
            AssistantExtensionKind.QUICK_MESSAGE to listOf("shortcut1", "shortcut2"),
            AssistantExtensionKind.LOREBOOK to listOf("lorebook"),
            AssistantExtensionKind.MODE_INJECTION to listOf("injection"),
            AssistantExtensionKind.SKILL to listOf("skill"),
            AssistantExtensionKind.MCP_SERVER to listOf("server"),
        )
        repo.update(assistant.id) { it.copy(name = "Updated") }
        choices.forEach { (kind, ids) ->
            assertTrue(repo.saveExtensionIds(assistant.id, kind, kind.fields(assistant), ids, generation))
        }
        assertFalse(
            repo.saveExtensionIds(
                assistant.id, AssistantExtensionKind.MCP_SERVER, listOf("[]"), listOf("older"), generation,
            ),
        )
        val saved = requireNotNull(repo.getById(assistant.id))
        assertEquals("Updated", saved.name)
        choices.forEach { (kind, ids) -> assertEquals(ids, repo.extensionIds(saved, kind)) }
    }

    @Test
    fun legacyLibrariesRoundTripAndAnOpenDraftCannotBeSavedAcrossRestore() = runBlocking {
        val assistant = AssistantEntity(
            id = "fixture",
            name = "Legacy",
            knowledgeBaseIdsJson = repo.serializeStringList(listOf("first", "second")),
        )
        val kind = AssistantExtensionKind.KNOWLEDGE_BASE
        repo.upsert(assistant)
        assertEquals(listOf("first::", "second::"), repo.extensionIds(assistant, kind))
        val generation = ProcessWriteGate.generation
        assertTrue(ProcessWriteGate.begin())
        try {
            assertFalse(repo.saveExtensionIds(assistant.id, kind, kind.fields(assistant), emptyList(), generation))
        } finally {
            ProcessWriteGate.end()
        }
        assertFalse(repo.saveExtensionIds(assistant.id, kind, kind.fields(assistant), emptyList(), generation))

        val selected = listOf("first::Reports", "second::")
        assertTrue(repo.saveExtensionIds(assistant.id, kind, kind.fields(assistant), selected, ProcessWriteGate.generation))
        val saved = requireNotNull(repo.getById(assistant.id))
        assertEquals(selected, repo.extensionIds(saved, kind))
        assertEquals(listOf("first", "second"), repo.parseKnowledgeBaseIds(saved))
    }
}
