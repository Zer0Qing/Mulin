package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

@Serializable
internal data class DeviceBackupArchive(val id: String, val bytes: Long, val sha256: String) {
    fun blob(): DeviceBackupBlob = DeviceBackupBlob(canonicalBackupUuid(id), bytes, sha256)

    companion object {
        fun fromBlob(blob: DeviceBackupBlob) = DeviceBackupArchive(blob.id.toString(), blob.bytes, blob.sha256)
    }
}

@Serializable
internal data class DeviceBackupRecipient(val identity: DeviceBackupPublicIdentity, val wrappedKey: String)

@Serializable
internal data class DeviceBackupAccessManifest(
    val version: Int,
    val vaultId: String,
    val generation: Long,
    val previous: String?,
    val archive: DeviceBackupArchive,
    val devices: List<DeviceBackupRecipient>,
    val recovery: DeviceBackupRecipient,
    val author: String,
) {
    fun recipient(identity: DeviceBackupPublicIdentity): DeviceBackupRecipient? =
        devices.find { it.identity == identity } ?: recovery.takeIf { it.identity == identity }
}

@Serializable
private data class SignedDeviceBackupAccess(val payload: String, val signature: String)

internal class DeviceBackupVerifiedHead private constructor(
    val manifest: DeviceBackupAccessManifest,
    val digest: String,
) {
    fun openArchiveKey(identity: DeviceBackupIdentity): DeviceBackupDataKey {
        val recipient = requireNotNull(manifest.recipient(identity.public)) { "Device is not authorized for this backup" }
        val packet = identity.unwrap(recipient.wrappedKey)
        try {
            require(packet.size == DeviceBackupDataKey.LENGTH * 2)
            val context = wrapContext(manifest, identity.public)
            require(MessageDigest.isEqual(context, packet.copyOfRange(DeviceBackupDataKey.LENGTH, packet.size)))
            return DeviceBackupDataKey.fromBytes(packet.copyOf(DeviceBackupDataKey.LENGTH))
        } finally {
            packet.fill(0)
        }
    }

    companion object {
        private const val MAX_CHAIN_ADVANCE = 4096

        fun create(
            vaultId: UUID,
            checkpoint: DeviceBackupVerifiedHead?,
            archive: DeviceBackupBlob,
            author: DeviceBackupIdentity,
            devices: List<DeviceBackupPublicIdentity>,
            recovery: DeviceBackupPublicIdentity,
            dataKey: DeviceBackupDataKey,
        ): ByteArray {
            require(devices.size in 1..MAX_BACKUP_RECIPIENTS)
            val previous = checkpoint?.manifest
            val generation = (previous?.generation ?: 0L) + 1L
            require(generation >= 1L)
            val draft = DeviceBackupAccessManifest(
                version = ACCESS_FORMAT,
                vaultId = vaultId.toString(),
                generation = generation,
                previous = checkpoint?.digest,
                archive = DeviceBackupArchive.fromBlob(archive),
                devices = emptyList(),
                recovery = DeviceBackupRecipient(recovery, ""),
                author = author.public.fingerprint,
            )
            val manifest = draft.copy(
                devices = devices.sortedBy { it.fingerprint }.map { wrap(draft, it, dataKey) },
                recovery = wrap(draft, recovery, dataKey),
            )
            validateManifest(manifest)
            if (previous == null) {
                require(manifest.devices.single().identity == author.public)
            } else {
                verifyChange(previous, manifest)
            }
            val payload = AppJson.encodeToString(manifest).encodeToByteArray()
            val encoded = AppJson.encodeToString(
                SignedDeviceBackupAccess(
                    encodeBackupBase64(payload),
                    encodeBackupBase64(author.sign(signingMessage(payload))),
                ),
            ).encodeToByteArray()
            require(encoded.size <= DEVICE_BACKUP_HEAD_LIMIT)
            return encoded
        }

        fun anchor(bytes: ByteArray, vaultId: UUID, digest: String): DeviceBackupVerifiedHead = parse(bytes).also {
            require(it.manifest.vaultId == vaultId.toString() && it.digest == digest) { "Backup trust checkpoint did not match" }
        }

        suspend fun advance(
            checkpoint: DeviceBackupVerifiedHead,
            latest: ByteArray,
            archived: suspend (String) -> ByteArray?,
        ): DeviceBackupVerifiedHead {
            val head = parse(latest)
            val start = checkpoint.manifest.generation
            require(head.manifest.generation >= start && head.manifest.generation - start <= MAX_CHAIN_ADVANCE)
            val ancestor = walkBack(head, start, archived, checkpoint)
            require(ancestor.digest == checkpoint.digest) { "Backup authorization history forked" }
            return head
        }

        suspend fun recover(
            latest: ByteArray,
            kit: DeviceBackupRecoveryKit,
            archived: suspend (String) -> ByteArray?,
        ): DeviceBackupVerifiedHead {
            val head = parse(latest)
            require(head.manifest.generation <= MAX_CHAIN_ADVANCE && head.manifest.vaultId == kit.vaultId)
            val origin = walkBack(head, 1L, archived, null)
            require(origin.manifest.author == kit.founder && origin.manifest.recovery.identity == kit.keys.public)
            return head
        }

        private suspend fun walkBack(
            head: DeviceBackupVerifiedHead,
            floor: Long,
            archived: suspend (String) -> ByteArray?,
            checkpoint: DeviceBackupVerifiedHead?,
        ): DeviceBackupVerifiedHead {
            var child = head
            while (child.manifest.generation > floor) {
                val parentDigest = requireNotNull(child.manifest.previous)
                val parent = if (checkpoint != null && parentDigest == checkpoint.digest) {
                    checkpoint
                } else {
                    val parentBytes = requireNotNull(archived(parentDigest)) { "Backup authorization history is missing" }
                    parse(parentBytes).also { require(it.digest == parentDigest) }
                }
                verifyChange(parent.manifest, child.manifest)
                child = parent
            }
            return child
        }

        private fun parse(bytes: ByteArray): DeviceBackupVerifiedHead {
            require(bytes.size in 1..DEVICE_BACKUP_HEAD_LIMIT)
            val wire = AppJson.decodeFromString<SignedDeviceBackupAccess>(bytes.decodeToString(throwOnInvalidSequence = true))
            val payload = decodeBackupBase64(wire.payload, DEVICE_BACKUP_HEAD_LIMIT)
            val signature = decodeBackupBase64(wire.signature, 80)
            val manifest = AppJson.decodeFromString<DeviceBackupAccessManifest>(payload.decodeToString(throwOnInvalidSequence = true))
            validateManifest(manifest)
            val publisher = if (manifest.author == manifest.recovery.identity.fingerprint) {
                manifest.recovery.identity
            } else {
                requireNotNull(manifest.devices.find { it.identity.fingerprint == manifest.author }).identity
            }
            require(publisher.verify(signingMessage(payload), signature)) { "Invalid backup authorization signature" }
            // The canonical envelope binds the digest to the payload and signature without unsigned JSON fields.
            require(AppJson.encodeToString(wire).encodeToByteArray().contentEquals(bytes))
            return DeviceBackupVerifiedHead(manifest, Hashing.sha256Hex(bytes))
        }

        private fun verifyChange(parent: DeviceBackupAccessManifest, child: DeviceBackupAccessManifest) {
            require(parent.vaultId == child.vaultId && parent.generation < Long.MAX_VALUE && child.generation == parent.generation + 1)
            require(child.recovery.identity == parent.recovery.identity)
            require(child.archive.id != parent.archive.id && child.archive.sha256 != parent.archive.sha256)
            if (child.author == parent.recovery.identity.fingerprint) {
                require(child.devices.size == 1 && child.devices.single().identity !in parent.devices.map { it.identity })
            } else {
                require(parent.devices.any { it.identity.fingerprint == child.author }) { "Backup signing device was revoked" }
            }
        }

        private fun validateManifest(manifest: DeviceBackupAccessManifest) {
            require(manifest.version == ACCESS_FORMAT && manifest.generation >= 1L)
            canonicalBackupUuid(manifest.vaultId)
            require(if (manifest.generation == 1L) manifest.previous == null else manifest.previous?.let(::isBackupDigest) == true)
            manifest.archive.blob()
            require(isBackupDigest(manifest.author) && manifest.devices.size in 1..MAX_BACKUP_RECIPIENTS)
            val recipients = manifest.devices + manifest.recovery
            require(recipients.map { it.identity.signingKey }.toSet().size == recipients.size)
            require(recipients.map { it.identity.recipientKey }.toSet().size == recipients.size)
            recipients.forEach {
                it.identity.validate()
                require(decodeBackupBase64(it.wrappedKey, BACKUP_RSA_BITS / Byte.SIZE_BITS).size == BACKUP_RSA_BITS / Byte.SIZE_BITS)
            }
            require(
                manifest.devices.any { it.identity.fingerprint == manifest.author } ||
                    manifest.author == manifest.recovery.identity.fingerprint,
            )
            if (manifest.generation == 1L) require(manifest.devices.single().identity.fingerprint == manifest.author)
        }

        private fun wrap(
            manifest: DeviceBackupAccessManifest,
            recipient: DeviceBackupPublicIdentity,
            dataKey: DeviceBackupDataKey,
        ): DeviceBackupRecipient = DeviceBackupRecipient(recipient, dataKey.wrapFor(recipient, wrapContext(manifest, recipient)))
    }
}

internal class DeviceBackupDataKey private constructor(private val value: ByteArray) : AutoCloseable {
    private var destroyed = false
    fun password(): String {
        check(!destroyed)
        return encodeBackupBase64(value)
    }

    fun wrapFor(recipient: DeviceBackupPublicIdentity, binding: ByteArray): String {
        check(!destroyed)
        val packet = value + binding
        return try {
            recipient.wrap(packet)
        } finally {
            packet.fill(0)
        }
    }

    override fun close() {
        value.fill(0)
        destroyed = true
    }

    companion object {
        const val LENGTH = 32
        fun create(): DeviceBackupDataKey = fromBytes(ByteArray(LENGTH).also(SecureRandom()::nextBytes))
        fun fromBytes(bytes: ByteArray): DeviceBackupDataKey {
            require(bytes.size == LENGTH)
            return DeviceBackupDataKey(bytes)
        }
    }
}

internal const val MAX_BACKUP_RECIPIENTS = 32
private const val ACCESS_FORMAT = 1

internal fun canonicalBackupUuid(value: String): UUID = UUID.fromString(value).also { require(it.toString() == value) }

private fun signingMessage(payload: ByteArray): ByteArray = "muse-device-backup-access-v1\n".encodeToByteArray() + payload

private fun wrapContext(manifest: DeviceBackupAccessManifest, recipient: DeviceBackupPublicIdentity): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(
        listOf(
            "muse-device-backup-key-v1",
            manifest.vaultId,
            manifest.generation.toString(),
            manifest.archive.id,
            manifest.archive.sha256,
            recipient.fingerprint,
        ).joinToString("\n").encodeToByteArray(),
    )
