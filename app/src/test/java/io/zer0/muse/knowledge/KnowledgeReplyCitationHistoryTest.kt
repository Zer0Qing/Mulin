package io.zer0.muse.knowledge

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.RagCitation
import io.zer0.common.AppJson
import io.zer0.muse.data.session.ConversationTurnEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.ToolRoundEntity
import io.zer0.muse.knowledge.integration.SelectedCitation
import io.zer0.muse.knowledge.integration.bindKnowledgeCitations
import io.zer0.muse.ui.chat.replyKnowledgeCitations
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KnowledgeReplyCitationHistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `cold reopening keeps verified citations and ignores unrelated legacy and other reply versions`() = runBlocking {
        val official = citation(1002, "rename", "沐聆改名记录", "应用名称改为沐聆")
        val math = citation(1000, "math", "高数练习", "求曲线积分")
        val exercises = citation(1001, "more-math", "高数练习（二）", "求函数极限")
        val found = listOf(math, exercises, official)
        val oldUnrelated = answer("沐聆原来叫 Muse。", found)
        val oldVerified = answer("应用名称改为沐聆 [K1002]", found)
        val oldInvented = answer("沐聆原来叫 Muse [K1000]", listOf(math))
        val oldFailed = answer(oldVerified.content, listOf(official))
        val oldPassive = answer("沐聆原来叫 Muse [K1]", listOf(math.copy(index = 1, matchType = "knowledge_v2")))
        val newVerified = answer(oldVerified.content, emptyList()).let { row ->
            val bound = bindKnowledgeCitations(listOf(SelectedCitation(official, "new-read")), row.sessionId, row.id, row.content)
            row.copy(ragCitationsJson = AppJson.encodeToString(bound))
        }
        val copiedBranch = newVerified.copy(id = Uuid.random().toString(), variantIndex = 1)
        val editedReply = newVerified.copy(content = "编辑后的回答 [K1002]", id = Uuid.random().toString())

        val path = folder.root.resolve("knowledge-replies.db").absolutePath
        val rows = listOf(oldUnrelated, oldVerified, oldInvented, oldFailed, oldPassive, newVerified, copiedBranch, editedReply)
        withDatabase(path) { database ->
            database.sessionDao().insert(SessionEntity("knowledge-chat", "知识库", 1L, 1L))
            rows.forEachIndexed { index, row -> database.messageDao().upsert(row.copy(seq = index + 1L)) }
            val successfulSearches = found.map { "SUCCESS" to searchOutput(it) }
            writeSearches(database, oldUnrelated, successfulSearches)
            writeSearches(database, oldVerified, successfulSearches)
            writeSearches(database, oldInvented, listOf("SUCCESS" to searchOutput(official.copy(index = 1000))))
            writeSearches(database, oldFailed, listOf("FAILED" to searchOutput(official)))
        }
        withDatabase(path) { database ->
            val repository = SessionRepository(
                database.sessionDao(),
                database.messageDao(),
                database,
                context,
                MessageImageStore(folder.root.resolve("images")),
            )
            val restored = rows.associate { row -> row.id to requireNotNull(repository.getMessageAsUiMessage(row.sessionId, row.id)) }
            for (row in listOf(oldUnrelated, oldInvented, oldPassive, oldFailed, copiedBranch, editedReply)) {
                assertTrue(restored.getValue(row.id).ragCitations.isEmpty())
                assertEquals(row.ragCitationsJson, database.messageDao().getById(row.sessionId, row.id)?.ragCitationsJson)
            }
            for (row in listOf(oldVerified, newVerified)) {
                val citation = restored.getValue(row.id).ragCitations.single()
                assertEquals(official, citation.copy(replyProof = null))
                assertEquals(row.id, citation.replyProof?.messageId)
                assertEquals(listOf(citation), replyKnowledgeCitations(listOf(citation), row.content, row.id))
                assertTrue(replyKnowledgeCitations(listOf(citation), "编辑后的回答 [K1002]", row.id).isEmpty())
            }
        }
    }

    private suspend fun withDatabase(path: String, check: suspend (MuseDb) -> Unit) {
        val database = Room.databaseBuilder(context, MuseDb::class.java, path).build()
        try {
            check(database)
        } finally {
            database.close()
        }
    }

    private suspend fun writeSearches(database: MuseDb, row: MessageEntity, searches: List<Pair<String, String>>) {
        val turnId = "turn-${row.id}"
        database.conversationTurnDao().upsert(
            ConversationTurnEntity(turnId, row.sessionId, "question", row.id, "COMPLETED", startedAt = 1L, finishedAt = 3L, updatedAt = 3L),
        )
        searches.forEachIndexed { index, (status, output) ->
            val callId = "call-${row.id}-$index"
            database.toolRoundDao().upsert(
                ToolRoundEntity(callId, turnId, if (index < 2) 1 else 2, callId, "knowledge_search", "{}", output, status, 1L, 2L),
            )
        }
    }

    private fun searchOutput(citation: RagCitation): String =
        "[K${citation.index}] ${citation.docTitle} (docId=${citation.docId}, chunkId=${citation.chunkId})\n${citation.snippet}"

    private fun answer(text: String, citations: List<RagCitation>) = MessageEntity(
        id = Uuid.random().toString(),
        sessionId = "knowledge-chat",
        role = MessageRole.ASSISTANT.name,
        content = text,
        createdAt = 2L,
        ragCitationsJson = AppJson.encodeToString(citations),
    )

    private fun citation(index: Int, docId: String, title: String, snippet: String) = RagCitation(
        index, docId, title, "$docId-chunk", 0, snippet, 1f, "tool_search",
        revisionId = "chunk-sha256:fixture", locator = "p2s1",
    )
}
