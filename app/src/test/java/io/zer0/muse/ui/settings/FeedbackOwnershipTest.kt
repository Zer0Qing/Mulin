package io.zer0.muse.ui.settings

import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.channel.takeoverTailDistance
import io.zer0.muse.ui.channel.takeoverTailVisible
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable

class FeedbackOwnershipTest {
    @Test
    fun longTailIsAlignedWithoutIncludingTrailingCards() {
        assertEquals(550f, takeoverTailDistance(0, 950, 400), 0f)
        assertEquals(-600f, takeoverTailDistance(-900, 700, 400), 0f)
        assertTrue(takeoverTailVisible(-300, 700, 0, 400, following = true, moving = false))
        assertFalse(takeoverTailVisible(-900, 700, 0, 400, following = true, moving = false))
    }

    @Test
    fun restoredHostSeesSameRunAndPreparedInputClosesOnce() = runTest {
        val host = BackupOperations(this)
        val release = CompletableDeferred<Unit>()
        var submitted = 0
        var closed = 0
        val input = Closeable { closed++ }
        val id = host.start(BackupAction.IMPORT, prepared = input) {
            submitted++
            release.await()
            receipt = "done"
        }
        val operation = requireNotNull(host.active)
        assertEquals(id, operation.id)
        assertEquals(R.string.settings_backup_importing_data, operation.phase)
        assertNull(host.start(BackupAction.IMPORT, prepared = input) { submitted++ })
        assertNull(host.start(BackupAction.CLOUD_BACKUP, "other") { submitted++ })
        host.cancelCheck(operation.id)
        assertEquals(0, closed)
        assertSame(operation, host.active)
        release.complete(Unit)
        testScheduler.runCurrent()
        assertNull(host.active)
        assertSame(operation, host.lastLocal)
        assertEquals("done", operation.receipt)
        assertEquals(1, submitted)
        assertEquals(1, closed)
    }

    @Test
    fun rejectedPreflightNeverEntersTransferAndStaleCancelCannotStopAnotherTarget() = runTest {
        val host = BackupOperations(this)
        var writes = 0
        val check = CompletableDeferred<Boolean>()
        val id = requireNotNull(host.start(BackupAction.CLOUD_BACKUP, "A") {
            if (!check.await()) {
                receipt = "target changed"
                return@start
            }
            beginTransfer()
            writes++
        })
        assertEquals(R.string.motion_backup_check, host.active?.phase)
        check.complete(false)
        testScheduler.runCurrent()
        assertEquals(0, writes)
        assertEquals("A", host.lastCloud?.destination)
        assertEquals("target changed", host.lastCloud?.receipt)
        val finish = CompletableDeferred<Unit>()
        host.start(BackupAction.CLOUD_RESTORE, "B") {
            beginTransfer()
            finish.await()
            writes++
            receipt = "restored"
        }
        host.cancelCheck(id)
        assertEquals("A", host.lastCloud?.destination)
        assertEquals("B", host.active?.destination)
        assertEquals(R.string.settings_backup_restoring_cloud, host.active?.phase)
        finish.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, writes)
        assertEquals("B", host.lastCloud?.destination)
    }

    @Test
    fun cancellingVerificationClosesPreparedInputWithoutWriting() = runTest {
        val host = BackupOperations(this)
        val gate = CompletableDeferred<Unit>()
        var closed = false
        var submitted = false
        val id = requireNotNull(host.start(BackupAction.CLOUD_RESTORE, "A", Closeable { closed = true }) {
            gate.await()
            beginTransfer()
            submitted = true
        })
        host.cancelCheck(id)
        testScheduler.runCurrent()
        assertFalse(submitted)
        assertTrue(closed)
        assertNull(host.active)
        assertEquals(R.string.task_plan_status_cancelled, host.lastCloud?.terminalLabel)
    }

    @Test
    fun readbackRetryDoesNotRepeatRevocation() = runTest(Logger.mutedContext()) {
        val row = VerifiedSettingWrite(this)
        var writes = 0
        row.submit(false, write = { writes++ }) { error("read failure") }
        testScheduler.runCurrent()
        assertEquals(R.string.motion_setting_unknown, row.message)
        row.submit(true, write = { writes++ }) { false }
        testScheduler.runCurrent()
        assertEquals(1, writes)
        assertNull(row.message)
        row.submit(true, write = { error("write failure") }) { true }
        testScheduler.runCurrent()
        assertEquals(R.string.settings_fix_save_failed, row.message)
    }

    @Test
    fun cleanupFailureIsNotReportedAsAnUncommittedDelete() = runTest(Logger.mutedContext()) {
        var presence = ProviderPresence.SAME
        var calls = 0
        val result = removeProviderOnce({ presence }, null) {
            calls++
            presence = ProviderPresence.ABSENT
            error("cleanup")
        }
        assertEquals(R.string.motion_provider_cleanup, result)
        assertEquals(R.string.motion_provider_unknown, removeProviderOnce({ presence }, null) { calls++ })
        assertEquals(1, calls)
    }

    @Test
    fun revokeAndDeleteHaveSeparateOutcomes() = runTest(Logger.mutedContext()) {
        var revoked = 0
        val result = removeProviderOnce({ ProviderPresence.SAME }, { revoked++ }) { error("not committed") }
        assertEquals(R.string.motion_provider_revoked, result)
        assertEquals(1, revoked)
        assertEquals(
            R.string.provider_delete_failed,
            removeProviderOnce({ ProviderPresence.SAME }, null) { error("before commit") },
        )
    }

    @Test
    fun reenteredCloudPageObservesOnlyItsOwnVerifiedUpload() = runTest {
        val host = BackupOperations(this)
        val gate = CompletableDeferred<Unit>()
        val id = requireNotNull(host.start(BackupAction.CLOUD_BACKUP, "A") {
            beginTransfer()
            gate.await()
            host.uploadVerified(this.id)
        })
        val readVersion = { destination: String -> host.uploadVersion(destination) }
        assertNull(readVersion("A"))
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(id, readVersion("A"))
        assertNull(readVersion("B"))
        host.start(BackupAction.CLOUD_BACKUP, "B") {
            host.uploadVerified(id)
            host.uploadVerified(this.id)
        }
        assertNull(readVersion("B"))
        assertEquals(id, readVersion("A"))
        host.start(BackupAction.CLOUD_RESTORE, "A") {
            beginTransfer()
            host.uploadVerified(this.id)
        }
        assertEquals(id, readVersion("A"))
    }
}
