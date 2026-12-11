package io.zer0.muse.data.media

import java.io.File
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaAssetPublicationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun recoveryDiscardsUncommittedImageAndVideoButKeepsRegisteredAsset() {
        val root = temporary.newFolder("media")
        val journal = temporary.newFolder("journal")
        val interruptedVideo = UUID.randomUUID().toString()
        val interruptedImage = UUID.randomUUID().toString()
        val committed = UUID.randomUUID().toString()
        val firstProcess = MediaAssetPublication(root, journal)
        listOf(interruptedImage, interruptedVideo, committed).forEach(firstProcess::begin)
        val partialImage = artifact(root, "images/$interruptedImage.part")
        val video = artifact(root, "videos/$interruptedVideo.mp4")
        val thumbnail = artifact(root, "thumbs/$interruptedVideo.jpg")
        val savedImage = artifact(root, "images/$committed.png")

        val reopened = MediaAssetPublication(root, journal)
        reopened.pending().forEach { reopened.settle(it, published = it == committed) }

        assertFalse(partialImage.exists())
        assertFalse(video.exists())
        assertFalse(thumbnail.exists())
        assertTrue(savedImage.isFile)
        assertTrue(reopened.pending().isEmpty())
    }

    private fun artifact(root: File, path: String): File = File(root, path).apply {
        parentFile?.mkdirs()
        writeText("fixture")
    }
}
