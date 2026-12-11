package io.zer0.muse.runtime

import kotlinx.serialization.Serializable
import java.io.DataInputStream
import java.io.File

@Serializable
enum class RuntimeInstallOrigin { OFFICIAL, CUSTOM, LOCAL_ARCHIVE }

@Serializable
data class RuntimeGeneration(
    val revision: String,
    val directoryRevision: String,
    val origin: RuntimeInstallOrigin? = null,
)

internal data class RuntimeUpdate(val installed: RuntimeGeneration, val manifest: RuntimeManifest)

internal object RuntimeUpdatePolicy {
    private val officialRevision = Regex("r([1-9][0-9]*)")
    private val abiMachines = mapOf("arm64-v8a" to 183, "armeabi-v7a" to 40, "x86_64" to 62, "x86" to 3)

    suspend fun select(
        installed: RuntimeGeneration,
        hasPython: Boolean,
        candidates: List<ManifestCandidate>,
        id: RuntimeId,
        abi: String,
        canInstall: suspend (RuntimeManifest) -> Boolean,
    ): RuntimeUpdate? {
        val eligible = candidates.asSequence()
            .map(ManifestCandidate::document)
            .flatMap { document -> document.versionsOrLegacy().asSequence().map(document::toManifest) }
            .filter { permits(installed, hasPython, it, id, abi) }
            .sortedByDescending { revisionNumber(it.revision) }
        for (manifest in eligible) {
            if (canInstall(manifest)) return RuntimeUpdate(installed, manifest)
        }
        return null
    }

    fun permits(
        installed: RuntimeGeneration,
        hasPython: Boolean,
        manifest: RuntimeManifest,
        id: RuntimeId,
        abi: String,
    ): Boolean {
        val old = revisionNumber(installed.revision) ?: return false
        val next = revisionNumber(manifest.revision) ?: return false
        return installed.origin in setOf(null, RuntimeInstallOrigin.OFFICIAL) &&
            next > old && manifest.runtimeId == id.manifestKey && manifest.abi == abi && abi in abiMachines &&
            manifest.sourceTrust == RuntimeSourceTrust.CHECKSUM_PINNED &&
            RuntimeManifestDocument.isValidSha256(manifest.archive.sha256) &&
            manifest.archive.urls.isNotEmpty() && manifest.archive.urls.all(RuntimeUrlPolicy::isPublicShape) &&
            manifest.archive.sizeBytes > 0L && manifest.installedBytes > 0L &&
            (!hasPython || !manifest.upstream["python"].isNullOrBlank())
    }

    fun hasTargetNodeAbi(rootfs: File, abi: String): Boolean {
        val machine = abiMachines[abi] ?: return false
        val node = File(rootfs, "usr/local/bin/node")
        if (!node.canonicalFile.toPath().startsWith(rootfs.canonicalFile.toPath())) return false
        val header = ByteArray(20)
        if (node.length() < header.size) return false
        DataInputStream(node.inputStream().buffered()).use { it.readFully(header) }
        return header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[4] == (if (abi in setOf("arm64-v8a", "x86_64")) 2 else 1).toByte() &&
            header[5] == 1.toByte() &&
            (header[18].toInt() and 0xff) + ((header[19].toInt() and 0xff) shl 8) == machine
    }

    private fun revisionNumber(value: String): Long? = officialRevision.matchEntire(value)?.groupValues?.get(1)?.toLongOrNull()
}
