package io.zer0.muse.runtime

import android.content.Context
import android.os.Build
import android.os.Process
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

class RuntimeManifestSource(
    private val context: Context,
    private val remoteBaseUrl: String = DEFAULT_REMOTE_BASE,
) {

    suspend fun loadCandidates(
        id: RuntimeId = RuntimeId.UBUNTU_NODE,
        forCatalog: Boolean = false,
        offline: Boolean = false,
    ): List<ManifestCandidate> = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        val abi = primaryAbi()
        val remote = if (offline) null else fetchRemote(abi, id)
        val bundled = loadBundled(abi, id, resolveHosts = !forCatalog)
        Logger.i(TAG, "Manifest lookup: ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)} ms")
        orderCandidates(listOfNotNull(remote) + listOfNotNull(bundled))
    }

    // A bundled digest identifies a local archive without contacting any mirror.
    internal suspend fun localManifest(id: RuntimeId, revision: String, sha256: String?): RuntimeManifest? = withContext(Dispatchers.IO) {
        val abi = primaryAbi()
        loadBundled(abi, id, resolveHosts = false)?.document?.matchingArchive(revision, sha256)
            ?: fetchRemote(abi, id)?.document?.matchingArchive(revision, sha256)
    }

    suspend fun load(id: RuntimeId = RuntimeId.UBUNTU_NODE): RuntimeManifest? {
        val document = loadCandidates(id, forCatalog = true).firstOrNull()?.document ?: return null
        val version = document.versionsOrLegacy().firstOrNull() ?: return null
        return document.toManifest(version)
    }

    // Preview the built-in download size without DNS. Installation still validates each endpoint.
    internal fun bundledManifest(id: RuntimeId = RuntimeId.UBUNTU_NODE): RuntimeManifest? {
        val document = loadBundled(primaryAbi(), id, resolveHosts = false)?.document ?: return null
        val version = document.versionsOrLegacy().firstOrNull() ?: return null
        return document.toManifest(version)
    }

    internal suspend fun hasDownloadableArchive(manifest: RuntimeManifest): Boolean = withContext(Dispatchers.IO) {
        manifest.archive.urls.asReversed().any { url ->
            currentCoroutineContext().ensureActive()
            try {
                val connection = GuardedHttpConnector.openGuarded(url, maxRedirects = 3) {
                    it.requestMethod = "HEAD"
                    it.instanceFollowRedirects = false
                    it.connectTimeout = ARCHIVE_HEAD_TIMEOUT_MS
                    it.readTimeout = ARCHIVE_HEAD_TIMEOUT_MS
                    it.setRequestProperty("Accept-Encoding", "identity")
                }
                try {
                    connection.responseCode == 200 &&
                        connection.getHeaderField("Content-Length")?.toLongOrNull() == manifest.archive.sizeBytes
                } finally {
                    connection.disconnect()
                }
            } catch (error: IOException) {
                Logger.i(TAG, "运行环境包暂不可用：${error.javaClass.simpleName}")
                false
            } catch (error: IllegalArgumentException) {
                Logger.i(TAG, "已拒绝无效的运行环境下载线路")
                false
            }
        }
    }

    private suspend fun fetchRemote(abi: String, id: RuntimeId): ManifestCandidate? = withContext(Dispatchers.IO) {
        val url = "$remoteBaseUrl/manifest-$abi.json"
        try {
            val connection = GuardedHttpConnector.openGuarded(url) { connection ->
                connection.connectTimeout = REMOTE_TIMEOUT_MS
                connection.readTimeout = REMOTE_TIMEOUT_MS
                connection.instanceFollowRedirects = false
            }
            try {
                val status = connection.responseCode
                GuardedHttpConnector.checkResolved(connection.url.toString(), connection)
                if (status !in 200..299) {
                    Logger.i(TAG, "远程清单不可用（HTTP $status），改用内置")
                    return@withContext null
                }
                val raw = connection.inputStream.bufferedReader().use { it.readText() }
                validateCandidate(raw, "remote:$url", abi, id)
            } finally {
                connection.disconnect()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Logger.i(TAG, "远程清单请求失败: ${error.message}")
            null
        } catch (error: SecurityException) {
            Logger.w(TAG, "无法访问远程清单，继续读取内置版本", error)
            null
        } catch (error: IllegalArgumentException) {
            Logger.i(TAG, "远程清单请求失败: ${error.message}")
            null
        }
    }

    private fun loadBundled(abi: String, id: RuntimeId, resolveHosts: Boolean = true): ManifestCandidate? {
        val path = "runtime/manifest-$abi.json"
        val raw = try {
            context.assets.open(path).bufferedReader().use { it.readText() }
        } catch (error: IOException) {
            Logger.w(TAG, "读取内置清单失败: $path (${error.message})")
            return null
        } catch (error: SecurityException) {
            Logger.w(TAG, "读取内置清单失败: $path (${error.message})")
            return null
        }
        return validateCandidate(raw, "bundled:$path", abi, id, resolveHosts)
    }

    private fun validateCandidate(
        raw: String,
        source: String,
        abi: String,
        id: RuntimeId,
        resolveHosts: Boolean = true,
    ): ManifestCandidate? {
        val document = RuntimeManifestDocument.parse(raw)
        if (document == null || document.runtimeId != id.manifestKey) {
            Logger.w(TAG, "清单格式错误或 runtimeId 不匹配: $source")
            return null
        }
        return when (val validation = document.validateFor(abi, resolveHosts)) {
            ManifestValidation.Valid -> ManifestCandidate(document, source)
            is ManifestValidation.Invalid -> {
                Logger.w(TAG, "清单校验失败: $source: ${validation.reasons.joinToString()}")
                null
            }
        }
    }

    internal fun primaryAbi(): String {
        val processAbis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return processAbis.firstOrNull() ?: Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
    }

    companion object {
        fun orderCandidates(candidates: List<ManifestCandidate>): List<ManifestCandidate> {
            val seen = mutableSetOf<String>()
            return candidates.filter { seen.add(it.fingerprint) }
        }

        private const val TAG = "RuntimeManifestSource"
        private const val DEFAULT_REMOTE_BASE = "https://getmulin.com/api/runtime"
        private const val REMOTE_TIMEOUT_MS = 6_000
        private const val ARCHIVE_HEAD_TIMEOUT_MS = 1_500
    }
}
