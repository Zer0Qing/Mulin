package io.zer0.muse.backup

import io.zer0.common.Hashing
import java.io.File
import java.io.IOException
import java.util.UUID
import okhttp3.Response
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.sink

internal const val DEVICE_BACKUP_HEAD_LIMIT = 128 * 1024

internal sealed interface BackupObjectRevision {
    data object Absent : BackupObjectRevision

    data class Stored(val etag: String) : BackupObjectRevision {
        init {
            require(etag.length in 3..256 && etag.first() == '"' && etag.last() == '"')
            require(etag.drop(1).dropLast(1).all { it in '!'..'~' && it != '"' })
        }
    }

    fun requestHeader(): Pair<String, String> = when (this) {
        Absent -> "if-none-match" to "*"
        is Stored -> "if-match" to etag
    }
}

internal sealed interface BackupHeadRead {
    data object Absent : BackupHeadRead
    data class Stored(val bytes: ByteArray, val revision: BackupObjectRevision.Stored) : BackupHeadRead
    data object Unavailable : BackupHeadRead
}

internal enum class BackupObjectWrite {
    Written,
    Conflict,
    Unavailable,
}

internal data class DeviceBackupBlob(val id: UUID, val bytes: Long, val sha256: String) {
    init {
        require(bytes > 0)
        require(isBackupDigest(sha256))
    }

    val name: String get() = "muse-device-snapshot-$id.menc"

    companion object {
        fun inspect(id: UUID, file: File): DeviceBackupBlob = DeviceBackupBlob(id, file.length(), Hashing.sha256Hex(file))
    }
}

internal fun isBackupDigest(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

internal interface DeviceBackupObjectStore {
    suspend fun readHead(name: String): BackupHeadRead
    suspend fun writeHead(name: String, body: ByteArray, expected: BackupObjectRevision): BackupObjectWrite
    suspend fun writeSnapshot(snapshot: DeviceBackupBlob, file: File): BackupObjectWrite
    suspend fun readSnapshot(snapshot: DeviceBackupBlob, target: File? = null): Boolean
    suspend fun deleteProbe(name: String): Boolean
}

internal fun Response.readBackupHead(): BackupHeadRead {
    if (code == 404) return BackupHeadRead.Absent
    if (code != 200) return BackupHeadRead.Unavailable
    val etag = headers.values("ETag").singleOrNull() ?: return BackupHeadRead.Unavailable
    val revision = try {
        BackupObjectRevision.Stored(etag)
    } catch (_: IllegalArgumentException) {
        // A weak or invalid validator cannot protect a later conditional update.
        return BackupHeadRead.Unavailable
    }
    val source = body?.source() ?: return BackupHeadRead.Unavailable
    if (source.request(DEVICE_BACKUP_HEAD_LIMIT.toLong() + 1L) || source.exhausted()) return BackupHeadRead.Unavailable
    return BackupHeadRead.Stored(source.readByteArray(), revision)
}

internal fun Response.backupWriteOutcome(): BackupObjectWrite = when (code) {
    200, 201, 204 -> BackupObjectWrite.Written
    409, 412 -> BackupObjectWrite.Conflict
    else -> BackupObjectWrite.Unavailable
}

internal fun Response.readVerifiedBackupSnapshot(snapshot: DeviceBackupBlob, stagedTarget: File?): Boolean {
    if (code != 200) return false
    if (snapshot.bytes !in 0L..(MAX_PORTABLE_BYTES + BACKUP_FREE_SPACE_RESERVE)) return false
    if (stagedTarget != null && (stagedTarget.absoluteFile.parentFile?.usableSpace ?: 0L) < snapshot.bytes + BACKUP_FREE_SPACE_RESERVE) return false
    val payload = body ?: return false
    val reportedLength = payload.contentLength()
    if (reportedLength >= 0L && reportedLength != snapshot.bytes) return false
    val source = payload.source()
    val sink = HashingSink.sha256(stagedTarget?.sink() ?: blackholeSink())
    return sink.buffer().use { output ->
        output.write(source, snapshot.bytes)
        if (!source.exhausted()) throw IOException("Backup snapshot exceeded its declared length")
        output.flush()
        sink.hash.hex() == snapshot.sha256
    }
}
