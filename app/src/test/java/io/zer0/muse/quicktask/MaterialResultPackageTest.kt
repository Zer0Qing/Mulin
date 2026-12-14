package io.zer0.muse.quicktask

import io.zer0.common.Hashing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class MaterialResultPackageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val bytes = "Unmodified source".encodeToByteArray()
    private val original = QuickTaskInboxFile(Hashing.sha256Hex(bytes), "source.txt", "text/plain", bytes.size)
    private val material = requireNotNull(
        QuickTaskInboxMaterial.capture(
            QuickTaskInput.Content("Fruits for the trip", fromFile = true),
            10,
            chatSessionId = "local-chat-private",
            files = listOf(original),
        ),
    )
    private val task = QuickTaskReceipt(
        id = "task-1", action = QuickTaskAction.CHECKLIST, source = "local-receipt-source-private",
        draft = QuickTaskDraft(title = "Groceries", items = listOf("Pears", "Apples")),
        reminderMinutes = 15, savedRuleApplied = true, reminderAt = 12345, checkedItems = setOf(0), materialId = material.id,
    )
    private val signer = newSigner()

    @Test
    fun preservesSignedOriginalAndDraftWithoutLocalChatOrReminderState() = runBlocking {
        val archive = writeArchive()
        val review = MaterialResultPackage.read(archive)
        val result = QuickTaskLibrary().mergeMaterialPackage(review)
        val restored = result.library.receipts.single()
        assertArrayEquals(bytes, review.originals.single().bytes)
        assertEquals(Hashing.sha256Hex(signer.publicKey.encoded), review.signerFingerprint)
        assertEquals(listOf(review.signerFingerprint), review.material.packageSources)
        assertNull(review.material.chatSessionId)
        assertEquals(task.draft, restored.draft)
        assertEquals(setOf(0), restored.checkedItems)
        assertNull(restored.reminderAt)
        assertFalse(restored.savedRuleApplied)
        assertEquals(result.materialId, restored.materialId)
        assertEquals(result, result.library.mergeMaterialPackage(review))
        ZipFile(archive).use { zip ->
            val entry = zip.getEntry("manifest.json")
            val json = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            assertFalse(json.contains("local-chat-private"))
            assertFalse(json.contains("local-receipt-source-private"))
            assertFalse(json.contains("reminderAt"))
        }
    }

    @Test
    fun refusesContentOrManifestChangedAfterSigning() = runBlocking {
        val originalArchive = writeArchive()
        val changedBytes = rewrite(originalArchive) { name, data ->
            if (name.startsWith("originals/")) data.copyOf().also { it[0] = 'X'.code.toByte() } else data
        }
        val changedManifest = rewrite(originalArchive) { name, data ->
            if (name == "manifest.json") {
                data.decodeToString().replace("Fruits for the trip", "Local change").encodeToByteArray()
            } else {
                data
            }
        }
        assertThrows(IllegalArgumentException::class.java) { MaterialResultPackage.read(changedBytes) }
        assertThrows(IllegalArgumentException::class.java) { MaterialResultPackage.read(changedManifest) }
        Unit
    }

    @Test
    fun rejectsUnlistedZipEntriesEvenWhenSignedEntriesAreValid() = runBlocking {
        val archive = rewrite(writeArchive(), extra = "../unknown.txt") { _, data -> data }
        assertThrows(IllegalArgumentException::class.java) { MaterialResultPackage.read(archive) }
        Unit
    }

    @Test
    fun aChangedTaskKeepsLocalEditsAndImportsOneCopyPerIncomingVersion() = runBlocking {
        val first = MaterialResultPackage.read(writeArchive())
        val saved = QuickTaskLibrary().mergeMaterialPackage(first)
        val edited = saved.library.receipts.single().copy(draft = task.draft.copy(title = "Local edit"))
        val local = saved.library.copy(receipts = listOf(edited))
        val received = local.mergeMaterialPackage(first)
        assertTrue(received.keptLocalVersion)
        assertEquals(2, received.library.receipts.size)
        assertEquals(edited, received.library.receipts.first { it.id == edited.id })
        assertEquals(received, received.library.mergeMaterialPackage(first))
        assertEquals(task.draft, received.library.receipts.first { it.id == received.receiptId }.draft)
    }

    @Test
    fun separateSignersHaveSeparateTaskIdentityWithOneOriginalAndItsSources() = runBlocking {
        val first = MaterialResultPackage.read(writeArchive())
        val second = MaterialResultPackage.read(writeArchive(newSigner()))
        val saved = QuickTaskLibrary().mergeMaterialPackage(first)
        val merged = saved.library.mergeMaterialPackage(second)
        assertNotEquals(saved.receiptId, merged.receiptId)
        val group = archiveOriginals(listOf(material) + merged.library.materials).single()
        assertEquals(original.hash, group.file.hash)
        assertEquals(2, group.materials.size)
        assertEquals(listOf(first.signerFingerprint, second.signerFingerprint), merged.library.materials.single().packageSources)
    }

    private suspend fun writeArchive(signingKey: MaterialPackageSigner = signer): File = folder.newFile().also { file ->
        file.outputStream().use {
            MaterialResultPackage.write(
                it,
                MaterialResultPackage.manifest(material, task),
                signingKey,
            ) { bytes }
        }
    }

    private fun rewrite(file: File, extra: String? = null, transform: (String, ByteArray) -> ByteArray): File =
        folder.newFile().also { target ->
            ZipFile(file).use { input ->
                ZipOutputStream(target.outputStream()).use { output ->
                    for (entry in input.entries().asSequence()) {
                        output.putNextEntry(ZipEntry(entry.name))
                        output.write(transform(entry.name, input.getInputStream(entry).use { it.readBytes() }))
                        output.closeEntry()
                    }
                    if (extra != null) {
                        output.putNextEntry(ZipEntry(extra))
                        output.write(1)
                        output.closeEntry()
                    }
                }
            }
        }

    private fun newSigner(): MaterialPackageSigner {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair = generator.generateKeyPair()
        return object : MaterialPackageSigner {
            override val publicKey: PublicKey = pair.public
            override fun sign(payload: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update(payload)
                sign()
            }
        }
    }
}
