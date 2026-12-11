package io.zer0.muse.ui

import io.zer0.muse.ui.chat.deriveBubbleText
import io.zer0.muse.ui.chat.needsBubbleTextSanitization
import org.junit.Assert.assertEquals
import io.zer0.muse.ui.markdown.MarkdownBlock
import io.zer0.muse.ui.markdown.parseMarkdown
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文渲染派生值（`deriveBubbleText`）。
 *
 * 清理聊天内部标记，保留 Markdown 源文本供共享渲染器解析。
 */
class BubbleTextDerivationTest {

    private fun derive(
        content: String,
        body: String = content,
        imageUrls: List<String> = emptyList(),
        imageBase64List: List<String> = emptyList(),
        isCompressed: Boolean = false,
    ) = deriveBubbleText(
        content = content,
        body = body,
        imageUrls = imageUrls,
        imageBase64List = imageBase64List,
        isCompressed = isCompressed,
    )

    @Test
    fun `plain_text_passes_through`() {
        val result = derive("普通正文")
        assertEquals("普通正文", result.content)
        assertEquals("普通正文", result.bodyContent)
    }

    @Test
    fun `plain text does not need sticker or artifact sanitization`() {
        assertTrue(!needsBubbleTextSanitization("普通正文"))
        assertTrue(
            needsBubbleTextSanitization(
                "路径 /data/user/0/io.zer0.muse/files/stickers/a.webp",
            ),
        )
        assertTrue(
            needsBubbleTextSanitization(
                "[artifact:123e4567-e89b-12d3-a456-426614174000]",
            ),
        )
    }

    @Test
    fun `leading heading stays in the shared markdown pipeline`() {
        val result = derive("# **标题**\n正文第一段")
        assertEquals("# **标题**\n正文第一段", result.bodyContent)
        assertEquals(MarkdownBlock.Heading(1, "**标题**"), parseMarkdown(result.bodyContent).first())
    }

    @Test
    fun `heading-only response renders without needing a newline`() {
        val result = derive("## 只有标题")
        assertEquals(listOf(MarkdownBlock.Heading(2, "只有标题")), parseMarkdown(result.bodyContent))
    }

    @Test
    fun `compressed_marker_is_stripped`() {
        val result = derive("[COMPRESSED]  历史摘要正文", isCompressed = true)
        assertEquals("历史摘要正文", result.content)
    }

    @Test
    fun `sticker_paths_are_removed_when_message_has_no_images`() {
        val content = "看这个 /data/user/0/io.zer0.muse/files/stickers/a.webp 表情"
        val result = derive(content)
        assertTrue("贴纸路径不应留在正文里", !result.content.contains("stickers/a.webp"))
        assertTrue("其它文字要保留", result.content.contains("看这个"))
    }

    @Test
    fun `sticker_scan_is_skipped_when_message_has_images`() {
        // 有图片时正文里那串路径可能是有意保留的（图片与文本双渲染），不能剔除。
        val content = "带图正文"
        val result = derive(content, imageUrls = listOf("https://example.com/a.png"))
        assertEquals(content, result.content)
    }

    @Test
    fun `artifact_marker_is_removed_from_body`() {
        val marker = "[artifact:123e4567-e89b-12d3-a456-426614174000]"
        val result = derive("正文$marker 结束")
        assertTrue("artifact 标记不应出现在正文", !result.bodyContent.contains("artifact:"))
        assertTrue(result.bodyContent.contains("正文"))
    }

    @Test
    fun `empty_body_with_images_keeps_empty_and_without_images_uses_space`() {
        assertEquals("", derive("", imageUrls = listOf("x")).content)
        assertEquals(" ", derive("").content)
    }
}
