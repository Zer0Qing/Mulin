package io.zer0.muse.knowledge

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.knowledge.KnowledgeActiveGenerationEntity
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeGenChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeGenerationEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.SessionAttachment
import io.zer0.muse.ui.screen.observeSearchMatches
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KnowledgeGlobalSearchTest {
    @Test
    fun combinesTitleAndBodyTermsWithoutExposingDraftsOrPrivateDocuments() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val docs = db.knowledgeDocDao()
            val jobs = db.knowledgeJobDao()
            val current = KnowledgeDocEntity(
                id = "published",
                kbId = "work",
                title = "Budget",
                content = "Signed by the owner.",
                metadataJson = """{"folderPath":"Reports/2026"}""",
                chunkCount = 1,
            )
            val other = KnowledgeDocEntity(
                id = "legacy",
                kbId = "home",
                title = "Budget",
                content = "Signed copy",
                chunkCount = 1,
            )
            db.knowledgeBaseDao().upsert(KnowledgeBaseEntity("work", "Work"))
            db.knowledgeBaseDao().upsert(KnowledgeBaseEntity("home", "Home"))
            docs.upsert(current)
            docs.upsert(other)
            docs.upsert(current.copy(id = "hidden", content = "signed 50%_\\", isInternal = true))
            docs.upsert(current.copy(id = "typed", content = "signed 50%_\\", fileType = SessionAttachment.FILE_TYPE))
            docs.upsert(current.copy(id = SessionAttachment.DOC_ID_PREFIX + "old", content = "signed 50%_\\"))
            docs.upsert(current.copy(id = "wildcards", content = "signed 50success\\"))
            db.knowledgeChunkDao().insertAll(
                listOf(
                    KnowledgeChunkEntity("legacy-tail", other.id, "Rebate 50%_\\ owed."),
                    KnowledgeChunkEntity("superseded-legacy", current.id, "ignoredlegacy"),
                    KnowledgeChunkEntity("wildcards-tail", "wildcards", "Rebate 50success\\ owed."),
                ),
            )
            jobs.insertGeneration(KnowledgeGenerationEntity("live", current.id, 1, "ACTIVE"))
            jobs.insertGeneration(KnowledgeGenerationEntity("draft", current.id, 2, "STAGING"))
            jobs.insertGenChunks(
                listOf(
                    KnowledgeGenChunkEntity("live#0", "live", 0, "Rebate 50%_\\ owed.", locator = "p12s2"),
                    KnowledgeGenChunkEntity("draft#0", "draft", 0, "draftonly"),
                ),
            )
            jobs.upsertActiveGeneration(KnowledgeActiveGenerationEntity(current.id, "live"))

            assertEquals("live", jobs.getActiveGeneration(current.id))
            assertEquals("ACTIVE", jobs.getGeneration("live")?.state)
            assertEquals("Rebate 50%_\\ owed.", jobs.getGenChunks("live").single().content)
            assertEquals(current.id, docs.observeSearchMatches("50%_\\", current.id).first().singleOrNull()?.id)
            val matches = docs.observeSearchMatches("BUDGET  signed 50%_\\").first()
            assertEquals(setOf(current.id, other.id), matches.map { it.id }.toSet())
            val published = matches.single { it.id == current.id }
            assertEquals("Work / Reports/2026", published.path)
            assertEquals(listOf(null, "p12s2"), published.passages.map { it.locator })
            assertTrue(published.passages.last().text.contains("50%_\\"))
            assertEquals("Home", matches.single { it.id == other.id }.path)
            assertTrue(docs.observeSearchMatches("draftonly").first().isEmpty())
            assertTrue(docs.observeSearchMatches("ignoredlegacy").first().isEmpty())

            db.withTransaction {
                jobs.insertGeneration(KnowledgeGenerationEntity("replacement", current.id, 3, "ACTIVE"))
                jobs.insertGenChunks(listOf(KnowledgeGenChunkEntity("replacement#0", "replacement", 0, "New rates.")))
                jobs.upsertActiveGeneration(KnowledgeActiveGenerationEntity(current.id, "replacement"))
            }
            assertTrue(docs.observeSearchMatches("50%_\\", current.id).first().isEmpty())
            assertEquals(current.id, docs.observeSearchMatches("New rates", current.id).first().single().id)
        } finally {
            db.close()
        }
    }

    @Test
    fun searchesBodyAndTitleWhileHidingInternalDocsAndSessionAttachments() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = db.knowledgeDocDao()
            val term = "budget%_\\"
            val body = "intro ".repeat(100) + term + " due on Friday"
            dao.upsert(KnowledgeDocEntity(id = "body", title = "Notes", content = body, updatedAt = 2))
            dao.upsert(KnowledgeDocEntity(id = "title", title = term.uppercase(), updatedAt = 1))
            dao.upsert(KnowledgeDocEntity(id = "internal", title = term, isInternal = true))
            dao.upsert(KnowledgeDocEntity(id = "by-file-type", title = term, fileType = SessionAttachment.FILE_TYPE))
            dao.upsert(KnowledgeDocEntity(id = "${SessionAttachment.DOC_ID_PREFIX}legacy", title = term))
            dao.upsert(KnowledgeDocEntity(id = "wildcard", title = "budget1234\\"))

            val results = dao.searchVisibleDocuments(term).first()

            assertEquals(listOf("body", "title"), results.map { it.id })
            assertTrue(results[0].excerpt.contains(term))
            assertTrue(results[0].excerpt.length <= 180)
        } finally {
            db.close()
        }
    }
}
