package io.zer0.muse.data.plugin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files

class ToolPkgImageFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun readsBoundedContentFromPrivateVirtualPaths() {
        val root = temporary.newFolder("package")
        val config = root.resolve("config").apply { mkdir() }
        val image = byteArrayOf(1, 3, 5)
        config.resolve("image.png").writeBytes(image)
        val files = ToolPkgFiles(root)
        assertArrayEquals(image, files.readImageInput("/config/image.png") {})
        assertArrayEquals(image, files.readImageInput("config/image.png") {})

        for (path in listOf("/etc/image.png", "/config/../../image.png", "C:/private/image.png", "/config")) {
            assertThrows(RuntimeException::class.java) { files.readImageInput(path) {} }
        }
        RandomAccessFile(config.resolve("large.png"), "rw").use { it.setLength(ToolPkgData.MAX_BYTES + 1L) }
        assertThrows(IllegalArgumentException::class.java) { files.readImageInput("/config/large.png") {} }
    }

    @Test fun rejectsLinksInThePrivatePath() {
        val root = temporary.newFolder("package")
        val external = temporary.newFile("image.png").apply { writeBytes(byteArrayOf(1, 3, 5)) }
        val config = root.resolve("config").apply { mkdir() }
        try {
            Files.createSymbolicLink(config.resolve("linked.png").toPath(), external.toPath())
        } catch (error: IOException) {
            assumeNoException(error)
        } catch (error: UnsupportedOperationException) {
            assumeNoException(error)
        }
        val files = ToolPkgFiles(root)
        assertThrows(IllegalArgumentException::class.java) { files.readImageInput("/config/linked.png") {} }
    }
}
