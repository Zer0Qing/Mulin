package io.zer0.muse.tools

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.knowledge.BuiltInKnowledgeDocSeeder
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.integration.KnowledgeTurnEvidence
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagService
import io.zer0.muse.rag.VectorSearchService
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProductHelpSearchIntegrationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val localChat = ToolExecutionContext(scope = "test", spaceId = "test", allowsProductHelp = true)

    @Test
    fun `first lookup seeds bundled answers for product questions without user or web retrieval`() = runBlocking {
        withDatabase { db ->
            val dao = db.knowledgeDocDao()
            val search = tool(db, BuiltInKnowledgeDocSeeder(context, dao))
            assertTrue(dao.getInternalDocs().isEmpty())
            val cases = mapOf(
                "沐聆和 Muse 有什么关系" to "io.zer0.muse",
                "深度思考 档位" to "恢复默认",
                "定时任务 执行记录" to "scheduled_task_create",
                "知识库导入 文档" to "资源与工具 → 知识库",
                "Python运行环境 下载" to "runtime_selfcheck",
                "消息渠道 微信 QQ" to "飞书",
                "助手如何查工具 MCP" to "find_tools",
                "创作工坊 图片视频" to "generate_image",
            )
            cases.forEach { (query, expected) ->
                val answer = search.execKnowledgeSearch(mapOf("query" to query, "internal_only" to "true"), localChat)
                assertTrue("$query should retrieve $expected, actual: $answer", answer.contains(expected))
            }
            assertTrue(dao.getInternalDocs().any { it.id == "devdoc-product_help" && it.isInternal })
        }
    }

    @Test
    fun `upgraded help replaces an indexed revision before retrieval and rebuild`() = runBlocking {
        withDatabase { db ->
            val dao = db.knowledgeDocDao()
            val rag = mockk<RagService>()
            val config = RagConfig()
            val oldBody = "# 沐聆旧帮助\n\n## 沐聆和 Muse\nRETIRED_GUIDANCE"
            dao.upsert(
                KnowledgeDocEntity(
                    id = "devdoc-product_help", title = "沐聆旧帮助", content = oldBody,
                    isInternal = true, fileType = "devdoc", createdAt = 12L,
                    contentHash = RagService.computeContentHash(oldBody), chunkCount = 4, embeddingModel = "old-model",
                ),
            )
            dao.upsert(
                KnowledgeDocEntity(
                    id = "devdoc-retired",
                    title = "Retired fixture",
                    content = "oldfixturemarker",
                    isInternal = true,
                    fileType = "devdoc",
                    contentHash = RagService.computeContentHash("oldfixturemarker"),
                    chunkCount = 1,
                    embeddingModel = RagConfig.embeddingModelKey(config),
                ),
            )
            coEvery { rag.deleteDocIndex("devdoc-product_help") } returns Unit
            coEvery { rag.indexDocument(any(), any(), config) } returns 3
            val seeder = BuiltInKnowledgeDocSeeder(context, dao, rag) { config }
            val query = mapOf("query" to "沐聆和 Muse 有什么关系", "internal_only" to "true")

            val result = tool(db, seeder).execKnowledgeSearch(query, localChat)
            assertTrue(result.contains("io.zer0.muse"))
            assertFalse(result.contains("RETIRED_GUIDANCE"))
            val refreshed = dao.getInternalDocs().single { it.id == "devdoc-product_help" }
            assertEquals(12L, refreshed.createdAt)
            assertEquals(0, refreshed.chunkCount)
            seeder.ensureIndexed()
            io.mockk.coVerifyOrder {
                rag.deleteDocIndex(refreshed.id)
                rag.indexDocument(refreshed.id, refreshed.content, config)
            }
            assertEquals(3, dao.getInternalDocs().single { it.id == refreshed.id }.chunkCount)
            coVerify(exactly = 1) { rag.deleteDocIndex(refreshed.id) }
            val scopedIds = seeder.currentDocuments().map { it.id }
            assertFalse("devdoc-retired" in scopedIds)
            coEvery { rag.retrieve("unmatchedalias", 5, 0.3f, config, scopeDocIds = any()) } returns listOf(
                VectorSearchService.SearchResult(refreshed.id, refreshed.title, "current indexed fixture", 0.9f, 0, isInternal = true),
                VectorSearchService.SearchResult("devdoc-retired", "Retired fixture", "oldfixturemarker", 0.9f, 0, isInternal = true),
            )
            val indexed = SkillSearchToolsImpl(
                context,
                OkHttpClient(),
                null,
                dao,
                rag,
                ragConfigProvider = { config },
                builtInKnowledgeDocSeeder = seeder,
            ).execKnowledgeSearch(query + ("query" to "unmatchedalias"), localChat)
            assertTrue(indexed.contains("current indexed fixture"))
            assertFalse(indexed.contains("oldfixturemarker"))
            coVerify { rag.retrieve("unmatchedalias", 5, 0.3f, config, scopeDocIds = match { "devdoc-retired" !in it.orEmpty() }) }
        }
    }

    @Test
    fun `mixed lookup exposes only allowed user evidence to the receipt`() = runBlocking {
        withDatabase { db ->
            val dao = db.knowledgeDocDao()
            dao.upsert(KnowledgeDocEntity(id = "user-doc", title = "Muse PRIVATE_NOTE", content = "PRIVATE_NOTE"))
            dao.upsert(KnowledgeDocEntity(id = "other-doc", title = "Muse EXCLUDED_NOTE", content = "EXCLUDED_NOTE"))
            val search = SkillSearchToolsImpl(
                context = context,
                client = OkHttpClient(),
                webSearchService = null,
                knowledgeDocDao = dao,
                ragService = null,
                builtInKnowledgeDocSeeder = BuiltInKnowledgeDocSeeder(context, dao),
                trustedContextProvider = { ToolSearchContext(allowedDocIds = setOf("user-doc")) },
            )
            val query = mapOf("query" to "Muse")
            val product = search.execKnowledgeSearch(query + ("internal_only" to "true"), localChat)
            assertTrue(product.contains("io.zer0.muse"))
            assertFalse(product.contains("PRIVATE_NOTE"))
            assertFalse(search.execKnowledgeSearch(query + ("internal_only" to "true")).contains("io.zer0.muse"))
            var receipt = ""
            val ledger = KnowledgeTurnEvidence()
            val call = requireNotNull(ledger.openCall("knowledge_search", "mixed-help"))
            val mixed = search.execKnowledgeSearch(
                query + ("include_internal" to "true"),
                localChat.copy(knowledgeEvidence = call),
            ) { receipt = it }
            call.finish(mixed, success = true)
            assertTrue(mixed.contains("io.zer0.muse"))
            assertTrue(mixed.contains("PRIVATE_NOTE"))
            assertFalse(mixed.contains("EXCLUDED_NOTE"))
            assertTrue(receipt.contains("PRIVATE_NOTE"))
            assertFalse(receipt.contains("io.zer0.muse"))
            val markers = Regex("""\[K1000-[a-f0-9]{32}]""").findAll(mixed).toList()
            val marker = markers.single().value
            val cited = ledger.select(
                "$marker [K1001]",
                listOf(UIMessage(role = MessageRole.TOOL, content = mixed, toolCallId = "mixed-help")),
            )
            assertEquals("user-doc", cited.citations.single().citation.docId)
            assertFalse(search.execKnowledgeSearch(query, localChat).contains("io.zer0.muse"))
        }
    }

    private suspend fun withDatabase(check: suspend (MuseDb) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            check(db)
        } finally {
            db.close()
        }
    }

    private fun tool(db: MuseDb, seeder: BuiltInKnowledgeDocSeeder) = SkillSearchToolsImpl(
        context = context,
        client = OkHttpClient(),
        webSearchService = null,
        knowledgeDocDao = db.knowledgeDocDao(),
        ragService = null,
        builtInKnowledgeDocSeeder = seeder,
    )
}
