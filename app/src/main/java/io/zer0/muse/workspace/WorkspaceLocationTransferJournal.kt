package io.zer0.muse.workspace

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.serialization.Serializable

internal class WorkspaceLocationTransferJournal(private val file: File) {
    @Serializable
    data class Record(
        val id: String,
        val toDownloads: Boolean,
        val target: String,
        val prepared: List<Entry>? = null,
    )

    @Serializable
    data class Entry(val name: String, val fileKey: String?, val directoryMarker: Boolean = false)

    fun read(): Record? {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        check(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        return AppJson.decodeFromString(Record.serializer(), file.readText()).also {
            check(UUID.fromString(it.id).toString() == it.id)
        }
    }

    fun begin(targetRoot: Path, toDownloads: Boolean, id: String): Path {
        check(read() == null)
        check(UUID.fromString(id).toString() == id)
        val record = Record(id, toDownloads, targetRoot.toString())
        write(record)
        return createStage(stagePath(targetRoot, record.id), record.id)
    }

    fun prepareToPublish(contents: Path, names: List<String>) {
        val record = requireNotNull(read())
        check(record.prepared == null)
        check(contents == stagePath(contents.fileSystem.getPath(record.target), record.id).resolve(CONTENTS))
        check(isOwnedStage(contents.parent, record.id))
        // Save each filesystem identity before any rename makes a file visible at the target.
        val prepared = names.map { name ->
            val path = child(contents, name)
            val key = fileKey(path)
            val directoryMarker = key == null && Files.isDirectory(path, NOFOLLOW_LINKS)
            if (directoryMarker) Files.createFile(path.resolve(directoryMarkerName(record.id)))
            if (key == null && Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                val anchors = contents.parent.resolve(ANCHORS)
                if (Files.notExists(anchors, NOFOLLOW_LINKS)) Files.createDirectory(anchors)
                check(workspaceLocationRoot(anchors) == anchors)
                runCatching { Files.createLink(child(anchors, name), path) }
                    .onFailure { Logger.w(TAG, "文件系统无法记录迁移副本的标识", it) }
            }
            Entry(name, key, directoryMarker)
        }
        write(record.copy(prepared = prepared))
    }

    fun recover(target: Path, committed: Boolean) {
        val record = read() ?: return
        val targetRoot = target.parent.toRealPath().resolve(target.fileName)
        check(targetRoot.toString() == record.target)
        if (Files.exists(targetRoot, NOFOLLOW_LINKS)) check(workspaceLocationRoot(targetRoot) == targetRoot)
        val stage = stagePath(targetRoot, record.id)
        val backup = targetRoot.resolveSibling(".muse-workspace-recovered-${record.id}")
        val prepared = record.prepared

        // Creation or cleanup can stop with only the empty container present.
        if (Files.isDirectory(stage, NOFOLLOW_LINKS) && isEmpty(stage)) Files.delete(stage)
        if (Files.notExists(stage, NOFOLLOW_LINKS)) {
            if (committed || prepared.isNullOrEmpty() || isOwnedStage(backup, record.id)) {
                Files.deleteIfExists(file.toPath())
                return
            }
            createStage(stage, record.id)
        }
        check(isOwnedStage(stage, record.id))
        val contents = stage.resolve(CONTENTS)
        val anchors = stage.resolve(ANCHORS)
        if (Files.notExists(contents, NOFOLLOW_LINKS)) Files.createDirectory(contents)
        check(workspaceLocationRoot(contents) == contents)
        if (Files.exists(anchors, NOFOLLOW_LINKS)) check(workspaceLocationRoot(anchors) == anchors)

        if (!committed && prepared != null) {
            for (entry in prepared) {
                val published = child(targetRoot, entry.name)
                val staged = child(contents, entry.name)
                // Without an identity match, the path may now belong to the file manager.
                if (Files.notExists(staged, NOFOLLOW_LINKS) &&
                    Files.exists(published, NOFOLLOW_LINKS) && !Files.isSymbolicLink(published) &&
                    matchesPublishedEntry(published, child(anchors, entry.name), entry, record.id)
                ) {
                    Files.move(published, staged)
                }
            }
        }
        prepared.orEmpty().filter { it.directoryMarker }.forEach { entry ->
            val parent = if (committed) targetRoot else contents
            val directory = child(parent, entry.name)
            if (hasDirectoryMarker(directory, record.id)) Files.deleteIfExists(directory.resolve(directoryMarkerName(record.id)))
        }

        val owner = stage.resolve(ownerName(record.id))
        val unexpected = Files.newDirectoryStream(stage).use { entries ->
            entries.any { it != contents && it != owner && it != anchors }
        }
        removeWorkspaceCopyTree(anchors)
        if ((prepared != null && !isEmpty(contents)) || unexpected) {
            // Published copies may have been edited while the process was gone.
            Files.move(stage, backup)
        } else {
            removeWorkspaceCopyTree(contents)
            Files.delete(owner)
            Files.delete(stage)
        }
        Files.deleteIfExists(file.toPath())
    }

    private fun write(record: Record) {
        AtomicFileStore.writeText(file, AppJson.encodeToString(Record.serializer(), record))
    }

    private fun stagePath(target: Path, id: String): Path = target.resolveSibling(".muse-workspace-copy-$id")

    private fun createStage(stage: Path, id: String): Path {
        Files.createDirectory(stage)
        Files.createFile(stage.resolve(ownerName(id)))
        return Files.createDirectory(stage.resolve(CONTENTS))
    }

    private fun isOwnedStage(stage: Path, id: String): Boolean {
        if (!Files.isDirectory(stage, NOFOLLOW_LINKS) || stage.toRealPath() != stage) return false
        val marker = stage.resolve(ownerName(id))
        return Files.isRegularFile(marker, NOFOLLOW_LINKS) && Files.size(marker) == 0L
    }

    private fun ownerName(id: String): String = "owner-$id"

    private fun fileKey(path: Path): String? =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()?.toString()

    private fun matchesPublishedEntry(published: Path, anchor: Path, entry: Entry, id: String): Boolean {
        if (entry.fileKey != null) return fileKey(published) == entry.fileKey
        if (entry.directoryMarker) return hasDirectoryMarker(published, id)
        return Files.isRegularFile(anchor, NOFOLLOW_LINKS) && Files.isSameFile(published, anchor)
    }

    private fun hasDirectoryMarker(path: Path, id: String): Boolean {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || path.toRealPath() != path) return false
        val marker = path.resolve(directoryMarkerName(id))
        return Files.isRegularFile(marker, NOFOLLOW_LINKS) && Files.size(marker) == 0L
    }

    private fun directoryMarkerName(id: String): String = ".muse-workspace-entry-$id"

    private fun child(directory: Path, name: String): Path {
        val path = directory.resolve(name)
        check(path.parent == directory && path.fileName.toString() == name && name != "." && name != "..")
        return path
    }

    private fun isEmpty(directory: Path): Boolean =
        Files.newDirectoryStream(directory).use { !it.iterator().hasNext() }

    private companion object {
        const val TAG = "WorkspaceLocation"
        const val CONTENTS = "contents"
        const val ANCHORS = "anchors"
    }
}
