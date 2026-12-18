package io.zer0.muse.ui.markdown

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** E 组 Markdown 阅读改动的纯 JVM 合成测试：清洗、表格对齐与列宽、高亮预算。 */
class MarkdownReadingETest {

    @Test
    fun pageKeepsPrefixAndLatestBlocksWhenStreamingEnds() {
        val live = markdownVisibleIndices(400, 30)
        val settled = markdownVisibleIndices(400, 120)
        assertEquals(30, live.size)
        assertEquals(120, settled.size)
        assertTrue(settled.containsAll(live))
        assertEquals(0, live.first())
        assertEquals(399, live.last())
        assertTrue(markdownVisibleIndices(400, 150).containsAll(settled))
        assertEquals((0 until 16).toList(), markdownVisibleIndices(16, 30))
    }

    private val colors = CodeHighlighter.HighlightColors(
        keyword = Color.Red, string = Color.Green, comment = Color.Gray, number = Color.Blue,
        annotation = Color.Yellow, diffAdded = Color.Green, diffRemoved = Color.Red, diffHunk = Color.Blue,
    )

    @Test
    fun `lone surrogates are replaced and valid pairs survive`() {
        val valid = "ok 😀 tail"
        assertSame(valid, sanitizeMarkdownText(valid))

        val broken = "a\uD83Db\uDE00c"
        val clean = sanitizeMarkdownText(broken)
        assertEquals("a\uFFFD" + "b\uFFFD" + "c", clean)
        assertFalse(clean.any { it.isSurrogate() })
    }

    @Test
    fun `parseMarkdown sanitizes before parsing and caching input`() {
        val blocks = parseMarkdown("# T\uD83D\n\nbody\uDE00")
        val heading = blocks[0] as MarkdownBlock.Heading
        assertEquals("T\uFFFD", heading.text)
        assertEquals("body\uFFFD", (blocks[2] as MarkdownBlock.Paragraph).text)
    }

    @Test
    fun `incremental parser matches full parse on lone surrogate input`() {
        val parser = IncrementalMarkdownParser()
        val first = "前文\uD83D"
        assertEquals(parseMarkdown(first), parser.parse(first))
        val next = first + "\n\n后文"
        assertEquals(parseMarkdown(next), parser.parse(next))
    }

    @Test
    fun `table alignments parse from separator colons`() {
        val blocks = parseMarkdown("| L | C | R | N |\n|:---|:---:|---:|---|\n| 1 | 2 | 3 | 4 |")
        val table = blocks.single() as MarkdownBlock.Table
        assertEquals(
            listOf(TableAlignment.START, TableAlignment.CENTER, TableAlignment.END, TableAlignment.NONE),
            table.alignments,
        )
        assertEquals(listOf(listOf("1", "2", "3", "4")), table.rows)
    }

    @Test
    fun `table alignment defaults are padded to header width`() {
        val ok = parseMarkdown("| A | B |\n|---|\n| 1 | 2 |").single() as MarkdownBlock.Table
        assertEquals(listOf(TableAlignment.NONE, TableAlignment.NONE), ok.alignments)
    }

    @Test
    fun `table column widths scale to available width and clamp to bounds`() {
        assertEquals(24f, MarkdownTableLayout.clampColumnWidth(5f))
        assertEquals(640f, MarkdownTableLayout.clampColumnWidth(9000f))
        val scaled = MarkdownTableLayout.columnWidths(listOf(100f, 100f), 300f)
        assertEquals(listOf(150f, 150f), scaled)
        val overflow = MarkdownTableLayout.columnWidths(listOf(200f, 200f), 300f)
        assertEquals(listOf(200f, 200f), overflow)
    }

    @Test
    fun `table row paging keeps streaming and settled first screen equal then reveals 100 per page`() {
        assertEquals(30, MarkdownTableLayout.visibleRows(500, 0, streaming = true))
        assertEquals(30, MarkdownTableLayout.visibleRows(500, 0, streaming = false))
        assertEquals(130, MarkdownTableLayout.visibleRows(500, 100, streaming = false))
        assertEquals(130, MarkdownTableLayout.visibleRows(500, 100, streaming = true))
        assertEquals(370, MarkdownTableLayout.hiddenRows(500, 100, streaming = true))
        assertEquals(0, MarkdownTableLayout.hiddenRows(10, 0, streaming = true))
        assertEquals(
            MarkdownTableLayout.visibleRows(500, 0, streaming = true),
            MarkdownTableLayout.visibleRows(500, 0, streaming = false),
        )
    }

    @Test
    fun `settled frame keeps streamed block budget and history uses static cap`() {
        assertEquals(30, markdownTransitionBudget(isStreaming = true, streamedBudget = null))
        assertEquals(30, markdownTransitionBudget(isStreaming = false, streamedBudget = 30))
        assertEquals(120, markdownTransitionBudget(isStreaming = false, streamedBudget = 120))
        assertEquals(STATIC_BLOCK_CAP, markdownTransitionBudget(isStreaming = false, streamedBudget = null))
        assertEquals(30, markdownTransitionBudget(isStreaming = false, streamedBudget = 0))
        val live = markdownVisibleIndices(400, markdownTransitionBudget(true, null))
        val settled = markdownVisibleIndices(400, markdownTransitionBudget(false, 30))
        assertEquals(live, settled)
    }

    @Test
    fun `code block keeps user choice across streaming growth and done switch`() {
        // 默认：短代码展开，超过 30 行折叠
        assertTrue(codeBlockExpanded(0, 12))
        assertTrue(codeBlockExpanded(0, 30))
        assertFalse(codeBlockExpanded(0, 31))
        // 用户在流式中途展开后，续写变长与完成帧都保持展开
        assertTrue(codeBlockExpanded(1, 31))
        assertTrue(codeBlockExpanded(1, 800))
        // 用户手动折叠后，完成帧仍折叠
        assertFalse(codeBlockExpanded(2, 12))
        assertFalse(codeBlockExpanded(2, 31))
    }

    @Test
    fun `oversized code skips regex highlighting`() {
        val big = "val x = 1\n".repeat(400)
        assertFalse(CodeHighlighter.withinHighlightBudget(big, "kotlin"))
        val plain = CodeHighlighter.highlightCode(big, "kotlin", colors)
        assertEquals(big, plain.text)
        assertTrue(plain.spanStyles.isEmpty())

        val wide = "val x = 1;".repeat(2000)
        assertFalse(CodeHighlighter.withinHighlightBudget(wide, "kotlin"))

        val small = "val x = 1"
        assertTrue(CodeHighlighter.withinHighlightBudget(small, "kotlin"))
        val highlighted = CodeHighlighter.highlightCode(small, "kotlin", colors)
        assertEquals(small, highlighted.text)
        assertTrue(highlighted.spanStyles.isNotEmpty())
    }
}
