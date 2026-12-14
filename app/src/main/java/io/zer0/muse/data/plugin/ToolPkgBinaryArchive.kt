package io.zer0.muse.data.plugin

import io.zer0.muse.util.SafePaths
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The original ZIP is the sole on-disk copy of the package's binary data. */
internal class ToolPkgBinaryArchive(private val zip: ZipFile) {
    private val entries = linkedMapOf<String, ZipEntry>()
    private val directories = linkedSetOf<String>()
    val paths: Set<String> get() = entries.keys

    init {
        require(zip.size() <= MAX_ENTRIES) { "Too many ToolPkg entries" }
        val names = mutableMapOf<String, String>()
        var total = 0L
        for (entry in zip.entries()) {
            val name = entry.name.removeSuffix("/")
            require(isPath(name) && names.putIfAbsent(name.lowercase(Locale.ROOT), name) == null) {
                "Invalid or duplicate ToolPkg path: $name"
            }
            require(!name.endsWith(".so", true)) { "Native libraries are unsupported: $name" }
            require(entry.size in 0..MAX_ASSET_BYTES && (!entry.isDirectory || entry.size == 0L)) {
                "ToolPkg entry exceeds its size limit: $name"
            }
            total += entry.size
            require(total <= MAX_UNPACKED_BYTES) { "ToolPkg uncompressed size limit exceeded" }
            if (entry.isDirectory) directories += name else entries[name] = entry
        }
        val prefixes = mutableMapOf<String, String>()
        for (name in names.values) {
            var parent = name.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                val normalized = parent.lowercase(Locale.ROOT)
                require(names[normalized]?.let { it == parent && it in directories } != false) { "ToolPkg path collides with an entry" }
                val previous = prefixes.putIfAbsent(normalized, parent)
                require(previous == null || previous == parent) { "Ambiguous ToolPkg directory name" }
                parent = parent.substringBeforeLast('/', "")
            }
        }
    }

    fun validateContents() {
        for (entry in entries.values) copyEntry(entry, discard)
    }

    fun hasDirectory(path: String): Boolean =
        path in directories || entries.keys.any { it.startsWith("$path/") } || directories.any { it.startsWith("$path/") }

    fun children(path: String): List<Pair<String, Boolean>> {
        require(hasDirectory(path))
        val prefix = "$path/"
        return (entries.keys + directories).filter { it.startsWith(prefix) }.sorted()
            .map { it.removePrefix(prefix) to (it in directories) }
    }

    data class ResourceSize(val bytes: Long, val directory: Boolean, val fileCount: Int)

    fun resourceSize(path: String): ResourceSize {
        entries[path]?.let { return ResourceSize(it.size, false, 1) }
        require(hasDirectory(path)) { "Missing ToolPkg resource" }
        val children = entries.filterKeys { it.startsWith("$path/") }.values
        return ResourceSize(children.sumOf(ZipEntry::getSize), true, children.size)
    }

    fun read(path: String, max: Long): ByteArray {
        val entry = entries.getValue(path)
        require(entry.size <= max) { "ToolPkg entry exceeds its size limit: $path" }
        val out = java.io.ByteArrayOutputStream(entry.size.toInt())
        copyEntry(entry, out)
        return out.toByteArray()
    }

    fun write(path: String, output: OutputStream, checkActive: () -> Unit) {
        entries[path]?.let { entry ->
            copyEntry(entry, output, checkActive)
            return
        }
        require(hasDirectory(path)) { "Missing ToolPkg resource: $path" }
        val children = (entries.keys + directories).filter { it.startsWith("$path/") }.sorted()
        val bounded = object : OutputStream() {
            private var size = 0L
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
            override fun write(b: ByteArray, off: Int, len: Int) {
                size += len
                require(size <= MAX_ASSET_BYTES) { "ToolPkg directory export exceeds its size limit" }
                output.write(b, off, len)
            }
        }
        ZipOutputStream(bounded).use { out ->
            for (child in children) {
                checkActive()
                val name = child.removePrefix("$path/")
                val entry = entries[child]
                out.putNextEntry(ZipEntry(if (entry == null) "$name/" else name).apply { time = 0 })
                if (entry != null) copyEntry(entry, out, checkActive)
                out.closeEntry()
            }
        }
    }

    private fun copyEntry(entry: ZipEntry, output: OutputStream, checkActive: () -> Unit = {}) {
        val crc = CRC32()
        val size = zip.getInputStream(entry).use { input ->
            copy(input, output, entry.size) { block, count ->
                checkActive()
                crc.update(block, 0, count)
            }
        }
        require(size == entry.size && crc.value == entry.crc) { "ToolPkg entry integrity check failed: ${entry.name}" }
    }

    companion object {
        const val FILE_NAME = "toolpkg/source.zip"
        const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024
        const val MAX_ASSET_BYTES = 32L * 1024 * 1024
        const val MAX_UNPACKED_BYTES = 64L * 1024 * 1024
        const val MAX_WASM_BYTES = 512L * 1024
        const val MAX_METADATA_BYTES = 512L * 1024
        const val MAX_ENTRIES = 512
        val shaPattern = Regex("[a-f0-9]{64}")

        private val discard = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }

        fun isPath(path: String): Boolean = SafePaths.isSafeRelative(path) && !path.endsWith('/') &&
            path.length <= 512 && path.none { it.isISOControl() || it == ':' } &&
            path.split('/').let { it.size <= 16 && it.all { part -> part.length <= 180 } }

        fun digest(file: File, output: OutputStream = discard, checkActive: () -> Unit = {}): String {
            require(file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath()))
            val hash = MessageDigest.getInstance("SHA-256")
            val digest = DigestOutputStream(output, hash)
            file.inputStream().use { input -> copy(input, digest, MAX_ARCHIVE_BYTES) { _, _ -> checkActive() } }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }

        private inline fun copy(input: InputStream, output: OutputStream, max: Long, onBlock: (ByteArray, Int) -> Unit): Long {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return total
                total += count
                require(total <= max) { "ToolPkg payload exceeds its size limit" }
                onBlock(buffer, count)
                output.write(buffer, 0, count)
            }
        }
    }
}
