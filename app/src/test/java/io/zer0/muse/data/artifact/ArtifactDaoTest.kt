package io.zer0.muse.data.artifact

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ArtifactDaoTest {
    private lateinit var database: MuseDb

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            MuseDb::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun normalMutationsReportWhetherAnArtifactWasActuallyChanged() = runTest {
        val repository = ArtifactRepository(database.artifactDao())
        database.sessionDao().insert(SessionEntity("session-1", "test", 1, 1))
        val artifact = ArtifactEntity("existing", "session-1", "message-1", "Before", "markdown", "Keep this body")
        repository.upsert(artifact)

        assertTrue(repository.rename(artifact.id, "After"))
        assertEquals("After", repository.getById(artifact.id)?.title)
        assertEquals(artifact.content, repository.getById(artifact.id)?.content)
        assertTrue(repository.delete(artifact.id))
        assertFalse(repository.rename(artifact.id, "Stale edit"))
        assertFalse(repository.delete(artifact.id))
        assertNull(repository.getById(artifact.id))
    }

    @Test
    fun `batch observation returns only requested message artifacts`() = runTest {
        database.sessionDao().insert(SessionEntity("session-1", "test", 1, 1))
        database.artifactDao().upsertAll(
            listOf(
                ArtifactEntity("a1", "session-1", "message-1", "one", "markdown"),
                ArtifactEntity("a2", "session-1", "message-2", "two", "markdown"),
                ArtifactEntity("a3", "session-1", "message-3", "three", "markdown"),
            ),
        )

        val observed = database.artifactDao()
            .observeByMessages(listOf("message-1", "message-3"))
            .first()
            .map { it.id }

        assertEquals(listOf("a1", "a3"), observed)
    }

    @Test
    fun duplicateSavesRetainVersionsAndStaleEditorsCannotOverwriteThem() = runTest {
        val source = insertReplySource()
        val repository = ArtifactRepository(database.artifactDao())
        val generation = ProcessWriteGate.generation
        val saves = List(8) {
            async { repository.createChecklist(source, "Trip", listOf(ArtifactChecklistItem("Take keys")), generation) }
        }.awaitAll()
        val initial = requireNotNull(saves.first())
        assertTrue(saves.all { it == initial })
        assertEquals(listOf(initial), database.artifactDao().getAll())

        assertTrue(repository.saveChecklistVersion(initial, listOf(ArtifactChecklistItem("Changed", checked = true))))
        assertFalse(repository.saveChecklistVersion(initial, listOf(ArtifactChecklistItem("Stale edit"))))
        database.messageDao().upsert(source.copy(content = "- New reply"))
        val reopened = requireNotNull(repository.replyChecklist(source.sessionId, source.id))
        val versions = requireNotNull(ArtifactChecklist.decode(reopened.content)).versions
        assertEquals("Trip", reopened.title)
        assertEquals(listOf("Take keys", "Changed"), versions.map { it.items.single().text })
    }

    @Test
    fun checklistRequiresTheSameLiveReplyAndRestoreGeneration() = runTest {
        val source = insertReplySource()
        val repository = ArtifactRepository(database.artifactDao())
        val items = listOf(ArtifactChecklistItem("Take keys"))
        val generation = ProcessWriteGate.generation

        assertTrue(repository.hasLiveSource(source.sessionId, source.id))
        assertFalse(repository.hasLiveSource("other-session", source.id))
        database.messageDao().upsert(source.copy(content = "- New reply"))
        assertNull(repository.createChecklist(source, "Trip", items, generation))
        database.messageDao().upsert(source.copy(role = "USER"))
        assertNull(repository.createChecklist(source, "Trip", items, generation))
        database.messageDao().upsert(source.copy(deletedAt = 2))
        assertFalse(repository.hasLiveSource(source.sessionId, source.id))
        assertNull(repository.createChecklist(source, "Trip", items, generation))

        database.messageDao().upsert(source)
        assertTrue(ProcessWriteGate.begin())
        try {
            assertNull(repository.createChecklist(source, "Trip", items, ProcessWriteGate.generation))
        } finally {
            ProcessWriteGate.end()
        }
        assertNull(repository.createChecklist(source, "Trip", items, generation))
        database.sessionDao().softDelete(source.sessionId, 2)
        assertFalse(repository.hasLiveSource(source.sessionId, source.id))
        assertNull(repository.createChecklist(source, "Trip", items, ProcessWriteGate.generation))
        assertTrue(database.artifactDao().getAll().isEmpty())
    }

    private suspend fun insertReplySource(): MessageEntity {
        database.sessionDao().insert(SessionEntity("session-1", "test", 1, 1))
        return MessageEntity("message-1", "session-1", "ASSISTANT", "- Item one", createdAt = 1)
            .also { database.messageDao().upsert(it) }
    }

    @Test
    fun presentationCreationPreservesEditsAndStaleSavesFail() = runTest {
        val source = insertReplySource()
        val repository = ArtifactRepository(database.artifactDao())
        val generation = ProcessWriteGate.generation
        val firstDeck = PresentationDeck("Outline", listOf(PresentationSlide("First")))
        database.messageDao().upsert(source.copy(content = "# Changed reply"))
        assertNull(repository.createReplyPresentation(source, firstDeck, generation))
        assertNull(repository.replyPresentation(source.sessionId, source.id))
        database.messageDao().upsert(source)
        val initial = requireNotNull(repository.createReplyPresentation(source, firstDeck, generation))
        val edited = PresentationDeck("Edited", listOf(PresentationSlide("Updated")))
        val saved = requireNotNull(repository.savePresentation(initial, edited, generation))

        assertNull(repository.savePresentation(initial, edited.copy(title = "Stale"), generation))
        assertNull(repository.createReplyPresentation(source, firstDeck, generation))
        val reopened = repository.replyPresentation(source.sessionId, source.id)
        assertEquals(saved, reopened)
        assertEquals(edited, PresentationDeck.decode(requireNotNull(reopened).content))
    }

    @Test
    fun mermaidCopyPreservesMessageSourceAndRejectsDuplicateAndStaleWrites() = runTest {
        database.sessionDao().insert(SessionEntity("session-1", "test", 1, 1))
        val repository = ArtifactRepository(database.artifactDao())
        val original = ArtifactEntity(
            id = "flow",
            sessionId = "session-1",
            messageId = "message-1",
            title = "Original",
            type = "rich_card",
            content = "flowchart TD\nA --> B",
            language = "mermaid",
        )
        repository.upsert(original)
        val generation = ProcessWriteGate.generation
        val copySource = "flowchart TD\nA --> C"
        val latest = "flowchart TD\nA --> D"

        assertTrue(repository.saveMermaidCopy(original, null, "Edited", copySource, generation))
        assertFalse(repository.saveMermaidCopy(original, null, "Edited", latest, generation))
        val copy = requireNotNull(repository.getById(mermaidCopyId(original.id)))
        assertEquals(original.messageId, copy.messageId)
        assertEquals(original.sessionId, copy.sessionId)
        assertTrue(repository.saveMermaidCopy(copy, copySource, "Edited", latest, generation))
        assertFalse(repository.saveMermaidCopy(copy, copySource, "Edited", copySource, generation))
        assertEquals(latest, repository.getById(copy.id)?.content)
        assertEquals(original, repository.getById(original.id))
    }
}
