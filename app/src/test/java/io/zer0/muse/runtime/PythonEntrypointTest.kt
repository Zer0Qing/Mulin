package io.zer0.muse.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

class PythonEntrypointTest {
    @get:Rule val temporary = TemporaryFolder()

    private val root get() = temporary.root.toPath()
    private val bin get() = root.resolve("usr/bin")
    private val entry get() = bin.resolve("python3")

    @Test
    fun `relative python link resolves to the versioned executable`() {
        Files.createDirectories(bin)
        Files.createFile(bin.resolve("python3.12"))
        link(entry, Path.of("python3.12"))
        assertTrue(PythonRuntime.hasPythonEntrypoint(temporary.root))
    }

    @Test
    fun `absolute python link resolves through guest merged usr`() {
        Files.createDirectories(bin)
        Files.createFile(bin.resolve("python3.12"))
        link(root.resolve("bin"), Path.of("usr/bin"))
        link(entry, Path.of("/bin/python3.12"))
        assertTrue(PythonRuntime.hasPythonEntrypoint(temporary.root))
    }

    @Test
    fun `missing broken and cyclic python entries are unavailable`() {
        Files.createDirectories(bin)
        assertFalse(PythonRuntime.hasPythonEntrypoint(temporary.root))
        link(entry, Path.of("does-not-exist"))
        assertFalse(PythonRuntime.hasPythonEntrypoint(temporary.root))
        Files.delete(entry)
        link(entry, Path.of("python3"))
        assertFalse(PythonRuntime.hasPythonEntrypoint(temporary.root))
    }

    private fun link(path: Path, target: Path) {
        try {
            Files.createSymbolicLink(path, target)
        } catch (error: IOException) {
            assumeNoException("Symbolic link creation is unavailable on this host", error)
        }
    }
}
