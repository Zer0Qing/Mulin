package io.zer0.muse.workspace

import android.system.ErrnoException
import android.system.OsConstants
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.tools.TextFilePage
import io.zer0.muse.tools.ToolTextFilePager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** 工作区文件系统的一处 IO 失败。消息面向用户，可原样展示。 */
open class WorkspaceIoException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal class WorkspacePreviewTooLarge(limit: Int) :
    WorkspaceIoException("文件超过预览上限（${limit / (1024 * 1024)} MB）")

internal fun readBoundedWorkspaceBytes(source: InputStream, maxBytes: Int, checkActive: () -> Unit): ByteArray {
    val buffer = ByteArray(64 * 1024)
    val out = ByteArrayOutputStream()
    while (true) {
        checkActive()
        val count = source.read(buffer, 0, minOf(buffer.size, maxBytes - out.size() + 1))
        if (count < 0) return out.toByteArray()
        if (count > maxBytes - out.size()) throw WorkspacePreviewTooLarge(maxBytes)
        out.write(buffer, 0, count)
    }
}

/**
 * 跑一段可能抛异常的 IO 块，失败统一转成 [WorkspaceIoException]。
 *
 * 已经就是 [WorkspaceIoException] 的失败原样上抛，避免消息被套两层。
 *
 * @param op 动作名，用于拼出「读取失败: xxx」这类给用户看的消息
 * @param block 实际 IO 动作
 */
internal inline fun <T> workspaceIo(op: String, block: () -> T): T {
    val result = resultOf(block)
    if (result is Result.Error) {
        val cause = result.throwable
        if (cause is WorkspaceIoException) throw cause
        if (cause != null && workspaceStorageFull(cause)) {
            throw WorkspaceIoException(WORKSPACE_STORAGE_FULL, cause)
        }
        throw WorkspaceIoException("${op}失败: ${result.message}", cause)
    }
    return result.getOrThrow()
}

internal const val WORKSPACE_STORAGE_FULL = "目标位置空间不足。清理空间后重试。"

internal fun workspaceStorageFull(error: Throwable): Boolean = generateSequence(error) { it.cause }
    .any {
        (it is ErrnoException && (it.errno == OsConstants.ENOSPC || it.errno == OsConstants.EDQUOT)) ||
            it.message?.let { message ->
                message.contains("No space left", ignoreCase = true) ||
                    message.contains("disk quota exceeded", ignoreCase = true) ||
                    message.contains("ENOSPC") || message.contains("EDQUOT")
            } == true
    }

internal fun copyWorkspaceStream(source: InputStream, destination: OutputStream, maxBytes: Long, checkActive: () -> Unit): Long {
    val buffer = ByteArray(64 * 1024)
    var written = 0L
    while (true) {
        checkActive()
        val count = source.read(buffer)
        if (count < 0) return written
        if (count == 0) continue
        if (count.toLong() > maxBytes - written) throw WorkspaceIoException("文件过大")
        checkActive()
        destination.write(buffer, 0, count)
        written += count
    }
}

/**
 * 工作区里的一条目录/文件条目。
 *
 * 不同来源（本地目录、系统授权目录）统一成这一种形状，界面与工具不必关心底层。
 *
 * @param name 显示名（不含路径）
 * @param relativePath 相对所属挂载根目录的路径（以 "/" 分隔，根目录为空串）
 * @param isDirectory 是否为目录
 * @param size 字节数（目录恒为 0）
 * @param lastModified 最后修改时间戳（毫秒）
 */
data class FsEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val identity: WorkspaceEntryIdentity? = null,
)

sealed interface WorkspaceEntryIdentity {
    data class Local(
        val canonicalPath: String,
        val fileKey: String?,
        val createdAt: FileTime,
        val unkeyedSize: Long?,
        val unkeyedModifiedAt: FileTime?,
    ) : WorkspaceEntryIdentity
    data class Saf(val treeUri: String, val parentUri: String, val documentUri: String) : WorkspaceEntryIdentity
}

/**
 * 一个挂载背后的文件系统。
 *
 * 抽象出这一层的原因：本地目录能直接拿到 [File]，系统授权目录只能拿到文档句柄，
 * 两套 API 语义差得远。上层只面对这组方法，就不再被来源绑死。
 */
// 文件系统抽象天然是"一组基本操作"：增删改查 + 列目录 + 范围读 + stat。
// 把它拆成几个接口只会让调用方同时持有多个引用，判定逻辑反而更散。
@Suppress("TooManyFunctions")
interface WorkspaceFs {
    /** 列目录。不存在或不是目录时抛 [WorkspaceIoException]。 */
    suspend fun list(relative: String): List<FsEntry>

    /** 是否存在。 */
    suspend fun exists(relative: String): Boolean

    /** 是否是目录。 */
    suspend fun isDirectory(relative: String): Boolean

    /** 字节数；不存在或不是文件时返回 0。 */
    suspend fun size(relative: String): Long

    /** 最后修改时间（毫秒）。与 [size] 一起构成 revision：同内容同版本。 */
    suspend fun lastModified(relative: String): Long

    /** 读文本。超出调用方上限由上层判断，这里不设业务上限。 */
    suspend fun readText(relative: String): String

    /** 读原始字节。 */
    suspend fun readBytes(relative: String): ByteArray?

    suspend fun readPreview(relative: String, maxBytes: Int, identity: WorkspaceEntryIdentity?): ByteArray

    /**
     * 只读文件头 [maxBytes] 字节，用于内容类型嗅探。
     *
     * 不能拿 [readBytes] 代替：工作区允许导入到 256MB，为了判断类型
     * 先把整个视频读进内存是把 bug 换成另一个 bug。不存在或不是文件返回 null。
     */
    suspend fun readHead(relative: String, maxBytes: Int): ByteArray?

    /**
     * 该文件的Uri（供图片预览 / OCR / 上传类能力使用）。
     *
     * 本地挂载给 `file://`，系统授权目录给 `content://`；不存在或不是文件返回 null。
     * 上层不再需要自己区分两种挂载去拼 Uri。
     */
    suspend fun contentUri(relative: String): android.net.Uri?

    /** 按字符区间读文本。 */
    suspend fun readTextRange(relative: String, offsetChars: Int, lengthChars: Int): TextFilePage

    /** 写文本，[append] 为真时追加。父目录不存在时自动创建。 */
    suspend fun writeText(relative: String, content: String, append: Boolean)

    /**
     * 把一段输入流写到文件，返回写入字节数。
     *
     * 导入外部文件走这条路：流式拷贝，不会把整个文件读进内存。
     * 超过 [maxBytes] 时抛异常并中断。
     */
    suspend fun writeStream(relative: String, source: InputStream, maxBytes: Long, replaceExisting: Boolean = true): Long

    /** 删除文件或目录。 */
    suspend fun delete(relative: String, identity: WorkspaceEntryIdentity? = null)

    /** 创建目录（含多级）。 */
    suspend fun mkdirs(relative: String)

    /** 移动或重命名。 */
    suspend fun move(from: String, to: String)

    /** 复制。 */
    suspend fun copy(from: String, to: String)

    /** 递归收集文件（相对路径），最多 [limit] 个，跳过点开头的目录。 */
    suspend fun walkFiles(relative: String, limit: Int): List<String>
}

/**
 * 直接挂在本机目录上的文件系统。
 *
 * 所有路径都先取 canonicalPath 再校验与根目录的前缀关系：`..`、符号链接、
 * 相对路径拼接这些绕过手段在 canonical 之后都会现形。
 *
 * @param root 挂载根目录
 */
// 文件系统门面定死了操作数量（增删改查 + stat + 范围读 + Uri），
// 方法多不等于职责杂；拆成几个接口只会让调用方同时持有多个引用。与 SafWorkspaceFs 同一处理。
@Suppress("TooManyFunctions")
class LocalWorkspaceFs internal constructor(
    private val root: File,
    private val localStages: LocalWorkspaceStages?,
) : WorkspaceFs {
    constructor(root: File) : this(root, null)

    private val rootPath by lazy { root.canonicalFile.toPath() }

    /**
     * 把相对路径解析成真实文件，并做越界校验。
     *
     * @param relative 相对根目录的路径
     * @param allowRoot 是否允许指向根目录本身
     * @return 解析后的文件；越界或解析失败返回 null
     */
    private fun resolve(relative: String, allowRoot: Boolean, allowLeafLink: Boolean = false): File? {
        val segments = relative.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) return null
        if (segments.isEmpty() && !allowRoot) return null
        return workspaceIo("验证路径") {
            val candidate = rootPath.resolve(segments.joinToString("/")).normalize()
            if (!candidate.startsWith(rootPath) || (!allowRoot && candidate == rootPath)) return@workspaceIo null
            val checked = if (allowLeafLink && candidate != rootPath) candidate.parent else candidate
            if (checked.toFile().canonicalFile.toPath() != checked) return@workspaceIo null
            var cursor = rootPath
            for (segment in rootPath.relativize(checked)) {
                cursor = cursor.resolve(segment)
                if (Files.isSymbolicLink(cursor)) return@workspaceIo null
            }
            candidate.toFile()
        }
    }

    private fun require(relative: String, allowRoot: Boolean = false): File =
        resolve(relative, allowRoot) ?: throw WorkspaceIoException("非法路径或越界访问: $relative")

    override suspend fun list(relative: String): List<FsEntry> = withContext(Dispatchers.IO) {
        val operation = currentCoroutineContext()
        localStages?.recover(root.toPath()) { operation.ensureActive() }
        val dir = require(relative, allowRoot = true)
        if (!dir.isDirectory) throw WorkspaceIoException("不是文件夹: $relative")
        val dirPath = dir.canonicalFile.toPath()
        workspaceIo("列目录") {
            verifyLocalDirectory(dirPath)
            Files.newDirectoryStream(dirPath).use { entries ->
                entries.mapNotNull { file ->
                    if (localStages?.isActive(file) == true) return@mapNotNull null
                    val attrs = localAttributes(file)
                    FsEntry(
                        name = file.fileName.toString(),
                        relativePath = relativeOf(file),
                        isDirectory = attrs.isDirectory,
                        size = if (attrs.isRegularFile) attrs.size() else 0L,
                        lastModified = attrs.lastModifiedTime().toMillis(),
                        identity = identityOf(file, attrs),
                    )
                }
            }.sortedWith(compareByDescending<FsEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    override suspend fun exists(relative: String): Boolean = withContext(Dispatchers.IO) {
        resolve(relative, allowRoot = true)?.exists() == true
    }

    override suspend fun isDirectory(relative: String): Boolean = withContext(Dispatchers.IO) {
        resolve(relative, allowRoot = true)?.isDirectory == true
    }

    override suspend fun lastModified(relative: String): Long = withContext(Dispatchers.IO) {
        require(relative).lastModified()
    }

    override suspend fun size(relative: String): Long = withContext(Dispatchers.IO) {
        val file = resolve(relative, allowRoot = false) ?: return@withContext 0L
        if (file.isFile) file.length() else 0L
    }

    override suspend fun readText(relative: String): String = withContext(Dispatchers.IO) {
        val file = require(relative)
        if (!file.isFile) throw WorkspaceIoException("不是文件: $relative")
        workspaceIo("读取") { file.readText(Charsets.UTF_8) }
    }

    override suspend fun readBytes(relative: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = resolve(relative, allowRoot = false) ?: return@withContext null
        if (!file.isFile) return@withContext null
        runCatching { file.readBytes() }.getOrNull()
    }

    override suspend fun readPreview(relative: String, maxBytes: Int, identity: WorkspaceEntryIdentity?): ByteArray =
        withContext(Dispatchers.IO) {
            val path = require(relative).toPath()
            val operation = currentCoroutineContext()
            workspaceIo("读取") {
                val attrs = localAttributes(path)
                requireIdentity(path, attrs, identity)
                if (!attrs.isRegularFile) throw WorkspaceIoException("目标不是文件")
                if (attrs.size() > maxBytes) throw WorkspacePreviewTooLarge(maxBytes)
                Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                    readBoundedWorkspaceBytes(input, maxBytes) { operation.ensureActive() }
                }
            }
        }

    override suspend fun contentUri(relative: String): android.net.Uri? = withContext(Dispatchers.IO) {
        val file = resolve(relative, allowRoot = false) ?: return@withContext null
        if (!file.isFile) return@withContext null
        android.net.Uri.fromFile(file)
    }

    override suspend fun readHead(relative: String, maxBytes: Int): ByteArray? = withContext(Dispatchers.IO) {
        val file = resolve(relative, allowRoot = false) ?: return@withContext null
        if (!file.isFile) return@withContext null
        runCatching {
            file.inputStream().buffered().use { input ->
                val buf = ByteArray(maxBytes.coerceAtLeast(1))
                var filled = 0
                while (filled < buf.size) {
                    val n = input.read(buf, filled, buf.size - filled)
                    if (n < 0) break
                    filled += n
                }
                if (filled == buf.size) buf else buf.copyOf(filled)
            }
        }.getOrNull()
    }

    override suspend fun readTextRange(relative: String, offsetChars: Int, lengthChars: Int): TextFilePage = withContext(Dispatchers.IO) {
        val file = require(relative)
        if (!file.isFile) throw WorkspaceIoException("不是文件: $relative")
        val operation = currentCoroutineContext()
        workspaceIo("读取") {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                ToolTextFilePager.readTextPage(reader, offsetChars, lengthChars, operation::ensureActive)
            }
        }
    }

    override suspend fun writeText(relative: String, content: String, append: Boolean): Unit = withContext(Dispatchers.IO) {
        val file = require(relative)
        workspaceIo("写入") {
            file.parentFile?.takeIf { !it.exists() }?.mkdirs()
            if (append) file.appendText(content, Charsets.UTF_8) else file.writeText(content, Charsets.UTF_8)
        }
    }

    override suspend fun writeStream(relative: String, source: InputStream, maxBytes: Long, replaceExisting: Boolean): Long =
        withContext(Dispatchers.IO) {
            val operation = currentCoroutineContext()
            writeStaged(require(relative), source, maxBytes, replaceExisting, operation::ensureActive)
        }

    internal fun readConfirmedText(relative: String, limit: Int, checkActive: () -> Unit): WorkspaceTextRead? {
        val path = require(relative).toPath()
        val before = try {
            localAttributes(path)
        } catch (_: java.nio.file.NoSuchFileException) {
            return null // 新文件也需要保存一份「不存在」的基线。
        }
        if (!before.isRegularFile) throw WorkspaceIoException("目标不是文件")
        val bytes = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use {
            readBoundedWorkspaceBytes(it, limit, checkActive)
        }
        val after = localAttributes(path)
        val version = textVersion(before)
        if (version != textVersion(after) || bytes.size.toLong() != after.size()) {
            throw WorkspaceIoException("文件已变化")
        }
        return WorkspaceTextRead(version, bytes)
    }

    private fun textVersion(attrs: BasicFileAttributes): String =
        listOf(attrs.fileKey(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.size()).joinToString("\n")

    internal fun writeConfirmedText(
        relative: String,
        bytes: ByteArray,
        replaceExisting: Boolean,
        checkActive: () -> Unit,
        beforePublish: () -> Unit,
    ): Long = bytes.inputStream().use {
        writeStaged(require(relative), it, bytes.size.toLong(), replaceExisting, checkActive, beforePublish)
    }

    private fun writeStaged(
        file: File,
        source: InputStream,
        maxBytes: Long,
        replaceExisting: Boolean,
        checkActive: () -> Unit,
        beforePublish: (() -> Unit)? = null,
    ): Long =
        workspaceIo("写入") {
            val parent = file.parentFile ?: throw WorkspaceIoException("目标缺少上级目录")
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw WorkspaceIoException("无法创建目标目录")
            }
            localStages?.recover(root.toPath(), checkActive)
            val registered = localStages?.begin(root.toPath(), parent.canonicalFile.toPath(), LocalWorkspaceStages.ContentType.FILE)
            val stage = registered?.content ?: File.createTempFile(".muse-write-", ".tmp", parent).toPath()
            val type = LocalWorkspaceStages.ContentType.FILE
            val proof = if (registered == null) LocalWorkspaceStages.ContentProof.capture(stage, type)
                else requireNotNull(registered.proof)
            fun verifyStage() {
                requireCopyParent(stage.parent)
                if (localStages != null && registered != null) localStages.requireOwnedContent(registered)
                else if (!proof.matches(stage, type)) throw WorkspaceIoException("暂存内容已变化，已停止写入")
            }
            try {
                val bytes = FileChannel.open(stage, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { fileOutput ->
                    verifyStage()
                    val written = copyWorkspaceStream(source, Channels.newOutputStream(fileOutput), maxBytes, checkActive)
                    fileOutput.force(true)
                    written
                }
                checkActive()
                beforePublish?.invoke()
                verifyStage()
                if (replaceExisting) {
                    Files.move(stage, file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } else {
                    // 链接的创建由文件系统拒绝已占用的目标名，即便外部程序恰在核对后创建了同名文件。
                    try {
                        Files.createLink(file.toPath(), stage)
                    } catch (error: java.nio.file.FileAlreadyExistsException) {
                        throw WorkspaceSaveRefused("目标已存在，请换个名称")
                    } catch (error: UnsupportedOperationException) {
                        throw WorkspaceSaveRefused("此目录暂不支持安全新建")
                    }
                }
                if (replaceExisting) {
                    // 发布已经完成，清理失败时不能让上层误判为可以重试覆盖。
                    runCatching { proof.removeWitness(stage, file.toPath()) }
                        .onFailure { Logger.w(TAG, "暂存链接待核实：${it.javaClass.simpleName}") }
                }
                bytes
            } finally {
                if (localStages != null && registered != null) {
                    localStages.complete(registered)
                } else {
                    runCatching {
                        if (!Files.notExists(stage, LinkOption.NOFOLLOW_LINKS)) {
                            verifyStage()
                            proof.removeFile(stage)
                        }
                    }
                        .onFailure { Logger.w(TAG, "无法清理未完成的工作区文件：${it.javaClass.simpleName}") }
                }
            }
        }

    override suspend fun delete(relative: String, identity: WorkspaceEntryIdentity?): Unit = withContext(Dispatchers.IO) {
        val path = resolve(relative, allowRoot = false, allowLeafLink = true)?.toPath()
            ?: throw WorkspaceIoException("非法路径或越界访问: $relative")
        workspaceIo("删除") {
            requireIdentity(path, localAttributes(path), identity)
            Files.walkFileTree(
                path,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        verifyLocalDirectory(dir)
                        if (dir == path) requireIdentity(dir, localAttributes(dir), identity)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        val current = localAttributes(file)
                        if (file == path) requireIdentity(file, current, identity)
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        verifyLocalDirectory(dir)
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
            Unit
        }
    }

    override suspend fun mkdirs(relative: String): Unit = withContext(Dispatchers.IO) {
        val dir = require(relative)
        if (dir.exists()) {
            if (!dir.isDirectory) throw WorkspaceIoException("目标已存在且不是文件夹: $relative")
            return@withContext
        }
        if (!dir.mkdirs()) throw WorkspaceIoException("目录创建失败: $relative")
    }

    override suspend fun move(from: String, to: String): Unit = withContext(Dispatchers.IO) {
        val src = require(from)
        val dst = require(to)
        if (!src.exists()) throw WorkspaceIoException("源路径不存在: $from")
        if (dst.exists()) throw WorkspaceIoException("目标已存在: $to")
        if (src.isDirectory && dst.toPath().startsWith(src.toPath())) {
            throw WorkspaceIoException("不能把目录移动到自身的子目录")
        }
        dst.parentFile?.takeIf { !it.exists() }?.mkdirs()
        workspaceIo("移动") {
            Files.move(src.toPath(), dst.toPath())
            Unit
        }
    }

    override suspend fun copy(from: String, to: String): Unit = withContext(Dispatchers.IO) {
        val src = require(from)
        val dst = require(to)
        if (!src.exists()) throw WorkspaceIoException("源路径不存在: $from")
        if (dst.exists()) throw WorkspaceIoException("目标已存在: $to")
        if (src.isDirectory && dst.toPath().startsWith(src.toPath())) {
            throw WorkspaceIoException("不能把目录复制到自身的子目录")
        }
        val operation = currentCoroutineContext()
        workspaceIo("复制") {
            if (src.isDirectory) {
                localStages?.recover(root.toPath()) { operation.ensureActive() }
                val parent = dst.parentFile ?: throw WorkspaceIoException("目标缺少上级目录")
                Files.createDirectories(parent.toPath())
                copyLocalWorkspaceDirectory(src.toPath(), dst.toPath(), localStages, root.toPath()) { operation.ensureActive() }
            } else {
                src.inputStream().use { input ->
                    writeStaged(dst, input, Long.MAX_VALUE, replaceExisting = false, checkActive = operation::ensureActive)
                }
            }
            Unit
        }
    }

    override suspend fun walkFiles(relative: String, limit: Int): List<String> = withContext(Dispatchers.IO) {
        val base = require(relative, allowRoot = true).toPath()
        if (limit <= 0 || !Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) return@withContext emptyList()
        val out = mutableListOf<String>()
        val operation = currentCoroutineContext()
        workspaceIo("遍历") {
            Files.walkFileTree(
                base,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        operation.ensureActive()
                        verifyLocalDirectory(dir)
                        if (dir != base && dir.fileName.toString().startsWith(".")) return FileVisitResult.SKIP_SUBTREE
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        operation.ensureActive()
                        if (localAttributes(file).isRegularFile) out.add(relativeOf(file))
                        return if (out.size >= limit) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
                    }
                },
            )
        }
        out
    }

    private fun relativeOf(path: Path): String = rootPath.relativize(path).joinToString("/") { it.toString() }

    private fun verifyLocalDirectory(path: Path) {
        if (!path.startsWith(rootPath) || path.toRealPath() != path) {
            throw WorkspaceIoException("目录已变化或超出工作区")
        }
    }

    private fun localAttributes(path: Path): BasicFileAttributes {
        verifyLocalDirectory(path.parent)
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attrs.isSymbolicLink && path.toRealPath() != path) throw WorkspaceIoException("文件已变化或超出工作区")
        return attrs
    }

    private fun identityOf(path: Path, attrs: BasicFileAttributes): WorkspaceEntryIdentity.Local {
        val key = attrs.fileKey()?.toString()
        return WorkspaceEntryIdentity.Local(
            canonicalPath = path.toString(),
            fileKey = key,
            createdAt = attrs.creationTime(),
            unkeyedSize = if (key == null) attrs.size() else null,
            unkeyedModifiedAt = if (key == null) attrs.lastModifiedTime() else null,
        )
    }

    private fun requireIdentity(path: Path, attrs: BasicFileAttributes, identity: WorkspaceEntryIdentity?) {
        if (identity != null && identityOf(path, attrs) != identity) {
            throw WorkspaceIoException("目标已变化，请刷新目录后重新选择")
        }
    }
    companion object {
        private const val TAG = "LocalWorkspaceFs"
    }
}
