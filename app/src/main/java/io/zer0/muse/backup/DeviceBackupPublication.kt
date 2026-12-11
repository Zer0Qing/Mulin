package io.zer0.muse.backup

import io.zer0.common.Hashing
import io.zer0.common.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface DeviceBackupPublishResult {
    data class Published(val head: BackupHeadRead.Stored) : DeviceBackupPublishResult
    data object Conflicted : DeviceBackupPublishResult
    data object ConditionalWriteUnavailable : DeviceBackupPublishResult
    data object SnapshotNotVerified : DeviceBackupPublishResult
    data object ManifestNotVerified : DeviceBackupPublishResult
    data object HeadNotVerified : DeviceBackupPublishResult
}

internal class DeviceBackupPublication(private val storage: DeviceBackupObjectStore) {
    suspend fun readHead(): BackupHeadRead = withContext(Dispatchers.IO) { storage.readHead(HEAD_NAME) }

    private suspend fun readArchivedManifest(sha256: String): BackupHeadRead.Stored? {
        val manifest = storage.readHead(manifestName(sha256)) as? BackupHeadRead.Stored ?: return null
        return manifest.takeIf { Hashing.sha256Hex(it.bytes) == sha256 }
    }

    suspend fun readManifest(sha256: String): ByteArray? = withContext(Dispatchers.IO) {
        readArchivedManifest(sha256)?.bytes
    }

    suspend fun publish(
        snapshot: DeviceBackupBlob,
        encryptedSnapshot: File,
        expected: BackupObjectRevision,
        signedHead: ByteArray,
    ): DeviceBackupPublishResult = withContext(Dispatchers.IO) {
        check(encryptedSnapshot.isFramedEncryptedBackup())
        val pointer = signedHead.copyOf()
        require(pointer.size in 1..DEVICE_BACKUP_HEAD_LIMIT)
        val manifestDigest = Hashing.sha256Hex(pointer)
        val before = storage.readHead(HEAD_NAME)
        if (before is BackupHeadRead.Unavailable) return@withContext DeviceBackupPublishResult.HeadNotVerified
        if (before is BackupHeadRead.Stored && before.bytes.contentEquals(pointer)) {
            return@withContext when {
                !storage.readSnapshot(snapshot) -> DeviceBackupPublishResult.SnapshotNotVerified
                readArchivedManifest(manifestDigest) == null -> DeviceBackupPublishResult.ManifestNotVerified
                else -> DeviceBackupPublishResult.Published(before)
            }
        }
        val observed = if (before is BackupHeadRead.Stored) before.revision else BackupObjectRevision.Absent
        if (observed != expected) return@withContext DeviceBackupPublishResult.Conflicted
        if (DeviceBackupBlob.inspect(snapshot.id, encryptedSnapshot) != snapshot) {
            return@withContext DeviceBackupPublishResult.SnapshotNotVerified
        }
        if (!supportsConditionalWrites()) return@withContext DeviceBackupPublishResult.ConditionalWriteUnavailable
        currentCoroutineContext().ensureActive()

        // A lost response can leave the immutable object present. Always verify it before writing the head.
        storage.writeSnapshot(snapshot, encryptedSnapshot)
        if (!storage.readSnapshot(snapshot)) return@withContext DeviceBackupPublishResult.SnapshotNotVerified
        currentCoroutineContext().ensureActive()
        storage.writeHead(manifestName(manifestDigest), pointer, BackupObjectRevision.Absent)
        if (readArchivedManifest(manifestDigest) == null) return@withContext DeviceBackupPublishResult.ManifestNotVerified
        currentCoroutineContext().ensureActive()
        val write = storage.writeHead(HEAD_NAME, pointer, expected)
        val after = storage.readHead(HEAD_NAME)
        when {
            after is BackupHeadRead.Stored && after.bytes.contentEquals(pointer) -> DeviceBackupPublishResult.Published(after)
            write == BackupObjectWrite.Conflict -> DeviceBackupPublishResult.Conflicted
            else -> DeviceBackupPublishResult.HeadNotVerified
        }
    }

    suspend fun downloadVerified(snapshot: DeviceBackupBlob, target: File): Boolean = withContext(Dispatchers.IO) {
        val parent = requireNotNull(target.absoluteFile.parentFile)
        val staged = try {
            File.createTempFile("muse-device-restore-", ".tmp", parent)
        } catch (failure: IOException) {
            Logger.w(TAG, "Unable to stage backup download", failure)
            return@withContext false
        }
        try {
            if (!storage.readSnapshot(snapshot, staged)) return@withContext false
            currentCoroutineContext().ensureActive()
            Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            true
        } catch (failure: IOException) {
            Logger.w(TAG, "Unable to publish verified backup download", failure)
            false
        } finally {
            if (staged.exists() && !staged.delete()) Logger.w(TAG, "Unable to remove staged backup download")
        }
    }

    private suspend fun supportsConditionalWrites(): Boolean {
        val probe = "muse-device-write-probe-${UUID.randomUUID()}.json"
        val initial = "{\"probe\":1}".encodeToByteArray()
        val replacement = "{\"probe\":2}".encodeToByteArray()
        try {
            if (storage.writeHead(probe, initial, BackupObjectRevision.Absent) != BackupObjectWrite.Written) return false
            val current = storage.readHead(probe) as? BackupHeadRead.Stored ?: return false
            if (!current.bytes.contentEquals(initial)) return false
            if (storage.writeHead(probe, replacement, BackupObjectRevision.Absent) != BackupObjectWrite.Conflict) return false
            val stale = BackupObjectRevision.Stored("\"muse-mismatch-${UUID.randomUUID()}\"")
            if (storage.writeHead(probe, replacement, stale) != BackupObjectWrite.Conflict) return false
            if (storage.writeHead(probe, replacement, current.revision) != BackupObjectWrite.Written) return false
            val updated = storage.readHead(probe) as? BackupHeadRead.Stored ?: return false
            return updated.revision != current.revision && updated.bytes.contentEquals(replacement)
        } finally {
            // Probe cleanup failure leaves only a small object with no backup data.
            if (!storage.deleteProbe(probe)) Logger.w(TAG, "Unable to remove conditional-write probe")
        }
    }

    companion object {
        private const val TAG = "DeviceBackupPublication"
        internal const val HEAD_NAME = "muse-device-backup-head.json"

        internal fun manifestName(sha256: String): String {
            require(isBackupDigest(sha256))
            return "muse-device-access-$sha256.json"
        }
    }
}

private fun File.isFramedEncryptedBackup(): Boolean = inputStream().buffered().use { input ->
    val header = "MENC".encodeToByteArray() + FramedBackupCrypto.VERSION.toByte()
    header.all { byte -> input.read() == byte.toInt() }
}
