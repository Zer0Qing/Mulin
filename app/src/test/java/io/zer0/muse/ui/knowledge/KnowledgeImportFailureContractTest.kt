package io.zer0.muse.ui.knowledge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 页面等待删除结果，导入作业在索引验证通过后才公开文档。
 */
class KnowledgeImportFailureContractTest {

    private val sourceRoot = File("src/main/java/io/zer0/muse")

    private fun screen(): String = sourceRoot.resolve("ui/knowledge/KnowledgeScreen.kt").readText()

    private fun importer(): String = sourceRoot.resolve("knowledge/ingest/KnowledgeImportService.kt").readText()

    @Test
    fun `document delete awaits result before showing success`() {
        val source = screen()
        // 旧写法：直接 scope.launch { deleteDocument(id) } 然后无条件 toast「已删除」
        val oldDelete = Regex(
            "scope\\.launch\\s*\\{\\s*ragService\\.deleteDocument\\(doc\\.id\\)\\s*\\}",
        )
        assertFalse(
            "删除文档不得先弹成功再异步删",
            oldDelete.containsMatchIn(source),
        )
        assertTrue(
            "删除必须包在 resultOf 里等结果",
            source.contains("resultOf { ragService.deleteDocument(doc.id) }"),
        )
        assertTrue(
            "删除失败必须显示原因",
            source.contains("R.string.knowledge_delete_failed_reason"),
        )
    }

    @Test
    fun `failed import cannot expose an unindexed document`() {
        val source = importer().substringAfter("private suspend fun importDocument(")
            .substringBefore("private fun publishedOutcome(")
        val transaction = source.indexOf("database.withTransaction {")
        val invalidBlocks = source.indexOf("parsed.blocks.isEmpty()")
        val validation = source.indexOf("check(publisher.validate(")
        val publication = source.indexOf("check(publisher.publish(")
        val ftsWrite = source.indexOf("fts.insertAll(")
        val upsert = source.indexOf("docs.upsert(doc)")

        assertTrue("没有正文的文件必须在写入前停止", invalidBlocks >= 0 && transaction > invalidBlocks)
        assertTrue("索引必须在写入事务内验证并发布", validation > transaction && publication > validation)
        assertTrue("文档必须在同一事务内写入全文索引后才可见", ftsWrite > publication && upsert > ftsWrite)
    }

    @Test
    fun `legacy doc is rejected before any read`() {
        val source = importer().substringAfter("private suspend fun parse(")
        val legacyGuard = source.indexOf("ext == \"doc\") return ParseOutcome(ParseCoverage.FAILED")
        val textBranch = source.indexOf("context.contentResolver.openInputStream(uri)")

        assertTrue("必须显式识别 .doc", legacyGuard >= 0)
        assertTrue("必须在文本分支之前拒收", textBranch > legacyGuard)
        val adapter = sourceRoot.resolve("knowledge/ingest/DocumentParserAdapter.kt").readText()
        assertTrue("解析器的旧格式判定应提供可执行提示", adapter.contains("R.string.doc_err_legacy_doc_unsupported"))
    }

    @Test
    fun `parse path uses ParseOutcome instead of raw string`() {
        val source = screen()
        val importer = importer()
        assertTrue(
            "解析型导入必须走 parseToOutcome",
            importer.contains("adapter.parseToOutcome("),
        )
        assertTrue("FAILED 不得落库", importer.contains("parsed.coverage == ParseCoverage.FAILED"))
        assertTrue("NO_TEXT 不得建 chunk", importer.contains("if (parsed.coverage == ParseCoverage.NO_TEXT)"))
        assertTrue(
            "PARTIAL 要写入 metadata 覆盖度",
            importer.contains("withParseCoverage("),
        )
        assertTrue(
            "PARTIAL 要在 UI 上可见",
            source.contains("R.string.knowledge_doc_partial_badge"),
        )
        assertTrue(
            "解析块必须保存为不可变工件",
            importer.contains("KnowledgeParsedArtifact.of("),
        )
        assertTrue(
            "索引必须接住结构化定位",
            importer.contains("it.copy(locator = KnowledgeParsedArtifact.locator(block))"),
        )
        assertTrue(
            "单篇重索引与批量重索引必须走同一服务",
            source.contains("val indexTarget = KnowledgeIndexTarget.Document(doc.id, doc.title)") &&
                source.contains("onReindex = { if (!reindexing) startReindex(indexTarget) }") &&
                source.contains("startReindex(KnowledgeIndexTarget.AllLibraries)") &&
                source.contains("indexOperations.start(target)") &&
                File("src/main/java/io/zer0/muse/rag/KnowledgeIndexOperations.kt").readText()
                    .contains("rag.reindexDocument(target.id, config, restoreGeneration = generation)"),
        )
        assertTrue(
            "编辑正文必须交由正文和索引一起提交的入口",
            source.contains("ragService.saveDocumentBody(doc, content, config, generation)"),
        )
    }

    @Test
    fun `no cloud-default embedding fallback remains`() {
        assertFalse(
            "导入页面及发布作业都不得使用 cloud-default 作为嵌入模型",
            screen().contains("\"cloud-default\"") || importer().contains("\"cloud-default\""),
        )
        assertTrue(
            "可检索状态以已发布的关键词索引为准",
            importer().contains("publisher.publish(generation, requestRevision)") &&
                importer().contains("KnowledgeAvailability.KEYWORD_READY"),
        )
    }

    @Test
    fun `kb and folder mutations go through shared cascade`() {
        val dialogInputs = screen().substringAfter("KnowledgeLibraryDialogs(", "").substringBefore("onCloseEditor =")
        assertTrue("页面将删库请求交给知识库弹窗", dialogInputs.contains("deletingKb = deletingKb,"))
        assertTrue("页面将目录请求交给知识库弹窗", dialogInputs.contains("folderRequest = folderRequest,"))
        assertTrue("弹窗使用页面的共享级联", dialogInputs.contains("cascade = cascade,"))

        val dialogs = File("src/main/java/io/zer0/muse/ui/knowledge/KnowledgeLibraryDialogs.kt").readText()
        assertTrue("删库走共享级联", dialogs.contains("cascade.deleteKnowledgeBase(target.id, target.name, target.generation)"))
        assertTrue("目录新建走共享级联", dialogs.contains("cascade.createFolder(request.kbId, path)"))
        assertTrue("目录重命名走共享级联", dialogs.contains("cascade.renameFolder(request.kbId, request.path, trimmed)"))
        assertTrue("目录删除走共享级联", dialogs.contains("cascade.deleteFolder(request.kbId, request.path)"))
    }
}
