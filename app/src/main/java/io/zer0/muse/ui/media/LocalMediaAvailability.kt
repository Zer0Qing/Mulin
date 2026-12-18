package io.zer0.muse.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.media.readableMediaFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Composable
internal fun localMediaAvailable(path: String): Boolean? = key(path) {
    produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) { readableMediaFile(path) != null }
    }.value
}

/** 离线副本允许的操作范围（离线时只暴露这份副本能做的事）。 */
@Serializable
enum class OfflineCopyAction { VIEW, SHARE, EDIT }

/**
 * 最近可读副本的说明（H57）：离线也能知道看的是哪一版、什么时候存的、来源与可操作范围。
 *
 * @property ownerId 归属账号/空间；换账号后旧副本不可见。
 * @property source 来源标识（会话/工件/远端路径），撤权后据此判定不可见。
 */
@Serializable
data class OfflineCopyMeta(
    val key: String,
    val version: String,
    val source: String,
    val ownerId: String,
    val cachedAt: Long,
    val byteLength: Long,
    val sha256: String,
    val actions: List<OfflineCopyAction> = listOf(OfflineCopyAction.VIEW),
)

/** 读取离线副本的结果。 */
sealed interface OfflineCopyState {
    data class Ready(val meta: OfflineCopyMeta, val bytes: ByteArray) : OfflineCopyState

    data class Unavailable(val reason: OfflineCopyUnavailable) : OfflineCopyState
}

enum class OfflineCopyUnavailable {
    /** 还没存过副本。 */
    NOT_CACHED,

    /** 副本属于另一个账号。 */
    OWNER_CHANGED,

    /** 来源已撤权（例如站点授权被撤回），旧缓存不可见。 */
    REVOKED,

    /** 副本损坏：只重取这一项，不影响其它副本。 */
    CORRUPT,
}

/**
 * 离线可读副本仓库。
 *
 * 写入用 [AtomicFileStore] 原子替换：写到一半断掉时原有完整副本仍在。
 * 每个条目单独校验长度与摘要，坏掉的只是那一项（返回 [OfflineCopyUnavailable.CORRUPT] 供重取）。
 */
object OfflineCopyStore {

    private const val TAG = "OfflineCopyStore"
    private const val META_SUFFIX = ".meta.json"

    fun save(
        dir: File,
        key: String,
        version: String,
        source: String,
        ownerId: String,
        bytes: ByteArray,
        actions: List<OfflineCopyAction> = listOf(OfflineCopyAction.VIEW),
        cachedAt: Long = System.currentTimeMillis(),
    ): OfflineCopyMeta? {
        if (key.isBlank() || ownerId.isBlank()) return null
        val meta = OfflineCopyMeta(
            key = key,
            version = version,
            source = source,
            ownerId = ownerId,
            cachedAt = cachedAt,
            byteLength = bytes.size.toLong(),
            sha256 = Hashing.sha256Hex(bytes),
            actions = actions,
        )
        val previous = runCatching { readMeta(dir, key) }.getOrNull()
        return runCatching {
            AtomicFileStore.writeBytes(contentFile(dir, key, version), bytes)
            AtomicFileStore.writeText(metaFile(dir, key), AppJson.encodeToString(OfflineCopyMeta.serializer(), meta))
            meta
        }.onFailure { error ->
            Logger.w(TAG, "离线副本写入失败: ${error.message}")
            // 新副本写失败时把旧说明恢复回去，旧内容文件本来就没被动过。
            if (previous != null) {
                runCatching {
                    AtomicFileStore.writeText(
                        metaFile(dir, key),
                        AppJson.encodeToString(OfflineCopyMeta.serializer(), previous),
                    )
                }
            }
        }.getOrNull()
    }

    fun read(
        dir: File,
        key: String,
        ownerId: String,
        revokedSources: Set<String> = emptySet(),
    ): OfflineCopyState {
        if (key.isBlank()) return OfflineCopyState.Unavailable(OfflineCopyUnavailable.NOT_CACHED)
        val meta = readMeta(dir, key)
            ?: return OfflineCopyState.Unavailable(OfflineCopyUnavailable.NOT_CACHED)
        if (meta.ownerId != ownerId) return OfflineCopyState.Unavailable(OfflineCopyUnavailable.OWNER_CHANGED)
        if (meta.source in revokedSources) return OfflineCopyState.Unavailable(OfflineCopyUnavailable.REVOKED)
        val bytes = contentFile(dir, key, meta.version).takeIf { it.isFile }?.readBytes()
            ?: return OfflineCopyState.Unavailable(OfflineCopyUnavailable.CORRUPT)
        val intact = bytes.size.toLong() == meta.byteLength && Hashing.sha256Hex(bytes) == meta.sha256
        return if (intact) OfflineCopyState.Ready(meta, bytes)
        else OfflineCopyState.Unavailable(OfflineCopyUnavailable.CORRUPT)
    }

    /** 只丢掉损坏/失效的这一项内容，其它副本不动（下次联网按需重取）。 */
    fun invalidate(dir: File, key: String) {
        val meta = readMeta(dir, key) ?: return
        runCatching { contentFile(dir, key, meta.version).delete() }
        runCatching { metaFile(dir, key).delete() }
        Logger.w(TAG, "已清理损坏的离线副本: $key")
    }

    private fun readMeta(dir: File, key: String): OfflineCopyMeta? {
        val file = metaFile(dir, key)
        if (!file.isFile) return null
        return runCatching {
            AppJson.decodeFromString(OfflineCopyMeta.serializer(), file.readText())
        }.onFailure { error -> Logger.w(TAG, "离线副本说明损坏: ${error.message}") }.getOrNull()
            ?.takeIf { it.key == key }
    }

    private fun readContent(dir: File, meta: OfflineCopyMeta): ByteArray? =
        contentFile(dir, meta.key, meta.version).takeIf { it.isFile }?.readBytes()

    private fun metaFile(dir: File, key: String): File = File(dir, fileStem(key) + META_SUFFIX)

    private fun contentFile(dir: File, key: String, version: String): File =
        File(dir, fileStem(key) + "." + fileStem(version) + ".bin")

    private fun fileStem(value: String): String = Hashing.sha256Hex(value).take(16)
}
