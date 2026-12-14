package io.zer0.muse.runtime

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

class RuntimeStore internal constructor(
    filesDir: File,
    private val nativeLibraryDir: () -> File,
) {
    constructor(context: Context) : this(context.filesDir, { File(context.applicationInfo.nativeLibraryDir) })

    private val root = File(filesDir, "runtime")

    fun rootDir(): File = root.apply { mkdirs() }

    fun dirFor(id: RuntimeId): File = File(root, id.manifestKey)

    fun installDir(id: RuntimeId, revision: String): File {
        require(isSafeRevision(revision)) { "运行环境版本目录名非法" }
        val pointer = readPointer(id)
        val directoryRevision = when (revision) {
            pointer?.revision -> pointer.directoryRevision
            pointer?.previousRevision -> pointer.previousDirectoryRevision ?: revision
            else -> revision
        }
        return File(dirFor(id), directoryRevision)
    }

    fun pointerFile(id: RuntimeId): File = File(dirFor(id), "current.json")

    fun currentRevision(id: RuntimeId): String? = readPointer(id)?.revision

    fun isCurrentGeneration(id: RuntimeId, revision: String, directoryRevision: String?): Boolean =
        directoryRevision != null && readPointer(id)?.let {
            it.revision == revision && it.directoryRevision == directoryRevision
        } == true

    fun previousRevision(id: RuntimeId): String? = readPointer(id)?.previousRevision

    internal fun installedGeneration(id: RuntimeId): RuntimeGeneration? = readPointer(id)?.let {
        RuntimeGeneration(it.revision, it.directoryRevision, it.origin)
    }

    internal fun guestHome(id: RuntimeId): File? = readPointer(id)?.homeDirectoryRevision
        ?.let { File(dirFor(id), "$it/root") }
        ?.takeIf { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }

    fun operationFile(id: RuntimeId = RuntimeId.UBUNTU_NODE): File = File(dirFor(id), "operation.json")

    fun state(id: RuntimeId): RuntimeState {
        if (!pointerFile(id).isFile) return RuntimeState.NotInstalled
        val pointer = readPointer(id) ?: return RuntimeState.Broken("指针文件损坏")
        return when (val health = healthAt(id, pointer.directoryRevision, pointer.revision)) {
            is RuntimeHealth.Ready -> RuntimeState.Ready(
                pointer.revision,
                pointer.installedBytes,
                PythonRuntime.hasPythonEntrypoint(File(dirFor(id), pointer.directoryRevision)),
            )
            is RuntimeHealth.Broken -> RuntimeState.Broken(health.reason)
        }
    }

    fun health(id: RuntimeId, revision: String): RuntimeHealth {
        if (!isSafeRevision(revision)) return RuntimeHealth.Broken(revision, "运行环境版本目录名非法", listOf(revision))
        val pointer = readPointer(id)
        val directoryRevision = when (revision) {
            pointer?.revision -> pointer.directoryRevision
            pointer?.previousRevision -> pointer.previousDirectoryRevision ?: revision
            else -> revision
        }
        return healthAt(id, directoryRevision, revision)
    }

    fun healthAt(id: RuntimeId, directoryRevision: String, revision: String = directoryRevision): RuntimeHealth {
        if (!isSafeRevision(directoryRevision)) {
            return RuntimeHealth.Broken(revision, "运行环境版本目录名非法", listOf(directoryRevision))
        }
        val rootfs = File(dirFor(id), directoryRevision)
        return inspectHealth(rootfs, nativeLibraryDir(), revision)
    }

    suspend fun markReady(id: RuntimeId, revision: String, installedBytes: Long, directoryRevision: String = revision) {
        publish(id, revision, installedBytes, directoryRevision, null)
    }

    internal fun publish(id: RuntimeId, revision: String, installedBytes: Long, directoryRevision: String, origin: RuntimeInstallOrigin?) {
        require(isSafeRevision(revision) && isSafeRevision(directoryRevision)) { "运行环境版本目录名非法" }
        val old = readPointer(id)
        val retainOld = old != null && old.directoryRevision != directoryRevision &&
            healthAt(id, old.directoryRevision, old.revision) is RuntimeHealth.Ready
        val previousRevision = if (retainOld) old.revision else old?.previousRevision
        val previousDirectory = if (retainOld) old.directoryRevision else old?.previousDirectoryRevision
        val previousBytes = if (retainOld) old.installedBytes else old?.previousInstalledBytes
        val pointer = Pointer(
            revision = revision,
            installedBytes = installedBytes,
            directoryRevision = directoryRevision,
            previousRevision = previousRevision,
            previousInstalledBytes = previousBytes,
            previousDirectoryRevision = previousDirectory,
            origin = origin,
            previousOrigin = if (retainOld) old.origin else old?.previousOrigin,
            publishedDirectories = old?.let { it.publishedDirectories + listOfNotNull(it.directoryRevision, it.previousDirectoryRevision) }
                .orEmpty() + directoryRevision,
            homeDirectoryRevision = old?.homeDirectoryRevision ?: old?.directoryRevision?.takeIf {
                Files.isDirectory(File(dirFor(id), "$it/root").toPath(), LinkOption.NOFOLLOW_LINKS)
            },
        )
        AtomicFileStore.writeText(pointerFile(id), AppJson.encodeToString(pointer))
    }

    suspend fun rollback(
        id: RuntimeId,
        revision: String? = null,
        probe: suspend (File, String) -> Boolean = { _, _ -> true },
    ): Result<Unit> {
        val current = readPointer(id)
            ?: return Result.failure(IllegalStateException("没有可回滚的运行环境指针"))
        val targetRevision = revision ?: current.previousRevision
            ?: return Result.failure(IllegalStateException("没有可用的旧版本"))
        if (!isSafeRevision(targetRevision)) return Result.failure(IllegalArgumentException("回滚版本无效"))
        val targetDirectoryRevision = if (targetRevision == current.previousRevision) {
            current.previousDirectoryRevision ?: targetRevision
        } else {
            targetRevision
        }
        if (targetDirectoryRevision == current.directoryRevision) {
            return Result.failure(IllegalArgumentException("回滚版本无效"))
        }
        return when (val health = healthAt(id, targetDirectoryRevision, targetRevision)) {
            is RuntimeHealth.Broken -> Result.failure(IllegalStateException("旧版本不可回滚：${health.reason}"))
            is RuntimeHealth.Ready -> {
                val target = File(dirFor(id), targetDirectoryRevision)
                if (!probe(target, targetRevision) || current != readPointer(id)) {
                    return Result.failure(IllegalStateException("旧版本自检失败或当前版本已更改"))
                }
                val bytes = if (targetRevision == current.previousRevision) {
                    current.previousInstalledBytes ?: directoryBytes(File(dirFor(id), targetDirectoryRevision))
                } else {
                    directoryBytes(File(dirFor(id), targetDirectoryRevision))
                }
                val pointer = Pointer(
                    revision = health.revision,
                    installedBytes = bytes,
                    directoryRevision = targetDirectoryRevision,
                    previousRevision = current.revision,
                    previousInstalledBytes = current.installedBytes,
                    previousDirectoryRevision = current.directoryRevision,
                    origin = current.previousOrigin.takeIf { targetRevision == current.previousRevision },
                    previousOrigin = current.origin,
                    publishedDirectories = current.publishedDirectories + current.directoryRevision + targetDirectoryRevision,
                    homeDirectoryRevision = current.homeDirectoryRevision,
                )
                AtomicFileStore.writeText(pointerFile(id), AppJson.encodeToString(pointer))
                Result.success(Unit)
            }
        }
    }

    internal fun hasInstallFiles(id: RuntimeId): Boolean =
        Files.exists(dirFor(id).toPath(), LinkOption.NOFOLLOW_LINKS) || installArchives(id).isNotEmpty() || imports().isNotEmpty()

    suspend fun uninstall(id: RuntimeId) = withContext(Dispatchers.IO) {
        val directory = dirFor(id).toPath()
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            // Clear readiness before removing the rootfs. Walking without FOLLOW_LINKS keeps removal inside this runtime.
            if (!Files.isSymbolicLink(directory)) Files.deleteIfExists(pointerFile(id).toPath())
            deleteTree(directory)
        }
        (installArchives(id) + imports()).forEach { Files.deleteIfExists(it.toPath()) }
    }

    private fun imports(): List<File> {
        val directory = File(root, "imports")
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
        return directory.listFiles().orEmpty().filter {
            IMPORT_PATTERN.matches(it.name) && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
    }

    internal fun releaseImport(path: String, pending: RuntimeInstallOperation?) {
        if (pending?.isLocalArchive == true && pending.phase.canResume && pending.archivePath == path) return
        runCatching {
            imports().firstOrNull { it.absolutePath == path }?.let { Files.deleteIfExists(it.toPath()) }
        }.onFailure { Logger.w(TAG, "无法清理本地归档副本", it) }
    }

    internal fun retainedBytes(id: RuntimeId): Long {
        val pointer = readPointer(id) ?: return 0L
        val retained = pointer.publishedDirectories + listOfNotNull(pointer.previousDirectoryRevision, pointer.homeDirectoryRevision)
        return retained.filter { it != pointer.directoryRevision && isSafeRevision(it) }
            .sumOf { directoryBytes(File(dirFor(id), it)) }
    }

    internal fun updateArchive(id: RuntimeId, operationId: String): File {
        require(GENERATION_PATTERN.matches("generation-$operationId"))
        return File(dirFor(id), "downloads/$operationId/archive.tar.gz")
    }

    internal fun cleanupUpdateDownload(id: RuntimeId, operationId: String) {
        updateArchive(id, operationId).parentFile?.let(::removeInstallTree)
    }

    private fun installArchives(id: RuntimeId): List<File> {
        val archivePrefix = "${id.manifestKey}-"
        return root.listFiles().orEmpty().filter { file ->
            file.isFile && file.name.startsWith(archivePrefix) &&
                (file.name.endsWith(".tar.gz") || file.name.endsWith(".tar.gz.part") || file.name.endsWith(".tar.gz.part.meta"))
        }
    }

    fun pruneOld(id: RuntimeId, keepRevision: String) {
        val pointer = readPointer(id)?.takeIf { it.revision == keepRevision } ?: return
        val retained = pointer.publishedDirectories +
            listOfNotNull(pointer.directoryRevision, pointer.previousDirectoryRevision, pointer.homeDirectoryRevision, "downloads")
        dirFor(id).listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in retained) removeInstallTree(child)
        }
    }

    fun cleanupGeneration(id: RuntimeId, directoryRevision: String) {
        if (!GENERATION_PATTERN.matches(directoryRevision)) return
        val pointer = readPointer(id)
        if (pointer == null && pointerFile(id).exists()) return
        if (directoryRevision == pointer?.directoryRevision || directoryRevision == pointer?.previousDirectoryRevision ||
            directoryRevision == pointer?.homeDirectoryRevision || directoryRevision in pointer?.publishedDirectories.orEmpty()
        ) {
            return
        }
        removeInstallTree(File(dirFor(id), directoryRevision))
    }

    private fun removeInstallTree(file: File) {
        runCatching {
            val path = file.toPath()
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) deleteTree(path)
        }.onFailure { Logger.w(TAG, "无法清理运行环境目录 ${file.name}", it) }
    }

    private fun deleteTree(path: Path) {
        Files.walkFileTree(
            path,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun readPointer(id: RuntimeId): Pointer? {
        val file = pointerFile(id)
        if (!file.isFile) return null
        return runCatching { AppJson.decodeFromString<Pointer>(file.readText()) }
            .onFailure { Logger.w(TAG, "运行环境指针解析失败", it) }
            .getOrNull()
            ?.takeIf {
                isSafeRevision(it.revision) && isSafeRevision(it.directoryRevision) &&
                    (it.previousRevision == null || isSafeRevision(it.previousRevision)) &&
                    (it.previousDirectoryRevision == null || isSafeRevision(it.previousDirectoryRevision)) &&
                    (it.homeDirectoryRevision == null || isSafeRevision(it.homeDirectoryRevision))
            }
    }

    private fun directoryBytes(directory: File): Long {
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0L
        var bytes = 0L
        Files.walkFileTree(
            directory.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) bytes += attrs.size()
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return bytes
    }

    @Serializable
    private data class Pointer(
        val revision: String,
        val installedBytes: Long,
        val directoryRevision: String = revision,
        val previousRevision: String? = null,
        val previousInstalledBytes: Long? = null,
        val previousDirectoryRevision: String? = previousRevision,
        val origin: RuntimeInstallOrigin? = null,
        val previousOrigin: RuntimeInstallOrigin? = null,
        val publishedDirectories: Set<String> = emptySet(),
        val homeDirectoryRevision: String? = null,
    )

    companion object {
        private const val TAG = "RuntimeStore"
        private val REVISION_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
        private val IMPORT_PATTERN = Regex("""import-[A-Za-z0-9._-]+-[0-9]+\.tar\.gz""")
        private val GENERATION_PATTERN = Regex("generation-[0-9a-f-]{36}")
        private val ROOTFS_PATHS = listOf(
            "usr/local/bin/node",
            "usr/local/lib/node_modules/npm/bin/npm-cli.js",
            "usr/bin",
            "tmp",
        )
        private val NATIVE_PATHS = listOf(
            "libmuse_proot.so",
            "libmuse_proot_loader.so",
            "libtalloc.so",
            "libandroid-shmem.so",
        )

        fun isSafeRevision(revision: String): Boolean = REVISION_PATTERN.matches(revision) && ".." !in revision

        internal fun missingNativeFiles(nativeLibraryDir: File): List<String> = NATIVE_PATHS.filterNot { File(nativeLibraryDir, it).isFile }

        fun inspectHealth(rootfs: File, nativeLibraryDir: File, revision: String): RuntimeHealth {
            if (!Files.isDirectory(rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return RuntimeHealth.Broken(revision, "安装目录缺失：$revision", listOf(rootfs.path))
            }
            val missingRootfs = ROOTFS_PATHS
                .map { File(rootfs, it) }
                .filterNot { file ->
                    if (file.name == "node" || file.name == "npm-cli.js") {
                        file.isFile && file.length() > 0
                    } else {
                        file.isDirectory
                    }
                }
                .map { "rootfs/${it.relativeTo(rootfs).invariantSeparatorsPath}" }
            val missingNative = missingNativeFiles(nativeLibraryDir).map { "native/$it" }
            val missing = missingRootfs + missingNative
            if (missing.isNotEmpty()) {
                return RuntimeHealth.Broken(revision, "运行环境关键文件缺失", missing)
            }
            return RuntimeHealth.Ready(revision, ROOTFS_PATHS + NATIVE_PATHS)
        }
    }
}
