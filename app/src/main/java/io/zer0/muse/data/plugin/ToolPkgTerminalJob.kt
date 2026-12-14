package io.zer0.muse.data.plugin

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal class ToolPkgTerminalJob(
    val command: ToolPkgTerminalCommand,
    val deadline: Long,
    val invocation: String?,
) {
    val id = UUID.randomUUID().toString()
    val stopped = AtomicBoolean(false)
    var stepping = false
    var exitCode: Int? = null
        private set
    val running get() = exitCode == null
    val interactive get() = command.verb == ToolPkgTerminalCommand.Verb.COLLECT
    private var sentStart = false
    private var offset = 0
    private var chunkIndex = 0
    private val output = StringBuilder()
    private val lines = StringBuilder()
    val lineData: String get() = lines.toString()

    fun addLine(line: String): Boolean {
        val nextSize = lines.toString().encodeToByteArray().size + line.encodeToByteArray().size + 1
        if (nextSize > ToolPkgTerminalWorkspace.MAX_BYTES) return false
        lines.append(line).append('\n')
        output.append(line).append('\n')
        return true
    }

    fun complete(result: ToolPkgTerminalOutput) {
        if (!running) return
        exitCode = result.exitCode
        output.append(result.text)
        lines.clear()
    }

    fun stop(code: Int) {
        if (!running) return
        stopped.set(true)
        exitCode = code
        lines.clear()
    }

    fun next(sessionId: String, show: (String) -> Unit) = when {
        !sentStart -> event(sessionId, "start").also { sentStart = true }
        offset < output.length -> {
            var end = minOf(offset + CHUNK_CHARS, output.length)
            if (end < output.length && output[end - 1].isHighSurrogate()) end--
            val chunk = output.substring(offset, end)
            offset = end
            show(chunk)
            buildJsonObject {
                put("type", "chunk")
                put("sessionId", sessionId)
                put("command", command.display)
                put("chunk", chunk)
                put("chunkIndex", chunkIndex++)
                put("receivedChars", offset)
            }
        }
        !running -> buildJsonObject {
            put("type", "done")
            put("value", result(sessionId))
        }
        interactive -> event(sessionId, "waiting")
        else -> null // The approved batch operation runs on the first pull after the start event.
    }

    private fun event(sessionId: String, type: String) = buildJsonObject {
        put("type", type)
        put("sessionId", sessionId)
        put("command", command.display)
    }

    private fun result(sessionId: String) = buildJsonObject {
        put("command", command.display)
        put("output", output.toString())
        put("exitCode", requireNotNull(exitCode))
        put("sessionId", sessionId)
        put("sessionAlive", true)
        put("timedOut", exitCode == TIMED_OUT)
    }

    companion object {
        const val TIMED_OUT = 124
        const val CANCELLED = 130
        private const val CHUNK_CHARS = 256
    }
}
