package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.CharacterCodingException
import java.security.GeneralSecurityException
import java.util.UUID

@Serializable
internal class DeviceBackupRecoveryKit(
    val vaultId: String,
    val founder: String,
    val keys: BackupRecoveryKeys,
) {
    init {
        canonicalBackupUuid(vaultId)
        require(isBackupDigest(founder))
    }

    fun encode(): ByteArray = AppJson.encodeToString(this).encodeToByteArray()

    companion object {
        fun create(founder: DeviceBackupPublicIdentity): DeviceBackupRecoveryKit = DeviceBackupRecoveryKit(
            UUID.randomUUID().toString(),
            founder.fingerprint,
            DeviceBackupIdentity.generateRecovery().exportRecoveryKeys(),
        )

        fun decode(bytes: ByteArray): DeviceBackupRecoveryKit = try {
            require(bytes.size in 1..8192)
            AppJson.decodeFromString<DeviceBackupRecoveryKit>(bytes.decodeToString(throwOnInvalidSequence = true))
                .also { it.keys.identity() }
        } catch (_: SerializationException) {
            // Deserialization errors may quote fragments of the recovery key file.
            throw IllegalArgumentException("Invalid backup recovery key file")
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("Invalid backup recovery key file")
        } catch (_: GeneralSecurityException) {
            throw IllegalArgumentException("Invalid backup recovery key file")
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid backup recovery key file")
        }
    }
}

@Serializable
internal data class DeviceBackupInvitation(val vaultId: String, val manifestSha256: String, val recipient: String) {
    init {
        canonicalBackupUuid(vaultId)
        require(isBackupDigest(manifestSha256) && isBackupDigest(recipient))
    }
}

internal sealed interface DeviceBackupAccessChange {
    data object Refresh : DeviceBackupAccessChange
    data class Authorize(val device: DeviceBackupPublicIdentity, val confirmedFingerprint: String) : DeviceBackupAccessChange
    data class Revoke(val fingerprint: String) : DeviceBackupAccessChange
}

internal data class DeviceBackupLocalView(
    val fingerprint: String,
    val manifest: DeviceBackupAccessManifest?,
    val pendingDigest: String?,
) {
    val authorized: Boolean get() = manifest?.devices?.any { it.identity.fingerprint == fingerprint } == true
}

internal class DeviceBackupVault(
    private val directory: File,
    private val publication: DeviceBackupPublication,
    val target: CloudBackupConfig? = null,
    private val identity: () -> DeviceBackupIdentity,
) {
    private fun previewFile(vaultId: String) = File(directory, "verified-${canonicalBackupUuid(vaultId)}.json")
    private val checkpointFile get() = File(directory, "checkpoint.json")
    private val pendingFile get() = File(directory, "pending.json")

    suspend fun publicIdentity(): DeviceBackupPublicIdentity = withContext(Dispatchers.IO) { identity().public }

    suspend fun localView(): DeviceBackupLocalView = locked {
        DeviceBackupLocalView(
            identity().public.fingerprint,
            readCheckpoint()?.manifest,
            readPending()?.let { Hashing.sha256Hex(it.signedBytes()) },
        )
    }

    suspend fun canInitialize(kit: DeviceBackupRecoveryKit): Boolean = locked {
        !checkpointFile.exists() && !pendingFile.exists() && kit.founder == identity().public.fingerprint &&
            publication.readHead() == BackupHeadRead.Absent
    }

    suspend fun newRecoveryKit(): DeviceBackupRecoveryKit = withContext(Dispatchers.IO) {
        DeviceBackupRecoveryKit.create(identity().public)
    }

    suspend fun prepareNewVault(kit: DeviceBackupRecoveryKit, writeArchive: suspend (OutputStream) -> Unit): String = locked {
        check(!pendingFile.exists() && !checkpointFile.exists())
        check(publication.readHead() == BackupHeadRead.Absent)
        val author = identity()
        require(author.public.fingerprint == kit.founder)
        kit.keys.identity()
        stage(
            canonicalBackupUuid(kit.vaultId),
            null,
            BackupObjectRevision.Absent,
            author,
            listOf(author.public),
            kit.keys.public,
            writeArchive,
        )
    }

    suspend fun refresh(): DeviceBackupVerifiedHead = locked { refreshTrustedHead().verified }

    suspend fun prepareChange(change: DeviceBackupAccessChange, writeArchive: suspend (OutputStream) -> Unit): String = locked {
        check(!pendingFile.exists()) { "There is an unfinished backup publication" }
        stageChange(change, automatic = false, writeArchive = writeArchive)
    }

    suspend fun prepareScheduledRefresh(writeArchive: suspend (OutputStream) -> Unit): String? = locked {
        val pending = readPending()
        if (pending != null) {
            return@locked if (pending.automatic) Hashing.sha256Hex(pending.signedBytes()) else null
        }
        stageChange(DeviceBackupAccessChange.Refresh, automatic = true, writeArchive = writeArchive)
    }

    private suspend fun stageChange(
        change: DeviceBackupAccessChange,
        automatic: Boolean,
        writeArchive: suspend (OutputStream) -> Unit,
    ): String {
        val current = refreshTrustedHead()
        val head = current.verified
        val author = identity()
        val members = head.manifest.devices.map { it.identity }
        require(author.public in members) { "Device is not authorized to publish backups" }
        val devices = when (change) {
            DeviceBackupAccessChange.Refresh -> members
            is DeviceBackupAccessChange.Authorize -> {
                require(change.device.fingerprint == change.confirmedFingerprint && change.device !in members)
                change.device.validate()
                members + change.device
            }
            is DeviceBackupAccessChange.Revoke -> {
                require(members.any { it.fingerprint == change.fingerprint } && change.fingerprint != author.public.fingerprint)
                members.filterNot { it.fingerprint == change.fingerprint }
            }
        }
        require(devices.size <= MAX_BACKUP_RECIPIENTS)
        val copyArchive: suspend (OutputStream) -> Unit = when (change) {
            DeviceBackupAccessChange.Refresh -> writeArchive
            is DeviceBackupAccessChange.Authorize, is DeviceBackupAccessChange.Revoke -> { output ->
                openArchive(head, author) { input -> input.copyTo(output) }
            }
        }
        return stage(
            canonicalBackupUuid(head.manifest.vaultId), head, current.remote.revision, author, devices,
            head.manifest.recovery.identity, copyArchive, automatic, change == DeviceBackupAccessChange.Refresh,
        )
    }

    suspend fun createInvitation(fingerprint: String): DeviceBackupInvitation = locked {
        val current = refreshTrustedHead().verified
        require(current.manifest.devices.any { it.identity == identity().public })
        require(current.manifest.devices.any { it.identity.fingerprint == fingerprint })
        DeviceBackupInvitation(current.manifest.vaultId, current.digest, fingerprint)
    }

    suspend fun acceptInvitation(invite: DeviceBackupInvitation, confirmedSha256: String): DeviceBackupVerifiedHead = locked {
        check(!pendingFile.exists())
        val prior = readCheckpoint()
        require(
            prior == null || prior.manifest.vaultId == invite.vaultId && prior.manifest.devices.none { it.identity == identity().public },
        )
        require(invite.manifestSha256 == confirmedSha256 && identity().public.fingerprint == invite.recipient)
        val origin = requireNotNull(publication.readManifest(invite.manifestSha256))
        val checkpoint = DeviceBackupVerifiedHead.anchor(origin, canonicalBackupUuid(invite.vaultId), invite.manifestSha256)
        require(checkpoint.manifest.devices.any { it.identity == identity().public })
        val latest = readRemoteHead()
        val verified = DeviceBackupVerifiedHead.advance(checkpoint, latest.bytes, publication::readManifest)
        (prior ?: readCheckpoint(previewFile(invite.vaultId)))?.let {
            DeviceBackupVerifiedHead.advance(it, latest.bytes, publication::readManifest)
        }
        require(verified.manifest.devices.any { it.identity == identity().public })
        saveCheckpoint(verified, latest.bytes)
        verified
    }

    suspend fun downloadForRestore(target: File, kit: DeviceBackupRecoveryKit?): String = locked {
        val (observed, reader) = if (kit == null) {
            refreshTrustedHead() to identity()
        } else {
            verifyRecoveryHead(kit) to kit.keys.identity()
        }
        val head = observed.verified
        head.openArchiveKey(reader).use { key ->
            check(publication.downloadVerified(head.manifest.archive.blob(), target)) { "Backup archive download could not be verified" }
            if (kit != null) {
                saveCheckpoint(head, observed.remote.bytes, if (checkpointFile.exists()) checkpointFile else previewFile(kit.vaultId))
            }
            key.password()
        }
    }

    suspend fun requireRestoreAccess(archiveSha256: String, kit: DeviceBackupRecoveryKit?) = locked {
        val (observed, reader) = if (kit == null) {
            refreshTrustedHead() to identity()
        } else {
            verifyRecoveryHead(kit) to kit.keys.identity()
        }
        if (observed.verified.manifest.archive.sha256 != archiveSha256) throw BackupRestoreChanged()
        observed.verified.openArchiveKey(reader).close()
    }

    suspend fun prepareRecovery(kit: DeviceBackupRecoveryKit): String = locked {
        check(!pendingFile.exists())
        val recovered = verifyRecoveryHead(kit)
        val checkpoint = recovered.verified
        val recoveryIdentity = kit.keys.identity()
        val replacement = identity().public
        require(checkpoint.manifest.devices.none { it.identity == replacement }) { "Use device authorization on this device" }
        saveCheckpoint(checkpoint, recovered.remote.bytes)
        stage(
            canonicalBackupUuid(kit.vaultId),
            checkpoint,
            recovered.remote.revision,
            recoveryIdentity,
            listOf(replacement),
            kit.keys.public,
            writeArchive = { output -> openArchive(checkpoint, recoveryIdentity) { input -> input.copyTo(output) } },
        )
    }

    suspend fun pendingCollectionTime(digest: String): Long = locked {
        val pending = requireNotNull(readPending())
        check(Hashing.sha256Hex(pending.signedBytes()) == digest)
        pending.collectedAt
    }

    suspend fun pendingDigest(): String? = locked { readPending()?.let { Hashing.sha256Hex(it.signedBytes()) } }

    suspend fun publishPending(confirmedDigest: String): DeviceBackupPublishResult = locked {
        val pending = requireNotNull(readPending())
        val bytes = pending.signedBytes()
        require(Hashing.sha256Hex(bytes) == confirmedDigest)
        val prepared = DeviceBackupVerifiedHead.anchor(bytes, canonicalBackupUuid(pending.vaultId), confirmedDigest)
        val checkpoint = readCheckpoint()
        if (checkpoint == null) {
            require(prepared.manifest.generation == 1L && prepared.manifest.author == identity().public.fingerprint)
        } else if (checkpoint.manifest.generation <= prepared.manifest.generation) {
            DeviceBackupVerifiedHead.advance(checkpoint, bytes, publication::readManifest)
        }

        // A process can die after the cloud accepts the pointer while another device publishes the next one.
        val remote = publication.readHead() as? BackupHeadRead.Stored
        if (remote != null && !remote.bytes.contentEquals(bytes)) {
            val publishedBytes = publication.readManifest(prepared.digest)
            if (publishedBytes?.contentEquals(bytes) == true && includesPreparedHead(prepared, remote)) {
                val latest = DeviceBackupVerifiedHead.advance(checkpoint ?: prepared, remote.bytes, publication::readManifest)
                saveCheckpoint(latest, remote.bytes)
                clearPending(prepared.manifest.archive.blob())
                return@locked DeviceBackupPublishResult.Published(remote)
            }
        }
        if (checkpoint != null && checkpoint.manifest.generation > prepared.manifest.generation) {
            return@locked DeviceBackupPublishResult.Conflicted
        }
        val blob = prepared.manifest.archive.blob()
        val result = publication.publish(blob, stagedArchive(blob), pending.revision(), bytes)
        if (result is DeviceBackupPublishResult.Published) {
            saveCheckpoint(prepared, bytes)
            clearPending(blob)
        }
        result
    }

    suspend fun discardPending(confirmedDigest: String) = locked {
        val pending = requireNotNull(readPending())
        val head = DeviceBackupVerifiedHead.anchor(pending.signedBytes(), canonicalBackupUuid(pending.vaultId), confirmedDigest)
        when (val remote = publication.readHead()) {
            BackupHeadRead.Unavailable -> error("Backup publication cannot be checked")
            BackupHeadRead.Absent -> Unit
            is BackupHeadRead.Stored -> check(!includesPreparedHead(head, remote)) { "Backup has already been published" }
        }
        clearPending(head.manifest.archive.blob())
    }

    private suspend fun includesPreparedHead(prepared: DeviceBackupVerifiedHead, remote: BackupHeadRead.Stored): Boolean = try {
        DeviceBackupVerifiedHead.advance(prepared, remote.bytes, publication::readManifest)
        true
    } catch (invalid: IllegalArgumentException) {
        Logger.w(TAG, "Stored backup does not descend from the pending publication", invalid)
        false
    }

    private suspend fun refreshTrustedHead(): ObservedHead {
        val previous = requireNotNull(readCheckpoint()) { "Backup vault is not enrolled" }
        val latest = readRemoteHead()
        val verified = DeviceBackupVerifiedHead.advance(previous, latest.bytes, publication::readManifest)
        if (verified.digest != previous.digest) saveCheckpoint(verified, latest.bytes)
        return ObservedHead(verified, latest)
    }

    private suspend fun verifyRecoveryHead(kit: DeviceBackupRecoveryKit): ObservedHead {
        val latest = readRemoteHead()
        val trusted = readCheckpoint() ?: readCheckpoint(previewFile(kit.vaultId))
        val verified = if (trusted == null) {
            DeviceBackupVerifiedHead.recover(latest.bytes, kit, publication::readManifest)
        } else {
            DeviceBackupVerifiedHead.advance(trusted, latest.bytes, publication::readManifest).also {
                require(it.manifest.vaultId == kit.vaultId && it.manifest.recovery.identity == kit.keys.public)
            }
        }
        return ObservedHead(verified, latest)
    }

    private suspend fun readRemoteHead(): BackupHeadRead.Stored =
        requireNotNull(publication.readHead() as? BackupHeadRead.Stored) { "No verified backup head could be read" }

    private suspend fun <T> openArchive(
        head: DeviceBackupVerifiedHead,
        reader: DeviceBackupIdentity,
        block: suspend (InputStream) -> T,
    ): T {
        head.openArchiveKey(reader).use { key ->
            check(directory.isDirectory || directory.mkdirs())
            val file = File.createTempFile("read-backup-", ".menc", directory)
            try {
                check(publication.downloadVerified(head.manifest.archive.blob(), file)) { "Backup archive download could not be verified" }
                file.inputStream().buffered().use { input ->
                    val header = ByteArray(5).also(DataInputStream(input)::readFully)
                    require(header.contentEquals("MENC".encodeToByteArray() + FramedBackupCrypto.VERSION.toByte()))
                    FramedBackupCrypto.decryptingStream(input, key.password()).use { verified -> return block(verified) }
                }
            } finally {
                deleteTemporary(file)
            }
        }
    }

    private suspend fun stage(
        vaultId: UUID,
        parent: DeviceBackupVerifiedHead?,
        revision: BackupObjectRevision,
        author: DeviceBackupIdentity,
        devices: List<DeviceBackupPublicIdentity>,
        recovery: DeviceBackupPublicIdentity,
        writeArchive: suspend (OutputStream) -> Unit,
        automatic: Boolean = false,
        collectsData: Boolean = parent == null,
    ): String {
        check(directory.isDirectory || directory.mkdirs())
        val id = UUID.randomUUID()
        val collectedAt = if (collectsData) System.currentTimeMillis() else 0L
        val file = File(directory, "pending-$id.menc")
        try {
            return DeviceBackupDataKey.create().use { dataKey ->
                file.outputStream().use { sink -> FramedBackupCrypto.encryptingStream(sink, dataKey.password()).use { writeArchive(it) } }
                RandomAccessFile(file, "rw").use { it.fd.sync() }
                val archive = DeviceBackupBlob.inspect(id, file)
                val bytes = DeviceBackupVerifiedHead.create(vaultId, parent, archive, author, devices, recovery, dataKey)
                val state =
                    Pending(
                        vaultId.toString(),
                        encodeBackupBase64(bytes),
                        (revision as? BackupObjectRevision.Stored)?.etag,
                        automatic,
                        collectedAt,
                    )
                AtomicFileStore.writeText(pendingFile, AppJson.encodeToString(state))
                Hashing.sha256Hex(bytes)
            }
        } finally {
            if (!pendingFile.exists()) deleteTemporary(file)
        }
    }

    private fun saveCheckpoint(head: DeviceBackupVerifiedHead, bytes: ByteArray, file: File = checkpointFile) {
        AtomicFileStore.writeText(file, AppJson.encodeToString(Checkpoint(head.manifest.vaultId, head.digest, encodeBackupBase64(bytes))))
    }

    private fun readCheckpoint(file: File = checkpointFile): DeviceBackupVerifiedHead? = readState<Checkpoint>(file)?.let {
        DeviceBackupVerifiedHead.anchor(decodeBackupBase64(it.signed, DEVICE_BACKUP_HEAD_LIMIT), canonicalBackupUuid(it.vaultId), it.digest)
    }

    private fun readPending(): Pending? = readState(pendingFile)

    private inline fun <reified T> readState(file: File): T? {
        if (!file.exists()) return null
        require(file.isFile && file.length() in 1L..(DEVICE_BACKUP_HEAD_LIMIT * 2L))
        return AppJson.decodeFromString<T>(file.readText())
    }

    private fun stagedArchive(blob: DeviceBackupBlob) = File(directory, "pending-${blob.id}.menc")

    private fun clearPending(blob: DeviceBackupBlob) {
        check(pendingFile.delete()) { "Unable to clear pending backup publication" }
        deleteTemporary(stagedArchive(blob))
    }

    private fun deleteTemporary(file: File) {
        if (file.exists() && !file.delete()) Logger.w(TAG, "Unable to remove temporary encrypted backup")
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { operation.withLock { block() } }

    @Serializable
    private data class Pending(
        val vaultId: String,
        val signed: String,
        val etag: String?,
        val automatic: Boolean = false,
        val collectedAt: Long = 0,
    ) {
        fun signedBytes() = decodeBackupBase64(signed, DEVICE_BACKUP_HEAD_LIMIT)
        fun revision() = etag?.let { BackupObjectRevision.Stored(it) } ?: BackupObjectRevision.Absent
    }

    @Serializable
    private data class Checkpoint(val vaultId: String, val digest: String, val signed: String)

    private data class ObservedHead(val verified: DeviceBackupVerifiedHead, val remote: BackupHeadRead.Stored)

    private companion object {
        const val TAG = "DeviceBackupVault"
        val operation = Mutex()
    }
}
