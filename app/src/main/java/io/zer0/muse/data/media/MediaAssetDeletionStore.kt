package io.zer0.muse.data.media

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal class MediaAssetDeletionStore(private val mediaRoot: File, private val pendingRoot: File) {
    @Serializable
    data class Record(val assetId: String, val relativeFiles: List<String>)

    data class Deletion(val directory: Path, val record: Record)

    fun prepare(assetId: String, paths: List<String>): Deletion? {
        val base = mediaRoot.absoluteFile.toPath().normalize()
        val candidates = paths.filter(String::isNotBlank).map { File(it).absoluteFile.toPath().normalize() }
            .filter { it != base && it.startsWith(base) }.distinct()
        if (candidates.isEmpty() || Files.notExists(base, NOFOLLOW_LINKS)) return null
        val root = checkedRoot(base)
        val selected = candidates.map(base::relativize).map(Path::toString).filter { relative ->
            val file = resolve(root, relative)
            if (Files.notExists(file, NOFOLLOW_LINKS)) return@filter false
            checkOwnedFile(file)
            true
        }
        if (selected.isEmpty()) return null
        val pending = Files.createDirectories(pendingRoot.toPath())
        val directory = Files.createDirectory(checkedRoot(pending).resolve(directoryName(assetId)))
        val record = Record(assetId, selected)
        AtomicFileStore.writeText(directory.resolve(RECORD).toFile(), AppJson.encodeToString(Record.serializer(), record))
        return Deletion(directory, record)
    }

    fun isPending(assetId: String): Boolean = !Files.notExists(pendingRoot.toPath().resolve(directoryName(assetId)), NOFOLLOW_LINKS)

    fun stage(deletion: Deletion) {
        val root = checkedRoot(mediaRoot.toPath())
        deletion.record.relativeFiles.forEachIndexed { index, relative ->
            val original = resolve(root, relative)
            checkOwnedFile(original)
            val staged = stagedFile(deletion, index)
            check(Files.notExists(staged, NOFOLLOW_LINKS))
            Files.move(original, staged, ATOMIC_MOVE)
        }
    }

    suspend fun finish(deletion: Deletion, restore: Boolean) {
        deletion.record.relativeFiles.forEachIndexed { index, relative ->
            val staged = stagedFile(deletion, index)
            if (Files.notExists(staged, NOFOLLOW_LINKS)) return@forEachIndexed
            checkOwnedFile(staged)
            if (restore) {
                val original = resolve(checkedRoot(mediaRoot.toPath()), relative)
                check(Files.notExists(original, NOFOLLOW_LINKS))
                check(checkedRoot(original.parent) == original.parent)
                Files.move(staged, original, ATOMIC_MOVE)
            } else {
                Files.delete(staged)
            }
        }
        removeSettledJournal(deletion.directory)
    }

    // Some filesystems briefly keep a just-moved entry open. Retry only final
    // metadata cleanup, never an asset move or a database delete.
    private suspend fun removeSettledJournal(directory: Path) {
        val manifest = directory.resolve(RECORD)
        for (attempt in 0..3) {
            if (Files.notExists(directory, NOFOLLOW_LINKS)) return
            try {
                check(checkedRoot(directory) == directory)
                check(Files.newDirectoryStream(directory).use { entries -> entries.all { it == manifest } })
                Files.deleteIfExists(manifest)
                Files.deleteIfExists(directory)
                if (Files.notExists(directory, NOFOLLOW_LINKS)) return
                throw IOException("Deletion journal still in use")
            } catch (failure: IOException) {
                if (attempt == 3) throw failure
                delay(20L shl attempt)
            }
        }
    }

    fun originalPaths(deletion: Deletion): List<String> {
        val root = mediaRoot.absoluteFile.toPath().normalize()
        return deletion.record.relativeFiles.map { resolve(root, it).toString() }
    }

    suspend fun recover(shouldRestore: suspend (Deletion) -> Boolean) {
        val pending = pendingRoot.toPath()
        if (Files.notExists(pending, NOFOLLOW_LINKS)) return
        val root = checkedRoot(pending)
        val directories = Files.newDirectoryStream(root, "$PREFIX*").use { it.toList() }
        for (directory in directories) {
            try {
                if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || directory.toRealPath() != directory) continue
                val manifest = directory.resolve(RECORD)
                if (Files.notExists(manifest, NOFOLLOW_LINKS)) {
                    if (Files.newDirectoryStream(directory).use { !it.iterator().hasNext() }) removeSettledJournal(directory)
                    continue
                }
                checkOwnedFile(manifest)
                val record = AppJson.decodeFromString(Record.serializer(), manifest.toFile().readText())
                check(record.assetId.isNotBlank() && record.relativeFiles.size in 1..2)
                check(directory.fileName.toString() == directoryName(record.assetId))
                val deletion = Deletion(directory, record)
                finish(deletion, shouldRestore(deletion))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "作品删除暂存等待恢复", error)
            }
        }
    }

    private fun resolve(root: Path, relative: String): Path {
        val relativePath = root.fileSystem.getPath(relative)
        check(!relativePath.isAbsolute)
        val file = root.resolve(relativePath)
        check(file != root && file.startsWith(root) && file.normalize() == file)
        return file
    }

    private fun checkedRoot(directory: Path): Path {
        check(Files.isDirectory(directory, NOFOLLOW_LINKS))
        return directory.toRealPath()
    }

    private fun checkOwnedFile(file: Path) {
        check(Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file)
    }

    private fun stagedFile(deletion: Deletion, index: Int): Path = deletion.directory.resolve("media-$index")

    private fun directoryName(assetId: String): String = PREFIX + Hashing.sha256Hex(assetId.encodeToByteArray())

    private companion object {
        const val TAG = "MediaAssetDeletion"
        const val PREFIX = "delete-"
        const val RECORD = "asset.json"
    }
}
