package io.zer0.muse.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.workspace.LocalWorkspaceFs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.zip.GZIPOutputStream

/** Run on Android even when the workstation has no permission to create symbolic links. */
@RunWith(AndroidJUnit4::class)
class RuntimeLinksDeviceTest {
    private lateinit var root: Path

    @Before
    fun prepare() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        root = Files.createTempDirectory(cache.toPath(), "mulin-links-")
    }

    @After
    fun clean() {
        // Walk without following the links, including the deliberate cycle.
        if (::root.isInitialized) {
            Files.walk(root).use { entries ->
                entries.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    private fun guestBin() = Files.createDirectories(root.resolve("usr/bin"))

    @Test
    fun relativePythonLink() {
        val bin = guestBin()
        Files.createFile(bin.resolve("python3.12"))
        Files.createSymbolicLink(bin.resolve("python3"), Paths.get("python3.12"))
        assertTrue(PythonRuntime.hasPythonEntrypoint(root.toFile()))
    }

    @Test
    fun absolutePythonLinkUsesGuestRoot() {
        val bin = guestBin()
        Files.createFile(bin.resolve("python3.12"))
        Files.createSymbolicLink(root.resolve("bin"), Paths.get("usr/bin"))
        Files.createSymbolicLink(bin.resolve("python3"), Paths.get("/bin/python3.12"))
        assertTrue(PythonRuntime.hasPythonEntrypoint(root.toFile()))
    }

    @Test
    fun missingBrokenAndCyclicPythonLinks() {
        val entry = guestBin().resolve("python3")
        assertFalse(PythonRuntime.hasPythonEntrypoint(root.toFile()))
        Files.createSymbolicLink(entry, Paths.get("missing"))
        assertFalse(PythonRuntime.hasPythonEntrypoint(root.toFile()))
        Files.delete(entry)
        Files.createSymbolicLink(entry, Paths.get("python3"))
        assertFalse(PythonRuntime.hasPythonEntrypoint(root.toFile()))
    }

    @Test
    fun unpackingKeepsRelativeLink() {
        val archive = root.resolve("fixture.tar.gz").toFile()
        GZIPOutputStream(archive.outputStream()).use { tar ->
            // A single POSIX symlink entry followed by two zero blocks.
            val header = ByteArray(512)
            fun field(index: Int, value: String) = value.toByteArray(Charsets.US_ASCII).copyInto(header, index)
            field(0, "bin/sh")
            field(100, "0000777")
            field(124, "00000000000")
            field(148, "        ")
            field(156, "2dash")
            field(257, "ustar")
            field(263, "00")
            val checksum = header.sumOf { it.toInt() and 255 }.toString(8).padStart(6, '0')
            field(148, "$checksum\u0000 ")
            tar.write(header)
            tar.write(ByteArray(1024))
        }
        val folder = root.resolve("out")
        Files.createDirectories(folder.resolve("bin"))
        TarGzExtractor.extract(archive, folder.toFile())
        val link = folder.resolve("bin/sh")
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("dash", Files.readSymbolicLink(link).toString())
    }

    @Test
    fun workspaceTraversalDoesNotFollowExternalTargets() = runBlocking {
        val work = Files.createDirectory(root.resolve("workspace"))
        val other = Files.createDirectory(root.resolve("outside"))
        val keep = File(other.toFile(), "keep.txt").apply { writeText("untouched") }
        val nested = Files.createDirectory(work.resolve("nested"))
        val shortcut = Files.createSymbolicLink(work.resolve("shortcut"), other)
        Files.createSymbolicLink(nested.resolve("external"), other)
        nested.resolve("real.txt").toFile().writeText("listed")
        val fs = LocalWorkspaceFs(work.toFile())
        assertEquals(listOf("nested/real.txt"), fs.walkFiles("", 5))
        val selected = fs.list("").single { it.name == "shortcut" }
        fs.delete(selected.relativePath, selected.identity)
        assertFalse(Files.isSymbolicLink(shortcut))
        fs.delete("nested")
        assertEquals("untouched", keep.readText())
        assertTrue(runCatching { fs.delete("./") }.isFailure)
    }

    @Test
    fun copyingALinkedFolderKeepsTheLinkInsideItsCopy() = runBlocking {
        val source = Files.createDirectory(root.resolve("source"))
        val original = source.resolve("data.txt").toFile().apply { writeText("original") }
        Files.createSymbolicLink(source.resolve("shortcut"), original.toPath())
        LocalWorkspaceFs(root.toFile()).copy("source", "copy")
        original.writeText("edited")
        val link = root.resolve("copy/shortcut")
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("original", link.toFile().readText())
    }
}
