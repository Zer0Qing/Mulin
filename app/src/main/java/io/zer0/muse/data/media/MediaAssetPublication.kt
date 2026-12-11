package io.zer0.muse.data.media

import java.io.File
import java.nio.file.Files
import java.util.UUID

/** A durable marker records ownership before an attempt can create private files. */
internal class MediaAssetPublication(private val mediaRoot: File, private val journal: File) {
    fun begin(assetId: String) {
        check(isAttemptId(assetId))
        Files.createDirectories(journal.toPath())
        Files.createFile(File(journal, assetId).toPath())
    }

    fun pending(): List<String> = journal.list()?.filter(::isAttemptId).orEmpty()

    fun settle(assetId: String, published: Boolean) {
        check(isAttemptId(assetId))
        if (!published) {
            for (relativePath in listOf(
                "images/$assetId.part", "images/$assetId.jpg", "images/$assetId.png",
                "images/$assetId.webp", "images/$assetId.gif", "videos/$assetId.part",
                "videos/$assetId.mp4", "thumbs/$assetId.part", "thumbs/$assetId.jpg",
            )) {
                Files.deleteIfExists(File(mediaRoot, relativePath).toPath())
            }
        }
        Files.deleteIfExists(File(journal, assetId).toPath())
    }

    private fun isAttemptId(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
}
