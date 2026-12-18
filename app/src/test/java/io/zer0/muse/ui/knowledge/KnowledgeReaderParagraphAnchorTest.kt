package io.zer0.muse.ui.knowledge

import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** H58：标注锚点存段落摘要；原件段落变化后旧标注不能继续当作当前锚点。 */
class KnowledgeReaderParagraphAnchorTest {

    private val document = KnowledgeDocEntity(id = "doc", kbId = "kb", title = "原文", content = "段落", createdAt = 1L)

    private fun reading(body: String): KnowledgeReaderText =
        buildKnowledgeReaderText(document.copy(content = body), body)

    @Test
    fun `mark with a matching paragraph digest stays current`() {
        val body = "第一段。\n\n第二段：核心结论。\n\n第三段。"
        val text = reading(body)
        val start = body.indexOf("核心结论")
        val digest = io.zer0.muse.annotation.DocumentAnnotationAndArtifactContract.paragraphDigestAt(body, start)
        val mark = KnowledgeReaderMark(start, start + "核心结论".length, KnowledgeReaderMarkKind.NOTE, "记一下", digest)

        assertTrue(text.markIsCurrent(mark))
    }

    @Test
    fun `mark whose paragraph changed is no longer current`() {
        val body = "第一段。\n\n第二段：核心结论。\n\n第三段。"
        val text = reading(body)
        val start = body.indexOf("核心结论")
        val stale = KnowledgeReaderMark(
            start = start,
            end = start + "核心结论".length,
            kind = KnowledgeReaderMarkKind.NOTE,
            note = "记一下",
            paragraphDigest = io.zer0.muse.annotation.DocumentAnnotationAndArtifactContract.paragraphDigestAt(body, 0),
        )

        assertFalse("段落摘要对不上就不能当当前标注", text.markIsCurrent(stale))
    }

    @Test
    fun `legacy mark without digest keeps working`() {
        val body = "第一段。\n\n第二段：核心结论。"
        val text = reading(body)
        val start = body.indexOf("核心结论")
        val legacy = KnowledgeReaderMark(start, start + 4, KnowledgeReaderMarkKind.HIGHLIGHT)

        assertTrue(text.markIsCurrent(legacy))
    }
}
