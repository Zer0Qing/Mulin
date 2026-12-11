package io.zer0.muse.workspace

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

class LocalWorkspaceSelectionTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun deletingAnExactSelectionKeepsTheTrimmedNamesakeAndRejectsAReplacement() = runBlocking {
        val root = temp.newFolder()
        val exact = root.resolve(" leading.txt").apply { writeText("selected") }
        val other = root.resolve("leading.txt").apply { writeText("other") }
        val fs = LocalWorkspaceFs(root)
        val selection = fs.list("").single { it.name.startsWith(" ") }
        val roundTrip = WorkspacePathParser.parse(WorkspacePathParser.format("docs", selection.relativePath), setOf("docs"))
        fs.delete(roundTrip.relative, selection.identity)
        assertFalse(exact.exists())
        assertEquals("other", other.readText())

        val beforeReplacement = fs.list("").single()
        Files.move(other.toPath(), root.resolve("renamed.txt").toPath())
        other.writeText("replacement")
        assertTrue(runCatching { fs.delete(beforeReplacement.relativePath, beforeReplacement.identity) }.isFailure)
        assertEquals("replacement", other.readText())
    }

    @Test
    fun localTraversalIgnoresLinksAndDeletingASelectedLinkOnlyUnlinksIt() = runBlocking {
        val root = temp.newFolder()
        val outside = temp.newFolder()
        val content = outside.resolve("keep.txt").apply { writeText("keep") }
        val nested = root.resolve("nested").apply { mkdir() }
        val link = createLink(root.resolve("shortcut").toPath(), outside.toPath())
        createLink(nested.resolve("shortcut").toPath(), outside.toPath())
        nested.resolve("real.txt").writeText("listed")
        val fs = LocalWorkspaceFs(root)

        assertEquals(listOf("nested/real.txt"), fs.walkFiles("", 5))
        val selected = fs.list("").single { it.name == "shortcut" }
        fs.delete(selected.relativePath, selected.identity)
        assertFalse(Files.isSymbolicLink(link))
        fs.delete("nested")
        assertEquals("keep", content.readText())
        assertTrue(runCatching { fs.delete("./") }.isFailure)
    }

    @Test
    fun previewReadsOnlyToTheLimitAndPropagatesSourceFailure() {
        val bytes = "abcd".byteInputStream()
        assertTrue(runCatching { readBoundedWorkspaceBytes(bytes, 3) {} }.exceptionOrNull() is WorkspacePreviewTooLarge)
        val io = IOException("source stopped")
        val broken = object : InputStream() {
            override fun read(): Int = throw io
        }
        assertEquals(io, runCatching { readBoundedWorkspaceBytes(broken, 8) {} }.exceptionOrNull())
    }

    private fun createLink(link: Path, target: Path): Path {
        try {
            Files.createSymbolicLink(link, target)
        } catch (error: IOException) {
            assumeNoException("Host cannot create symbolic links", error)
        } catch (error: UnsupportedOperationException) {
            assumeNoException("Host does not support symbolic links", error)
        }
        return link
    }
}
