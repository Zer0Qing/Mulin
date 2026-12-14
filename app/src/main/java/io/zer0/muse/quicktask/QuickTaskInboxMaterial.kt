package io.zer0.muse.quicktask

import io.zer0.muse.doc.DocumentSourceExcerpt
import io.zer0.muse.doc.DocumentSourceLocation
import io.zer0.muse.doc.OfficePreviewFormat
import kotlinx.serialization.Serializable
import java.security.MessageDigest

internal class QuickTaskInboxFull : IllegalStateException("Inbox capacity reached")

@Serializable
internal data class QuickTaskInboxFile(
    val hash: String,
    val title: String,
    val mime: String,
    val size: Int,
    val excerpts: List<DocumentSourceExcerpt> = emptyList(),
    val excerptsTruncated: Boolean = false,
    val pdfPageCount: Int? = null,
    val excerptsIndexed: Boolean = false,
) {
    val canIndexExcerpts: Boolean
        get() = mime == "application/pdf" || OfficePreviewFormat.entries.any { it.mimeType == mime }

    val isValid: Boolean get() = HASH.matches(hash) && title.length in 1..160 && title.none { it.isISOControl() } &&
        mime in TYPES && size in 1..FILE_BYTES &&
        (!excerptsIndexed || canIndexExcerpts) &&
        (pdfPageCount == null || (mime == "application/pdf" && pdfPageCount > 0)) &&
        excerpts.size <= DocumentSourceExcerpt.MAX_SECTIONS &&
        excerpts.sumOf { it.text.length } <= DocumentSourceExcerpt.MAX_SOURCE_CHARS &&
        excerpts.map { it.location }.distinct().size == excerpts.size &&
        excerpts.all { excerpt ->
            excerpt.isValid() && when (val location = excerpt.location) {
                is DocumentSourceLocation.PdfPage -> mime == "application/pdf" && pdfPageCount != null && location.number <= pdfPageCount
                is DocumentSourceLocation.WordParagraph -> mime == OfficePreviewFormat.WORD.mimeType
                is DocumentSourceLocation.Slide -> mime == OfficePreviewFormat.SLIDES.mimeType
                is DocumentSourceLocation.SheetRow -> mime == OfficePreviewFormat.SHEET.mimeType
            }
        }

    companion object {
        const val FILE_BYTES = 4 * 1024 * 1024
        const val MAX_FILES_PER_MATERIAL = 5
        const val STORAGE_BYTES = 16 * 1024 * 1024L
        const val DIRECTORY = "quick_task_materials"
        val TYPES = setOf(
            "application/pdf", "image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif",
            "text/plain", "text/csv", "text/markdown",
        ) + OfficePreviewFormat.entries.map(OfficePreviewFormat::mimeType)
        private val HASH = Regex("^[a-f0-9]{64}$")

        fun acceptsFileName(name: String): Boolean = HASH.matches(name)
    }
}

internal data class IncomingInboxFile(val metadata: QuickTaskInboxFile, val bytes: ByteArray)

@Serializable
internal data class QuickTaskAudioReference(
    val workspacePath: String,
    val identity: String,
    val positionMs: Long,
    val fromChat: Boolean,
) {
    fun isValid(): Boolean = workspacePath.length in 1..2048 && workspacePath.none { it.isISOControl() } &&
        QuickTaskInboxFile.acceptsFileName(identity) && positionMs >= 0L
}

@Serializable
internal data class QuickTaskCardOrigin(val key: String, val revision: String) {
    fun isValid(): Boolean = QuickTaskInboxFile.acceptsFileName(key) && QuickTaskInboxFile.acceptsFileName(revision)
}

@Serializable
internal data class QuickTaskInboxMaterial(
    val id: String,
    val text: String,
    val receivedAt: Long,
    val fromFile: Boolean,
    val missingFiles: Int = 0,
    val chatSessionId: String? = null,
    val files: List<QuickTaskInboxFile> = emptyList(),
    val audio: QuickTaskAudioReference? = null,
    val card: QuickTaskCardOrigin? = null,
    val packageSources: List<String> = emptyList(),
) {
    val label: String
        get() = files.firstOrNull()?.title ?: text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(120)

    fun matches(query: String): Boolean = query.isBlank() || query.trim().split(WORDS).all { word ->
        text.contains(word, ignoreCase = true) || files.any { it.title.contains(word, ignoreCase = true) }
    }

    fun matchesSource(source: String): Boolean = text == normalized(source)

    fun isValid(): Boolean = (text.isNotEmpty() || files.isNotEmpty()) && text == normalized(text) &&
        receivedAt >= 0 && missingFiles >= 0 && files.size <= QuickTaskInboxFile.MAX_FILES_PER_MATERIAL &&
        files.all(QuickTaskInboxFile::isValid) && files.map(QuickTaskInboxFile::hash).distinct().size == files.size &&
        (chatSessionId == null || SESSION_ID.matches(chatSessionId)) &&
        (audio == null || (fromFile && files.isEmpty() && audio.isValid() && (audio.fromChat || chatSessionId == null))) &&
        (card == null || (card.isValid() && audio == null && files.isEmpty() && !fromFile)) &&
        packageSources.size <= MAX_PACKAGE_SOURCES && packageSources.distinct().size == packageSources.size &&
        packageSources.all(QuickTaskInboxFile::acceptsFileName) &&
        id == identity(text, fromFile, chatSessionId, files, audio, card)

    companion object {
        const val MAX_PACKAGE_SOURCES = 8
        private val SESSION_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
        private val WORDS = Regex("""\s+""")

        fun capture(
            input: QuickTaskInput.Content,
            receivedAt: Long,
            chatSessionId: String? = null,
            files: List<QuickTaskInboxFile> = emptyList(),
            audio: QuickTaskAudioReference? = null,
            card: QuickTaskCardOrigin? = null,
        ): QuickTaskInboxMaterial? {
            val text = normalized(input.text)
            if (text.isBlank() && files.isEmpty()) return null
            require(chatSessionId == null || SESSION_ID.matches(chatSessionId))
            return QuickTaskInboxMaterial(
                id = identity(text, input.fromFile, chatSessionId, files, audio, card),
                text = text,
                receivedAt = receivedAt,
                fromFile = input.fromFile,
                missingFiles = input.missing,
                chatSessionId = chatSessionId,
                files = files,
                audio = audio,
                card = card,
            )
        }

        private fun normalized(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "").trim()
            .take(QuickTaskDrafts.SOURCE_LIMIT).trimEnd()

        private fun identity(
            text: String,
            fromFile: Boolean,
            session: String?,
            files: List<QuickTaskInboxFile>,
            audio: QuickTaskAudioReference?,
            card: QuickTaskCardOrigin?,
        ): String {
            val prefix = if (files.isEmpty()) "" else files.joinToString(separator = "", postfix = "\n") { it.hash }
            if (card != null) {
                return quickTaskDigest("muse-card:${session.orEmpty()}:\n${card.key}\n${card.revision}\n$text".encodeToByteArray())
            }
            if (audio != null) {
                return quickTaskDigest(
                    "muse-audio:${session.orEmpty()}:\n${audio.identity}\n${audio.positionMs}\n${audio.fromChat}\n${audio.workspacePath}"
                        .encodeToByteArray(),
                )
            }
            return quickTaskDigest("muse-inbox:$fromFile:${session.orEmpty()}\n$prefix$text".encodeToByteArray())
        }
    }
}

internal fun quickTaskDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

internal fun QuickTaskLibrary.receiveMaterial(material: QuickTaskInboxMaterial): QuickTaskLibrary {
    require(material.isValid())
    val existing = materials.firstOrNull { it.id == material.id }
    if (existing != null) {
        val enriched = mergeMaterialEvidence(existing, material)
        return if (enriched == existing) this else copy(materials = materials.map { if (it.id == material.id) enriched else it })
    }
    if (materials.size == QuickTaskStore.MAX_MATERIALS) throw QuickTaskInboxFull()
    return copy(materials = listOf(material) + materials)
}

internal fun mergeMaterialEvidence(saved: QuickTaskInboxMaterial, incoming: QuickTaskInboxMaterial): QuickTaskInboxMaterial {
    val byHash = incoming.files.associateBy(QuickTaskInboxFile::hash)
    return saved.copy(
        missingFiles = minOf(saved.missingFiles, incoming.missingFiles),
        packageSources = (saved.packageSources + incoming.packageSources).distinct().take(QuickTaskInboxMaterial.MAX_PACKAGE_SOURCES),
        files = saved.files.map { original ->
            val newer = byHash[original.hash]
            if (newer != null && newer.mime == original.mime && newer.size == original.size &&
                (original.excerpts.isEmpty() || original.excerptsTruncated) &&
                (newer.excerpts.isNotEmpty() || (original.excerpts.isEmpty() && newer.excerptsIndexed))
            ) {
                original.withSourceIndex(newer)
            } else {
                original
            }
        },
    )
}

internal fun QuickTaskInboxFile.withSourceIndex(indexed: QuickTaskInboxFile): QuickTaskInboxFile = copy(
    excerpts = indexed.excerpts,
    excerptsTruncated = indexed.excerptsTruncated,
    pdfPageCount = indexed.pdfPageCount,
    excerptsIndexed = indexed.excerptsIndexed,
)

internal fun QuickTaskLibrary.openOrAddMaterialReceipt(receipt: QuickTaskReceipt, materialId: String): Pair<QuickTaskLibrary, String> {
    val material = requireNotNull(materials.firstOrNull { it.id == materialId })
    require(material.matchesSource(receipt.source))
    val existing = receiptForMaterial(material, receipt.action)
    if (existing != null) return this to existing.id
    check(receipts.size < QuickTaskStore.MAX_RECEIPTS && receipts.none { it.id == receipt.id })
    val next = receipt.copy(materialId = materialId)
    return copy(receipts = listOf(next) + receipts) to next.id
}

internal fun QuickTaskLibrary.receiptForMaterial(material: QuickTaskInboxMaterial, action: QuickTaskAction): QuickTaskReceipt? =
    receipts.firstOrNull { it.materialId == material.id && it.action == action && material.matchesSource(it.source) }

internal fun QuickTaskLibrary.saveDraftReceipt(receipt: QuickTaskReceipt, materialId: String?): Pair<QuickTaskLibrary, String> {
    require(receipt.materialId == null)
    val source = materials.firstOrNull { it.id == materialId && it.matchesSource(receipt.source) }
    if (source != null) return openOrAddMaterialReceipt(receipt, source.id)
    check(receipts.size < QuickTaskStore.MAX_RECEIPTS && receipts.none { it.id == receipt.id })
    return copy(receipts = listOf(receipt) + receipts) to receipt.id
}

internal fun QuickTaskLibrary.remapMaterialSessions(resolve: (String) -> String?): QuickTaskLibrary {
    val reassigned = materials.associate { material ->
        val session = material.chatSessionId?.let(resolve)
        material.id to if (session == material.chatSessionId) {
            material
        } else {
            checkNotNull(
                QuickTaskInboxMaterial.capture(
                    QuickTaskInput.Content(material.text, material.missingFiles, material.fromFile),
                    material.receivedAt,
                    session,
                    material.files,
                    material.audio,
                    material.card,
                ),
            )
        }
    }
    return copy(
        materials = reassigned.values.distinctBy(QuickTaskInboxMaterial::id),
        receipts = receipts.map { receipt -> receipt.copy(materialId = receipt.materialId?.let { reassigned[it]?.id }) },
    )
}

internal fun completeMissingMaterial(
    source: String,
    missing: Int,
    prior: QuickTaskInboxMaterial?,
    picked: QuickTaskInboxMaterial,
): QuickTaskInboxMaterial {
    require(missing > 0 && picked.text.isNotBlank())
    val text = listOf(source, picked.text).filter(String::isNotBlank).joinToString("\n")
    require(text.length <= QuickTaskDrafts.SOURCE_LIMIT)
    val originals = (prior?.files.orEmpty() + picked.files).distinctBy { it.hash }
    require(originals.size <= QuickTaskInboxFile.MAX_FILES_PER_MATERIAL)
    return requireNotNull(
        QuickTaskInboxMaterial.capture(
            QuickTaskInput.Content(text, missing - 1, fromFile = true),
            picked.receivedAt,
            files = originals,
        ),
    )
}
