package io.zer0.muse.annotation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** H58：锚点带段落摘要与前后文；前面插段落仍可定位，重复段落不武断绑定；原件与批注导出件分开。 */
class AnnotationAnchorParagraphTest {

    private val quote = "核心结论：批注必须绑定文件版本摘要"

    private fun recordOf(doc: String): DocumentAnnotationRecord {
        val start = doc.indexOf(quote)
        return DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file-1",
            documentContent = doc,
            selectionStart = start,
            selectionEnd = start + quote.length,
            noteText = "要核对版本规则",
            annotationId = "ann-1",
        )
    }

    @Test
    fun `paragraph digest is captured with the anchor`() {
        val doc = "第一段背景。\n\n$quote。\n\n结尾备注。"
        val record = recordOf(doc)

        assertTrue(record.paragraphDigest.isNotBlank())
        assertEquals(
            DocumentAnnotationAndArtifactContract.paragraphDigestAt(doc, record.provenance.selectionStart),
            record.paragraphDigest,
        )
    }

    @Test
    fun `inserting two paragraphs before still reanchors correctly`() {
        val doc = "第一段背景。\n\n$quote。\n\n结尾备注。"
        val record = recordOf(doc)
        val updated = "新增开头一。\n\n新增开头二。\n\n" + doc

        val result = DocumentAnnotationAndArtifactContract.reanchorAnnotation(record, updated)

        val anchored = result as ReanchorResult.Anchored
        assertEquals(ReanchorStatus.REANCHORED, anchored.status)
        assertEquals(updated.indexOf(quote), anchored.startOffset)
        assertEquals(updated.indexOf(quote) + quote.length, anchored.endOffset)
        assertTrue(anchored.versionChanged)
    }

    @Test
    fun `identical duplicate paragraphs are not bound arbitrarily`() {
        val marker = "核心结论"
        val para = "填充".repeat(20) + marker + "说明".repeat(20)
        val doc = "$para\n\n$para"
        val start = doc.indexOf(marker)
        val record = DocumentAnnotationAndArtifactContract.createAnnotationRecord(
            fileId = "file-1",
            documentContent = doc,
            selectionStart = start,
            selectionEnd = start + marker.length,
            noteText = "重复段落",
            annotationId = "ann-dup",
        )
        val updated = "前面新加一段。\n\n" + doc

        val result = DocumentAnnotationAndArtifactContract.reanchorAnnotation(record, updated)

        val failed = result as ReanchorResult.StaleAnchor
        assertEquals(StaleAnchorReason.AMBIGUOUS_MATCH, failed.reason)
    }

    @Test
    fun `annotated export is a separate copy while the original stays untouched`() {
        val doc = "第一段背景。\n\n$quote。\n\n结尾备注。"
        val record = recordOf(doc)

        val pair = DocumentAnnotationAndArtifactContract.exportAnnotatedCopy(doc, listOf(record))

        assertEquals("原件逐字符不变", doc, pair.original)
        assertEquals(
            DocumentAnnotationAndArtifactContract.computeDocumentDigest(doc),
            pair.originalDigest,
        )
        assertNotEquals(pair.originalDigest, pair.annotatedDigest)
        assertTrue(pair.annotated.startsWith(doc.trimEnd()))
        assertTrue(pair.annotated.contains("要核对版本规则"))
    }
}
