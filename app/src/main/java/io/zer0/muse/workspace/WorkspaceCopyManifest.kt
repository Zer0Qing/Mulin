package io.zer0.muse.workspace

import io.zer0.common.AppJson
import io.zer0.muse.workspace.LocalWorkspaceStages.ContentProof
import io.zer0.muse.workspace.LocalWorkspaceStages.ContentType
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

// 未登记复制只保留进程内凭据。生产挂载使用独立的应用私有登记目录。
private val processVault by lazy {
    val base = java.io.File(requireNotNull(System.getProperty("java.io.tmpdir"))).toPath().toRealPath()
    Files.createTempDirectory(base, "muse-copy-private-")
}

internal fun privateCopyVault(): Path = processVault

internal fun requireCopyParent(path: Path) {
    var dir = requireNotNull(path.root)
    for (part in path) {
        dir = dir.resolve(part)
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)) {
            throw WorkspaceIoException("暂存上级目录已变化")
        }
    }
    if (path.toRealPath() != path) throw WorkspaceIoException("暂存上级目录已变化")
}

internal class WorkspaceCopyManifest(
    private val root: Path,
    private val vault: Path,
    private val journal: Path? = null,
    checkActive: () -> Unit = {},
) {
    @Serializable
    private data class Entry(
        val name: String,
        val type: ContentType? = null,
        val proof: ContentProof? = null,
        val linkKey: String? = null,
        val linkTarget: String? = null,
    )

    private val entries = linkedMapOf<Path, Entry>()
    private val encoded = MessageDigest.getInstance("SHA-256")

    init {
        if (vault.startsWith(root.parent) || root.startsWith(vault)) changed()
        requireCopyParent(vault)
        if (journal != null && !Files.notExists(journal, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(journal, NOFOLLOW_LINKS)) changed()
            Files.newInputStream(journal, NOFOLLOW_LINKS).bufferedReader().useLines { lines ->
                lines.forEach {
                    checkActive()
                    encoded.update((it + "\n").toByteArray())
                    val entry = AppJson.decodeFromString(Entry.serializer(), it)
                    entry.proof?.bind(vault)
                    val relative = root.fileSystem.getPath(entry.name)
                    val child = root.resolve(relative)
                    if (relative.isAbsolute || relative.any { part -> part.toString() in listOf(".", "..", "") } ||
                        child.normalize() != child || !child.startsWith(root) || child == root ||
                        entries.put(child, entry) != null
                    ) changed()
                }
            }
        }
    }

    private fun changed(): Nothing = throw WorkspaceIoException("暂存子项已变化，保留现场")

    // 只接受本次独占创建成功的条目，不能从目录现状补登记。
    private fun remember(path: Path, entry: Entry) {
        if (entries.containsKey(path)) changed()
        if (journal != null) {
            val line = AppJson.encodeToString(Entry.serializer(), entry) + "\n"
            encoded.update(line.toByteArray())
            FileChannel.open(journal, CREATE, APPEND, WRITE, NOFOLLOW_LINKS).use { out ->
                Channels.newOutputStream(out).write(line.toByteArray())
                out.force(true)
            }
        }
        entries[path] = entry
    }

    private fun checkEntry(path: Path) {
        val entry = entries[path] ?: changed()
        if (root.relativize(path).toString() != entry.name) changed()
        val type = entry.type
        if (type != null) {
            if (entry.proof?.matches(path, type) != true) changed()
        } else {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attrs.isSymbolicLink || entry.linkKey == null || attrs.fileKey()?.toString() != entry.linkKey ||
                Files.readSymbolicLink(path).toString() != entry.linkTarget
            ) changed()
        }
    }

    private fun parents(path: Path) {
        if (!path.startsWith(root) || path == root || path.normalize() != path) changed()
        var parent = root
        if (path.parent == root) return
        for (part in root.relativize(path.parent)) {
            parent = parent.resolve(part)
            if (entries[parent]?.type != ContentType.DIRECTORY) changed()
            checkEntry(parent)
        }
    }

    fun current(path: Path) {
        parents(path)
        checkEntry(path)
    }

    fun directory(path: Path) {
        parents(path)
        Files.createDirectory(path)
        remember(path, Entry(root.relativize(path).toString(), ContentType.DIRECTORY,
            ContentProof.capture(path, ContentType.DIRECTORY, vault)))
    }

    fun file(path: Path, write: (FileChannel) -> Unit) {
        parents(path)
        FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
            val proof = ContentProof.capture(path, ContentType.FILE, vault)
            remember(path, Entry(root.relativize(path).toString(), ContentType.FILE, proof))
            current(path)
            write(output)
            current(path)
            output.force(true)
        }
    }

    fun link(path: Path, target: Path) {
        parents(path)
        if (target.isAbsolute || !path.parent.resolve(target).normalize().startsWith(root)) changed()
        // 在不能证明链接对象身份的卷上，创建前就停止。
        if (Files.readAttributes(root, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() == null) changed()
        Files.createSymbolicLink(path, target)
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val key = attrs.fileKey()?.toString()?.takeIf(String::isNotBlank) ?: changed()
        if (!attrs.isSymbolicLink || Files.readSymbolicLink(path) != target) changed()
        remember(path, Entry(root.relativize(path).toString(), linkKey = key, linkTarget = target.toString()))
    }

    // 只在发布和回收边界完整枚举；逐块写入不扫描树。
    fun verify(allowMissing: Boolean = false, checkActive: () -> Unit = {}) {
        if (journal != null && entries.isNotEmpty()) {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(journal, NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            if (!digest.digest().contentEquals(encoded.digest())) changed()
        }
        val pending = java.util.ArrayDeque<Path>()
        pending.add(root)
        var seen = 0
        while (!pending.isEmpty()) {
            checkActive()
            val dir = pending.removeFirst()
            if (dir != root) {
                parents(dir)
                checkEntry(dir)
            }
            Files.newDirectoryStream(dir).use { children ->
                for (child in children) {
                    checkActive()
                    current(child)
                    seen++
                    if (entries[child]?.type == ContentType.DIRECTORY) pending.add(child)
                }
            }
        }
        if (!allowMissing && seen != entries.size) changed()
    }

    private fun presentForRemoval(path: Path): Boolean {
        var current = root
        for (part in root.relativize(path)) {
            current = current.resolve(part)
            if (Files.notExists(current, NOFOLLOW_LINKS)) return false
            if (current != path) {
                if (entries[current]?.type != ContentType.DIRECTORY) changed()
                checkEntry(current)
            }
        }
        return true
    }

    fun remove(checkRoot: () -> Unit) {
        checkRoot()
        verify(allowMissing = true, checkActive = checkRoot)
        // 父目录总是在它的子项之前登记。逆序只删除经过逐项复核的条目。
        for (path in entries.keys.toList().asReversed()) {
            checkRoot()
            // 先前的清理可能在两次删除间被中断。缺失项不生成任何删除权限。
            if (!presentForRemoval(path)) continue
            checkEntry(path)
            Files.delete(path)
        }
        checkRoot()
        Files.delete(root)
        // 登记副本由 finishRecord 统一释放，清理失败时可从私有记录继续。
        if (journal == null) forget()
    }

    fun forget(checkActive: () -> Unit = {}) {
        for ((path, entry) in entries) {
            checkActive()
            if (entry.type == ContentType.FILE) requireNotNull(entry.proof).release(path)
        }
        checkActive()
        if (journal != null) Files.deleteIfExists(journal)
    }
}
