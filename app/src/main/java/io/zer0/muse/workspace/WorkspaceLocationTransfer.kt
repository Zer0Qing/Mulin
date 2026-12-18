package io.zer0.muse.workspace

import io.zer0.common.Logger
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

internal const val PRIVATE_WORKSPACE_SKILLS = "skills"

/** Prepare the complete copy before publishing anything into either workspace. */
internal fun transferWorkspaceLocation(
    source: Path,
    target: Path,
    toDownloads: Boolean,
    id: String,
    journal: WorkspaceLocationTransferJournal,
    saveLocation: (List<String>) -> Unit,
): Int {
    val sourceRoot = workspaceLocationRoot(source)
    val targetRoot = workspaceLocationRoot(target)
    if (targetRoot.startsWith(sourceRoot) || sourceRoot.startsWith(targetRoot)) {
        throw WorkspaceIoException("源目录和目标目录必须是不同的独立目录")
    }
    val keepSkillsAtSource = toDownloads
    val sources = workspaceLocationEntries(sourceRoot, keepSkillsAtSource)
    if (workspaceLocationEntries(targetRoot, keepSkills = !toDownloads).isNotEmpty()) {
        throw WorkspaceIoException("目标目录已有文件。请先移走目标目录中的文件，再重试")
    }
    if (!toDownloads && sources.any { it.fileName.toString() == PRIVATE_WORKSPACE_SKILLS }) {
        throw WorkspaceIoException("目标目录的 skills 文件夹用于已安装技能。请先重命名待迁移的同名文件夹")
    }

    val stage = journal.begin(targetRoot, toDownloads, id)
    var committed = false
    try {
        val files = sources.sumOf { copyWorkspaceLocationEntry(it, stage.resolve(it.fileName)) }
        // Check again before publishing because the target is accessible from a file manager.
        if (workspaceLocationEntries(targetRoot, keepSkills = !toDownloads).isNotEmpty()) {
            throw WorkspaceIoException("目标目录已有文件。请先移走目标目录中的文件，再重试")
        }
        val names = sources.map { it.fileName.toString() }
        journal.prepareToPublish(stage, names)
        for (name in names) {
            Files.move(stage.resolve(name), targetRoot.resolve(name))
        }
        saveLocation(names)
        committed = true
        return files
    } finally {
        runCatching { journal.recover(targetRoot, committed) }
            .onFailure { Logger.w("WorkspaceLocation", "工作区迁移暂存等待下次恢复", it) }
    }
}

internal fun workspaceLocationRoot(path: Path): Path {
    if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw WorkspaceIoException("无法打开工作区目录：$path")
    return path.toRealPath()
}

internal fun workspaceLocationEntries(root: Path, keepSkills: Boolean): List<Path> = Files.newDirectoryStream(root).use { paths ->
    paths.filterNot { keepSkills && it.fileName.toString() == PRIVATE_WORKSPACE_SKILLS }
}

private fun copyWorkspaceLocationEntry(source: Path, destination: Path): Int {
    var count = 0
    Files.walkFileTree(
        source,
        object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir.toRealPath() != dir) throw WorkspaceIoException("源目录已变化，请重试")
                Files.createDirectory(destination.resolve(source.relativize(dir)))
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile || file.toRealPath() != file) {
                    throw WorkspaceIoException("工作区包含链接或无法迁移的文件：${file.fileName}")
                }
                val copied = destination.resolve(source.relativize(file))
                Files.copy(file, copied, NOFOLLOW_LINKS)
                val staged = Files.readAttributes(copied, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                val current = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!staged.isRegularFile || staged.size() != attrs.size() || !current.isRegularFile ||
                    current.size() != attrs.size() || current.lastModifiedTime() != attrs.lastModifiedTime() ||
                    current.fileKey() != attrs.fileKey()
                ) {
                    throw WorkspaceIoException("复制期间源文件发生变化：${file.fileName}。请重试")
                }
                FileChannel.open(copied, WRITE, NOFOLLOW_LINKS).use { it.force(true) }
                count++
                return FileVisitResult.CONTINUE
            }
        },
    )
    return count
}
