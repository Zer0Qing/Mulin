package io.zer0.muse.ui.screen

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.workspace.MountCapability
import io.zer0.muse.workspace.MountProvider
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalSearchSourcesTest {
    @Test
    fun favoritesMatchTheLocalizedGroupAndKeepTheOriginalFavoriteId() {
        val fixed = UIMessage(
            role = MessageRole.USER, content = "An earlier version", favorite = true, favoriteTag = "__group_code__",
        )
        val removed = fixed.copy(id = kotlin.uuid.Uuid.random(), favorite = false)
        val labels = mapOf("__group_code__" to "Coding notes")

        val hits = searchFavoriteEntries("coding", listOf(fixed, removed), labels)
        assertEquals(listOf(fixed.id.toString()), hits.map { it.id })
        assertEquals("Coding notes", hits.single().path)
        assertTrue(searchFavoriteEntries("__group_code__", listOf(fixed), labels).isEmpty())
    }

    @Test
    fun scheduledContentMatchesItsTaskIdAndKeepsSecretsOutOfThePreview() {
        val task = ScheduledTaskEntity("daily-review", "Planning", "Review milestones, token: regression123456")
        val hit = searchScheduledEntries("milestones", listOf(task)).single()
        assertEquals(task.id, hit.id)
        assertTrue(hit.preview.contains("milestones"))
        assertFalse(hit.preview.contains("regression123456"))
        assertTrue(searchScheduledEntries("regression123456", listOf(task)).isEmpty())
    }

    @Test
    fun workspaceSearchSkipsUnboundAndUnreadableMountsAndRejectsAReplacement() = runTest {
        val manager = mockk<WorkspaceManager>()
        val main = WorkspaceMount("main", "Workspace", MountProvider.LOCAL)
        val restricted = WorkspaceMount("private", "Private", MountProvider.SAF)
        val listOnly = WorkspaceMount("list-only", "List only", MountProvider.SAF, capabilities = setOf(MountCapability.LIST))
        val entry = WorkspaceManager.WorkspaceEntry("report.txt", "report.txt", false, 7L, 10L)
        coEvery { manager.mounts() } returns listOf(main, restricted, listOnly)
        coEvery { manager.sessionMountIds("session") } returns setOf("main", "list-only")
        coEvery { manager.listDir("main:/", setOf("main")) } returns WorkspaceManager.ListResult.Success(listOf(entry))

        val hit = searchWorkspaceFiles(manager, "session", "report").hits.single()
        assertEquals(entry, hit.entry)
        coVerify(exactly = 0) { manager.listDir("private:/", any()) }
        coVerify(exactly = 0) { manager.listDir("list-only:/", any()) }

        coEvery { manager.findMount("main") } returns main
        coEvery { manager.resolveExisting("report.txt", setOf("main", "list-only")) } returns "report.txt"
        assertTrue(manager.canOpenSearchFile(hit))
        coEvery { manager.listDir("main:/", setOf("main")) } returns
            WorkspaceManager.ListResult.Success(listOf(entry.copy(lastModified = 11L)))
        assertFalse(manager.canOpenSearchFile(hit))

        coEvery { manager.sessionMountIds("session") } returns emptySet()
        assertTrue(searchWorkspaceFiles(manager, "session", "report").hits.isEmpty())
        assertFalse(manager.canOpenSearchFile(hit))
    }
}
