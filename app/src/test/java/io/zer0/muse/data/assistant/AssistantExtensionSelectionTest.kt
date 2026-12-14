package io.zer0.muse.data.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.lorebook.LorebookEntity
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.transformer.LorebookTransformer
import io.zer0.muse.transformer.TransformContext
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
    fun volumeGrantsAreScopedAndDeduplicatedAndDeletionRevokesOnlyTheVolumeGrant() = runBlocking {
        val books = LorebookRepository(db.lorebookDao())
        val entry = LorebookEntity(id = "entry", name = "Entry", keywordsJson = "[\"topic\"]", content = "setting")
        val disabled = entry.copy(id = "disabled", enabled = false)
        val volume = LorebookEntity(
            id = LorebookRepository.VOLUME_PREFIX + "fixture",
            name = "Volume",
            keywordsJson = LorebookRepository.encodeKeywords(listOf(entry.id, disabled.id)),
        )
        listOf(entry, disabled, volume).forEach { db.lorebookDao().upsert(it) }
        assertEquals(emptyList<LorebookEntity>(), books.getByIdsEnabled(emptyList()))
        assertEquals(listOf(entry), books.getByIdsEnabled(listOf(volume.id, entry.id)))
        assertTrue(books.deleteIfCurrent(volume, ProcessWriteGate.generation))
        assertEquals(emptyList<LorebookEntity>(), books.getByIdsEnabled(listOf(volume.id)))
        assertEquals(listOf(entry), books.getByIdsEnabled(listOf(entry.id)))
    }

    @Test
    fun differentExtensionsSaveIndependentlyAndAnOlderEditCannotReplaceTheSameField() = runBlocking {
        val assistant = AssistantEntity(id = "fixture", name = "Initial")
        repo.upsert(assistant)
        val generation = ProcessWriteGate.generation
        listOf("shortcut1", "shortcut2").forEach { id ->
            db.quickMessageDao().upsert(
                io.zer0.muse.data.quickmsg.QuickMessageEntity(id, id, scope = "assistant", assistantId = assistant.id),
            )
        }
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
                assistant.id,
                AssistantExtensionKind.MCP_SERVER,
                listOf("[]"),
                listOf("older"),
                generation,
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

    @Test
    fun reorderedPeersWithIdenticalRanksKeepAllOtherFields() = runBlocking {
        val rows = listOf("first", "second", "third").mapIndexed { index, name ->
            AssistantEntity(name, name, createdAt = index.toLong(), sortIndex = if (index == 2) 9 else 0)
        }
        rows.forEach { repo.upsert(it) }
        repo.move("second", -1)
        assertEquals(listOf("second", "first", "third"), repo.getAll().map { it.id })
        repo.move("first", 1)
        assertEquals(listOf("second", "third", "first"), repo.getAll().map { it.id })
        assertEquals(rows[1].name, repo.getById("second")?.name)
    }

    @Test
    fun shortcutsOwnedByAnotherAssistantCannotBecomeAnAllowList() = runBlocking {
        val assistant = AssistantEntity("a", "A")
        repo.upsert(assistant)
        val kind = AssistantExtensionKind.QUICK_MESSAGE
        val dao = db.quickMessageDao()
        val local = io.zer0.muse.data.quickmsg.QuickMessageEntity("own", "Own", scope = "assistant", assistantId = "a")
        dao.upsert(local)
        dao.upsert(local.copy(id = "other", assistantId = "b"))
        dao.upsert(local.copy(id = "global", scope = "global", assistantId = ""))
        suspend fun bind(id: String) =
            repo.saveExtensionIds(assistant.id, kind, kind.fields(assistant), listOf(id), ProcessWriteGate.generation)
        assertFalse(bind("other"))
        assertFalse(bind("global"))
        assertTrue(bind("own"))
        assertEquals(listOf("own"), repo.parseQuickMessageIds(requireNotNull(repo.getById("a"))))
    }

    @Test
    fun ordinaryLorebookBindingAffectsOnlyMatchingRequestsOfItsOwner() = runBlocking {
        val bound = AssistantEntity("bound", "Bound")
        val other = AssistantEntity("other", "Other")
        repo.upsert(bound)
        repo.upsert(other)
        val entry = LorebookEntity(
            "book",
            "Book",
            keywordsJson = LorebookRepository.encodeKeywords(listOf("C++")),
            content = "orange fixture",
            wholeWord = true,
        )
        db.lorebookDao().upsert(entry)
        val books = LorebookRepository(db.lorebookDao())
        val kind = AssistantExtensionKind.LOREBOOK
        assertTrue(repo.saveExtensionIds(bound.id, kind, kind.fields(bound), listOf(entry.id), ProcessWriteGate.generation))
        suspend fun injected(owner: AssistantEntity, question: String): Boolean {
            val ids = repo.parseLorebookIds(requireNotNull(repo.getById(owner.id)))
            val context = TransformContext(extras = mapOf("lorebook_entries" to books.getByIdsEnabled(ids)))
            val history = listOf(UIMessage(role = MessageRole.USER, content = question))
            return LorebookTransformer(books).transform(history, context).any { it.content.contains(entry.content) }
        }
        assertFalse(injected(other, "C++!"))
        assertTrue(injected(bound, "C++!"))
        assertFalse(injected(bound, "XC++."))
    }
}
