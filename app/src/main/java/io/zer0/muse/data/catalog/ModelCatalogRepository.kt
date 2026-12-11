package io.zer0.muse.data.catalog

import android.content.Context
import android.util.AtomicFile
import io.zer0.ai.registry.ModelRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import io.zer0.ai.core.ModelCatalog
import io.zer0.ai.core.ModelCatalogLoader
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 保留最后一次完整目录，并在缓存提交后更新投影和兼容性查询。 */
class ModelCatalogRepository(
    private val context: Context,
    private val fetchCatalog: (() -> String?)? = null,
) {
    companion object {
        private const val TAG = "ModelCatalogRepo"
        const val REMOTE_URL = "https://museai.ltd/api/model-catalog.json"
        private const val CACHE_FILE = "model-catalog.json"
        private const val ASSET_FILE = "model-catalog.json"
        private const val TIMEOUT_MS = 10_000
    }

    private val cacheFile = AtomicFile(File(context.filesDir, CACHE_FILE))
    private val stateLock = Any()
    private val refreshLock = Any()
    private val revisions = MutableStateFlow(0L)
    val changes = revisions.asStateFlow()

    private data class Snapshot(val catalog: ModelCatalog, val fromCache: Boolean)

    @Volatile
    private var snapshot: Snapshot? = null

    fun builtIn(): ModelCatalog = runCatching {
        context.assets.open(ASSET_FILE).bufferedReader().use { ModelCatalogLoader.loadOrEmpty(it.readText()) }
    }.getOrElse {
        Logger.w(TAG, "读取内置模型目录失败", it)
        ModelCatalog()
    }

    fun cached(): ModelCatalog? = synchronized(stateLock) {
        if (!cacheFile.baseFile.exists() && !File(cacheFile.baseFile.path + ".bak").exists()) {
            return@synchronized null
        }
        runCatching { ModelCatalogLoader.loadOrEmpty(cacheFile.readFully().decodeToString()) }
            .onFailure { Logger.w(TAG, "读取模型目录缓存失败", it) }
            .getOrNull()?.takeIf { it.providers.isNotEmpty() }
    }

    private fun currentSnapshot(): Snapshot = snapshot ?: synchronized(stateLock) {
        snapshot ?: cached().let { cached ->
            Snapshot(cached ?: builtIn(), cached != null).also {
                ModelRegistry.installCatalog(it.catalog)
                snapshot = it
            }
        }
    }

    fun current(): ModelCatalog = currentSnapshot().catalog

    fun refresh(): RefreshResult = synchronized(refreshLock) {
        val remoteText = runCatching {
            if (fetchCatalog == null) httpGet(REMOTE_URL) else fetchCatalog.invoke()
        }.onFailure { Logger.w(TAG, "拉取模型目录失败", it) }.getOrNull()
            ?: return@synchronized RefreshResult(ok = false, message = "网络请求失败")
        val remote = ModelCatalogLoader.loadOrEmpty(remoteText)
        if (remote.providers.isEmpty() || publishedAt(remote) == null) {
            return@synchronized RefreshResult(ok = false, message = "远程目录为空或格式不合法")
        }

        synchronized(stateLock) {
            val current = currentSnapshot()
            if ((remote == current.catalog && current.fromCache) || isOlder(remote, current.catalog)) {
                RefreshResult(ok = true, message = "已是最新(${current.catalog.publishedAt})")
            } else {
                saveSnapshot(remoteText, remote)
            }
        }
    }

    private fun saveSnapshot(text: String, catalog: ModelCatalog): RefreshResult {
        return runCatching {
            AtomicFileStore.writeText(cacheFile.baseFile, text)
            check(cacheFile.readFully().decodeToString() == text)
            ModelRegistry.installCatalog(catalog)
            snapshot = Snapshot(catalog, fromCache = true)
            revisions.value += 1
            RefreshResult(ok = true, updated = true, message = "已更新到 ${catalog.publishedAt}")
        }.getOrElse {
            Logger.w(TAG, "写入模型目录缓存失败", it)
            RefreshResult(ok = false, message = "写入缓存失败")
        }
    }

    private fun publishedAt(catalog: ModelCatalog): Instant? =
        runCatching { Instant.parse(catalog.publishedAt) }.getOrNull()

    private fun isOlder(remote: ModelCatalog, current: ModelCatalog): Boolean {
        val latest = publishedAt(current) ?: return false
        val incoming = publishedAt(remote) ?: return true
        return incoming < latest
    }

    fun status(): CatalogStatus = currentSnapshot().let { snapshot ->
        val catalog = snapshot.catalog
        CatalogStatus(
            publishedAt = catalog.publishedAt,
            providerCount = catalog.providers.size,
            modelCount = catalog.providers.values.sumOf { it.size },
            fromCache = snapshot.fromCache,
        )
    }

    private fun httpGet(url: String): String? {
        val conn = URL(url).openConnection() as? HttpURLConnection ?: return null
        return try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}

/** 拉取结果。 */
data class RefreshResult(
    val ok: Boolean,
    val updated: Boolean = false,
    val message: String,
)

/** 目录状态摘要。 */
data class CatalogStatus(
    val publishedAt: String,
    val providerCount: Int,
    val modelCount: Int,
    /** true = 来自缓存(曾成功拉取);false = 内置目录。 */
    val fromCache: Boolean,
)
