package io.zer0.muse.workspace

import android.content.Context
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal class WorkspaceSessionTempFiles(cache: File) {
    private val directory = File(cache.canonicalFile, "workspace-session-copies")
    private val lock = Any()
    private val pending = mutableMapOf<String, MutableSet<UUID>>()
    private val leases = mutableMapOf<UUID, String>()
    private val owned = mutableMapOf<String, BasicFileAttributes>()
    private val materializer = SessionTempFileMaterializer(deletePhysicalFile = ::deleteOwned)
    private var prepared = false

    suspend fun <T> use(
        assistantId: String, sessionId: String, source: String, extension: String,
        block: suspend (File, () -> Boolean) -> T,
    ): T? = withContext(Dispatchers.IO) {
        require(extension.matches(Regex("[a-zA-Z0-9]{1,12}")))
        val token = UUID.randomUUID()
        val file = File(directory, "copy-$token.$extension")
        try {
            val lease = synchronized(lock) {
                prepare()
                pending.getOrPut(sessionId) { mutableSetOf() }.add(token)
                Files.createFile(file.toPath())
                owned[file.path] = attributes(file)
                materializer.materialize(assistantId, sessionId, source, file.path).also {
                    leases[token] = it.leaseId
                }
            }
            try {
                materializer.withLease(lease.leaseId, assistantId, sessionId) {
                    val current = { synchronized(lock) { pending[sessionId]?.contains(token) == true } }
                    block(file, current).takeIf { current() }
                }
            } finally {
                materializer.releaseLease(lease.leaseId)
            }
        } finally {
            synchronized(lock) {
                leases.remove(token)
                pending[sessionId]?.let {
                    it.remove(token)
                    if (it.isEmpty()) pending.remove(sessionId)
                }
                // 物化登记失败也只清理由本服务独占创建、身份仍相同的文件。
                deleteOwned(file.path)
            }
        }
    }

    internal fun detach(sessionId: String): (() -> Unit)? {
        val revoked = synchronized(lock) {
            pending.remove(sessionId)?.mapNotNull { leases.remove(it) }.orEmpty()
        }
        if (revoked.isEmpty()) return null
        return { revoked.forEach(materializer::releaseLease) }
    }

    private fun prepare() {
        Files.createDirectories(directory.toPath())
        check(!Files.isSymbolicLink(directory.toPath()) && directory.canonicalFile == directory)
        if (prepared) return
        directory.listFiles().orEmpty().forEach { orphan ->
            if (copyName.matches(orphan.name) && Files.isRegularFile(orphan.toPath(), NOFOLLOW_LINKS)) {
                if (!orphan.delete()) Logger.w("WorkspaceTemp", "无法清理上次退出遗留的会话副本")
            }
        }
        prepared = true
    }

    private fun deleteOwned(path: String): Boolean = synchronized(lock) {
        val identity = owned.remove(path) ?: return@synchronized true
        val file = File(path)
        if (file.parentFile != directory || !copyName.matches(file.name) ||
            Files.isSymbolicLink(directory.toPath()) || Files.isSymbolicLink(file.toPath())
        ) return@synchronized false
        try {
            val current = attributes(file)
            val sameFile = if (identity.fileKey() != null || current.fileKey() != null) {
                current.fileKey() == identity.fileKey()
            } else {
                current.creationTime() == identity.creationTime()
            }
            if (!current.isRegularFile || !sameFile) return@synchronized false
            Files.deleteIfExists(file.toPath())
            true
        } catch (_: NoSuchFileException) {
            true
        } catch (error: java.io.IOException) {
            Logger.w("WorkspaceTemp", "无法清理会话文件副本", error)
            false
        }
    }

    private fun attributes(file: File) = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    companion object {
        private val copyName = Regex("copy-[0-9a-f-]{36}\\.[a-zA-Z0-9]{1,12}")
        private val instances = mutableMapOf<File, WorkspaceSessionTempFiles>()

        fun forContext(context: Context): WorkspaceSessionTempFiles = synchronized(instances) {
            val cache = context.applicationContext.cacheDir.absoluteFile
            instances.getOrPut(cache) { WorkspaceSessionTempFiles(cache) }
        }

        fun invalidate(context: Context, sessionId: String): (() -> Unit)? {
            val instance = synchronized(instances) { instances[context.applicationContext.cacheDir.absoluteFile] }
            return instance?.detach(sessionId)
        }

        suspend fun release(context: Context, sessionId: String) = withContext(Dispatchers.IO) {
            invalidate(context, sessionId)?.invoke()
            Unit
        }
    }
}
