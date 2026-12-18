package io.zer0.muse.knowledge.study

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.SessionAttachment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StudyTopicStoreTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MuseDb::class.java)
        .allowMainThreadQueries().build()
    private var clock = 10_000L
    private val store = StudyTopicStore(database) { clock }

    @After
    fun close() = database.close()

    @Test
    fun `edition changes and additions invalidate material and in-flight generation`() = runTest {
        val first = document("first", "Launch time is Monday morning.")
        database.knowledgeDocDao().upsert(first)
        val topicId = store.create("default", "Launch", listOf(first.id))
        val initial = checkNotNull(store.prepare(topicId))
        val draft = draft(1, "Launch time is Monday morning.")
        assertTrue(store.publish(initial, draft))
        val preparedBeforeReplacement = checkNotNull(store.prepare(topicId))
        database.knowledgeDocDao().upsert(document("first", "Launch time is Tuesday morning."))
        assertFalse(store.publish(preparedBeforeReplacement, draft))
        val stale = checkNotNull(store.observeTopic(topicId).first())
        assertEquals(StudyTopicAvailability.SOURCES_CHANGED, stale.availability)
        assertNull(stale.material)

        val second = document("second", "Bring the signed checklist.")
        database.knowledgeDocDao().upsert(second)
        val preparedBeforeAdding = checkNotNull(store.prepare(topicId))
        assertTrue(store.edit(stale.topic, "Launch", listOf(first.id, second.id)))
        assertFalse(store.publish(preparedBeforeAdding, draft(1, "Launch time is Tuesday morning.")))
        val current = checkNotNull(store.prepare(topicId))
        assertEquals(listOf(first.id, second.id), current.input.sources.map { it.docId })
        assertTrue(store.publish(current, draft(2, "Bring the signed checklist.")))
        val ready = checkNotNull(store.observeTopic(topicId).first())
        val citation = checkNotNull(ready.material).brief.single().citations.single()
        assertEquals(second.id, citation.docId)
        val context = checkNotNull(store.resolveCitation(topicId, citation))
        assertEquals(second.content, context.excerpt)
        database.knowledgeDocDao().updateTitle(second.id, "Renamed checklist", clock)
        assertEquals("Renamed checklist", store.resolveCitation(topicId, citation)?.citation?.docTitle)
        database.knowledgeDocDao().delete(second.id)
        assertNull(store.resolveCitation(topicId, citation))
        assertEquals(StudyTopicAvailability.SOURCE_MISSING, store.observeTopic(topicId).first()?.availability)
        assertNull(store.prepare(topicId))
    }

    @Test
    fun `invalid evidence cannot be published and unchanged cards retain review progress`() = runTest {
        val doc = document("schedule", "The session starts at 9 AM. The checklist is required.")
        database.knowledgeDocDao().upsert(doc)
        val id = store.create("default", "Schedule", listOf(doc.id))
        val initial = checkNotNull(store.prepare(id))
        assertTrue(runCatching { store.publish(initial, draft(2, "The checklist is required.")) }.isFailure)
        assertTrue(runCatching { store.publish(initial, draft(1, "The checklist is optional.")) }.isFailure)
        assertNull(store.observeTopic(id).first()?.material)
        val valid = draft(1, "The session starts at 9 AM.")
        assertTrue(store.publish(initial, valid))
        val ready = checkNotNull(store.observeTopic(id).first())
        val card = checkNotNull(ready.material).cards.single()
        assertTrue(store.review(ready.topic, card.id, remembered = true))
        assertFalse(store.review(ready.topic, card.id, remembered = true))
        val regenerated = checkNotNull(store.prepare(id))
        assertTrue(store.publish(regenerated, valid))
        val scheduled = checkNotNull(store.observeTopic(id).first())
        assertEquals(clock + 86_400_000, checkNotNull(scheduled.material).cards.single().dueAt)
        assertFalse(store.review(scheduled.topic, card.id, remembered = false))
        clock += 86_400_000
        assertTrue(store.review(scheduled.topic, card.id, remembered = false))
        assertEquals(clock + 600_000, store.observeTopic(id).first()?.material?.cards?.single()?.dueAt)
    }

    @Test
    fun `only explicitly selected same-library sources are sent and indexed chunks bind their current text`() = runTest {
        val doc = document(
            "large",
            "Original source excerpt.",
        ).copy(content = "Preview only", filePath = "content://document/large", chunkCount = 1)
        database.knowledgeDocDao().upsert(doc)
        database.knowledgeDocDao().upsert(document("other", "Not selected").copy(kbId = "different"))
        database.knowledgeDocDao().upsert(document("attachment", "Do not include").copy(fileType = SessionAttachment.FILE_TYPE))
        database.knowledgeDocDao().upsert(document("internal", "Do not include").copy(isInternal = true))
        assertEquals(listOf(doc.id), store.observeSources("default").first().map { it.id })
        for (id in listOf("other", "attachment", "internal")) {
            assertTrue(runCatching { store.create("default", "Cannot include", listOf(doc.id, id)) }.isFailure)
        }
        val id = store.create("default", "Source excerpt", listOf(doc.id))
        assertEquals(StudyTopicAvailability.SOURCE_NO_TEXT, store.observeTopic(id).first()?.availability)
        val chunk = KnowledgeChunkEntity(id = "chunk-large-0", docId = doc.id, content = "Original source excerpt.")
        database.knowledgeChunkDao().insertAll(listOf(chunk))
        val captured = checkNotNull(store.prepare(id))
        assertEquals(chunk.content, captured.input.excerpts.single().text)
        assertEquals(chunk.id, captured.input.excerpts.single().citation.chunkId)
        database.knowledgeChunkDao().insertAll(listOf(chunk.copy(content = "Updated index text.")))
        assertFalse(store.publish(captured, draft(1, chunk.content)))
    }

    @Test
    fun `response from before a completed restore window is discarded`() = runTest {
        val doc = document("process", "The handoff starts Monday.")
        database.knowledgeDocDao().upsert(doc)
        val topic = store.create("default", "Handoff", listOf(doc.id))
        val captured = checkNotNull(store.prepare(topic))
        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        assertFalse(store.publish(captured, draft(1, "The handoff starts Monday.")))
    }

    @Test
    fun `repeated creation with the same request id opens the saved topic`() = runTest {
        val source = document("handbook", "The source is available.")
        database.knowledgeDocDao().upsert(source)
        val ids = listOf(source.id)
        val topic = store.create("default", "Getting started", ids, id = "creation-request")
        assertEquals(topic, store.create("default", "Getting started", ids, id = "creation-request"))
        assertEquals(1, database.knowledgeStudyTopicDao().count())
        assertTrue(runCatching { store.create("default", "Different topic", ids, id = "creation-request") }.isFailure)
        assertEquals("Getting started", database.knowledgeStudyTopicDao().get(topic)?.title)
    }

    @Test
    fun `graded choice and completed progress survive store recreation`() = runTest {
        val source = document("answer", "The entrance is on the north side.")
        database.knowledgeDocDao().upsert(source)
        val id = store.create("default", "Directions", listOf(source.id))
        val input = checkNotNull(store.prepare(id))
        val quote = source.content
        val valid = """
            {"brief":[{"text":"$quote","citations":[{"source":1,"quote":"$quote"}]}],
            "cards":[{"question":"Which side?","options":["East","North"],"correctIndex":1,"answer":"$quote",
            "citations":[{"source":1,"quote":"$quote"}]}]}
        """.trimIndent()
        val invalid = valid.replace("\"correctIndex\":1", "\"correctIndex\":2")
        assertTrue(runCatching { store.publish(input, invalid) }.isFailure)
        assertTrue(store.publish(input, valid))
        val detail = checkNotNull(store.observeTopic(id).first())
        val card = checkNotNull(detail.material).cards.single()
        assertEquals(1, card.correctIndex)
        assertFalse(card.hasBeenReviewed)
        assertTrue(store.review(detail.topic, card.id, remembered = false))
        val reopened = StudyTopicStore(database) { clock }
        val saved = checkNotNull(reopened.observeTopic(id).first()?.material).cards.single()
        assertEquals(clock, saved.lastReviewedAt)
        assertTrue(saved.hasBeenReviewed)
        assertEquals(clock + 600_000L, saved.dueAt)
    }

    private fun document(id: String, text: String) = KnowledgeDocEntity(id, id, text, contentHash = Hashing.sha256Hex(text), createdAt = 1)

    private fun draft(source: Int, quote: String) = """
        {"brief":[{"text":"$quote","citations":[{"source":$source,"quote":"$quote"}]}],
        "cards":[{"question":"What does the source say?","answer":"$quote","citations":[{"source":$source,"quote":"$quote"}]}]}
    """.trimIndent()
}
