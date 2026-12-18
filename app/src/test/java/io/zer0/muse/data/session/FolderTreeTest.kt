package io.zer0.muse.data.session

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderTreeTest {

    @Test
    fun flattensThreeLevelsInParentOrderAndKeepsOrphansAtRoot() {
        val root = FolderEntity(id = "root", name = "根", sortIndex = 0, createdAt = 1)
        val child = FolderEntity(id = "child", name = "子", sortIndex = 0, createdAt = 2, parentId = "root")
        val grandchild = FolderEntity(id = "grand", name = "孙", sortIndex = 0, createdAt = 3, parentId = "child")
        val orphan = FolderEntity(id = "orphan", name = "孤儿", sortIndex = 1, createdAt = 4, parentId = "missing")

        val items = flattenFolderTree(listOf(grandchild, orphan, child, root))

        assertEquals(listOf("root", "child", "grand", "orphan"), items.map { it.folder.id })
        assertEquals(listOf(0, 1, 2, 0), items.map { it.depth })
    }

    @Test
    fun cycleDoesNotLoopAndEveryFolderAppearsOnce() {
        val a = FolderEntity(id = "a", name = "A", parentId = "b")
        val b = FolderEntity(id = "b", name = "B", parentId = "a")

        val items = flattenFolderTree(listOf(a, b))

        assertEquals(setOf("a", "b"), items.map { it.folder.id }.toSet())
        assertEquals(items.size, items.map { it.folder.id }.distinct().size)
    }
}
