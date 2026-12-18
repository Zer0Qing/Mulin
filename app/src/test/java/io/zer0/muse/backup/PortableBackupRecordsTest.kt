package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.muse.data.schedule.ScheduledTaskCreationEntity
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
    fun scheduledTaskCreationReceiptsRequireTheNewFormatAndOlderDigestsStillValidate() {
        val receipt = ScheduledTaskCreationEntity("deleted-schedule", "original-call")
        val receiptRecord = buildJsonObject {
            put("type", "scheduledTaskCreation")
            put("data", AppJson.encodeToJsonElement(ScheduledTaskCreationEntity.serializer(), receipt))
        }.toString()
        val old = meta(7)
        val current = meta(PORTABLE_BACKUP_VERSION, scheduledTaskCreations = 1)
        val parent = File(checkNotNull(System.getProperty("java.io.tmpdir")))
        fun trailer(first: String, records: List<String>): String {
            val digest = BackupRecordDigest().apply { add(first); records.forEach { add(it) } }.finish()
            return """{"type":"end","sha256":"$digest"}"""
        }
        BackupStreamFiles.Staging(parent, parent).use { staging ->
            val priorRecords = listOf(record)
            assertEquals(7, validatePortableRecords(old, (priorRecords + trailer(old, priorRecords)).asSequence(), staging).version)
            val records = listOf(record, receiptRecord)
            assertEquals(1, validatePortableRecords(current, (records + trailer(current, records)).asSequence(), staging)
                .counts["scheduledTaskCreations"])
            assertThrows(IllegalArgumentException::class.java) {
                validatePortableRecords(old, (records + trailer(old, records)).asSequence(), staging)
            }
        }
    }

    @Test
    fun limitsLineLengthBeforeGrowingTheEntireRecord() {
        BackupLineReader(StringReader("123456789\n")).use { input ->
            assertThrows(IllegalStateException::class.java) { input.readLine(8) }
        }
    }

    private fun meta(version: Int, omit: String? = null, scheduledTaskCreations: Int = 0): String = buildJsonObject {
        put("type", "meta")
        put("version", version)
        if (version in 3..PORTABLE_BACKUP_VERSION) {
            portableRequiredCounts(version).filterNot { it == omit }.forEach { put(it, when (it) {
                "sessions" -> 1
                "scheduledTaskCreations" -> scheduledTaskCreations
                else -> 0
            }) }
        }
    }.toString()
}
