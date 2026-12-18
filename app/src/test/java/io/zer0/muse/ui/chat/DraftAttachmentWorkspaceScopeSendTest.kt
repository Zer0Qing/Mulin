package io.zer0.muse.ui.chat

import io.zer0.muse.workspace.MountCapability
import io.zer0.muse.workspace.MountProvider
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * H83 + H13：发送前核对附件所在目录是否仍属于当前会话；切目录/撤权/原件失效时保留草稿并拦住发送。
 */
class DraftAttachmentWorkspaceScopeSendTest {
    private fun mount(
        id: String,
        removalPending: Boolean = false,
        capabilities: Set<MountCapability> = WorkspaceMount.DEFAULT_CAPABILITIES,
    ) = WorkspaceMount(id = id, label = id, provider = MountProvider.LOCAL, capabilities = capabilities, removalPending = removalPending)

    private val mounts = listOf(mount("main"), mount("work"))

    private fun probe(scopeCurrent: Boolean, local: Boolean = true) = DraftAttachmentProbe(
        localOriginalReadable = local,
        remoteOriginalConfigured = false,
        computerOnline = local,
        readAuthorized = true,
        previewCached = false,
        workspaceScopeCurrent = scopeCurrent,
    )

    @Test
    fun switchedDirectoryStopsSendingEvenWhenTheLocalCopyStillReads() {
        val state = draftAttachmentAvailability(probe(scopeCurrent = false, local = true))
        assertEquals(DraftAttachmentOrigin.INVALID, state.origin)
        assertEquals(DraftAttachmentRecoveryAction.RESTORE_WORKSPACE_SCOPE, state.action)
        assertFalse(state.originalUsable)

        val cachedPreview = draftAttachmentAvailability(probe(scopeCurrent = false, local = false).copy(previewCached = true))
        assertEquals(DraftAttachmentOrigin.PREVIEW_ONLY, cachedPreview.origin)
        assertEquals(DraftAttachmentRecoveryAction.RESTORE_WORKSPACE_SCOPE, cachedPreview.action)
        assertFalse(cachedPreview.originalUsable)
    }

    @Test
    fun scopeCheckFollowsMountRemovalSessionScopeAndPathValidity() {
        assertTrue(draftAttachmentWorkspaceScopeCurrent("attachments/a.txt", mounts, setOf("main")))
        assertTrue(draftAttachmentWorkspaceScopeCurrent("work:/src/a.kt", mounts, setOf("work")))
        assertTrue(draftAttachmentWorkspaceScopeCurrent("work:/src/a.kt", mounts, null))
        assertFalse(draftAttachmentWorkspaceScopeCurrent("work:/src/a.kt", mounts, setOf("main")))
        assertFalse(draftAttachmentWorkspaceScopeCurrent("attachments/a.txt", listOf(mount("main", removalPending = true)), setOf("main")))
        assertFalse(draftAttachmentWorkspaceScopeCurrent("attachments/a.txt", listOf(mount("main", capabilities = emptySet())), setOf("main")))
        assertTrue(draftAttachmentWorkspaceScopeCurrent("attachments/a.txt", listOf(mount("main", capabilities = WorkspaceMount.READ_ONLY_CAPABILITIES)), setOf("main")))
        assertFalse(draftAttachmentWorkspaceScopeCurrent("gone:/a.txt", mounts, setOf("main")))
        assertFalse(draftAttachmentWorkspaceScopeCurrent("attachments/../secret.txt", mounts, setOf("main")))
        assertFalse(draftAttachmentWorkspaceScopeCurrent("", mounts, null))
    }

    @Test
    fun changingTheSessionDirectoryAdvancesTheScopeRevisionCheckedBeforeSend() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir"), "mulin-finish-d-" + System.nanoTime())
        dir.mkdirs()
        try {
            val store = WorkspaceSessionBindingStore(File(dir, "workspace_session_mounts.json"))
            assertTrue(store.replaceScope("session", setOf("main")))
            assertEquals(setOf("main"), store.sessionDirectory("session").allowed)
            val scopeRevision = WorkspaceSessionBindingStore.scopeChanges.value
            // 切目录（改会话范围）必须让版本前进，发送前核对才能发现范围已变。
            assertTrue(store.replaceScope("session", setOf("work")))
            assertNotEquals(scopeRevision, WorkspaceSessionBindingStore.scopeChanges.value)
            assertEquals(setOf("work"), store.sessionDirectory("session").allowed)
            // 撤销目录范围：版本再次前进，范围回到未限定。
            val beforeClear = WorkspaceSessionBindingStore.scopeChanges.value
            assertTrue(store.clear("session"))
            assertNotEquals(beforeClear, WorkspaceSessionBindingStore.scopeChanges.value)
            assertNull(store.sessionDirectory("session").allowed)
        } finally {
            dir.deleteRecursively()
        }
    }
}
