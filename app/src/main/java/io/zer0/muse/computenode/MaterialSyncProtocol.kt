package io.zer0.muse.computenode

import io.zer0.common.Hashing
import io.zer0.muse.quicktask.MaterialPackageSigner
import io.zer0.muse.quicktask.MaterialResultPackage
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Base64

internal val MATERIAL_SYNC_DIGEST = Regex("[a-f0-9]{64}")
internal const val MATERIAL_SYNC_PAGE_SIZE = 48
internal const val MATERIAL_SYNC_REPLY_BYTES = 64L * 1024L

@Serializable
internal data class MaterialSyncReceipt(val recipient: String, val sender: String, val sha256: String, val bytes: Long) {
    init {
        require(recipient.matches(MATERIAL_SYNC_DIGEST) && sender.matches(MATERIAL_SYNC_DIGEST) && recipient != sender)
        require(sha256.matches(MATERIAL_SYNC_DIGEST) && bytes in 1..MaterialResultPackage.MAX_ARCHIVE_BYTES)
    }

    fun uploadHeaders(signer: MaterialPackageSigner): Map<String, String> {
        require(signer.materialSyncFingerprint() == sender)
        return signer.materialSyncProof("muse-material-sync-v1\n$recipient\n$sha256\n$bytes") + ("X-Muse-Material-Bytes" to bytes.toString())
    }

    fun acknowledgementHeaders(signer: MaterialPackageSigner): Map<String, String> {
        require(signer.materialSyncFingerprint() == recipient)
        return signer.materialSyncProof("muse-material-sync-ack-v1\n$recipient\n$sha256")
    }

    companion object {
        fun inspect(recipient: String, signer: MaterialPackageSigner, file: File): MaterialSyncReceipt {
            val bytes = file.length()
            require(bytes in 1..MaterialResultPackage.MAX_ARCHIVE_BYTES)
            return MaterialSyncReceipt(recipient, signer.materialSyncFingerprint(), Hashing.sha256Hex(file), bytes)
        }
    }
}

@Serializable
internal data class MaterialSyncPage(val recipient: String, val deliveries: List<MaterialSyncReceipt>, val next: String? = null) {
    fun matches(expected: String, after: String?): Boolean = recipient == expected &&
        deliveries.size <= MATERIAL_SYNC_PAGE_SIZE &&
        deliveries.all { it.recipient == expected && (after == null || it.sha256 > after) } &&
        deliveries.zipWithNext().all { (left, right) -> left.sha256 < right.sha256 } &&
        (
            next == null || next.matches(MATERIAL_SYNC_DIGEST) && (after == null || next > after) &&
                (deliveries.isEmpty() || next >= deliveries.last().sha256)
            )
}

@Serializable
internal data class MaterialSyncAcknowledgement(val recipient: String, val sha256: String, val received: Boolean)

internal fun MaterialPackageSigner.materialSyncFingerprint(): String = Hashing.sha256Hex(publicKey.encoded)

private fun MaterialPackageSigner.materialSyncProof(message: String): Map<String, String> {
    val encoder = Base64.getEncoder()
    return mapOf(
        "X-Muse-Material-Key" to encoder.encodeToString(publicKey.encoded),
        "X-Muse-Material-Signature" to encoder.encodeToString(sign(message.encodeToByteArray())),
    )
}
