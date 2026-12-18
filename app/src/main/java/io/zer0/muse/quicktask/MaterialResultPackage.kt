package io.zer0.muse.quicktask

import io.zer0.common.Hashing
import io.zer0.muse.util.readZipEntryWithLimit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@Serializable
internal data class PortableMaterialTask(
    val id: String,
    val action: QuickTaskAction,
    val draft: QuickTaskDraft,
    val checkedItems: Set<Int>,
) {
    fun isValid(): Boolean = id.matches(Regex("[A-Za-z0-9_-]{1,64}")) &&
        listOf(draft.title, draft.whenText, draft.endText, draft.location).all { it.length <= QuickTaskDrafts.SOURCE_LIMIT } &&
        draft.items.size <= QuickTaskDrafts.MAX_ITEMS &&
        draft.items.all { it.length <= QuickTaskDrafts.ITEM_LIMIT } &&
        checkedItems.all { it in draft.items.indices }

    fun matches(receipt: QuickTaskReceipt): Boolean =
        action == receipt.action && draft == receipt.draft && checkedItems == receipt.checkedItems

    fun toReceipt(material: QuickTaskInboxMaterial, id: String = this.id): QuickTaskReceipt = QuickTaskReceipt(
        id = id,
        action = action,
        source = material.text,
        draft = draft,
        reminderMinutes = 0,
        savedRuleApplied = false,
        status = if (action == QuickTaskAction.CHECKLIST) QuickTaskStatus.SAVED else QuickTaskStatus.REVIEW,
        checkedItems = checkedItems,
        materialId = material.id,
    )

    companion object {
        fun from(receipt: QuickTaskReceipt) = PortableMaterialTask(
            receipt.id,
            receipt.action,
            receipt.draft,
            receipt.checkedItems.toSortedSet(),
        )
    }
}

@Serializable
internal data class PortableMaterialFile(val hash: String, val title: String, val mime: String, val size: Int) {
    fun toInboxFile(): QuickTaskInboxFile = QuickTaskInboxFile(hash, title, mime, size)

    companion object {
        fun from(file: QuickTaskInboxFile) = PortableMaterialFile(file.hash, file.title, file.mime, file.size)
    }
}

@Serializable
internal data class PortableMaterialManifest(
    val format: Int,
    val source: String,
    val createdAt: Long,
    val fromFile: Boolean,
    val missingFiles: Int,
    val files: List<PortableMaterialFile>,
    val task: PortableMaterialTask?,
) {
    fun inboxMaterial(): QuickTaskInboxMaterial = requireNotNull(
        QuickTaskInboxMaterial.capture(
            QuickTaskInput.Content(source, missingFiles, fromFile),
            createdAt,
            files = files.map(PortableMaterialFile::toInboxFile),
        ),
    )
}

@Serializable
private data class SignedMaterialManifest(val payload: PortableMaterialManifest, val publicKey: String, val signature: String)

internal interface MaterialPackageSigner {
    val publicKey: PublicKey
    fun sign(payload: ByteArray): ByteArray
}

internal data class ReviewedMaterialPackage(
    val manifest: PortableMaterialManifest,
    val signerFingerprint: String,
    val originals: List<IncomingInboxFile>,
) {
    val material: QuickTaskInboxMaterial
        get() = manifest.inboxMaterial().copy(packageSources = listOf(signerFingerprint))
}

internal data class MaterialPackageImport(
    val library: QuickTaskLibrary,
    val materialId: String,
    val receiptId: String?,
    val keptLocalVersion: Boolean = false,
)

internal sealed interface MaterialSyncImportResult {
    data class Imported(val value: MaterialPackageImport) : MaterialSyncImportResult
    data object AlreadyImported : MaterialSyncImportResult
}

internal fun QuickTaskLibrary.mergeMaterialPackage(review: ReviewedMaterialPackage): MaterialPackageImport {
    val material = review.material
    val updated = receiveMaterial(material)
    val task = review.manifest.task ?: return MaterialPackageImport(updated, material.id, null)
    val originId = MaterialResultPackage.receiptId(review.signerFingerprint, task.id)
    val current = receipts.firstOrNull { it.id == originId }
    if (current != null && current.materialId == material.id && task.matches(current)) {
        return MaterialPackageImport(updated, material.id, current.id)
    }
    val separateCopy = current != null
    val targetId = if (separateCopy) MaterialResultPackage.conflictCopyId(originId, task, material) else originId
    val existingTarget = receipts.firstOrNull { it.id == targetId }
    if (existingTarget != null) {
        check(existingTarget.materialId == material.id && existingTarget.action == task.action)
        return MaterialPackageImport(updated, material.id, existingTarget.id, keptLocalVersion = true)
    }
    check(receipts.size < QuickTaskStore.MAX_RECEIPTS)
    val imported = task.toReceipt(material, targetId)
    return MaterialPackageImport(
        updated.copy(receipts = listOf(imported) + receipts),
        material.id,
        imported.id,
        keptLocalVersion = separateCopy,
    )
}

internal object MaterialResultPackage {
    const val MIME = "application/x-muse-material"
    const val EXTENSION = ".muse-material"
    const val MAX_ARCHIVE_BYTES = QuickTaskInboxFile.STORAGE_BYTES + 512 * 1024L
    private const val VERSION = 1
    private const val MANIFEST_ENTRY = "manifest.json"
    private const val MAX_MANIFEST_BYTES = 384 * 1024L
    private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    private val canonical = Json { encodeDefaults = true }

    fun manifest(material: QuickTaskInboxMaterial, receipt: QuickTaskReceipt?): PortableMaterialManifest {
        require(receipt == null || (!receipt.sample && receipt.materialId == material.id))
        return PortableMaterialManifest(
            VERSION,
            material.text,
            material.receivedAt,
            material.fromFile,
            material.missingFiles,
            material.files.map(PortableMaterialFile::from),
            receipt?.let(PortableMaterialTask::from),
        ).also(::validate)
    }

    suspend fun write(
        output: OutputStream,
        manifest: PortableMaterialManifest,
        signer: MaterialPackageSigner,
        readOriginal: suspend (PortableMaterialFile) -> ByteArray,
    ) {
        validate(manifest)
        val encoder = Base64.getEncoder()
        val signed = SignedMaterialManifest(
            manifest,
            encoder.encodeToString(signer.publicKey.encoded),
            encoder.encodeToString(signer.sign(payload(manifest))),
        )
        val metadata = canonical.encodeToString(SignedMaterialManifest.serializer(), signed).encodeToByteArray()
        require(metadata.size <= MAX_MANIFEST_BYTES)
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            zip.write(metadata)
            zip.closeEntry()
            for (file in manifest.files) {
                val data = readOriginal(file)
                check(data.size == file.size && Hashing.sha256Hex(data) == file.hash)
                zip.putNextEntry(ZipEntry(fileName(file)))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }

    fun read(archive: File): ReviewedMaterialPackage {
        require(archive.length() in 1..MAX_ARCHIVE_BYTES)
        ZipFile(archive).use { zip ->
            val manifestEntry = requireNotNull(zip.getEntry(MANIFEST_ENTRY))
            require(!manifestEntry.isDirectory && manifestEntry.size in 1..MAX_MANIFEST_BYTES)
            val rawManifest = zip.getInputStream(manifestEntry).use { readZipEntryWithLimit(it, MAX_MANIFEST_BYTES) }
            val signed = canonical.decodeFromString(
                SignedMaterialManifest.serializer(),
                rawManifest.decodeToString(throwOnInvalidSequence = true),
            )
            validate(signed.payload)
            val expectedNames = signed.payload.files.mapTo(mutableSetOf(), ::fileName).apply { add(MANIFEST_ENTRY) }
            require(zip.size() == expectedNames.size && zip.entries().asSequence().all { expectedNames.remove(it.name) })
            val signer = verify(signed)
            val originals = signed.payload.files.map { file ->
                val entry = requireNotNull(zip.getEntry(fileName(file)))
                require(!entry.isDirectory && entry.size == file.size.toLong())
                val bytes = zip.getInputStream(entry).use { readZipEntryWithLimit(it, file.size.toLong()) }
                require(bytes.size == file.size && Hashing.sha256Hex(bytes) == file.hash)
                IncomingInboxFile(file.toInboxFile(), bytes)
            }
            return ReviewedMaterialPackage(signed.payload, signer, originals)
        }
    }

    private fun validate(manifest: PortableMaterialManifest) {
        require(manifest.format == VERSION && manifest.source.length <= QuickTaskDrafts.SOURCE_LIMIT)
        require(manifest.createdAt >= 0 && manifest.missingFiles >= 0)
        require(manifest.files.size <= QuickTaskInboxFile.MAX_FILES_PER_MATERIAL)
        require(manifest.files.map(PortableMaterialFile::hash).distinct().size == manifest.files.size)
        require(manifest.files.sumOf { it.size.toLong() } <= QuickTaskInboxFile.STORAGE_BYTES)
        require(manifest.files.all { it.toInboxFile().isValid })
        require(manifest.task == null || manifest.task.isValid())
        require(manifest.inboxMaterial().text == manifest.source)
    }

    private fun verify(signed: SignedMaterialManifest): String {
        require(signed.publicKey.length in 1..256 && signed.signature.length in 1..128)
        val decoder = Base64.getDecoder()
        val keyBytes = decoder.decode(signed.publicKey)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes)) as? ECPublicKey
        require(key != null && key.params.curve.field.fieldSize == 256)
        val verifier = Signature.getInstance(SIGNATURE_ALGORITHM)
        verifier.initVerify(key)
        verifier.update(payload(signed.payload))
        require(verifier.verify(decoder.decode(signed.signature)))
        return Hashing.sha256Hex(key.encoded)
    }

    private fun payload(manifest: PortableMaterialManifest): ByteArray =
        ("muse.material.v1\u0000" + canonical.encodeToString(PortableMaterialManifest.serializer(), manifest)).encodeToByteArray()

    fun receiptId(fingerprint: String, taskId: String): String =
        Hashing.sha256Hex("muse.material.receipt.v1\u0000$fingerprint\u0000$taskId").take(40)

    fun conflictCopyId(originId: String, task: PortableMaterialTask, material: QuickTaskInboxMaterial): String {
        val body = canonical.encodeToString(PortableMaterialTask.serializer(), task)
        return Hashing.sha256Hex("muse.material.task.v1\u0000$originId\u0000${material.id}\u0000$body").take(40)
    }

    private fun fileName(file: PortableMaterialFile): String = "originals/${file.hash}"
}
