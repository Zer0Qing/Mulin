package io.zer0.muse.backup

import io.zer0.muse.data.stats.AutoBackupHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class SnapshotSpaceAndVersionPTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `snapshot space requirement doubles databases plus fixed reserve`() {
        val reserve = AutoBackupHelper.SNAPSHOT_SPACE_RESERVE_BYTES
        assertEquals(reserve, AutoBackupHelper.snapshotSpaceRequirement(0L))
        assertEquals(reserve, AutoBackupHelper.snapshotSpaceRequirement(-10L))
        assertEquals(2L * 1024L + reserve, AutoBackupHelper.snapshotSpaceRequirement(1024L))
        assertEquals(Long.MAX_VALUE, AutoBackupHelper.snapshotSpaceRequirement(Long.MAX_VALUE))
    }

    @Test
    fun `space check requires both backup and staging directories to fit the requirement`() {
        val required = AutoBackupHelper.snapshotSpaceRequirement(1024L)
        assertTrue(AutoBackupHelper.hasSnapshotSpace(required, required, required))
        assertFalse(AutoBackupHelper.hasSnapshotSpace(required, required - 1L, required))
        assertFalse(AutoBackupHelper.hasSnapshotSpace(required, required, required - 1L))
        assertFalse(AutoBackupHelper.hasSnapshotSpace(required, 0L, 0L))
    }

    @Test
    fun `snapshot database classification separates too new from corrupt and unsupported`() {
        assertEquals(
            BackupService.Companion.SnapshotIntegrity.TOO_NEW,
            BackupService.classifySnapshotDatabase(999, 162, integrityOk = false),
        )
        assertEquals(
            BackupService.Companion.SnapshotIntegrity.TOO_NEW,
            BackupService.classifySnapshotDatabase(163, 162, integrityOk = true),
        )
        assertEquals(
            BackupService.Companion.SnapshotIntegrity.UNSUPPORTED_VERSION,
            BackupService.classifySnapshotDatabase(0, 162, integrityOk = true),
        )
        assertEquals(
            BackupService.Companion.SnapshotIntegrity.CORRUPT,
            BackupService.classifySnapshotDatabase(162, 162, integrityOk = false),
        )
        assertEquals(
            BackupService.Companion.SnapshotIntegrity.VALID,
            BackupService.classifySnapshotDatabase(162, 162, integrityOk = true),
        )
    }

    @Test
    fun `snapshot header user version is read before opening the database`() {
        val tooNew = folder.newFile("muse-999.db")
        tooNew.writeBytes(sqliteHeader(userVersion = 999))
        assertEquals(999, BackupService.readSnapshotUserVersion(tooNew))

        val current = folder.newFile("muse-162.db")
        current.writeBytes(sqliteHeader(userVersion = 162))
        assertEquals(162, BackupService.readSnapshotUserVersion(current))

        val garbage = folder.newFile("garbage.db").apply { writeText("not a database".repeat(20)) }
        assertNull(BackupService.readSnapshotUserVersion(garbage))

        val short = folder.newFile("short.db").apply { writeBytes(sqliteHeader(userVersion = 999).copyOf(32)) }
        assertNull(BackupService.readSnapshotUserVersion(short))
    }

    @Test
    fun `version exceptions keep distinct types and message keywords`() {
        val tooNew = BackupService.SnapshotVersionTooNewException("muse.db")
        val unsupported = BackupService.SnapshotVersionUnsupportedException("muse.db")
        val corrupt = BackupService.SnapshotCorruptException("muse.db")
        val base: IllegalStateException = tooNew
        assertEquals("muse.db", base.message.orEmpty().substringBefore(" "))
        assertTrue(tooNew.message.orEmpty().contains("version"))
        assertTrue(tooNew.message.orEmpty().contains("too new"))
        assertTrue(unsupported.message.orEmpty().contains("version"))
        assertTrue(corrupt.message.orEmpty().contains("corrupt"))
        assertFalse(tooNew.message == corrupt.message)
    }

    @Test
    fun `automatic backup checks space before staging and keeps the existing snapshot`() {
        val source = listOf(
            Path.of("src/main/java/io/zer0/muse/data/stats/AutoBackupHelper.kt"),
            Path.of("app/src/main/java/io/zer0/muse/data/stats/AutoBackupHelper.kt"),
        ).firstOrNull(Files::exists)?.let { Files.newBufferedReader(it).use { r -> r.readText() } }
            ?: error("AutoBackupHelper.kt not found")
        val body = source.substringAfter("private suspend fun writeSnapshot()")
            .substringBefore("private suspend fun writeSettingsSnapshot")
        val spaceCheck = body.indexOf("hasSnapshotSpace(")
        val staging = body.indexOf("auto_backup_staging_")
        val vacuum = body.indexOf("vacuumInto(")
        assertTrue(spaceCheck in 0 until staging)
        assertTrue(spaceCheck in 0 until vacuum)
        // 空间不足走失败分支，不触碰已有快照。
        val insufficient = body.substringAfter("insufficient storage space").substringBefore("return@withContext false")
        assertFalse(insufficient.contains("delete"))

        val service = listOf(
            Path.of("src/main/java/io/zer0/muse/backup/BackupService.kt"),
            Path.of("app/src/main/java/io/zer0/muse/backup/BackupService.kt"),
        ).firstOrNull(Files::exists)?.let { Files.newBufferedReader(it).use { r -> r.readText() } }
            ?: error("BackupService.kt not found")
        val restore = service.substringAfter("private suspend fun restoreAutoBackupLocked")
            .substringBefore("private fun extractAutoBackupBundle")
        assertTrue(restore.contains("SnapshotVersionTooNewException"))
        assertTrue(restore.contains("SnapshotCorruptException"))
        assertTrue(restore.indexOf("SnapshotVersionTooNewException") in 0 until restore.indexOf("AutoBackupDatabaseRecovery.replace"))
    }

    private fun sqliteHeader(userVersion: Int): ByteArray {
        val header = ByteArray(100)
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 0)
        header[60] = ((userVersion ushr 24) and 0xFF).toByte()
        header[61] = ((userVersion ushr 16) and 0xFF).toByte()
        header[62] = ((userVersion ushr 8) and 0xFF).toByte()
        header[63] = (userVersion and 0xFF).toByte()
        return header
    }
}
