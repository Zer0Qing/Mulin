package io.zer0.muse.workspace

import io.zer0.common.Logger
import java.nio.channels.Channels
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal fun copyLocalWorkspaceDirectory(
    source: Path,
    target: Path,
    stages: LocalWorkspaceStages? = null,
    mountRoot: Path? = null,
    checkActive: () -> Unit,
) {
    val parent = target.toAbsolutePath().normalize().parent ?: throw WorkspaceIoException("目标缺少上级目录")
    requireCopyParent(parent)
    val sourceRoot = source.toRealPath()
    if (parent.startsWith(sourceRoot)) throw WorkspaceIoException("不能把目录复制到自身的子目录")
    val registered = stages?.begin(requireNotNull(mountRoot), parent, LocalWorkspaceStages.ContentType.DIRECTORY)
    val stage = registered?.directory ?: Files.createTempDirectory(parent, ".muse-copy-")
    val type = LocalWorkspaceStages.ContentType.DIRECTORY
    val stagedRoot = registered?.content ?: Files.createDirectory(stage.resolve(LocalWorkspaceStages.CONTENT))
    val manifest by lazy {
        if (registered != null) requireNotNull(stages).inventory(registered)
        else WorkspaceCopyManifest(stagedRoot, privateCopyVault())
    }
    val proof = if (registered == null) LocalWorkspaceStages.ContentProof.capture(stagedRoot, type)
        else requireNotNull(registered.proof)
    fun verifyStage() {
        requireCopyParent(stage)
        if (stages != null && registered != null) stages.requireOwnedContent(registered)
        else if (!proof.matches(stagedRoot, type)) throw WorkspaceIoException("暂存目录已变化")
    }
    fun checkCopy() {
        checkActive()
        verifyStage()
    }
    try {
        Files.walkFileTree(
            sourceRoot,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    checkCopy()
                    if (stages?.isActive(dir) == true) {
                        if (dir == sourceRoot) throw WorkspaceIoException("暂存目录仍在使用，请稍后重试")
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    if (dir.toRealPath() != dir) throw WorkspaceIoException("源目录已变化，请重新复制")
                    if (dir != sourceRoot) manifest.directory(stagedRoot.resolve(sourceRoot.relativize(dir)))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    checkCopy()
                    val stagedFile = stagedRoot.resolve(sourceRoot.relativize(file))
                    when {
                        attrs.isSymbolicLink -> copyDirectoryLink(sourceRoot, stagedRoot, file, stagedFile, manifest)
                        attrs.isRegularFile -> copyDirectoryFile(sourceRoot, file, stagedFile, manifest, ::checkCopy)
                        else -> throw WorkspaceIoException("目录包含无法复制的文件类型：${file.fileName}")
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        checkCopy()
        manifest.verify(checkActive = ::checkCopy)
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) throw java.nio.file.FileAlreadyExistsException(target.toString())
        checkCopy()
        // 同一存储卷内通过重命名发布，目标已存在时沿用默认的拒绝行为。
        Files.move(stagedRoot, parent.resolve(target.fileName))
        if (registered == null) {
            runCatching { manifest.forget() }
                .onFailure { Logger.w("LocalWorkspaceFs", "已发布，暂存凭据待清理：${it.javaClass.simpleName}") }
        }
    } finally {
        if (stages != null && registered != null) {
            stages.complete(registered)
        } else {
            runCatching {
                if (!Files.notExists(stagedRoot, LinkOption.NOFOLLOW_LINKS)) {
                    verifyStage()
                    manifest.remove(::verifyStage)
                }
                Files.delete(stage)
            }
                .onFailure { Logger.w("LocalWorkspaceFs", "无法清理未完成的目录复制：${it.javaClass.simpleName}") }
        }
    }
}

private fun copyDirectoryLink(source: Path, stage: Path, file: Path, stagedFile: Path, manifest: WorkspaceCopyManifest) {
    val originalTarget = file.parent.resolve(Files.readSymbolicLink(file))
    val actualTarget = originalTarget.toRealPath()
    if (!actualTarget.startsWith(source)) {
        throw WorkspaceIoException("目录中的链接指向复制范围之外：${file.fileName}")
    }
    // 使用副本内的相对路径，移动原目录后链接仍指向这份副本。
    val copiedTarget = stage.resolve(source.relativize(actualTarget))
    val relativeTarget = stagedFile.parent.relativize(copiedTarget)
    val link = if (relativeTarget.toString().isEmpty()) stage.fileSystem.getPath(".") else relativeTarget
    manifest.link(stagedFile, link)
}

private fun copyDirectoryFile(source: Path, file: Path, stagedFile: Path, manifest: WorkspaceCopyManifest, checkActive: () -> Unit) {
    if (!file.toRealPath().startsWith(source)) throw WorkspaceIoException("源文件已变化，请重新复制")
    Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
        manifest.file(stagedFile) { output ->
            copyWorkspaceStream(input, Channels.newOutputStream(output), Long.MAX_VALUE) {
                checkActive()
                manifest.current(stagedFile)
            }
        }
    }
}
