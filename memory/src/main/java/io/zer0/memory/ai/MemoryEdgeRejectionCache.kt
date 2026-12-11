package io.zer0.memory.ai

import io.zer0.common.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** The builder holds its mutex while using this cache. Only digests of completed judgments are stored. */
internal class MemoryEdgeRejectionCache(private val file: File?) {
    private val entries = object : LinkedHashMap<String, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > MAX_ENTRIES
    }
    private var loaded = false

    fun contains(digest: String): Boolean {
        loadOnce()
        return entries[digest] != null
    }

    fun record(digests: List<String>) {
        if (digests.isEmpty()) return
        loadOnce()
        digests.forEach { entries[it] = Unit }
        val target = file ?: return
        val temp = File(target.parentFile, "${target.name}.tmp")
        try {
            target.parentFile?.let { Files.createDirectories(it.toPath()) }
            temp.bufferedWriter().use { writer -> entries.keys.forEach { writer.appendLine(it) } }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            Logger.w(TAG, "Could not persist rejected edge judgments; the in-memory cache remains available")
        }
    }

    private fun loadOnce() {
        if (loaded) return
        loaded = true
        val target = file?.takeIf(File::isFile) ?: return
        try {
            if (target.length() > MAX_ENTRIES * 65L) return
            target.useLines { lines -> lines.filter { HASH.matches(it) }.forEach { entries[it] = Unit } }
        } catch (_: IOException) {
            Logger.w(TAG, "Could not read rejected edge judgments; uncached pairs will be evaluated")
        }
    }

    companion object {
        private const val TAG = "MemoryEdgeBuilder"
        private const val MAX_ENTRIES = 4096
        private val HASH = Regex("[0-9a-f]{64}")
        private const val HEX = "0123456789abcdef"

        fun digest(parts: Iterable<String>): String {
            val hash = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                val bytes = part.toByteArray(Charsets.UTF_8)
                hash.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
                hash.update(':'.code.toByte())
                hash.update(bytes)
            }
            return buildString(64) {
                for (byte in hash.digest()) {
                    append(HEX[(byte.toInt() and 0xf0) shr 4])
                    append(HEX[byte.toInt() and 0xf])
                }
            }
        }
    }
}
