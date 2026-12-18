package io.zer0.muse.workspace

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.FileSystemException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// 系统可能通过 /data/user/0 映射应用目录。只解析应用根，保留其下各级的链接检查。
internal fun privateStageRecords(noBackup: File): File {
    val appRoot = requireNotNull(noBackup.absoluteFile.parentFile).canonicalFile
    return File(File(appRoot, noBackup.name), "workspace-stages")
}

internal class LocalWorkspaceStages(
    private val records: File,
    private val active: MutableSet<Path> = processStages,
) {
    @Serializable
    enum class ContentType { DIRECTORY, FILE }

    data class Stage(
        val directory: Path, val record: File, val owner: String, val fileKey: String?, val type: ContentType,
        val proof: ContentProof? = null,
    ) {
        val content: Path get() = directory.resolve(CONTENT)
    }

    @Serializable
    private data class Record(
        val root: String, val parent: String, val owner: String, val fileKey: String?, val type: ContentType,
        val proof: ContentProof? = null,
    )

    @Serializable
    class ContentProof private constructor(
        val key: String?,
        val token: String?,
        val created: String? = null,
        val privateAnchor: Boolean = false,
    ) {
        @kotlinx.serialization.Transient
        private var vault: Path? = null

        fun bind(folder: Path): ContentProof = apply { vault = folder }

        fun witness(path: Path): Path? {
            if (!privateAnchor) return null
            val name = token?.takeIf(UUID_PATTERN::matches) ?: return null
            return vault?.resolve(name)
        }

        fun release(path: Path) {
            if (!privateAnchor) return
            val ref = witness(path) ?: throw WorkspaceIoException("无法确认暂存凭据")
            requireCopyParent(ref.parent)
            if (Files.notExists(ref, LinkOption.NOFOLLOW_LINKS)) return
            if (!matches(ref, ContentType.FILE)) throw WorkspaceIoException("暂存凭据已变化")
            Files.delete(ref)
        }

        fun removeFile(path: Path) {
            if (!matches(path, ContentType.FILE)) throw WorkspaceIoException("无法确认暂存文件归属")
            Files.delete(path)
            release(path)
        }

        fun removeWitness(path: Path, original: Path) {
            if (privateAnchor) {
                if (!matches(original, ContentType.FILE)) throw WorkspaceIoException("无法确认发布文件归属")
                release(path)
            }
        }

        fun matches(path: Path, type: ContentType): Boolean {
            val attrs = attributes(path)
            if (!matchesType(attrs, type) || created == null) return false
            if (key == null && attrs.creationTime().toString() != created) return false
            if (key != null && (key.isBlank() || key != attrs.fileKey()?.toString())) return false
            if (type == ContentType.FILE) {
                if (!privateAnchor) return key != null && token == null
                val ref = witness(path) ?: return false
                return Files.isRegularFile(ref, LinkOption.NOFOLLOW_LINKS) && Files.isSameFile(path, ref)
            }
            if (key != null) return token == null
            val expected = token?.takeIf(UUID_PATTERN::matches)?.toByteArray() ?: return false
            val view = ownerView(path) ?: return false
            if (CONTENT_ATTRIBUTE !in view.list() || view.size(CONTENT_ATTRIBUTE) != expected.size) return false
            val actual = ByteBuffer.allocate(expected.size)
            return view.read(CONTENT_ATTRIBUTE, actual) == expected.size && actual.array().contentEquals(expected)
        }

        companion object {
            private const val CONTENT_ATTRIBUTE = "mID"
            private fun attributes(path: Path) =
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)

            private fun ownerView(path: Path) = Files.getFileAttributeView(
                path, UserDefinedFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS,
            )

            private fun matchesType(attrs: BasicFileAttributes, type: ContentType): Boolean = when (type) {
                ContentType.FILE -> attrs.isRegularFile && !attrs.isSymbolicLink
                ContentType.DIRECTORY -> attrs.isDirectory && !attrs.isSymbolicLink
            }

            fun capture(path: Path, type: ContentType, vault: Path? = null): ContentProof {
                val attrs = attributes(path)
                if (!matchesType(attrs, type)) throw WorkspaceIoException("暂存内容类型已变化")
                val key = attrs.fileKey()?.toString()?.takeIf(String::isNotBlank)
                val birth = attrs.creationTime().toString()
                if (type == ContentType.DIRECTORY && key != null) return ContentProof(key, null, birth)
                val token = UUID.randomUUID().toString()
                if (type == ContentType.FILE) {
                    // 工作区内的两个名称可能同时被替换，文件链接只能保存在应用私有目录中。
                    val folder = vault ?: privateCopyVault()
                    if (folder.fileSystem != path.fileSystem) {
                        if (key == null) throw WorkspaceIoException("此目录无法确认暂存文件归属")
                        return ContentProof(key, null, birth)
                    }
                    if (folder.startsWith(path.parent) || path.startsWith(folder)) {
                        throw WorkspaceIoException("暂存凭据位置与工作区重叠")
                    }
                    try {
                        Files.createLink(folder.resolve(token), path)
                    } catch (error: IOException) {
                        if (key == null) throw WorkspaceIoException("此目录无法确认暂存文件归属", error)
                        Logger.d(TAG, "跨卷无法创建私有链接，使用文件系统对象编号")
                        return ContentProof(key, null, birth)
                    } catch (error: UnsupportedOperationException) {
                        if (key == null) throw WorkspaceIoException("此目录无法确认暂存文件归属", error)
                        Logger.d(TAG, "此卷不支持链接，使用文件系统对象编号")
                        return ContentProof(key, null, birth)
                    }
                    return ContentProof(key, token, birth, true).bind(folder)
                }
                val view = ownerView(path) ?: throw WorkspaceIoException("无法确认暂存目录归属")
                view.write(CONTENT_ATTRIBUTE, ByteBuffer.wrap(token.toByteArray()))
                return ContentProof(null, token, birth)
            }
        }
    }

    private fun vault(): Path {
        val folder = records.absoluteFile.toPath().resolveSibling("workspace-stage-proof")
        requireCopyParent(folder.parent)
        Files.createDirectories(folder)
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) || folder.toRealPath() != folder) {
            throw WorkspaceIoException("暂存凭据目录已变化")
        }
        return folder
    }

    fun inventory(stage: Stage, checkActive: () -> Unit = {}): WorkspaceCopyManifest {
        val folder = vault()
        return WorkspaceCopyManifest(stage.content, folder, folder.resolve(stage.record.name + ".entries"), checkActive)
    }

    // 工作区路径消失时，私有清单仍是唯一可用的凭据。先释放已登记的链接，最后移除记录。
    private fun finishRecord(stage: Stage, checkActive: () -> Unit = {}) {
        checkActive()
        when (stage.type) {
            ContentType.DIRECTORY -> inventory(stage, checkActive).forget(checkActive)
            ContentType.FILE -> stage.proof?.release(stage.content)
        }
        checkActive()
        Files.deleteIfExists(stage.record.toPath())
    }

    fun requireOwnedContent(stage: Stage) {
        if (!sameDirectory(stage.directory, stage.fileKey) ||
            (stage.fileKey == null && !matchesDirectoryOwner(stage)) ||
            !matchesOwner(stage.directory.resolve(OWNER_FILE), stage.owner) ||
            stage.proof?.matches(stage.content, stage.type) != true
        ) throw WorkspaceIoException("暂存内容已变化，已停止写入")
    }

    fun begin(root: Path, parent: Path, type: ContentType): Stage {
        val realRoot = root.toRealPath()
        val privateRoot = records.toPath().toAbsolutePath().normalize().parent
        if (privateRoot.startsWith(realRoot) || realRoot.startsWith(privateRoot.resolve("workspace-stage-proof")) ||
            realRoot.startsWith(records.toPath().toAbsolutePath().normalize())
        ) {
            throw WorkspaceIoException("暂存凭据必须位于工作区之外")
        }
        if (!parent.startsWith(realRoot) || parent.toRealPath() != parent) {
            throw WorkspaceIoException("暂存位置不在当前挂载内")
        }
        val id = UUID.randomUUID().toString()
        val owner = UUID.randomUUID().toString()
        val record = File(records, "$id.json")
        val directory = parent.resolve("$PREFIX$id")
        check(active.add(directory))
        var reserved: Stage? = null
        var ready = false
        try {
            Files.createDirectory(directory)
            val stage = Stage(directory, record, owner, readDirectoryKey(directory), type)
            reserved = stage
            val entry = Record(realRoot.toString(), realRoot.relativize(parent).toString(), owner, stage.fileKey, type)
            AtomicFileStore.writeText(record, AppJson.encodeToString(Record.serializer(), entry))
            AtomicFileStore.writeText(directory.resolve(OWNER_FILE).toFile(), owner)
            if (stage.fileKey == null) rememberDirectoryOwner(stage)
            // 先在随机路径建立证明，固定名称若已被占用则拒绝接管。
            val pending = when (type) {
                ContentType.FILE -> Files.createTempFile(directory, "new-", ".tmp")
                ContentType.DIRECTORY -> Files.createTempDirectory(directory, "new-")
            }
            val proof = ContentProof.capture(pending, type, vault())
            val bound = stage.copy(proof = proof)
            AtomicFileStore.writeText(record, AppJson.encodeToString(Record.serializer(), entry.copy(proof = proof)))
            reserved = bound
            Files.move(pending, bound.content)
            requireOwnedContent(bound)
            ready = true
            return bound
        } finally {
            if (!ready) {
                val stage = reserved
                if (stage != null) abandonReservation(stage) else active.remove(directory)
            }
        }
    }

    fun complete(stage: Stage) {
        try {
            if (removeOwnedStage(stage)) finishRecord(stage)
            else Logger.w(TAG, "保留归属无法核实的工作区暂存")
        } catch (error: Exception) {
            Logger.w(TAG, "工作区暂存等待下次清理：${error.javaClass.simpleName}")
        } finally {
            active.remove(stage.directory)
        }
    }

    private fun abandonReservation(stage: Stage) {
        try {
            // 归属不明的内容必须留存，只额外尝试移除本次创建的空目录。
            if (!removeOwnedStage(stage)) {
                if (sameDirectory(stage.directory, stage.fileKey) &&
                    (stage.fileKey != null || matchesDirectoryOwner(stage))
                ) Files.delete(stage.directory)
                else Logger.w(TAG, "未确认暂存目录归属，保留登记现场")
            }
            if (Files.notExists(stage.directory, LinkOption.NOFOLLOW_LINKS)) finishRecord(stage)
        } catch (error: Exception) {
            Logger.w(TAG, "无法清理未使用的工作区暂存：${error.javaClass.simpleName}")
        } finally {
            active.remove(stage.directory)
        }
    }

    fun recover(root: Path, checkActive: () -> Unit) {
        if (ProcessWriteGate.restoring) return
        val files = records.listFiles()?.takeIf { it.isNotEmpty() } ?: return
        val missingRoot = Files.notExists(root, LinkOption.NOFOLLOW_LINKS)
        val realRoot = if (missingRoot) root.toAbsolutePath().normalize() else {
            runCatching { root.toRealPath() }
                .onFailure { Logger.w(TAG, "无法核对暂存挂载：${it.javaClass.simpleName}") }.getOrNull() ?: return
        }
        val generation = ProcessWriteGate.generation
        val checkRecovery = {
            checkActive()
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                throw IOException("暂存恢复已暂停")
            }
        }
        for (file in files) {
            checkActive()
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return
            recoverRecord(realRoot, file, missingRoot, checkRecovery)
        }
    }

    fun isActive(path: Path): Boolean = path in active

    private fun recoverRecord(root: Path, file: File, missingRoot: Boolean, checkActive: () -> Unit) {
        val id = file.name.removeSuffix(".json")
        if (!file.name.endsWith(".json") || !UUID_PATTERN.matches(id)) return
        try {
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                file.length() !in 1L..MAX_RECORD_BYTES
            ) return
            val record = AppJson.decodeFromString(Record.serializer(), file.readText())
            if (record.root != root.toString() || !UUID_PATTERN.matches(record.owner)) return
            val relativeParent = root.fileSystem.getPath(record.parent)
            if (relativeParent.isAbsolute || relativeParent.any { it.toString() == ".." }) return
            val parent = root.resolve(relativeParent).normalize()
            if (!parent.startsWith(root)) return
            val stage = Stage(
                parent.resolve("$PREFIX$id"), file, record.owner, record.fileKey, record.type, record.proof?.bind(vault()),
            )
            if (!active.add(stage.directory)) return
            try {
                checkActive()
                if (Files.notExists(stage.directory, LinkOption.NOFOLLOW_LINKS) ||
                    (!missingRoot && parent.toRealPath() == parent && removeRecoveredStage(stage, checkActive))
                ) {
                    finishRecord(stage, checkActive)
                } else {
                    Logger.w(TAG, "保留归属无法核实的工作区暂存记录")
                }
            } finally {
                active.remove(stage.directory)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "保留尚无法清理的工作区暂存记录：${error.javaClass.simpleName}")
        }
    }

    private fun removeRecoveredStage(stage: Stage, checkActive: () -> Unit): Boolean {
        for (retryDelay in RECOVERY_RETRY_DELAYS_MS) {
            checkActive()
            try {
                return removeOwnedStage(stage, checkActive)
            } catch (error: FileSystemException) {
                // 日志仍在，短时文件占用解除后重新核对所有权再清理。
                Logger.d(TAG, "等待重试工作区暂存清理：${error.javaClass.simpleName}")
                Thread.sleep(retryDelay)
            }
        }
        checkActive()
        return removeOwnedStage(stage, checkActive)
    }

    private fun removeOwnedStage(stage: Stage, checkActive: () -> Unit = {}): Boolean {
        val (directory, _, owner, fileKey, type) = stage
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return true
        if (!sameDirectory(directory, fileKey)) return false
        val marker = directory.resolve(OWNER_FILE)
        if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
            // 删除目录受阻时，目录自身的标记仍可供下次恢复核对。
            checkActive()
            if (!sameDirectory(directory, fileKey) || (fileKey == null && !matchesDirectoryOwner(stage))) return false
            deleteEmptyDirectory(stage)
            return true
        }
        if (!matchesOwner(marker, owner) || (fileKey == null && !matchesDirectoryOwner(stage))) return false
        val content = stage.content
        if (Files.newDirectoryStream(directory).use { entries ->
                entries.any { it != marker && it != content }
            }
        ) return false
        if (!Files.notExists(content, LinkOption.NOFOLLOW_LINKS)) {
            checkActive()
            requireOwnedContent(stage)
            when (type) {
                ContentType.DIRECTORY -> inventory(stage, checkActive).remove {
                    checkActive()
                    requireOwnedContent(stage)
                }
                ContentType.FILE -> {
                    requireNotNull(stage.proof).removeFile(content)
                }
            }
        }
        checkActive()
        if (!sameDirectory(directory, fileKey) || !matchesOwner(marker, owner) ||
            !Files.notExists(content, LinkOption.NOFOLLOW_LINKS)
        ) return false
        Files.delete(marker)
        deleteEmptyDirectory(stage)
        return true
    }

    private fun deleteEmptyDirectory(stage: Stage) {
        val directory = stage.directory
        val fileKey = stage.fileKey
        try {
            Files.delete(directory)
        } catch (error: java.nio.file.DirectoryNotEmptyException) {
            // 删除标记后目录枚举可能仍在更新。只有重新证实原目录为空时才可继续。
            if (!sameDirectory(directory, fileKey) || (fileKey == null && !matchesDirectoryOwner(stage)) ||
                Files.newDirectoryStream(directory).use { it.iterator().hasNext() }
            ) throw error
            Logger.d(TAG, "重新确认暂存目录已空")
            Files.delete(directory)
        }
    }

    private fun sameDirectory(directory: Path, fileKey: String?): Boolean {
        requireCopyParent(directory.parent)
        return Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && directory.toRealPath() == directory &&
            (fileKey == null || readDirectoryKey(directory) == fileKey)
    }

    private fun readDirectoryKey(directory: Path): String? =
        Files.readAttributes(directory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()?.toString()

    private inline fun <T> withDirectoryOwnerAttributes(stage: Stage, action: (UserDefinedFileAttributeView) -> T): T? {
        try {
            val attributes = Files.getFileAttributeView(
                stage.directory,
                UserDefinedFileAttributeView::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
            return attributes?.let(action)
        } catch (error: IOException) {
            Logger.d(TAG, "无法访问暂存目录所有权属性：${error.javaClass.simpleName}")
        } catch (error: UnsupportedOperationException) {
            Logger.d(TAG, "文件系统不支持暂存目录所有权属性：${error.javaClass.simpleName}")
        } catch (error: SecurityException) {
            Logger.d(TAG, "无权访问暂存目录所有权属性：${error.javaClass.simpleName}")
        }
        return null
    }

    private fun rememberDirectoryOwner(stage: Stage) {
        withDirectoryOwnerAttributes(stage) { attributes ->
            attributes.write(DIRECTORY_OWNER_ATTRIBUTE, ByteBuffer.wrap(stage.owner.toByteArray()))
        }
    }

    private fun matchesDirectoryOwner(stage: Stage): Boolean = withDirectoryOwnerAttributes(stage) { attributes ->
        // 升级前留下的记录仍需核实。两个标记同时存在时不推断目录归属。
        val name = attributes.list().singleOrNull {
            it == DIRECTORY_OWNER_ATTRIBUTE || it == LEGACY_DIRECTORY_OWNER_ATTRIBUTE
        } ?: return@withDirectoryOwnerAttributes false
        val expected = stage.owner.toByteArray()
        if (attributes.size(name) != expected.size) {
            false
        } else {
            val actual = ByteBuffer.allocate(expected.size)
            attributes.read(name, actual) == expected.size && actual.array().contentEquals(expected)
        }
    } ?: false

    private fun matchesOwner(marker: Path, owner: String): Boolean {
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return false
        val expected = owner.toByteArray(Charsets.UTF_8)
        if (Files.size(marker) != expected.size.toLong()) return false
        return DataInputStream(Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS)).use { input ->
            val actual = ByteArray(expected.size)
            input.readFully(actual)
            actual.contentEquals(expected) && input.read() < 0
        }
    }

    companion object {
        const val CONTENT = "content"
        private const val PREFIX = ".muse-copy-"
        private const val OWNER_FILE = ".owner"
        // 部分文件系统把属性名追加在目录路径后，长名称会让可用目录的属性访问越界。
        private const val DIRECTORY_OWNER_ATTRIBUTE = "museOwner"
        private const val LEGACY_DIRECTORY_OWNER_ATTRIBUTE = "muse.workspace-stage-owner"
        private const val TAG = "LocalWorkspaceStages"
        private const val MAX_RECORD_BYTES = 32_768L
        private val RECOVERY_RETRY_DELAYS_MS = longArrayOf(50L, 100L, 200L)
        private val UUID_PATTERN = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val processStages = ConcurrentHashMap.newKeySet<Path>()
    }
}

internal fun removeWorkspaceCopyTree(stage: Path, checkActive: () -> Unit = {}) {
    if (Files.notExists(stage, LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(
        stage,
        object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkActive()
                if (dir.toRealPath() != dir) throw IOException("暂存目录已变化")
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkActive()
                if (file.parent.toRealPath() != file.parent) throw IOException("暂存路径已变化")
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                checkActive()
                if (exc != null) throw exc
                if (dir.toRealPath() != dir) throw IOException("暂存目录已变化")
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        },
    )
}
