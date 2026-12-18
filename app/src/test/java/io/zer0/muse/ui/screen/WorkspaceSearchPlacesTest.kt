package io.zer0.muse.ui.screen

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.workspace.MountProvider
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** H63：没搜到的来源（未授权/正在移除/部分失败）单独标出，已搜到的结果仍保留。 */
class WorkspaceSearchPlacesTest {
    @Test
    fun unsearchedMountsAreReportedWhilePartialResultsStayUsable() = runTest {
        val manager = mockk<WorkspaceManager>()
        val main = WorkspaceMount("main", "Workspace", MountProvider.LOCAL)
        val revoked = WorkspaceMount("other", "Other device", MountProvider.SAF)
        val removing = WorkspaceMount("old", "Old folder", MountProvider.LOCAL, removalPending = true)
        val entry = WorkspaceManager.WorkspaceEntry("report.txt", "report.txt", false, 7L, 10L)
        coEvery { manager.mounts() } returns listOf(main, revoked, removing)
        coEvery { manager.sessionMountIds("session") } returns setOf("main", "old")
        coEvery { manager.listDir("main:/", setOf("main")) } returns WorkspaceManager.ListResult.Success(listOf(entry))

        val results = searchWorkspaceFiles(manager, "session", "report")
        assertEquals(listOf("report.txt"), results.hits.map { it.id })
        val states = results.places.associate { it.mountId to it.state }
        assertEquals(WorkspaceSearchPlaceState.SEARCHED, states["main"])
        assertEquals(WorkspaceSearchPlaceState.NOT_AUTHORIZED, states["other"])
        assertEquals(WorkspaceSearchPlaceState.REMOVAL_PENDING, states["old"])
        assertTrue(results.places.first { it.mountId == "main" }.hitCount == 1)
    }

    @Test
    fun failedMountIsPartialAndDoesNotDropHitsFromOtherMounts() = runTest {
        val manager = mockk<WorkspaceManager>()
        val main = WorkspaceMount("main", "Workspace", MountProvider.LOCAL)
        val nas = WorkspaceMount("nas", "NAS", MountProvider.SAF)
        val entry = WorkspaceManager.WorkspaceEntry("report.txt", "report.txt", false, 7L, 10L)
        coEvery { manager.mounts() } returns listOf(main, nas)
        coEvery { manager.sessionMountIds(null) } returns null
        coEvery { manager.listDir("main:/", setOf("main", "nas")) } returns WorkspaceManager.ListResult.Success(listOf(entry))
        coEvery { manager.listDir("nas:/", setOf("main", "nas")) } returns WorkspaceManager.ListResult.Error("denied")

        val results = searchWorkspaceFiles(manager, null, "report")
        assertEquals(listOf("report.txt"), results.hits.map { it.id })
        assertEquals(WorkspaceSearchPlaceState.SEARCHED, results.places.first { it.mountId == "main" }.state)
        assertEquals(WorkspaceSearchPlaceState.PARTIAL, results.places.first { it.mountId == "nas" }.state)
        assertTrue(results.partial)
    }

    @Test
    fun mountWithDirectoriesLeftUnsearchedIsPartialNotSearched() = runTest {
        val manager = mockk<WorkspaceManager>()
        val big = WorkspaceMount("big", "Big", MountProvider.LOCAL)
        coEvery { manager.mounts() } returns listOf(big)
        coEvery { manager.sessionMountIds(null) } returns null
        val dirs = (0 until 121).map { i ->
            WorkspaceManager.WorkspaceEntry(
                name = "d$i",
                relativePath = "big:/d$i",
                isDirectory = true,
                size = 0L,
                lastModified = 0L,
                mountId = "big",
                mountRelativePath = "d$i",
            )
        }
        coEvery { manager.listDir(any(), any()) } answers {
            if (firstArg<String>() == "big:/") WorkspaceManager.ListResult.Success(dirs)
            else WorkspaceManager.ListResult.Success(emptyList())
        }

        val results = searchWorkspaceFiles(manager, null, "report")
        assertEquals(WorkspaceSearchPlaceState.PARTIAL, results.places.first { it.mountId == "big" }.state)
        assertTrue(results.partial)
    }
}
