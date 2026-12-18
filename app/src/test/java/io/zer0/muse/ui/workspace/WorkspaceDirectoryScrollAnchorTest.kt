package io.zer0.muse.ui.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工作区目录刷新后按路径回到原文件，消失时就近落点，换目录不恢复（H62）。 */
class WorkspaceDirectoryScrollAnchorTest {
    private fun files(range: IntRange) = range.map { "f-$it.txt" }

    @Test
    fun `refresh restores the same path after fifty files are inserted before it`() {
        val before = files(0 until 200)
        val anchor = WorkspaceDirectoryScrollAnchor.capture("docs", before, visibleIndex = 120)
        assertNotNull(anchor)
        assertEquals("f-120.txt", anchor?.path)

        val inserted = files(1000 until 1050)
        val after = inserted + before
        val resolution = WorkspaceDirectoryScrollAnchor.resolve(anchor, "docs", after)

        assertNotNull(resolution)
        assertEquals("f-120.txt", resolution?.path)
        assertEquals(170, resolution?.index)
        assertTrue(resolution?.exact == true)
    }

    @Test
    fun `removed file falls back to the next neighbor and is marked inexact`() {
        val before = files(0 until 200)
        val anchor = WorkspaceDirectoryScrollAnchor.capture("docs", before, visibleIndex = 120)
        val after = (files(1000 until 1050) + before).filter { it != "f-120.txt" }

        val resolution = WorkspaceDirectoryScrollAnchor.resolve(anchor, "docs", after)

        assertNotNull(resolution)
        assertEquals("f-121.txt", resolution?.path)
        assertEquals(170, resolution?.index)
        assertFalse("消失后的就近恢复需要提示用户", resolution?.exact ?: true)
    }

    @Test
    fun `removed last file falls back to the previous neighbor`() {
        val before = listOf("a.txt", "b.txt", "c.txt")
        val anchor = WorkspaceDirectoryScrollAnchor.capture("docs", before, visibleIndex = 2)
        val after = listOf("new-a.txt", "new-b.txt", "a.txt", "b.txt")

        val resolution = WorkspaceDirectoryScrollAnchor.resolve(anchor, "docs", after)

        assertEquals("b.txt", resolution?.path)
        assertEquals(3, resolution?.index)
        assertEquals(false, resolution?.exact)
    }

    @Test
    fun `removed file without neighbors falls back to the old position clamped to the new list`() {
        val before = listOf("a.txt", "target.txt", "b.txt")
        val anchor = WorkspaceDirectoryScrollAnchor.capture("docs", before, visibleIndex = 1)
        val after = listOf("x.txt", "y.txt")

        val resolution = WorkspaceDirectoryScrollAnchor.resolve(anchor, "docs", after)

        assertEquals("y.txt", resolution?.path)
        assertEquals(1, resolution?.index)
        assertEquals(false, resolution?.exact)
    }

    @Test
    fun `switching directories never restores the previous directory anchor`() {
        val anchor = WorkspaceDirectoryScrollAnchor.capture("docs", files(0 until 10), visibleIndex = 3)

        assertNull(WorkspaceDirectoryScrollAnchor.resolve(anchor, "src", files(0 until 10)))
        assertNull(WorkspaceDirectoryScrollAnchor.resolve(null, "docs", files(0 until 10)))
        assertTrue(WorkspaceDirectoryScrollAnchor.resolve(anchor, "docs", emptyList()) == null)
    }

    @Test
    fun `capture ignores an out of range visible index`() {
        assertNull(WorkspaceDirectoryScrollAnchor.capture("docs", emptyList(), visibleIndex = 0))
        assertNull(WorkspaceDirectoryScrollAnchor.capture("docs", files(0 until 2), visibleIndex = -1))
        assertNull(WorkspaceDirectoryScrollAnchor.capture("docs", files(0 until 2), visibleIndex = 2))
    }
}
