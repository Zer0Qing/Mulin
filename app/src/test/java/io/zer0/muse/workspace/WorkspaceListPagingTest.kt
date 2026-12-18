package io.zer0.muse.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目录变动后按资源标识续页与回到原文件（H62）。 */
class WorkspaceListPagingTest {
    private fun entries(prefix: String, range: IntRange) = range.map { index ->
        WorkspaceListContract.Entry(
            key = "main:$prefix-$index",
            line = "$prefix-$index | file | 10 | 0",
        )
    }

    @Test
    fun `cursor resumes at the same entry after fifty files are inserted between pages`() {
        val first = entries("f", 0 until 300)
        val page1 = WorkspaceListContract.page(first, maxEntries = 200)
        assertEquals(200, page1.shown)
        assertNotNull(page1.nextCursor)
        val cursor = requireNotNull(page1.nextCursor)
        assertEquals("main:f-200", cursor)

        // 两页之间插入五十个文件，旧下标全部后移
        val inserted = entries("new", 0 until 50)
        val changed = inserted + first

        val page2 = WorkspaceListContract.page(changed, cursor = cursor, maxEntries = 200)
        assertEquals(cursor, page2.entries.first().key)
        assertNull(page2.entries.firstOrNull { it.key in page1.entries.map { old -> old.key } })
        assertEquals(changed.size, page2.total)
        assertTrue("单页不能整库重排返回全部 ${page2.shown}", page2.shown <= 200)
        assertEquals(100, page2.shown)
    }

    @Test
    fun `anchor locates the target by resource key and pages around it`() {
        val base = entries("f", 0 until 300)
        val changed = entries("new", 0 until 50) + base
        val target = "main:f-250"

        val restored = WorkspaceListContract.page(changed, anchor = target, maxEntries = 200)
        val targetIndex = changed.indexOfFirst { it.key == target }
        assertEquals(targetIndex, restored.anchorIndex)
        assertTrue(restored.entries.any { it.key == target })
        assertTrue(restored.entries.size <= 200)

        val missing = WorkspaceListContract.page(changed, anchor = "main:gone", maxEntries = 20)
        assertNull(missing.anchorIndex)
        assertEquals("main:new-0", missing.entries.first().key)
    }

    @Test
    fun `renderPage keeps full small directories unchanged and hints cursor only when truncated`() {
        val small = entries("f", 0 until 3).map { it.line }
        assertEquals(small.joinToString("\n"), WorkspaceListContract.render(small).text)
        val smallPage = WorkspaceListContract.page(entries("f", 0 until 3), maxEntries = 200)
        assertEquals(small.joinToString("\n"), WorkspaceListContract.renderPage(smallPage).text)
        assertFalse(WorkspaceListContract.renderPage(smallPage).truncated)

        val big = WorkspaceListContract.page(entries("f", 0 until 450), maxEntries = 200)
        val rendered = WorkspaceListContract.renderPage(big, maxEntries = 200)
        assertTrue(rendered.truncated)
        assertTrue(rendered.text.contains("cursor=main:f-200"))
    }
}
