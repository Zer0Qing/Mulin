package io.zer0.muse.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageMaintenanceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun cleanupMeasuresNestedFilesAndKeepsDraftsAndRecentShares() {
        val directory = temp.newFolder("export", "nested")
        val old = directory.resolve("old").apply { writeText("old") }
        val blocked = directory.resolve("held").apply { writeText("held") }
        val recent = directory.resolve("recent").apply { writeText("recent") }
        val draft = temp.newFolder("draft").resolve("draft").apply { writeText("draft") }
        val now = System.currentTimeMillis()
        listOf(old, blocked, draft).forEach { assertTrue(it.setLastModified(now - 2L * 86_400_000)) }
        assertEquals(7L, StorageMaintenance.inspect(temp.root, now = now).bytes)
        val result = StorageMaintenance.inspect(temp.root, clear = true, now = now) { it != blocked && it.delete() }
        assertEquals(1, result.failures)
        assertEquals(4L, result.bytes)
        assertEquals(result.bytes, StorageMaintenance.inspect(temp.root, now = now).bytes)
        assertFalse(old.exists())
        assertTrue(recent.exists())
        assertTrue(draft.exists())
        assertEquals(0L, StorageMaintenance.inspect(temp.root, clear = true, now = now).bytes)
    }

    @Test
    fun emptySubdirectoriesCanBeRemovedWithoutTouchingTheRoot() {
        val nested = temp.newFolder("html_preview", "empty")
        StorageMaintenance.inspect(temp.root, clear = true)
        assertFalse(nested.exists())
        assertTrue(nested.parentFile.isDirectory)
    }

    @Test
    fun usageIncludesCompanionsAndShardsButExcludesArchives() {
        listOf("muse.db", "muse.db-wal", "muse.db-shm", "facts_other.db", "memory.db", "old.db.bak").forEach {
            temp.newFile(it).writeText("a")
        }
        assertEquals(5L, StorageMaintenance.databaseBytes(temp.root))
    }
}
