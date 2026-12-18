package io.zer0.muse.ui.screen

import java.io.File
import java.io.IOException
import java.nio.file.Files

internal object StorageMaintenance {
    private const val KEEP_RECENT_MS = 24L * 60 * 60 * 1000
    private val disposable = listOf("export", "html_preview")

    fun databaseBytes(directory: File): Long {
        val files = directory.listFiles() ?: throw IOException("Cannot enumerate database files")
        return files.filter { file ->
            file.isFile && !Files.isSymbolicLink(file.toPath()) &&
                listOf(".db", ".db-wal", ".db-shm", ".db-journal").any { file.name.endsWith(it) }
        }.sumOf(File::length)
    }

    // 只清理可重建的分享和预览副本，文件选择器及后台任务可能仍持有其它临时文件。
    fun inspect(
        cache: File,
        clear: Boolean = false,
        now: Long = System.currentTimeMillis(),
        delete: (File) -> Boolean = File::delete,
    ): CacheResult {
        var bytes = 0L
        var failures = 0
        fun visit(file: File, depth: Int): Boolean {
            if (Files.isSymbolicLink(file.toPath())) return false
            if (depth > 64) throw IOException("Cache nesting limit exceeded")
            if (file.isDirectory) {
                val entries = file.listFiles() ?: throw IOException("Cannot enumerate cache")
                var empty = true
                entries.forEach { if (!visit(it, depth + 1)) empty = false }
                if (!clear || !empty || depth == 0) return false
            } else if (!file.isFile || file.lastModified() <= 0 || file.lastModified() > now - KEEP_RECENT_MS) {
                return false
            }
            if (clear) {
                if (delete(file) || !file.exists()) return true
                failures++
            }
            if (file.isFile) bytes += file.length()
            return false
        }
        disposable.map { cache.resolve(it) }.filter(File::exists).forEach { visit(it, 0) }
        return CacheResult(bytes, failures)
    }

    data class CacheResult(val bytes: Long, val failures: Int)
}
