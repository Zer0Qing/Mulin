package io.zer0.muse.data.plugin

import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

internal data class ToolPkgTerminalOutput(val text: String, val exitCode: Int = 0)

internal data class ToolPkgTerminalCommand(
    val verb: Verb,
    val display: String,
    val file: String = "",
    val text: String = "",
) {
    enum class Verb { HELP, PWD, CLEAR, LS, WRITE, CAT, WC, SORT, GREP, COLLECT }

    companion object {
        const val MAX_LINE = 240
        private val fileName = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,47}")

        fun parse(raw: String): ToolPkgTerminalCommand {
            if (raw.length !in 1..MAX_LINE || raw.any(::unsafeTextChar)) {
                ToolPkgTerminal.deny(ToolPkgTerminalDenial.INVALID)
            }
            val parts = raw.split(' ', limit = 3)
            val verb = Verb.entries.find { it.name.lowercase() == parts[0] }
                ?: ToolPkgTerminal.deny(ToolPkgTerminalDenial.UNSUPPORTED)
            val count = when (verb) {
                Verb.HELP, Verb.PWD, Verb.CLEAR, Verb.LS -> 1
                Verb.CAT, Verb.WC, Verb.SORT, Verb.COLLECT -> 2
                Verb.WRITE, Verb.GREP -> 3
            }
            if (parts.size != count || (count > 1 && !fileName.matches(parts[1]))) {
                ToolPkgTerminal.deny(ToolPkgTerminalDenial.INVALID)
            }
            return ToolPkgTerminalCommand(verb, raw, parts.getOrElse(1) { "" }, parts.getOrElse(2) { "" })
        }

        fun unsafeTextChar(c: Char) = c.isISOControl() || Character.getType(c) in setOf(
            Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
        )
    }
}

/** File names are interpreted only inside a disposable, flat workspace. */
internal class ToolPkgTerminalWorkspace(private val root: Path) {
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private var directory: Path? = null

    suspend fun prepare(authorized: () -> Unit) = io(authorized) { Unit }

    suspend fun run(command: ToolPkgTerminalCommand, authorized: () -> Unit): ToolPkgTerminalOutput = io(authorized) { dir ->
        val file = dir.resolve(command.file)
        when (command.verb) {
            ToolPkgTerminalCommand.Verb.HELP -> ToolPkgTerminalOutput("help pwd clear ls write cat wc sort grep collect")
            ToolPkgTerminalCommand.Verb.PWD -> ToolPkgTerminalOutput("/")
            ToolPkgTerminalCommand.Verb.CLEAR -> ToolPkgTerminalOutput("")
            ToolPkgTerminalCommand.Verb.LS -> ToolPkgTerminalOutput(entries(dir).joinToString("\n"))
            ToolPkgTerminalCommand.Verb.WRITE -> write(dir, file, command.text + "\n", authorized)
            ToolPkgTerminalCommand.Verb.CAT -> withText(file) { ToolPkgTerminalOutput(it) }
            ToolPkgTerminalCommand.Verb.WC -> withText(file) { text ->
                val lines = text.count { it == '\n' }
                val words = text.split(WHITESPACE).count { it.isNotEmpty() }
                ToolPkgTerminalOutput("$lines $words ${text.encodeToByteArray().size}")
            }
            ToolPkgTerminalCommand.Verb.SORT -> withText(file) { text ->
                ToolPkgTerminalOutput(text.removeSuffix("\n").split('\n').sorted().joinToString("\n", postfix = "\n"))
            }
            ToolPkgTerminalCommand.Verb.GREP -> withText(file) { text ->
                val matches = text.removeSuffix("\n").split('\n').filter { command.text in it }
                ToolPkgTerminalOutput(matches.joinToString("\n"), if (matches.isEmpty()) 1 else 0)
            }
            ToolPkgTerminalCommand.Verb.COLLECT -> error("Interactive job requires input")
        }
    }

    suspend fun save(command: ToolPkgTerminalCommand, text: String, authorized: () -> Unit): ToolPkgTerminalOutput =
        io(authorized) { dir -> write(dir, dir.resolve(command.file), text, authorized) }

    private suspend fun <T> io(authorized: () -> Unit, action: (Path) -> T): T = withContext(Dispatchers.IO) {
        val jobContext = coroutineContext
        synchronized(lock) {
            jobContext.ensureActive()
            authorized()
            ensureOpen()
            try {
                val dir = directory ?: openDirectory().also { directory = it }
                action(dir)
            } catch (error: IOException) {
                Logger.w(TAG, "Workspace operation unavailable (${error.javaClass.simpleName})")
                ToolPkgTerminal.deny(ToolPkgTerminalDenial.NOT_READY)
            }
        }
    }

    private fun entries(dir: Path): List<String> = Files.newDirectoryStream(dir).use { list ->
        list.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.map { it.fileName.toString() }.sorted()
    }

    private fun withText(file: Path, action: (String) -> ToolPkgTerminalOutput): ToolPkgTerminalOutput {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return ToolPkgTerminalOutput("File not found", 1)
        return Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
            val bytes = ByteArray(MAX_BYTES + 1)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            if (size > MAX_BYTES) {
                ToolPkgTerminalOutput("Workspace file limit reached", 2)
            } else {
                action(bytes.decodeToString(endIndex = size))
            }
        }
    }

    private fun write(dir: Path, file: Path, text: String, authorized: () -> Unit): ToolPkgTerminalOutput {
        val bytes = text.encodeToByteArray()
        if (bytes.size > MAX_BYTES || !Files.exists(file, NOFOLLOW_LINKS) && entries(dir).size >= MAX_FILES) {
            return ToolPkgTerminalOutput("Workspace limit reached", 2)
        }
        val staging = Files.createTempFile(dir, ".pending-", "")
        try {
            Files.write(staging, bytes)
            ensureOpen()
            authorized()
            Files.move(staging, file, REPLACE_EXISTING, ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(staging)
        }
        return ToolPkgTerminalOutput("")
    }

    private fun ensureOpen() {
        if (closed.get()) ToolPkgTerminal.deny(ToolPkgTerminalDenial.MISSING)
    }

    private fun openDirectory(): Path = synchronized(initializedRoots) {
        if (root !in initializedRoots) {
            // Recover private scratch volumes left behind by process termination.
            Files.newDirectoryStream(root, "toolpkg-terminal-*").use { paths ->
                paths.filter { ownedName.matches(it.fileName.toString()) && Files.isDirectory(it, NOFOLLOW_LINKS) }
                    .forEach(::purge)
            }
            initializedRoots.add(root)
        }
        Files.createTempDirectory(root, "toolpkg-terminal-")
    }

    private fun purge(dir: Path) {
        Files.newDirectoryStream(dir).use { paths -> paths.forEach { Files.deleteIfExists(it) } }
        Files.deleteIfExists(dir)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cleanup.launch {
            synchronized(lock) {
                val dir = directory ?: return@synchronized
                try {
                    purge(dir)
                    directory = null
                } catch (error: IOException) {
                    Logger.w(TAG, "Cache workspace cleanup unavailable (${error.javaClass.simpleName})")
                }
            }
        }
    }

    companion object {
        const val MAX_BYTES = 8 * 1024
        private const val MAX_FILES = 8
        private const val TAG = "ToolPkgTerminal"
        private val WHITESPACE = Regex("\\s+")
        private val ownedName = Regex("toolpkg-terminal-[0-9]+")
        private val initializedRoots = mutableSetOf<Path>()
        private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)
    }
}
