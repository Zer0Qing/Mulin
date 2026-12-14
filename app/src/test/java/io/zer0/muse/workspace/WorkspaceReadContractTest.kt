package io.zer0.muse.workspace

import io.zer0.muse.tools.ToolTextFilePager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

/**
 * 文件读取的结果合同（对比清单 P2-01）。
 *
 * 要解决的是"读到的到底是哪一版、哪一段"：之前返回的正文看起来永远完整，
 * 同一份文件改过之后再读，模型也无从判断拿到的是不是旧内容。
 */
class WorkspaceReadContractTest {

    private fun meta(
        offset: Int = 0,
        returned: Int = 100,
        total: Int = WorkspaceReadContract.TOTAL_UNKNOWN,
        revision: String = "1200:1699999999",
    ) = WorkspaceReadContract.Meta(
        displayPath = "notes.md",
        revision = revision,
        offsetChars = offset,
        returnedChars = returned,
        totalChars = total,
    )

    @Test
    fun `the header carries path revision and range`() {
        val header = WorkspaceReadContract.header(meta(total = 500))

        assertEquals("--- notes.md | revision=1200:1699999999 | chars 0..100 of 500 ---", header)
    }

    @Test
    fun `an unknown total is omitted rather than printed as minus one`() {
        val header = WorkspaceReadContract.header(meta())

        assertTrue("不能出现 -1: $header", !header.contains("-1"))
        assertTrue("要保留范围: $header", header.contains("chars 0..100"))
        assertFalse("总数未知时不该说 of: $header", header.contains("of "))
    }

    @Test
    fun `a blank revision is left out`() {
        val header = WorkspaceReadContract.header(meta(revision = ""))

        assertFalse("没有版本信息就不要写 revision=: $header", header.contains("revision="))
    }

    @Test
    fun `a paged read reports its own window`() {
        val header = WorkspaceReadContract.header(meta(offset = 4000, returned = 2000, total = 12000))

        assertTrue("要能看出读的是第二段: $header", header.contains("chars 4000..6000 of 12000"))
    }

    @Test
    fun `render puts the header before the content`() {
        val rendered = WorkspaceReadContract.render(meta(total = 500), "正文")

        assertTrue(rendered.startsWith("--- notes.md"))
        assertTrue(rendered.endsWith("正文"))
        assertEquals(2, rendered.lines().size)
    }

    @Test
    fun `the unknown sentinel stays negative so it cannot collide with a real length`() {
        assertTrue(WorkspaceReadContract.TOTAL_UNKNOWN < 0)
        assertFalse(meta(total = 0).totalKnown.not())
    }

    @Test
    fun `file and streamed text use the same UTF-16 cursor and preserve line endings`() {
        val text = "甲😀\r\nB\n乙🧪Z"
        val file = Files.createTempFile("workspace-page", ".txt").toFile()
        try {
            file.writeText(text)
            var offset = 0
            val reconstruction = StringBuilder()
            do {
                val local = file.bufferedReader().use { ToolTextFilePager.readTextPage(it, offset, 2) }
                val streamed = ByteArrayInputStream(text.toByteArray()).bufferedReader().use {
                    ToolTextFilePager.readTextPage(it, offset, 2)
                }
                assertEquals(local, streamed)
                assertEquals(offset, local.offsetChars)
                assertFalse(local.content.endsWith('\r'))
                val result = WorkspaceReadContract.render(
                    meta(offset = offset, returned = local.content.length).copy(nextOffsetChars = local.nextOffsetChars),
                    local.content,
                )
                assertEquals(local.content, result.substringAfter('\n'))
                reconstruction.append(local.content)
                local.nextOffsetChars?.let { next ->
                    assertTrue(result.substringBefore('\n').contains("next_offset_chars=$next"))
                    assertEquals(offset + local.content.length, next)
                    assertTrue(next > offset)
                    offset = next
                }
            } while (local.nextOffsetChars != null)
            assertEquals(text, reconstruction.toString())
        } finally {
            Files.delete(file.toPath())
        }
    }

    @Test
    fun `one unit page and displaced offset never return a split supplementary character`() {
        val page = ToolTextFilePager.readTextPage("😀z".reader(), 1, 1)
        assertEquals("😀", page.content)
        assertEquals(0, page.offsetChars)
        assertEquals(2, page.nextOffsetChars)
        assertNull(ToolTextFilePager.readTextPage("😀".reader(), 0, 1).nextOffsetChars)
    }

    @Test
    fun `exact EOF and out of range pages have no continuation`() {
        val lastPage = ToolTextFilePager.readTextPage("abc\n".reader(), 2, 2)
        assertEquals("c\n", lastPage.content)
        assertNull(lastPage.nextOffsetChars)
        val pastEnd = ToolTextFilePager.readTextPage("abc\n".reader(), Int.MAX_VALUE, 2)
        assertEquals(4, pastEnd.offsetChars)
        assertEquals("", pastEnd.content)
        assertNull(pastEnd.nextOffsetChars)
        assertNull(ToolTextFilePager.readTextPage("".reader(), 0, 2).nextOffsetChars)
    }

    @Test
    fun `page budget keeps the exact cursor and full body inline`() {
        val path = "长路径/".repeat(50) + "fixture.txt"
        val inlineLimit = 4096
        val maxPage = requireNotNull(WorkspaceReadContract.inlinePageLength(path, 64 * 1024, inlineLimit))
        val page = ToolTextFilePager.readTextPage("文".repeat(inlineLimit).reader(), 0, maxPage)
        val result = WorkspaceReadContract.render(
            meta(returned = page.content.length).copy(displayPath = path, nextOffsetChars = page.nextOffsetChars),
            page.content,
        )
        assertTrue(result.length <= inlineLimit)
        assertEquals(page.nextOffsetChars, result.substringAfter('\n').length)
        assertNull(WorkspaceReadContract.inlinePageLength("x".repeat(inlineLimit), 10, inlineLimit))
    }
}
