package io.zer0.muse.ui.knowledge

import io.zer0.common.AppJson
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.ingest.ParseCoverage
import io.zer0.muse.knowledge.ingest.ParsedBlock
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeParsedArtifactTest {

    private val blocks = listOf(
        ParsedBlock(text = "第一章正文", page = 1, section = 1, kind = "heading"),
        ParsedBlock(text = "第二章正文", page = 2, section = 3, kind = "paragraph"),
    )

    @Test
    fun `blocks are bound to doc and content hash in metadata`() {
        val canonicalHash = KnowledgeParsedArtifact.hashOf(KnowledgeParsedArtifact.joinedText(blocks))
        val artifact = KnowledgeParsedArtifact.of(
            docId = "doc-1",
            revisionId = "rev-doc-1-1-${canonicalHash.take(8)}",
            coverage = ParseCoverage.COMPLETE,
            blocks = blocks,
        )
        val metadata = KnowledgeParsedArtifact.attach(
            """{"folderPath":"合同"}""",
            artifact,
        )
        val json = AppJson.parseToJsonElement(metadata).jsonObject
        assertEquals("合同", json["folderPath"]?.jsonPrimitive?.content)
        val stored = json[KnowledgeParsedArtifact.META_ARTIFACT]?.jsonObject
        assertNotNull("工件应作为 JSON 对象保存,不是嵌套字符串", stored)
        assertEquals("doc-1", stored?.get("docId")?.jsonPrimitive?.content)
        assertEquals(artifact.contentHash, stored?.get("contentHash")?.jsonPrimitive?.content)
        assertEquals(
            "artifact 中的 revisionId 必须来自 docId + 解析正文 hash",
            "rev-doc-1-1-${artifact.contentHash.take(8)}",
            stored?.get("revisionId")?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `reopening a saved document restores page section and content binding`() {
        val doc = KnowledgeDocEntity(id = "doc-2", title = "x", kbId = "default")
        val artifact = KnowledgeParsedArtifact.of(
            docId = doc.id,
            revisionId = "rev-doc-2-1-abcdef12",
            coverage = ParseCoverage.PARTIAL,
            blocks = blocks,
        )
        val saved = doc.copy(
            contentHash = artifact.contentHash,
            metadataJson = KnowledgeParsedArtifact.attach("{}", artifact),
        )

        val reopened = KnowledgeParsedArtifact.read(saved.metadataJson)

        assertNotNull(reopened)
        assertTrue(KnowledgeParsedArtifact.matchesDocument(reopened!!, saved))
        assertEquals(ParseCoverage.PARTIAL, reopened.coverage)
        assertEquals(listOf("p1s1", "p2s3"), reopened.blocks.map(KnowledgeParsedArtifact::locator))
        assertEquals(listOf("第一章正文", "第二章正文"), reopened.blocks.map { it.text })
    }

    @Test
    fun largePdfStoresAndReopensOnlyItsPageLayout() {
        val pages = listOf(
            ParsedBlock(text = "甲".repeat(60_000), page = 1, section = 1),
            ParsedBlock(text = "丙".repeat(60_000), page = 3, section = 1),
        )
        val artifact = KnowledgeParsedArtifact.of("large-doc", "rev-large-doc", ParseCoverage.PARTIAL, pages)
        val original = """{"folderPath":"合同"}"""
        val saved = KnowledgeParsedArtifact.attach(original, artifact)
        assertTrue(saved.length < 512)
        assertTrue(saved.contains("folderPath"))
        assertNull(KnowledgeParsedArtifact.read(saved))
        val doc = KnowledgeDocEntity(
            id = "large-doc",
            title = "Large PDF",
            fileType = "pdf",
            contentHash = artifact.contentHash,
            metadataJson = saved,
        )
        val layout = checkNotNull(KnowledgeParsedArtifact.readPdfLayout(doc))
        val content = KnowledgeParsedArtifact.joinedText(pages)
        assertEquals(pages, KnowledgeParsedArtifact.restorePdfBlocks(layout, content))
        assertNull(KnowledgeParsedArtifact.restorePdfBlocks(layout, "$content changed"))
    }

    @Test
    fun `editing content marks the stored artifact stale`() {
        val artifact = KnowledgeParsedArtifact.of(
            docId = "doc-stale",
            revisionId = "rev-doc-stale-1-abcdef12",
            coverage = ParseCoverage.COMPLETE,
            blocks = blocks,
        )
        val metadata = KnowledgeParsedArtifact.attach("{}", artifact)
        val stale = KnowledgeParsedArtifact.read(KnowledgeParsedArtifact.markStale(metadata))

        assertNotNull(stale)
        assertTrue("编辑后不得再把旧块当当前正文重建真源", stale!!.staleAfterEdit)
        assertEquals(artifact.contentHash, stale.contentHash)
    }

    @Test
    fun `artifact from another document or changed content is rejected`() {
        val artifact = KnowledgeParsedArtifact.of(
            docId = "doc-3",
            revisionId = "rev-doc-3-1-abcdef12",
            coverage = ParseCoverage.COMPLETE,
            blocks = blocks,
        )
        val metadata = KnowledgeParsedArtifact.attach("{}", artifact)
        val wrongDoc = KnowledgeDocEntity(
            id = "doc-4",
            title = "x",
            contentHash = artifact.contentHash,
            metadataJson = metadata,
        )
        val changedContent = KnowledgeDocEntity(
            id = "doc-3",
            title = "x",
            contentHash = "changed-hash",
            metadataJson = metadata,
        )

        assertFalse(KnowledgeParsedArtifact.matchesDocument(KnowledgeParsedArtifact.read(metadata)!!, wrongDoc))
        assertFalse(KnowledgeParsedArtifact.matchesDocument(KnowledgeParsedArtifact.read(metadata)!!, changedContent))
        assertNull(KnowledgeParsedArtifact.read("""{"folderPath":""}"""))
    }
}
