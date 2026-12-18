package io.zer0.muse.data.plugin

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Base64
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.withLock

/** Virtual paths stay under the calling package. Host paths never come from JavaScript. */
internal class ToolPkgFiles(
    private val root: File,
    private val quotaRoot: File = root,
    private val spaceAvailable: (File) -> Long = File::getUsableSpace,
) {
    private fun resolve(name: String): File {
        val path = name.trim()
        require(path.length <= 512 && !path.contains('\\') && ':' !in path && path.none(Char::isISOControl)) { "Invalid file name" }
        val parts = path.removePrefix("/").split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.size <= 16 && parts.none { it == ".." || it.length > 180 }) { "Invalid path" }
        require(!ToolPkgChatWorkspace.STORAGE.equals(parts.firstOrNull(), ignoreCase = true)) { "Use the workspace for the current chat" }
        if (path.startsWith('/')) require(parts.firstOrNull() in roots) { "Use /config, /downloads or /temp" }
        var current = root
        require(!Files.isSymbolicLink(root.toPath())) { "File links are not supported" }
        for (segment in parts) {
            current = File(current, segment)
            require(!Files.isSymbolicLink(current.toPath())) { "File links are not supported" }
        }
        require(current.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) { "Outside package" }
        return current
    }

    private fun fileForWrite(name: String): File = resolve(name).also {
        require(it != root && !(it.parentFile == root && it.name in roots)) { "Reserved path" }
    }

    internal fun mediaInput(name: String): File = resolve(name).also {
        require(it.isFile && it.length() in 1..MEDIA_LIMIT) { "Media input is missing or exceeds 32 MiB" }
    }

    internal fun mediaOutput(name: String): File = fileForWrite(name).also {
        require(it.parentFile?.isDirectory == true && !it.exists()) {
            "Choose a new media file in an existing package folder"
        }
    }

    internal suspend fun publishMedia(temporary: File, name: String, checkCurrent: suspend () -> Unit) {
        // A waiter must recheck its lease before it acquires the file lock.
        while (true) {
            checkCurrent()
            if (lock.tryLock()) break
            delay(10)
        }
        try {
            val output = mediaOutput(name)
            require(temporary.parentFile == output.parentFile && !Files.isSymbolicLink(temporary.toPath()))
            // The absence check and rename share a lock with the other private file writers.
            Files.move(temporary.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            lock.unlock()
        }
    }

    private fun read(file: File, checkActive: () -> Unit = {}): ByteArray {
        require(file.isFile && file.length() <= LIMIT) { "Missing or oversized file" }
        val bytes = ByteArrayOutputStream()
        file.inputStream().use { stream(it, bytes, LIMIT.toLong(), checkActive) }
        return bytes.toByteArray()
    }

    fun readImageInput(name: String, checkActive: () -> Unit): ByteArray = lock.withLock {
        checkActive()
        try {
            val path = resolve(name).toPath()
            val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            require(attributes.isRegularFile && attributes.size() in 1..ToolPkgData.MAX_BYTES.toLong()) {
                "Missing or oversized package image"
            }
            val bytes = ByteArray(attributes.size().toInt())
            var complete = false
            try {
                DataInputStream(Files.newInputStream(path, NOFOLLOW_LINKS)).use { input ->
                    input.readFully(bytes)
                    require(input.read() == -1) { "Package image changed while reading" }
                }
                checkActive()
                complete = true
                bytes
            } finally {
                if (!complete) bytes.fill(0)
            }
        } catch (_: IOException) {
            error("Package image could not be read")
        }
    }

    fun readTransfer(path: String): ByteArray = lock.withLock { read(resolve(path)) }

    fun validateTransferDestination(path: String) = lock.withLock {
        require(!fileForWrite(path).isDirectory) { "Target is a directory" }
    }

    fun copyForHandoff(path: String, target: File, checkActive: () -> Unit): String = lock.withLock {
        val source = resolve(path)
        require(source.isFile && source.length() <= MAX_TRANSFER_BYTES) { "Missing or oversized file" }
        source.inputStream().use { input ->
            target.outputStream().use { output -> stream(input, output, MAX_TRANSFER_BYTES, checkActive) }
        }
        source.name
    }

    fun importTransfer(path: String, source: InputStream, limit: Long, checkActive: () -> Unit): Long = lock.withLock {
        var size = 0L
        writeAtomically(fileForWrite(path), checkActive) { output -> size = stream(source, output, limit, checkActive) }
        size
    }

    fun discardSelection(path: String) = lock.withLock {
        val folder = resolve(path)
        if (folder.isDirectory) {
            walk(folder).asReversed().forEach { Files.deleteIfExists(it.toPath()) }
            Files.deleteIfExists(folder.toPath())
        }
    }

    private fun write(file: File, data: ByteArray, checkActive: () -> Unit = {}) {
        require(data.size <= LIMIT && !file.isDirectory) { "File too large or target is a directory" }
        writeAtomically(file, checkActive, atomicParents = true) { it.write(data) }
    }

    private fun writeAtomically(file: File, checkActive: () -> Unit = {}, atomicParents: Boolean = false, output: (OutputStream) -> Unit) {
        require(!file.isDirectory) { "Target is a directory" }
        val parent = requireNotNull(file.parentFile)
        val (contents, missing) = beforeCreate(file)
        val existing = contents.filter(File::isFile).sumOf(File::length)
        require(contents.size + missing <= MAX_ENTRIES) { "Too many private files" }
        val room = minOf(MAX_PRIVATE_BYTES - existing + file.length(), availableFor(parent))
        require(room > 0) { "Insufficient ToolPkg storage" }
        if (atomicParents) {
            inWriteParent(file, checkActive) { target -> writeStaged(target, room, checkActive, output) }
        } else {
            check(parent.isDirectory || parent.mkdirs())
            writeStaged(file, room, checkActive, output)
        }
    }

    private fun writeStaged(file: File, room: Long, checkActive: () -> Unit, output: (OutputStream) -> Unit) {
        val temp = File.createTempFile(".pending-", ".part", file.parentFile)
        try {
            temp.outputStream().use { stream ->
                output(object : OutputStream() {
                    private var size = 0L
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        size += len
                        require(size <= room) { "Insufficient ToolPkg storage" }
                        checkActive()
                        stream.write(b, off, len)
                    }
                })
                stream.fd.sync()
            }
            checkActive()
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp.toPath())
        }
    }

    private fun inWriteParent(target: File, checkActive: () -> Unit, publish: (File) -> Unit) {
        val parent = requireNotNull(target.parentFile)
        if (parent.isDirectory) {
            publish(target)
            return
        }
        val ancestor = generateSequence(parent) { it.parentFile }.first(File::exists)
        require(ancestor.isDirectory) { "Parent is not a directory" }
        val relative = target.relativeTo(ancestor)
        val first = relative.toPath().getName(0)
        // Publish the new subtree at once so an interrupted write leaves no parent directories behind.
        val stage = Files.createTempDirectory(ancestor.toPath(), ".pending-").toFile()
        try {
            val pending = File(stage, relative.path)
            check(requireNotNull(pending.parentFile).mkdirs())
            publish(pending)
            checkActive()
            Files.move(stage.toPath().resolve(first), ancestor.toPath().resolve(first), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            check(stage.deleteRecursively()) { "Unable to clear ToolPkg staging directory" }
        }
    }

    private fun File.entry() = buildJsonObject {
        put("name", name)
        put("isDirectory", isDirectory)
        put(
            "fileType",
            when {
                isFile -> "file"
                isDirectory -> "directory"
                else -> "other"
            },
        )
        put("size", if (isFile) length() else 0L)
        put("exists", exists())
        put("permissions", if (exists()) "rw" else "")
        put("lastModified", lastModified().toString())
    }

    private fun children(dir: File, includeWorkspaces: Boolean = false): List<File> {
        require(dir.isDirectory)
        val list = requireNotNull(dir.listFiles())
        require(list.size <= MAX_ENTRIES) { "Too many files" }
        return list.filterNot {
            Files.isSymbolicLink(it.toPath()) || !includeWorkspaces &&
                (dir == root || dir == quotaRoot) && it.name == ToolPkgChatWorkspace.STORAGE
        }
            .sortedBy(File::getName)
    }

    private fun walk(dir: File, includeWorkspaces: Boolean = false): List<File> {
        val list = mutableListOf<File>()
        fun collect(folder: File, depth: Int) {
            check(depth <= if (includeWorkspaces) 18 else 16)
            children(folder, includeWorkspaces).forEach { file ->
                require(list.size < MAX_ENTRIES)
                list += file
                if (file.isDirectory) collect(file, depth + 1)
            }
        }
        collect(dir, 0)
        return list
    }

    private fun beforeCreate(target: File): Pair<List<File>, Int> {
        val contents = if (quotaRoot.isDirectory) walk(quotaRoot, includeWorkspaces = true) else emptyList()
        val missing = generateSequence(target) { it.parentFile }.takeWhile { it != quotaRoot }.count { !it.exists() }
        return contents to missing
    }

    private fun availableFor(parent: File): Long = spaceAvailable(generateSequence(parent) { it.parentFile }.first(File::isDirectory))

    fun resource(
        bundle: ToolPkgBundle,
        extras: Map<String, String>,
        args: JsonObject,
        archive: File? = null,
        checkActive: () -> Unit = {},
    ): JsonObject = lock.withLock {
        checkActive()
        val key = args.string("key")
        val item = requireNotNull(bundle.resources.singleOrNull { it.key.equals(key, true) }) { "Unknown resource" }
        val name = args.string("outputFileName")?.takeIf(String::isNotBlank) ?: item.name
        require(name == name.trim() && name !in listOf(".", "..") && '/' !in name)
        val prefix = if (args.bool("internal")) "/config" else "/downloads"
        val path = "$prefix/$name"
        val destination = fileForWrite(path)
        if (item.source == null) {
            val data = ToolPkgBundle.readBytes(extras, item)
            require(data.size <= LIMIT)
            writeAtomically(destination, checkActive) { it.write(data) }
        } else {
            val source = requireNotNull(archive)
            require(ToolPkgBinaryArchive.digest(source, checkActive = checkActive) == bundle.archiveSha256) {
                "ToolPkg archive integrity check failed"
            }
            ZipFile(source).use { zip ->
                val binary = ToolPkgBinaryArchive(zip)
                writeAtomically(destination, checkActive) { binary.write(item.source, it, checkActive) }
            }
        }
        buildJsonObject { put("path", path) }
    }

    fun clear() = lock.withLock {
        if (root.exists() || Files.isSymbolicLink(root.toPath())) {
            Files.walk(root.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::delete)
            }
        }
    }

    fun wasmBytes(bundle: ToolPkgBundle, archive: File?, key: String, checkActive: () -> Unit): JsonObject {
        val asset = requireNotNull(bundle.wasm.singleOrNull { it.key.equals(key, true) }) { "Unknown WASM module" }
        val file = requireNotNull(archive)
        require(ToolPkgBinaryArchive.digest(file, checkActive = checkActive) == bundle.archiveSha256) {
            "ToolPkg archive integrity check failed"
        }
        val bytes = ZipFile(file).use {
            ToolPkgBinaryArchive(it).read(requireNotNull(asset.source), ToolPkgBinaryArchive.MAX_WASM_BYTES)
        }
        checkActive()
        return buildJsonObject { put("contentBase64", Base64.getEncoder().encodeToString(bytes)) }
    }

    fun operate(args: JsonObject, grants: Set<String>, initializeRoots: Boolean = true, checkActive: () -> Unit = {}): JsonObject =
        lock.withLock {
            checkActive()
            val op = requireNotNull(args.string("op"))
            val path = requireNotNull(args.string("path"))
            require("environment" !in args || args.string("environment") == "android") {
                "Only the package's Android storage is available"
            }
            for (permission in permissions(args)) require(permission in grants) { "$permission required" }
            val writing = op in writes
            val file = if (writing && op !in setOf("copy", "zip", "unzip")) fileForWrite(path) else resolve(path)
            if (writing || initializeRoots) check(root.isDirectory || root.mkdirs())
            if (initializeRoots && !writing && file.parentFile == root && file.name in roots && !file.exists()) check(file.mkdir())
            buildJsonObject {
                put("env", "android")
                put("path", path)
                when (op) {
                    "list" -> put("entries", buildJsonArray { children(file).forEach { add(it.entry()) } })
                    "info" -> {
                        file.entry().forEach { (k, v) -> put(k, v) }
                        put("owner", "")
                        put("group", "")
                        put("rawStatOutput", "")
                    }
                    "read", "readBinary" -> {
                        val bytes = read(file, checkActive)
                        put("size", bytes.size)
                        if (op == "readBinary") {
                            put("contentBase64", Base64.getEncoder().encodeToString(bytes))
                        } else {
                            val text = bytes.decodeToString(throwOnInvalidSequence = true)
                            if ("startLine" in args || "endLine" in args) {
                                val lines = text.lines()
                                val start = if ("startLine" in args) requireNotNull(args.int("startLine")) else 1
                                val requestedEnd = if ("endLine" in args) {
                                    requireNotNull(args.int("endLine")).toLong()
                                } else {
                                    start.toLong() + 99
                                }
                                val end = minOf(requestedEnd, lines.size.toLong()).toInt()
                                require(start in 1..end)
                                put("content", lines.subList(start - 1, end).joinToString("\n"))
                                put("startLine", start)
                                put("endLine", end)
                                put("totalLines", lines.size)
                                val span = requestedEnd - start + 1
                                put("partIndex", (start - 1) / span + 1)
                                put("totalParts", (lines.size + span - 1) / span)
                            } else {
                                put("content", text)
                            }
                        }
                        checkActive()
                    }
                    "write", "writeBinary" -> {
                        val content = requireNotNull(args.string("content"))
                        val data = if (op == "writeBinary") ToolPkgData.decode(content) else content.encodeToByteArray()
                        val old = if (args.bool("append") && file.exists()) read(file, checkActive) else byteArrayOf()
                        write(file, old + data, checkActive)
                    }
                    "apply" -> {
                        val type = args.string("type")?.lowercase()
                        val content = if (type == "delete") {
                            ""
                        } else {
                            requireNotNull(args.string("content")) {
                                "New file content is required"
                            }
                        }
                        require(content.length <= LIMIT) { "File content exceeds the byte limit" }
                        when (type) {
                            "create" -> {
                                check(!file.exists()) { "Already exists" }
                                write(file, content.encodeToByteArray(), checkActive)
                            }
                            "edit", "replace", "delete" -> {
                                val before = requireNotNull(args.string("old")).also { require(it.isNotEmpty()) }
                                val text = read(file, checkActive).decodeToString(throwOnInvalidSequence = true)
                                val index = text.indexOf(before)
                                require(index != -1 && index == text.lastIndexOf(before)) { "Expected one matching span" }
                                write(file, text.replaceRange(index, index + before.length, content).encodeToByteArray(), checkActive)
                            }
                            else -> error("Unsupported file edit")
                        }
                        put("success", true)
                    }
                    "mkdir" -> {
                        val (contents, missing) = beforeCreate(file)
                        require(contents.size + missing <= MAX_ENTRIES) { "Too many private files" }
                        val parents = args["parents"] ?: JsonPrimitive(true)
                        require(parents == JsonPrimitive(false) || parents == JsonPrimitive(true)) { "Invalid create_parents" }
                        if (!file.isDirectory) {
                            val create = { directory: File ->
                                checkActive()
                                check(directory.mkdir()) { "Cannot create directory" }
                            }
                            if (parents == JsonPrimitive(true)) inWriteParent(file, checkActive, create) else create(file)
                        }
                    }
                    "delete" -> {
                        checkActive()
                        if (file.isDirectory && args.bool("recursive")) walk(file).asReversed().forEach { check(it.delete()) }
                        check(file.delete()) { "Cannot delete file" }
                    }
                    "copy", "move", "zip", "unzip" -> {
                        val to = fileForWrite(requireNotNull(args.string("destination")))
                        require(file != to && !to.exists()) { "Destination already exists" }
                        require(!to.toPath().startsWith(file.toPath())) { "Destination is inside the source" }
                        when (op) {
                            "unzip" -> extract(file, to, checkActive)
                            "zip" -> compress(file, to, args.bool("includeRoot"), checkActive)
                            "copy" -> copy(file, to, args.bool("recursive"), checkActive)
                            "move" -> {
                                val parent = requireNotNull(to.parentFile)
                                val (contents, missing) = beforeCreate(to)
                                require(contents.size + missing - 1 <= MAX_ENTRIES) { "Too many private files" }
                                check(parent.isDirectory || parent.mkdirs())
                                checkActive()
                                Files.move(file.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
                            }
                        }
                    }
                    "find" -> {
                        val pattern = requireNotNull(args.string("pattern")).also { require(it.length in 1..200) }
                        val options = args["options"] as? JsonObject
                        val limit = (options?.int("max_results") ?: MAX_ENTRIES).coerceIn(1, MAX_ENTRIES)
                        val candidates = if (file.isDirectory) walk(file) else listOf(file).filter(File::exists)
                        val matching = buildJsonArray {
                            candidates.asSequence().filter { candidate ->
                                checkActive()
                                glob(candidate.name, pattern)
                            }.take(limit).forEach { candidate ->
                                add(JsonPrimitive(candidate.relativeTo(root).invariantSeparatorsPath))
                            }
                        }
                        put("files", matching)
                        put("matches", matching)
                        put("totalMatches", matching.size)
                        put("pattern", pattern)
                    }
                    "grep", "grepContext" -> {
                        val pattern = requireNotNull(args.string("pattern")).also { require(it.length in 1..200) }
                        val options = args["options"] as? JsonObject ?: JsonObject(emptyMap())
                        val filter = options.string("file_pattern") ?: "*"
                        val contextual = op == "grepContext"
                        val terms = if (contextual) ToolPkgContextSearch.terms(pattern) else emptySet()
                        val limit = (options.int("max_results") ?: if (contextual) 10 else 100).coerceIn(1, MAX_ENTRIES)
                        val context = (options.int("context_lines") ?: 3).coerceIn(0, 8)
                        val candidates = if (file.isDirectory) walk(file) else listOf(file)
                        var budget = LIMIT * 4L
                        var count = 0
                        var searched = 0
                        val ranked = if (contextual) ToolPkgContextSearch(limit) else null
                        val literal = buildJsonArray {
                            for (candidate in candidates) {
                                checkActive()
                                if (count == limit) break
                                if (!candidate.isFile || !glob(candidate.name, filter)) continue
                                if (contextual && candidate.length() > LIMIT) continue
                                budget -= candidate.length()
                                require(budget >= 0) { "File search exceeds its byte budget" }
                                searched++
                                val lines = read(candidate).decodeToString().lines()
                                val relativePath = candidate.relativeTo(root).invariantSeparatorsPath
                                if (ranked != null) {
                                    ranked.add(relativePath, lines, terms, context, checkActive)
                                    continue
                                }
                                val found = buildJsonArray {
                                    for ((index, line) in lines.withIndex()) {
                                        if (count == limit) break
                                        if (!line.contains(pattern, ignoreCase = options.bool("case_insensitive"))) continue
                                        count++
                                        add(
                                            buildJsonObject {
                                                put("lineNumber", index + 1)
                                                put("lineContent", line.take(512))
                                                if (context > 0) {
                                                    val start = (index - context).coerceAtLeast(0)
                                                    val end = (index + context + 1).coerceAtMost(lines.size)
                                                    put("matchContext", lines.subList(start, end).joinToString("\n") { it.take(128) })
                                                }
                                            },
                                        )
                                    }
                                }
                                if (found.isNotEmpty()) {
                                    add(
                                        buildJsonObject {
                                            put("filePath", relativePath)
                                            put("lineMatches", found)
                                        },
                                    )
                                }
                            }
                        }
                        put("matches", ranked?.matches() ?: literal)
                        put("searchPath", path)
                        put("filePattern", filter)
                        put("pattern", pattern)
                        put("filesSearched", searched)
                        put("totalMatches", ranked?.size ?: count)
                    }
                    else -> error("Unknown file operation")
                }
                put("successful", true)
            }
        }

    private fun glob(name: String, pattern: String): Boolean {
        require(pattern.length in 1..200)
        var match = BooleanArray(name.length + 1).apply { this[0] = true }
        for (token in pattern) {
            val next = BooleanArray(match.size)
            next[0] = token == '*' && match[0]
            for (index in 1..name.length) {
                next[index] = if (token == '*') {
                    next[index - 1] || match[index]
                } else {
                    match[index - 1] && (token == '?' || token.equals(name[index - 1], ignoreCase = true))
                }
            }
            match = next
        }
        return match[name.length]
    }

    private fun extract(file: File, to: File, checkActive: () -> Unit) {
        require(file.isFile && file.length() <= ToolPkgBinaryArchive.MAX_ASSET_BYTES)
        stageDirectory(to, checkActive) { stage, limit ->
            var remaining = limit
            val names = mutableSetOf<String>()
            ZipInputStream(file.inputStream()).use { zip ->
                while (true) {
                    checkActive()
                    val item = zip.nextEntry ?: break
                    val name = item.name.removeSuffix("/")
                    require(ToolPkgBinaryArchive.isPath(name) && names.add(name) && names.size <= MAX_ENTRIES) {
                        "Invalid or duplicate ZIP path"
                    }
                    val target = File(stage, name)
                    if (item.isDirectory) {
                        require(zip.read() == -1) { "ZIP directory carries data" }
                        check(target.isDirectory || target.mkdirs())
                    } else {
                        val parent = requireNotNull(target.parentFile)
                        check(parent.isDirectory || parent.mkdirs())
                        require(!target.exists())
                        target.outputStream().use { remaining -= stream(zip, it, remaining, checkActive) }
                    }
                    zip.closeEntry()
                    require(walk(stage).size <= MAX_ENTRIES) { "Too many extracted files" }
                }
            }
            require(names.isNotEmpty())
        }
    }

    private fun compress(file: File, to: File, includeRoot: Boolean, checkActive: () -> Unit) {
        require(file.isDirectory || file.isFile)
        val list = if (file.isDirectory) walk(file) else emptyList()
        val entries = if (file.isFile || includeRoot) listOf(file) + list else list
        var remaining = ToolPkgBinaryArchive.MAX_ASSET_BYTES
        writeAtomically(to, checkActive) { output ->
            ZipOutputStream(output).use { zip ->
                for (child in entries) {
                    val base = if (file.isFile || includeRoot) requireNotNull(file.parentFile) else file
                    val name = child.relativeTo(base).invariantSeparatorsPath
                    require(ToolPkgBinaryArchive.isPath(name))
                    zip.putNextEntry(ZipEntry(if (child.isDirectory) "$name/" else name))
                    if (child.isFile) child.inputStream().use { remaining -= stream(it, zip, remaining, checkActive) }
                    zip.closeEntry()
                }
            }
        }
    }

    private fun copy(file: File, to: File, recursive: Boolean, checkActive: () -> Unit) {
        if (file.isFile) {
            writeAtomically(to, checkActive) { out ->
                file.inputStream().use { stream(it, out, ToolPkgBinaryArchive.MAX_ASSET_BYTES, checkActive) }
            }
            return
        }
        require(file.isDirectory && recursive) { "Directory copy requires recursive=true" }
        val contents = walk(file)
        stageDirectory(to, checkActive) { stage, limit ->
            var remaining = limit
            for (child in contents) {
                checkActive()
                val target = File(stage, child.relativeTo(file).invariantSeparatorsPath)
                if (child.isDirectory) {
                    check(target.mkdir())
                } else {
                    child.inputStream().use { input ->
                        target.outputStream().use { remaining -= stream(input, it, remaining, checkActive) }
                    }
                }
            }
        }
    }

    private fun stageDirectory(to: File, checkActive: () -> Unit, populate: (File, Long) -> Unit) {
        val parent = requireNotNull(to.parentFile)
        val (contents, missing) = beforeCreate(to)
        require(contents.size + missing <= MAX_ENTRIES) { "Too many private files" }
        val remaining = MAX_PRIVATE_BYTES - contents.filter(File::isFile).sumOf(File::length)
        val limit = minOf(remaining, availableFor(parent), ToolPkgBinaryArchive.MAX_ASSET_BYTES)
        require(limit > 0) { "Insufficient ToolPkg storage" }
        check(parent.isDirectory || parent.mkdirs())
        val stage = Files.createTempDirectory(parent.toPath(), ".pending-").toFile()
        try {
            populate(stage, limit)
            require(contents.size + missing + walk(stage).size <= MAX_ENTRIES) { "Too many private files" }
            checkActive()
            Files.move(stage.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            check(stage.deleteRecursively()) { "Unable to clear ToolPkg staging directory" }
        }
    }

    private fun stream(input: InputStream, output: OutputStream, max: Long, checkActive: () -> Unit): Long {
        var total = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return total
            total += n
            require(total <= max) { "ToolPkg file operation exceeds the byte limit" }
            checkActive()
            output.write(buffer, 0, n)
        }
    }

    companion object {
        const val MEDIA_LIMIT = 32L * 1024L * 1024L
        fun permissions(args: JsonObject): Set<String> {
            val op = args.string("op")
            return buildSet {
                if (op in writes) add("resource.write")
                if (op !in writes || op in both || args.bool("append") ||
                    (op == "apply" && args.string("type")?.lowercase() in setOf("edit", "replace", "delete"))
                ) {
                    add("resource.read")
                }
            }
        }
        private const val MAX_ENTRIES = 256
        private const val MAX_PRIVATE_BYTES = 64L * 1024 * 1024
        const val LIMIT = 1 shl 20
        const val MAX_TRANSFER_BYTES = 16L * 1024 * 1024
        private val lock = ReentrantLock()
        private val roots = setOf("config", "downloads", "temp")
        private val writes = setOf("apply", "write", "writeBinary", "mkdir", "delete", "move", "copy", "zip", "unzip")
        private val both = setOf("move", "copy", "zip", "unzip")
    }
}

internal fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull

internal fun InputStream.limited(maxBytes: Int): ByteArray {
    val buffer = java.io.ByteArrayOutputStream()
    val block = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val n = read(block)
        if (n < 0) break
        require(buffer.size() + n <= maxBytes) { "Payload too large" }
        buffer.write(block, 0, n)
    }
    return buffer.toByteArray()
}
