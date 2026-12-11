package io.zer0.muse.quicktask

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import java.io.File
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickTaskInboxDeviceTest {
    @Test
    fun signedPackageReimportsAtomicallyWithOneOriginalAndOneTask() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = QuickTaskStore(context)
        val title = "Package test ${UUID.randomUUID()}"
        val bytes = title.encodeToByteArray()
        val original = QuickTaskInboxFile(quickTaskDigest(bytes), "test.txt", "text/plain", bytes.size)
        val generation = ProcessWriteGate.generation
        val material = checkNotNull(
            QuickTaskInboxMaterial.capture(QuickTaskInput.Content(title, fromFile = true), 1, files = listOf(original)),
        )
        val task = QuickTaskDrafts.build(QuickTaskAction.CHECKLIST, title, Clock.systemUTC(), null).copy(materialId = material.id)
        val file = File.createTempFile("material-device-", ".zip", context.cacheDir)
        try {
            file.outputStream().use {
                MaterialResultPackage.write(it, MaterialResultPackage.manifest(material, task), DeviceMaterialPackageSigner) { bytes }
            }
            val review = MaterialResultPackage.read(file)
            val first = store.importMaterialPackage(review, generation)
            val other = QuickTaskStore(context)
            val repeated = other.importMaterialPackage(review, generation)
            assertEquals(first.materialId, repeated.materialId)
            assertEquals(first.receiptId, repeated.receiptId)
            assertEquals(1, other.library.first().receipts.count { it.materialId == first.materialId })
            assertEquals(title, checkNotNull(other.readableOriginal(first.materialId, original)).readText())
        } finally {
            store.removeMaterial(material.id)
            store.library.first().receipts.filter { it.source == title }.forEach { store.remove(it.id) }
            file.delete()
        }
    }

    @Test
    fun originalAndConcurrentDraftsSurviveAReloadWhileDeletingMaterialPreservesReceipts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = QuickTaskStore(context)
        val inputText = "Weekend event ${UUID.randomUUID()}"
        val bytes = inputText.encodeToByteArray()
        val metadata = QuickTaskInboxFile(quickTaskDigest(bytes), "event.txt", "text/plain", bytes.size)
        val input = QuickTaskInput.Content(inputText, fromFile = true, originals = listOf(IncomingInboxFile(metadata, bytes)))
        val generation = ProcessWriteGate.generation
        val material = checkNotNull(store.captureMaterial(input, 1, generation))
        try {
            val other = QuickTaskStore(context)
            val diskCopy = other.readableOriginal(material.id, metadata)
            assertNotNull(diskCopy)
            assertEquals(inputText, checkNotNull(diskCopy).readText())
            assertEquals(material.id, checkNotNull(other.captureMaterial(input, 2, generation)).id)

            val clock = Clock.systemUTC()
            val receiptIds = List(12) {
                async {
                    val candidate = QuickTaskDrafts.build(QuickTaskAction.CHECKLIST, inputText, clock, null)
                    other.openOrAddMaterialReceipt(candidate, material.id)
                }
            }.awaitAll().distinct()
            assertEquals(1, receiptIds.size)
            store.removeMaterial(material.id)
            assertNull(other.readableOriginal(material.id, metadata))
            val receipt = other.library.first().receipts.single { it.id == receiptIds.single() }
            assertNull(receipt.materialId)
            assertEquals(inputText, receipt.source)
        } finally {
            store.removeMaterial(material.id)
            store.library.first().receipts.filter { it.source == inputText }.forEach { store.remove(it.id) }
        }
    }
}
