package io.zer0.muse.quicktask

import io.zer0.muse.backup.BackupBinaryFiles
import io.zer0.muse.doc.DocumentSourceExcerpt
import io.zer0.muse.doc.DocumentSourceLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class QuickTaskInboxTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-06T02:00:00Z"), ZoneId.of("Asia/Singapore"))

    @Test
    fun duplicateShareKeepsItsIdentityAndASeparateReceiptForEachAction() {
        val entry = text("活动名称：周末市集\r\n2026年12月12日 14:00\r\n地点：社区会堂")
        val repeated = text(entry.text, 2L)
        assertEquals(entry.id, repeated.id)
        var library = QuickTaskLibrary().receiveMaterial(entry).receiveMaterial(repeated)
        assertEquals(listOf(entry), library.materials)
        val calendar = draft(QuickTaskAction.CALENDAR, entry)
        val checklist = draft(QuickTaskAction.CHECKLIST, entry)
        library = library.openOrAddMaterialReceipt(calendar, entry.id).first
        library = library.openOrAddMaterialReceipt(checklist, entry.id).first
        val (second, opened) = library.openOrAddMaterialReceipt(draft(QuickTaskAction.CALENDAR, entry), entry.id)
        assertEquals(library, second)
        assertEquals(calendar.id, opened)
        assertEquals("2026-12-12 14:00", library.receipts.first { it.id == opened }.draft.whenText)
        assertEquals("社区会堂", library.receipts.first { it.id == opened }.draft.location)
        assertTrue(library.receipts.all { it.materialId == entry.id })
    }

    @Test
    fun editedTextCreatesItsOwnDraftAndUnchangedTextStillOpensTheOriginal() {
        val entry = text("- Boots\n- Jacket")
        val action = QuickTaskAction.CHECKLIST
        val original = draft(action, entry)
        val revised = QuickTaskDrafts.build(action, "- Boots\n- Umbrella", clock, null)
        val before = QuickTaskLibrary().receiveMaterial(entry).saveDraftReceipt(original, entry.id).first

        val (updated, editedId) = before.saveDraftReceipt(revised, entry.id)
        val edited = updated.receipts.first { it.id == editedId }
        assertEquals(revised.id, editedId)
        assertEquals(listOf("Boots", "Umbrella"), edited.draft.items)
        assertNull(edited.materialId)
        assertEquals(listOf(entry), updated.materials)
        assertEquals(original.id, updated.saveDraftReceipt(draft(action, entry), entry.id).second)

        val legacy = revised.copy(materialId = entry.id)
        val legacyLibrary = before.copy(receipts = listOf(legacy) + before.receipts)
        assertEquals(original.id, legacyLibrary.receiptForMaterial(entry, action)?.id)
        assertThrows(IllegalArgumentException::class.java) { before.openOrAddMaterialReceipt(revised, entry.id) }
        assertTrue(entry.matchesSource("  - Boots\r\n- Jacket  "))
    }

    @Test
    fun attachmentIdentityDoesNotMergeDifferentFilesWithTheSameExtractedText() {
        val a = original("first")
        val b = original("second")
        val fromA = checkNotNull(QuickTaskInboxMaterial.capture(QuickTaskInput.Content("Only text", fromFile = true), 1, files = listOf(a)))
        val fromB = checkNotNull(QuickTaskInboxMaterial.capture(QuickTaskInput.Content("Only text", fromFile = true), 1, files = listOf(b)))
        assertNotEquals(fromA.id, fromB.id)
        assertTrue(fromA.matches("ONLY first"))
        assertFalse(fromA.matches("second"))
        assertTrue(BackupBinaryFiles.isAllowedPath("${QuickTaskInboxFile.DIRECTORY}/${a.hash}"))
        assertFalse(BackupBinaryFiles.isAllowedPath("${QuickTaskInboxFile.DIRECTORY}/nested/${a.hash}"))
        assertFalse(BackupBinaryFiles.isAllowedPath("${QuickTaskInboxFile.DIRECTORY}/../other"))
    }

    @Test
    fun emptyOcrCanKeepAnOriginalAndAWhollyEmptyShareCreatesNoMaterial() {
        val input = QuickTaskInput.Content("", missing = 1, fromFile = true)
        assertNull(QuickTaskInboxMaterial.capture(input, 1))
        val original = original("poster")
        val material = checkNotNull(QuickTaskInboxMaterial.capture(input, 1, files = listOf(original)))
        assertEquals(original.title, material.label)
        assertEquals(1, material.missingFiles)
        assertTrue(material.isValid())
    }

    @Test
    fun oldSnapshotsDecodeAndImportedChatLinksFollowTheCopiedChat() {
        assertEquals(emptyList<QuickTaskInboxMaterial>(), QuickTaskStore.decodeSnapshot("{}").materials)
        val original = checkNotNull(
            QuickTaskInboxMaterial.capture(QuickTaskInput.Content("Some Live speech"), 1L, "session1"),
        )
        val library = QuickTaskLibrary().receiveMaterial(original)
            .openOrAddMaterialReceipt(draft(QuickTaskAction.CHECKLIST, original), original.id).first
        val encoded = QuickTaskLibraryCodec.encode(library)
        assertEquals(library, QuickTaskStore.decodeSnapshot(encoded))
        val new = library.remapMaterialSessions { "merged-1" }
        assertEquals("merged-1", new.materials.single().chatSessionId)
        assertEquals(new.materials.single().id, new.receipts.single().materialId)
        assertNotEquals(original.id, new.materials.single().id)
        assertNull(library.remapMaterialSessions { null }.materials.single().chatSessionId)
    }

    @Test
    fun missingMaterialIsRejectedAndInvalidBackupCannotClaimAFilePath() {
        val entry = text("items")
        assertThrows(IllegalArgumentException::class.java) {
            QuickTaskLibrary().openOrAddMaterialReceipt(draft(QuickTaskAction.TODO, entry), entry.id)
        }
        val forged = entry.copy(files = listOf(original("../hidden").copy(hash = "../hidden")))
        assertThrows(IllegalArgumentException::class.java) {
            QuickTaskStore.decodeSnapshot(QuickTaskLibraryCodec.encode(QuickTaskLibrary(materials = listOf(forged))))
        }
    }

    @Test
    fun audioBookmarksDeduplicateByRecordingAndTimeAndKeepRelatedReceipts() {
        val identity = quickTaskDigest("recording revision".encodeToByteArray())
        val bookmark = QuickTaskAudioReference("audio/trip.ogg", identity, 32_000L, fromChat = true)

        fun mark(reference: QuickTaskAudioReference, title: String = "Trip recording") = requireNotNull(
            QuickTaskInboxMaterial.capture(
                QuickTaskInput.Content(title, fromFile = true),
                1,
                "chat-original",
                audio = reference,
            ),
        )

        val first = mark(bookmark)
        val repeated = mark(bookmark, "Renamed chapter")
        val next = mark(bookmark.copy(positionMs = 45_000L))
        assertEquals(first.id, repeated.id)
        assertNotEquals(first.id, next.id)
        assertNotEquals(first.id, mark(bookmark.copy(identity = quickTaskDigest(byteArrayOf(2)))).id)

        var library = QuickTaskLibrary().receiveMaterial(first).receiveMaterial(repeated).receiveMaterial(next)
        library = library.openOrAddMaterialReceipt(draft(QuickTaskAction.CALENDAR, first), first.id).first
        library = library.openOrAddMaterialReceipt(draft(QuickTaskAction.CHECKLIST, first), first.id).first
        val encoded = QuickTaskLibraryCodec.encode(library)
        assertEquals(library, QuickTaskStore.decodeSnapshot(encoded))

        val restored = library.remapMaterialSessions { null }
        val saved = restored.materials.single { it.audio?.positionMs == 32_000L }
        assertNull(saved.chatSessionId)
        assertTrue(requireNotNull(saved.audio).fromChat)
        assertTrue(restored.receipts.all { it.materialId == saved.id })
        assertEquals(setOf(QuickTaskAction.CALENDAR, QuickTaskAction.CHECKLIST), restored.receipts.map { it.action }.toSet())
    }

    @Test
    fun repeatedOriginalEnrichesAnOldMaterialWithoutDuplicatingItsReceipt() {
        val file = original("pdf").copy(mime = "application/pdf")
        val input = QuickTaskInput.Content("The third page", fromFile = true)
        val saved = requireNotNull(QuickTaskInboxMaterial.capture(input, 1, files = listOf(file)))
        val excerpt = DocumentSourceExcerpt(DocumentSourceLocation.PdfPage(3), input.text)
        val withExcerpts = file.copy(pdfPageCount = 4, excerpts = listOf(excerpt), excerptsIndexed = true)
        val later = requireNotNull(QuickTaskInboxMaterial.capture(input, 2, files = listOf(withExcerpts)))
        val initial = QuickTaskLibrary().receiveMaterial(saved)
            .openOrAddMaterialReceipt(draft(QuickTaskAction.TODO, saved), saved.id).first

        val enriched = initial.receiveMaterial(later)
        assertEquals(saved.id, enriched.materials.single().id)
        assertEquals(1L, enriched.materials.single().receivedAt)
        assertEquals(withExcerpts, enriched.materials.single().files.single())
        assertEquals(initial.receipts, enriched.receipts)
        assertEquals(enriched, QuickTaskStore.decodeSnapshot(QuickTaskStore.encodeSnapshot(enriched)))

        val forged = later.copy(files = listOf(withExcerpts.copy(pdfPageCount = 2)))
        assertThrows(IllegalArgumentException::class.java) {
            QuickTaskStore.decodeSnapshot(QuickTaskLibraryCodec.encode(QuickTaskLibrary(materials = listOf(forged))))
        }
    }

    @Test
    fun largeSnapshotKeepsOriginalsAndReceiptsWhenSourceIndexesCanBeRebuilt() {
        val excerpt = DocumentSourceExcerpt(DocumentSourceLocation.PdfPage(1), "\"".repeat(12_000))
        val materials = List(38) { row ->
            val files = List(5) { column ->
                original("document-$row-$column.pdf").copy(
                    mime = "application/pdf",
                    excerpts = listOf(excerpt),
                    pdfPageCount = 1,
                    excerptsIndexed = true,
                )
            }
            checkNotNull(QuickTaskInboxMaterial.capture(QuickTaskInput.Content("Material $row", fromFile = true), 1, files = files))
        }
        val material = materials.first()
        val library = QuickTaskLibrary(materials = materials)
            .openOrAddMaterialReceipt(draft(QuickTaskAction.TODO, material), material.id).first
        val restored = QuickTaskStore.decodeSnapshot(QuickTaskStore.encodeSnapshot(library))

        assertEquals(library.receipts, restored.receipts)
        assertEquals(materials.map { it.id to it.text }, restored.materials.map { it.id to it.text })
        assertEquals(
            materials.flatMap {
                it.files.map(QuickTaskInboxFile::hash)
            },
            restored.materials.flatMap { it.files.map(QuickTaskInboxFile::hash) },
        )
        assertTrue(restored.materials.flatMap { it.files }.all { it.canIndexExcerpts && !it.excerptsIndexed && it.excerpts.isEmpty() })
    }

    private fun text(value: String, timestamp: Long = 1L) =
        checkNotNull(QuickTaskInboxMaterial.capture(QuickTaskInput.Content(value), timestamp))

    private fun draft(action: QuickTaskAction, material: QuickTaskInboxMaterial) = QuickTaskDrafts.build(action, material.text, clock, null)

    private fun original(title: String): QuickTaskInboxFile {
        val bytes = title.encodeToByteArray()
        return QuickTaskInboxFile(quickTaskDigest(bytes), title, "image/png", bytes.size)
    }
}
