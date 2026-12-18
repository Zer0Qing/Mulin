package io.zer0.muse.workspace

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceSaveConflictCoordinatorTest {

    private class FakeConflictStorage : WorkspaceConflictStorage {
        data class StoredFile(
            val resourceId: String,
            val path: String,
            val versionToken: String,
            val bytes: ByteArray,
            val ownerAssistantId: String? = "assistant-a",
            val sourceDevice: String = "phone-local",
        )

        private val files = LinkedHashMap<String, StoredFile>()
        private var versionCounter = 0

        var writeCallCount: Int = 0
            private set

        var readOverride: ((String, String) -> WorkspaceReadProbe?)? = null
        var writeOverride: ((String, String, ByteArray) -> WorkspaceWriteProbe?)? = null
        var onAfterWrite: ((String, String) -> Unit)? = null

        fun putExternal(
            resourceId: String,
            path: String,
            content: String,
            ownerAssistantId: String? = "assistant-a",
            sourceDevice: String = "phone-local",
        ): WorkspaceFileSnapshot {
            val bytes = content.toByteArray(Charsets.UTF_8)
            val version = "v-${++versionCounter}"
            files[resourceId] = StoredFile(
                resourceId = resourceId,
                path = path,
                versionToken = version,
                bytes = bytes,
                ownerAssistantId = ownerAssistantId,
                sourceDevice = sourceDevice,
            )
            return WorkspaceFileSnapshot(
                resourceId = resourceId,
                path = path,
                versionToken = version,
                contentSha256 = computeWorkspaceSha256Hex(bytes),
                sizeBytes = bytes.size.toLong(),
                ownerAssistantId = ownerAssistantId,
                sourceDevice = sourceDevice,
            )
        }

        fun deleteExternal(resourceId: String) {
            files.remove(resourceId)
        }

        fun readRawText(resourceId: String): String? = files[resourceId]?.bytes?.toString(Charsets.UTF_8)

        override fun readCurrent(resourceId: String, path: String): WorkspaceReadProbe {
            readOverride?.invoke(resourceId, path)?.let { return it }
            val stored = files[resourceId] ?: return WorkspaceReadProbe.Missing(resourceId, path)
            val snapshot = WorkspaceFileSnapshot(
                resourceId = stored.resourceId,
                path = stored.path,
                versionToken = stored.versionToken,
                contentSha256 = computeWorkspaceSha256Hex(stored.bytes),
                sizeBytes = stored.bytes.size.toLong(),
                ownerAssistantId = stored.ownerAssistantId,
                sourceDevice = stored.sourceDevice,
            )
            return WorkspaceReadProbe.Present(snapshot, stored.bytes.copyOf())
        }

        override fun writeBytes(resourceId: String, path: String, content: ByteArray): WorkspaceWriteProbe {
            writeCallCount += 1
            writeOverride?.invoke(resourceId, path, content)?.let { return it }
            val existing = files[resourceId]
            val version = "v-${++versionCounter}"
            files[resourceId] = StoredFile(
                resourceId = resourceId,
                path = path,
                versionToken = version,
                bytes = content.copyOf(),
                ownerAssistantId = existing?.ownerAssistantId,
                sourceDevice = existing?.sourceDevice ?: "phone-local",
            )
            onAfterWrite?.invoke(resourceId, path)
            return WorkspaceWriteProbe.Written(versionToken = version, bytesWritten = content.size.toLong())
        }
    }

    @Test
    fun `preview snapshot commit verifies pre-check write and post-write read-back`() {
        val storage = FakeConflictStorage()
        storage.putExternal("res-1", "notes/plan.md", "line1\nline2\n")
        val coordinator = WorkspaceSaveConflictCoordinator(storage)

        val preview = coordinator.capturePreviewSnapshot(
            resourceId = "res-1",
            path = "notes/plan.md",
            ownerAssistantId = "assistant-main",
            sourceDevice = "pixel-9",
        )
        assertTrue(preview is PreviewSnapshotResult.Captured)
        val captured = preview as? PreviewSnapshotResult.Captured
            ?: error("expected captured snapshot")

        val updatedBytes = "line1\nline2-edited\nline3\n".toByteArray(Charsets.UTF_8)
        val outcome = coordinator.commitSave(captured.snapshot, updatedBytes)

        assertTrue(outcome is SaveCommitOutcome.Saved)
        val saved = outcome as? SaveCommitOutcome.Saved ?: error("expected saved outcome")
        assertEquals(computeWorkspaceSha256Hex(updatedBytes), saved.verifiedDigest)
        assertEquals("assistant-main", saved.resultingSnapshot.ownerAssistantId)
        assertEquals("pixel-9", saved.resultingSnapshot.sourceDevice)
        assertEquals(2, saved.diffSummary.addedLines)
        assertEquals(1, saved.diffSummary.removedLines)
        assertTrue(saved.diffSummary.unifiedText.contains("-line2"))
        assertTrue(saved.diffSummary.unifiedText.contains("+line2-edited"))
        assertTrue(coordinator.revisionManager.isAppEdited("res-1"))
    }

    @Test
    fun `external modification before commit returns Conflict with options and preserves external bytes`() {
        val storage = FakeConflictStorage()
        storage.putExternal("res-1", "notes/doc.txt", "original")
        val coordinator = WorkspaceSaveConflictCoordinator(storage)

        val preview = coordinator.capturePreviewSnapshot("res-1", "notes/doc.txt", "assistant-a", "phone")
        val expectedSnapshot = (preview as? PreviewSnapshotResult.Captured)?.snapshot
            ?: error("expected captured snapshot")

        // 第三方在预览后、提交前修改文件
        storage.putExternal("res-1", "notes/doc.txt", "external-newer-version", sourceDevice = "desktop-mac")

        val outcome = coordinator.commitSave(expectedSnapshot, "app-attempt".toByteArray(Charsets.UTF_8))

        assertTrue(outcome is SaveCommitOutcome.Conflict)
        val conflict = outcome as? SaveCommitOutcome.Conflict ?: error("expected conflict outcome")
        assertEquals(expectedSnapshot, conflict.expectedSnapshot)
        assertEquals(computeWorkspaceSha256Hex("external-newer-version".toByteArray()), conflict.actualSnapshot.contentSha256)
        assertEquals(
            listOf(
                ConflictResolutionOption.COMPARE,
                ConflictResolutionOption.SAVE_COPY,
                ConflictResolutionOption.CANCEL,
            ),
            conflict.options,
        )
        assertEquals(0, storage.writeCallCount)
        assertEquals("external-newer-version", storage.readRawText("res-1"))
    }

    @Test
    fun `external deletion before commit produces Conflict instead of silently recreating`() {
        val storage = FakeConflictStorage()
        storage.putExternal("res-del", "notes/gone.txt", "initial")
        val coordinator = WorkspaceSaveConflictCoordinator(storage)
        val expectedSnapshot = (
            coordinator.capturePreviewSnapshot("res-del", "notes/gone.txt", "assistant-a", "phone")
                as? PreviewSnapshotResult.Captured
            )?.snapshot ?: error("expected captured snapshot")

        storage.deleteExternal("res-del")

        val outcome = coordinator.commitSave(expectedSnapshot, "overwrite".toByteArray(Charsets.UTF_8))

        assertTrue(outcome is SaveCommitOutcome.Conflict)
        val conflict = outcome as? SaveCommitOutcome.Conflict ?: error("expected conflict outcome")
        assertFalse(conflict.actualSnapshot.exists)
        assertEquals(0, storage.writeCallCount)
    }

    @Test
    fun `saveConflictCopy writes copy without touching conflicted original`() {
        val storage = FakeConflictStorage()
        storage.putExternal("res-orig", "doc.md", "external-content")
        val coordinator = WorkspaceSaveConflictCoordinator(storage)

        val outcome = coordinator.saveConflictCopy(
            copyResourceId = "res-copy",
            copyPath = "doc (copy).md",
            newContent = "my-draft".toByteArray(Charsets.UTF_8),
            ownerAssistantId = "assistant-a",
            sourceDevice = "phone",
        )

        assertTrue(outcome is SaveCommitOutcome.Saved)
        assertEquals("external-content", storage.readRawText("res-orig"))
        assertEquals("my-draft", storage.readRawText("res-copy"))
    }

    @Test
    fun `unknown write status requires check-only and prevents blind retry`() {
        val storage = FakeConflictStorage()
        val expected = storage.putExternal("res-u", "report.txt", "v1")
        storage.writeOverride = { _, _, _ -> WorkspaceWriteProbe.Unknown("transport timeout") }
        val coordinator = WorkspaceSaveConflictCoordinator(storage)

        val outcome = coordinator.commitSave(expected, "v2".toByteArray(Charsets.UTF_8))

        assertTrue(outcome is SaveCommitOutcome.UnknownStatus)
        val unknown = outcome as? SaveCommitOutcome.UnknownStatus ?: error("expected unknown status")
        assertTrue(unknown.checkOnlyRequired)
        assertEquals(1, storage.writeCallCount)
        assertFalse(coordinator.revisionManager.isAppEdited("res-u"))

        // 只读核对绝不再次触发写入
        val checkUnchanged = coordinator.checkOnlyAfterUnknown(expected, "v2".toByteArray(Charsets.UTF_8))
        assertTrue(checkUnchanged is PostUnknownCheckResult.ConfirmedUnchanged)
        assertEquals(1, storage.writeCallCount)

        // 若远端其实已落盘，只读核对可明确识别为 ConfirmedApplied
        storage.putExternal("res-u", "report.txt", "v2")
        val checkApplied = coordinator.checkOnlyAfterUnknown(expected, "v2".toByteArray(Charsets.UTF_8))
        assertTrue(checkApplied is PostUnknownCheckResult.ConfirmedApplied)
        assertEquals(1, storage.writeCallCount)
    }

    @Test
    fun `post-write read-back digest mismatch returns UnknownStatus and skips revision recording`() {
        val storage = FakeConflictStorage()
        val expected = storage.putExternal("res-corrupt", "data.json", "{}")
        storage.onAfterWrite = { resId, path ->
            // 模拟底层写入被截断或被并发改写，导致写后回读摘要不符
            storage.putExternal(resId, path, "{\"corrupted\":true}")
        }
        val coordinator = WorkspaceSaveConflictCoordinator(storage)

        val outcome = coordinator.commitSave(expected, "{\"ok\":true}".toByteArray(Charsets.UTF_8))

        assertTrue(outcome is SaveCommitOutcome.UnknownStatus)
        assertTrue((outcome as? SaveCommitOutcome.UnknownStatus)?.checkOnlyRequired == true)
        assertFalse(coordinator.revisionManager.isAppEdited("res-corrupt"))
    }

    @Test
    fun `permission revoked and cancellation outcomes are reported exhaustively`() {
        val storage = FakeConflictStorage()
        val expected = storage.putExternal("res-p", "secret.txt", "v1")
        storage.readOverride = { _, _ -> WorkspaceReadProbe.PermissionRevoked("SAF grant revoked") }
        val revokedCoordinator = WorkspaceSaveConflictCoordinator(storage)

        assertTrue(revokedCoordinator.commitSave(expected, "v2".toByteArray()) is SaveCommitOutcome.PermissionRevoked)
        assertEquals(0, storage.writeCallCount)

        storage.readOverride = null
        val cancelledCoordinator = WorkspaceSaveConflictCoordinator(storage, isCancelled = { true })
        assertTrue(cancelledCoordinator.commitSave(expected, "v2".toByteArray()) is SaveCommitOutcome.Cancelled)
        assertEquals(0, storage.writeCallCount)
    }

    @Test
    fun `revision history only tracks app-edited files and requires confirmation after external edit or delete`() {
        val storage = FakeConflictStorage()
        storage.putExternal("res-ext", "external-only.txt", "never edited by app")
        val coordinator = WorkspaceSaveConflictCoordinator(storage)

        // 未经应用编辑的文件不允许查看恢复点或执行恢复
        assertFalse(coordinator.revisionManager.isAppEdited("res-ext"))
        assertTrue(coordinator.restoreRevision("res-ext", "rev-any") is RestoreRevisionOutcome.NotAppEdited)

        // 连续经应用编辑两次
        val snap0 = storage.putExternal("res-app", "memo.txt", "v0\nkeep", ownerAssistantId = "assistant-writer")
        val save1 = coordinator.commitSave(snap0, "v1\nkeep".toByteArray(Charsets.UTF_8)) as? SaveCommitOutcome.Saved
            ?: error("expected save1")
        val save2 = coordinator.commitSave(save1.resultingSnapshot, "v2\nkeep".toByteArray(Charsets.UTF_8)) as? SaveCommitOutcome.Saved
            ?: error("expected save2")

        val revisions = coordinator.revisionManager.revisionsFor("res-app")
        assertEquals(2, revisions.size)
        assertEquals(save1.revisionId, revisions[1].parentRevisionId)

        // 外部再修改文件后，尝试恢复到 save1 必须先要求确认
        storage.putExternal("res-app", "memo.txt", "external-v3\nkeep")
        val needConfirm = coordinator.restoreRevision("res-app", save1.revisionId, confirmedExternalOverwrite = false)
        assertTrue(needConfirm is RestoreRevisionOutcome.ConfirmationRequired)
        val confirmEdit = needConfirm as? RestoreRevisionOutcome.ConfirmationRequired ?: error("expected confirmation")
        assertFalse(confirmEdit.externallyDeleted)
        assertEquals("assistant-writer", confirmEdit.ownerAssistantId)
        assertTrue(confirmEdit.impactSummary.hasChanges)
        assertEquals("external-v3\nkeep", storage.readRawText("res-app"))

        // 显式确认后恢复成功并验证回读
        val restored = coordinator.restoreRevision("res-app", save1.revisionId, confirmedExternalOverwrite = true)
        assertTrue(restored is RestoreRevisionOutcome.Restored)
        assertEquals("v1\nkeep", storage.readRawText("res-app"))

        // 外部删除文件后，尝试恢复到 save2 同样必须先要求确认，确认后重建文件
        storage.deleteExternal("res-app")
        val deleteConfirm = coordinator.restoreRevision("res-app", save2.revisionId, confirmedExternalOverwrite = false)
        assertTrue(deleteConfirm is RestoreRevisionOutcome.ConfirmationRequired)
        assertTrue((deleteConfirm as? RestoreRevisionOutcome.ConfirmationRequired)?.externallyDeleted == true)

        val recreated = coordinator.restoreRevision("res-app", save2.revisionId, confirmedExternalOverwrite = true)
        assertTrue(recreated is RestoreRevisionOutcome.Restored)
        assertEquals("v2\nkeep", storage.readRawText("res-app"))
    }

    @Test
    fun `unified diff preserves missing snapshot warning when before text is absent`() {
        val diff = UnifiedLineDiff.compute(beforeText = null, afterText = "alpha\nbeta", path = "new.txt")
        assertEquals(2, diff.addedLines)
        assertEquals(0, diff.removedLines)
        assertNotNull(diff.snapshotMissingWarning)
    }

    @Test
    fun `session temp file materializer blocks cross-assistant access and revokes leases on session exit`() {
        val deletedPaths = mutableListOf<String>()
        val materializer = SessionTempFileMaterializer(
            deletePhysicalFile = { path ->
                deletedPaths.add(path)
                path != "/tmp/stuck.bin"
            },
        )

        val leaseA = materializer.materialize("assistant-a", "session-1", "res-1", "/tmp/a-1.txt")
        val leaseAStuck = materializer.materialize("assistant-a", "session-1", "res-2", "/tmp/stuck.bin")
        val leaseB = materializer.materialize("assistant-b", "session-9", "res-3", "/tmp/b-9.txt")

        // 本助手本会话允许访问
        assertTrue(materializer.openLease(leaseA.leaseId, "assistant-a", "session-1") is TempFileAccessResult.Granted)
        assertTrue(materializer.openByPath("/tmp/a-1.txt", "assistant-a", "session-1") is TempFileAccessResult.Granted)

        // 跨助手或跨会话均被阻断
        assertTrue(
            materializer.openLease(leaseA.leaseId, "assistant-b", "session-1")
                is TempFileAccessResult.DeniedCrossAssistant,
        )
        assertTrue(
            materializer.openByPath("/tmp/a-1.txt", "assistant-b", "session-9")
                is TempFileAccessResult.DeniedCrossAssistant,
        )
        assertTrue(
            materializer.openLease(leaseA.leaseId, "assistant-a", "session-2")
                is TempFileAccessResult.DeniedSessionMismatch,
        )

        // 退出 session-1 后释放并清理，同助手与其他助手都不可再打开
        val report = materializer.releaseSession("assistant-a", "session-1")
        assertEquals(listOf(leaseA.leaseId, leaseAStuck.leaseId), report.releasedLeaseIds)
        assertEquals(listOf("/tmp/stuck.bin"), report.failedCleanupPaths)
        assertEquals(listOf("/tmp/a-1.txt", "/tmp/stuck.bin"), deletedPaths)
        assertTrue(materializer.activeLeases("assistant-a", "session-1").isEmpty())
        assertTrue(materializer.openLease(leaseA.leaseId, "assistant-a", "session-1") is TempFileAccessResult.DeniedReleased)
        assertTrue(materializer.openByPath("/tmp/stuck.bin", "assistant-b", "session-9") is TempFileAccessResult.DeniedReleased)

        // 不影响其他助手的活动租约
        assertTrue(materializer.openLease(leaseB.leaseId, "assistant-b", "session-9") is TempFileAccessResult.Granted)
    }

    @Test
    fun `output receipt distinguishes DownloadStarted WriteVerified and PendingSave`() {
        val bytes = "exported report".toByteArray(Charsets.UTF_8)
        val expectedSha = computeWorkspaceSha256Hex(bytes)

        val download = FileOutputReceiptResolver.resolve(
            transferId = "tx-1",
            displayName = "report.pdf",
            event = FileOutputProviderEvent.DownloadInitiated(startedAtEpochMs = 1000L, sourceDevice = "web-browser"),
        )
        assertTrue(download is FileOutputReceipt.DownloadStarted)
        assertEquals(FileOutputSaveState.DOWNLOAD_IN_PROGRESS, download.saveState)
        assertFalse(download.isVerifiedSaved)

        val verified = FileOutputReceiptResolver.resolve(
            transferId = "tx-2",
            displayName = "report.pdf",
            event = FileOutputProviderEvent.WriteReadBackCompleted(
                targetUriOrPath = "content://docs/report.pdf",
                expectedSha256 = expectedSha,
                actualBytes = bytes,
                verifiedAtEpochMs = 2000L,
                sourceDevice = "android-saf",
            ),
        )
        assertTrue(verified is FileOutputReceipt.WriteVerified)
        assertEquals(FileOutputSaveState.SAVED_VERIFIED, verified.saveState)
        assertTrue(verified.isVerifiedSaved)
        assertEquals(expectedSha, (verified as? FileOutputReceipt.WriteVerified)?.verifiedSha256)

        val cancelled = FileOutputReceiptResolver.resolve(
            transferId = "tx-3",
            displayName = "report.pdf",
            event = FileOutputProviderEvent.ProviderCancelled(),
        )
        assertTrue(cancelled is FileOutputReceipt.PendingSave)
        assertEquals(FileOutputSaveState.PENDING_SAVE, cancelled.saveState)
        assertFalse(cancelled.isVerifiedSaved)
        assertEquals(PendingSaveReason.PROVIDER_CANCELLED, (cancelled as? FileOutputReceipt.PendingSave)?.reason)

        val unknown = FileOutputReceiptResolver.resolve(
            transferId = "tx-4",
            displayName = "report.pdf",
            event = FileOutputProviderEvent.ProviderUnknownResult(),
        )
        assertTrue(unknown is FileOutputReceipt.PendingSave)
        assertEquals(PendingSaveReason.PROVIDER_UNKNOWN_RESULT, (unknown as? FileOutputReceipt.PendingSave)?.reason)
        assertFalse(unknown.isVerifiedSaved)

        val mismatch = FileOutputReceiptResolver.resolve(
            transferId = "tx-5",
            displayName = "report.pdf",
            event = FileOutputProviderEvent.WriteReadBackCompleted(
                targetUriOrPath = "content://docs/report.pdf",
                expectedSha256 = expectedSha,
                actualBytes = "truncated".toByteArray(Charsets.UTF_8),
                verifiedAtEpochMs = 3000L,
                sourceDevice = "android-saf",
            ),
        )
        assertTrue(mismatch is FileOutputReceipt.PendingSave)
        assertEquals(PendingSaveReason.VERIFICATION_MISMATCH, (mismatch as? FileOutputReceipt.PendingSave)?.reason)
        assertFalse(mismatch.isVerifiedSaved)
        assertNull((verified as? FileOutputReceipt.PendingSave)?.reason)
        assertArrayEquals(bytes, "exported report".toByteArray(Charsets.UTF_8))
    }
}
