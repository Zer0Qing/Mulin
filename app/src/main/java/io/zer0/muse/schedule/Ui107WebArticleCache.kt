package io.zer0.muse.schedule

import android.util.AtomicFile
import io.zer0.common.Hashing
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class Ui107WebCachedArticle(
    val url: String,
    val scope: Ui107WebScope,
    val grant: String,
    val title: String,
    val paragraphs: List<String>,
    val publishedOn: String?,
    val fetchedAt: Long,
)

/**
 * 资讯正文独立短期缓存，与索引账本隔离，避免整账本写放大。
 */
internal class Ui107WebArticleCache(private val dir: File) {
    private val mutex = Mutex()

    suspend fun read(url: String, scope: Ui107WebScope, grant: String, now: Long): Ui107WebCachedArticle? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val file = fileFor(url)
                if (!file.exists()) return@withLock null
                val cached = runCatching {
                    Json.decodeFromString(Ui107WebCachedArticle.serializer(), AtomicFile(file).readFully().decodeToString())
                }.getOrNull() ?: run {
                    file.delete()
                    return@withLock null
                }
                val valid = cached.url == url &&
                    cached.scope == scope &&
                    cached.grant == grant &&
                    now in cached.fetchedAt until (cached.fetchedAt + CACHE_TTL_MS) &&
                    cached.paragraphs.isNotEmpty()
                if (!valid) {
                    file.delete()
                    return@withLock null
                }
                cached
            }
        }

    suspend fun write(article: Ui107WebCachedArticle, stillAllowed: () -> Boolean = { true }): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!stillAllowed()) return@withLock false
                if (!dir.exists() && !dir.mkdirs()) return@withLock false
                val target = AtomicFile(fileFor(article.url))
                val stream = target.startWrite()
                try {
                    val encoded = Json.encodeToString(Ui107WebCachedArticle.serializer(), article).encodeToByteArray()
                    stream.write(encoded)
                    stream.fd.sync()
                    if (!stillAllowed()) {
                        target.failWrite(stream)
                        return@withLock false
                    }
                    target.finishWrite(stream)
                    enforceFileLimitLocked()
                    true
                } catch (error: Exception) {
                    target.failWrite(stream)
                    Logger.w(TAG, "Could not persist cached article body")
                    false
                }
            }
        }

    suspend fun remove(url: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            fileFor(url).delete()
        }
    }

    suspend fun prune(valid: (Ui107WebScope, String) -> Boolean, now: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val files = dir.listFiles().orEmpty()
            for (file in files) {
                if (!file.isFile || !file.name.endsWith(".json")) continue
                val cached = runCatching {
                    Json.decodeFromString(Ui107WebCachedArticle.serializer(), AtomicFile(file).readFully().decodeToString())
                }.getOrNull()
                val keep = cached != null &&
                    valid(cached.scope, cached.grant) &&
                    now in cached.fetchedAt until (cached.fetchedAt + CACHE_TTL_MS) &&
                    Ui107WebEvidence.originalUrl(cached.url)?.toString() == cached.url
                if (!keep) file.delete()
            }
        }
    }

    private fun enforceFileLimitLocked() {
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }.orEmpty()
        if (files.size <= MAX_CACHED_ARTICLES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_ARTICLES)
            .forEach { it.delete() }
    }

    private fun fileFor(url: String): File = File(dir, "${Hashing.sha256Hex(url)}.json")

    private companion object {
        const val TAG = "Ui107WebArticleCache"
        const val CACHE_TTL_MS = 24 * 60 * 60 * 1_000L
        const val MAX_CACHED_ARTICLES = 48
    }
}
