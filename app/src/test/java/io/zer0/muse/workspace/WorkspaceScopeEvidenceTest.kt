package io.zer0.muse.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** H64/H83：文档绝对路径不跨设备打开；任务声明的目录在切目录/移除后失效。 */
class WorkspaceScopeEvidenceTest {
    private fun mount(id: String, label: String, removalPending: Boolean = false) = WorkspaceMount(
        id = id,
        label = label,
        provider = MountProvider.LOCAL,
        removalPending = removalPending,
    )

    @Test
    fun absoluteDocumentReferencesAreNeverWorkspacePaths() {
        assertTrue(WorkspaceReadContract.isAbsoluteDocumentReference("/Users/me/project/notes.md"))
        assertTrue(WorkspaceReadContract.isAbsoluteDocumentReference("C:\\Users\\me\\notes.md"))
        assertTrue(WorkspaceReadContract.isAbsoluteDocumentReference("\\\\server\\share\\a.txt"))
        assertTrue(WorkspaceReadContract.isAbsoluteDocumentReference("/sdcard/Download/a.pdf"))
        assertFalse(WorkspaceReadContract.isAbsoluteDocumentReference("notes/plan.md"))
        assertFalse(WorkspaceReadContract.isAbsoluteDocumentReference("work:/notes/plan.md"))
        assertFalse(WorkspaceReadContract.isAbsoluteDocumentReference("/notes.md"))
        assertFalse(WorkspaceReadContract.isAbsoluteDocumentReference(""))
        assertFalse(WorkspaceReadContract.isAbsoluteDocumentReference("/"))
    }

    @Test
    fun staleResourceScopeRejectsRemovedPendingAndRevokedMounts() {
        val mounts = listOf(mount("main", "Workspace"), mount("work", "Project", removalPending = true))
        assertNull(WorkspaceToolScope.staleResourceScope("main:/src", mounts, setOf("main", "work")))
        assertEquals("任务声明的目录正在移除", WorkspaceToolScope.staleResourceScope("work:/src", mounts, setOf("main", "work")))
        assertEquals("任务声明的目录已移除", WorkspaceToolScope.staleResourceScope("gone:/src", mounts, null))
        assertEquals(
            "当前会话已不再包含任务声明的目录",
            WorkspaceToolScope.staleResourceScope("main:/src", mounts, setOf("work")),
        )
        assertNull(WorkspaceToolScope.staleResourceScope("", mounts, emptySet()))
        assertEquals("任务声明的目录范围无效", WorkspaceToolScope.staleResourceScope("../outside", mounts, null))
    }
}
