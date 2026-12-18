package io.zer0.muse.backup

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.stats.AutoBackupHelper
import io.zer0.muse.data.stats.AutoBackupState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** K08.04/K08.14：自动快照内容指纹去重、失败退避与高版本库降级/恢复拦截。 */
class AutoBackupDedupAndStartupGuardTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun sameLengthDamageChangesArchiveDigest() {
        val archive = folder.newFile("archive.zip").apply { writeText("first") }
        val expected = AutoBackupHelper.archiveDigest(archive)
        assertNotNull(expected)
        archive.writeText("other")
        assertFalse(expected == AutoBackupHelper.archiveDigest(archive))
    }

    @Test
    fun unreadableWalCannotAuthorizeReplacement() {
        val db = folder.newFile("muse.db").apply { writeText("unreadable") }
        val wal = folder.newFile("muse.db-wal").apply { writeText("pending") }
        assertThrows(IllegalStateException::class.java) { AutoBackupDatabaseRecovery.ensureLocalDatabaseSupported(db) }
        assertEquals("pending", wal.readText())
        assertEquals("unreadable", db.readText())
    }

    @Test
    fun `database fingerprint changes with content or wal and is unknown when unreadable`() {
        val muse = folder.newFile("muse.db").apply { writeText("one") }
        val memory = folder.newFile("memory.db").apply { writeText("memory") }
        val facts = folder.newFile("facts.db").apply { writeText("facts") }
        val first = AutoBackupHelper.databaseFingerprint(listOf(muse, memory, facts))
        assertNotNull(first)
        assertEquals(first, AutoBackupHelper.databaseFingerprint(listOf(muse, memory, facts)))

        memory.writeText("memory changed")
        val second = AutoBackupHelper.databaseFingerprint(listOf(muse, memory, facts))
        assertNotNull(second)
        assertFalse("内容变化必须改变指纹", first == second)

        File("${muse.path}-wal").writeText("wal-frame")
        val third = AutoBackupHelper.databaseFingerprint(listOf(muse, memory, facts))
        assertNotNull(third)
        assertFalse("WAL 变化必须改变指纹", second == third)

        assertNull("文件缺失时有效性不明", AutoBackupHelper.databaseFingerprint(listOf(muse, File(folder.root, "missing.db"))))
        assertNull(AutoBackupHelper.databaseFingerprint(emptyList()))
    }

    @Test
    fun `unchanged fingerprint skips only when both sides are known`() {
        assertTrue(AutoBackupHelper.shouldSkipUnchanged("abc", "abc"))
        assertFalse(AutoBackupHelper.shouldSkipUnchanged("abc", "def"))
        assertFalse(AutoBackupHelper.shouldSkipUnchanged(null, "abc"))
        assertFalse(AutoBackupHelper.shouldSkipUnchanged("abc", null))
        assertFalse(AutoBackupHelper.shouldSkipUnchanged("", ""))

        assertNull(AutoBackupHelper.combinedFingerprint(null, "{}"))
        assertNull(AutoBackupHelper.combinedFingerprint("abc", null))
        val combined = AutoBackupHelper.combinedFingerprint("abc", "{}")
        assertNotNull(combined)
        assertFalse(combined == AutoBackupHelper.combinedFingerprint("abc", "{\"k\":\"v\"}"))
    }

    @Test
    fun `failure backoff grows from one hour and caps at a day`() {
        assertEquals(0L, AutoBackupHelper.failureBackoffMillis(0))
        assertEquals(60L * 60L * 1000L, AutoBackupHelper.failureBackoffMillis(1))
        assertEquals(2L * 60L * 60L * 1000L, AutoBackupHelper.failureBackoffMillis(2))
        assertEquals(AutoBackupHelper.FAILURE_BACKOFF_MAX_MS, AutoBackupHelper.failureBackoffMillis(20))

        val failedAt = 10_000L
        val state = AutoBackupState(
            consecutiveFailures = 1,
            nextAttemptAt = failedAt + AutoBackupHelper.failureBackoffMillis(1),
        )
        assertTrue(AutoBackupHelper.shouldDeferForBackoff(failedAt + 1L, state))
        assertFalse(AutoBackupHelper.shouldDeferForBackoff(state.nextAttemptAt, state))
        assertFalse("无失败记录时不退避", AutoBackupHelper.shouldDeferForBackoff(failedAt, AutoBackupState()))
    }

    @Test
    fun `backup state round trips and rejects corrupt content`() {
        val state = AutoBackupState(
            lastSuccessFingerprint = "abc",
            lastSuccessPath = "backups/muse_backup_1.zip",
            lastSuccessSize = 42L,
            consecutiveFailures = 2,
            lastFailureAt = 100L,
            nextAttemptAt = 200L,
        )
        val encoded = AutoBackupHelper.encodeAutoBackupState(state)
        assertEquals(state, AutoBackupHelper.decodeAutoBackupState(encoded))
        assertNull("状态损坏按未知处理", AutoBackupHelper.decodeAutoBackupState("not-json"))
    }

    @Test
    fun `startup guard blocks only databases newer than supported and never touches files`() {
        val dir = folder.newFolder("db")
        val supported = AutoBackupDatabaseRecovery.supportedDatabaseVersions()
        val tooNew = supported.getValue("muse.db") + 1
        val muse = File(dir, "muse.db").apply { writeBytes(sqliteHeader(tooNew)) }
        File(dir, "memory.db").apply { writeBytes(sqliteHeader(supported.getValue("memory.db"))) }
        File(dir, "facts.db").apply { writeText("not a database") }
        val context = mockk<Context>()
        every { context.getDatabasePath(any()) } answers { File(dir, firstArg<String>()) }

        val failure = assertThrows(BackupService.LocalDatabaseVersionTooNewException::class.java) {
            AutoBackupDatabaseRecovery.verifyStartupDatabaseVersions(context)
        }
        assertEquals("muse.db", failure.message.orEmpty().substringBefore(" "))
        val asBase: IllegalStateException = failure
        assertTrue(asBase is BackupService.SnapshotVersionTooNewException)
        assertTrue("拦截不得改动高版本库", muse.readBytes().contentEquals(sqliteHeader(tooNew)))

        muse.writeBytes(sqliteHeader(supported.getValue("muse.db")))
        AutoBackupDatabaseRecovery.verifyStartupDatabaseVersions(context)
        assertTrue(muse.readBytes().contentEquals(sqliteHeader(supported.getValue("muse.db"))))
    }

    @Test
    fun `pending recovery refuses to overwrite a newer local database`() {
        val databases = folder.newFolder("databases")
        val appFiles = folder.newFolder("files")
        val supported = AutoBackupDatabaseRecovery.supportedDatabaseVersions()
        val tooNew = supported.getValue("muse.db") + 1
        val main = File(databases, "muse.db").apply { writeBytes(sqliteHeader(tooNew)) }
        val settings = File(appFiles, "datastore/muse_settings.preferences_pb")
        settings.parentFile?.mkdirs()
        settings.writeText("old settings")
        val recovery = File(appFiles, "auto_restore_recovery_test")
        AutoBackupDatabaseRecovery.captureDurable(listOf(main), recovery, settings)
        val context = mockk<Context>()
        every { context.filesDir } returns appFiles
        every { context.getDatabasePath(any()) } answers { File(databases, firstArg<String>()) }

        assertThrows(BackupService.LocalDatabaseVersionTooNewException::class.java) {
            AutoBackupDatabaseRecovery.recoverPending(context)
        }
        assertTrue("高版本库保持不变", main.readBytes().contentEquals(sqliteHeader(tooNew)))
        assertTrue("恢复副本保留", recovery.exists())
        assertEquals("old settings", settings.readText())
    }

    @Test
    fun `restore and startup checks are wired before any file replacement`() {
        val service = source("src/main/java/io/zer0/muse/backup/BackupService.kt", "app/src/main/java/io/zer0/muse/backup/BackupService.kt")
        val restore = service.substringAfter("private suspend fun restoreAutoBackupLocked")
            .substringBefore("private fun extractAutoBackupBundle")
        val guard = restore.indexOf("ensureLocalDatabaseSupported")
        val replace = restore.indexOf("AutoBackupDatabaseRecovery.replace")
        assertTrue(guard in 0 until replace)

        val recovery = source(
            "src/main/java/io/zer0/muse/backup/AutoBackupDatabaseRecovery.kt",
            "app/src/main/java/io/zer0/muse/backup/AutoBackupDatabaseRecovery.kt",
        )
        val pending = recovery.substringAfter("fun recoverPending").substringBefore("internal fun retire")
        assertTrue(pending.contains("ensureLocalDatabaseSupported"))

        val helper = source(
            "src/main/java/io/zer0/muse/data/stats/AutoBackupHelper.kt",
            "app/src/main/java/io/zer0/muse/data/stats/AutoBackupHelper.kt",
        )
        val body = helper.substringAfter("private suspend fun writeSnapshot()")
            .substringBefore("private suspend fun writeSettingsSnapshot")
        val skip = body.indexOf("shouldSkipUnchanged(")
        val backoff = body.indexOf("shouldDeferForBackoff(")
        val staging = body.indexOf("auto_backup_staging_")
        assertTrue(skip in 0 until staging)
        assertTrue(backoff in 0 until staging)
        assertTrue(body.contains("lastSnapshotUsable("))

        val app = source("src/main/java/io/zer0/muse/MuseApp.kt", "app/src/main/java/io/zer0/muse/MuseApp.kt")
        val check = app.indexOf("verifyStartupDatabaseVersions")
        val recover = app.indexOf("recoverPending")
        assertTrue(check in 0 until recover)
        assertTrue(app.contains("LocalDatabaseVersionTooNewException"))
    }

    private fun source(vararg candidates: String): String =
        candidates.map { File(it).toPath() }.firstOrNull(Files::exists)?.let { Files.newBufferedReader(it).use { reader -> reader.readText() } }
            ?: error("source not found: ${candidates.first()}")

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
