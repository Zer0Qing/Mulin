package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.muse.data.session.SessionEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.StringReader

class PortableBackupRecordsTest {
    private val record = buildJsonObject {
        put("type", "session")
        put("data", AppJson.encodeToJsonElement(SessionEntity.serializer(), SessionEntity("fixture", "Test", 1, 1)))
    }.toString()

    @Test
    fun rejectsUnknownVersionsAndMissingRequiredCounts() {
        assertThrows(IllegalStateException::class.java) { readPortableManifest(decodeBackupRecord(meta(99))) }
        assertThrows(IllegalArgumentException::class.java) {
            readPortableManifest(decodeBackupRecord(meta(PORTABLE_BACKUP_VERSION, omit = "messages")))
        }
        assertEquals(1, readPortableManifest(decodeBackupRecord(meta(4))).counts["sessions"])
    }

    @Test
    fun rejectsMalformedEntityEvenWhenLegacyCountsMatch() {
        val parent = File(checkNotNull(System.getProperty("java.io.tmpdir")))
        BackupStreamFiles.Staging(parent, parent).use { staging ->
            assertThrows(IllegalArgumentException::class.java) {
                validatePortableRecords(meta(4), sequenceOf("""{"type":"session","data":{}}"""), staging)
            }
        }
    }

    @Test
    fun newerBackupVerifiesRecordCountsAndDigestBeforeImport() {
        val first = meta(PORTABLE_BACKUP_VERSION)
        val digest = BackupRecordDigest().apply { add(first); add(record) }.finish()
        val trailer = """{"type":"end","sha256":"$digest"}"""
        val parent = File(checkNotNull(System.getProperty("java.io.tmpdir")))
        BackupStreamFiles.Staging(parent, parent).use { staging ->
            assertEquals(1, validatePortableRecords(first, sequenceOf(record, trailer), staging).counts["sessions"])
            assertThrows(IllegalArgumentException::class.java) {
                validatePortableRecords(first, sequenceOf(record.replace("fixture", "different"), trailer), staging)
            }
            assertThrows(IllegalStateException::class.java) {
                validatePortableRecords(first, sequenceOf(record), staging)
            }
        }
    }

    @Test
    fun limitsLineLengthBeforeGrowingTheEntireRecord() {
        BackupLineReader(StringReader("123456789\n")).use { input ->
            assertThrows(IllegalStateException::class.java) { input.readLine(8) }
        }
    }

    private fun meta(version: Int, omit: String? = null): String = buildJsonObject {
        put("type", "meta")
        put("version", version)
        if (version in 3..PORTABLE_BACKUP_VERSION) {
            portableRequiredCounts(version).filterNot { it == omit }.forEach { put(it, if (it == "sessions") 1 else 0) }
        }
    }.toString()
}
