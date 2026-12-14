package io.zer0.muse.terminal

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import io.zer0.common.Logger
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal enum class TerminalWriteResult {
    NOT_WRITTEN,
    WRITTEN,
    UNCONFIRMED,
}

internal interface TerminalTransport {
    fun read(buffer: ByteArray, active: () -> Boolean): Int
    fun write(buffer: ByteArray, active: () -> Boolean): TerminalWriteResult
    fun waitFor(): Int
    fun stop()
    fun close()
    fun interrupt(): Boolean = false
    fun resize(rows: Int, cols: Int) = Unit
}

internal class PtyTerminalTransport private constructor(
    private val pid: Int,
    private val master: ParcelFileDescriptor,
) : TerminalTransport {
    private val exited = AtomicBoolean(false)

    override fun read(buffer: ByteArray, active: () -> Boolean): Int {
        while (true) {
            try {
                return Os.read(master.fileDescriptor, buffer, 0, buffer.size)
            } catch (error: ErrnoException) {
                when (error.errno) {
                    OsConstants.EIO -> return -1
                    OsConstants.EINTR -> continue
                    OsConstants.EAGAIN -> if (!active()) return -1
                    else -> throw error
                }
            }
            poll(OsConstants.POLLIN)
        }
    }

    override fun write(buffer: ByteArray, active: () -> Boolean): TerminalWriteResult =
        writePtyInput(buffer.size, active, { poll(OsConstants.POLLOUT) }) { offset, count ->
            Os.write(master.fileDescriptor, buffer, offset, count)
        }

    private fun poll(events: Int) {
        val descriptor = StructPollfd().apply {
            fd = master.fileDescriptor
            this.events = events.toShort()
        }
        Os.poll(arrayOf(descriptor), 100)
    }

    override fun waitFor(): Int = try {
        Pty.waitFor(pid)
    } finally {
        exited.set(true)
    }

    override fun stop() {
        signal(pid, OsConstants.SIGKILL)
    }

    override fun interrupt(): Boolean = signal(-pid, OsConstants.SIGINT)

    private fun signal(target: Int, signal: Int): Boolean {
        if (exited.get()) return false
        return runCatching { Os.kill(target, signal) }
            .onFailure { Logger.w("TerminalSession", "终端进程信号发送失败", it) }
            .isSuccess
    }

    override fun close() = master.close()

    override fun resize(rows: Int, cols: Int) = Pty.setWindowSize(master.fd, rows, cols)

    companion object {
        fun start(shell: String, workDir: File, extraPath: String, preloadLib: String): PtyTerminalTransport? {
            val pid = IntArray(1)
            val fd = Pty.createSubprocess(shell, workDir.absolutePath, pid, extraPath, preloadLib)
            if (fd < 0) return null
            val master = ParcelFileDescriptor.adoptFd(fd)
            return try {
                val flags = Os.fcntlInt(master.fileDescriptor, OsConstants.F_GETFL, 0)
                Os.fcntlInt(master.fileDescriptor, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
                PtyTerminalTransport(pid[0], master)
            } catch (error: Exception) {
                Logger.w("TerminalSession", "无法配置 PTY，改用管道", error)
                runCatching { Os.kill(pid[0], OsConstants.SIGKILL) }
                    .onFailure { Logger.w("TerminalSession", "无法结束未配置的 PTY", it) }
                master.close()
                Pty.waitFor(pid[0])
                null
            }
        }
    }
}

internal fun writePtyInput(
    size: Int,
    active: () -> Boolean,
    waitForWritable: () -> Unit,
    write: (offset: Int, count: Int) -> Int,
): TerminalWriteResult {
    var written = 0
    try {
        while (written < size && active()) {
            try {
                val count = write(written, size - written)
                if (count == 0) break
                written += count
            } catch (error: ErrnoException) {
                when (error.errno) {
                    OsConstants.EINTR -> continue
                    OsConstants.EAGAIN -> waitForWritable()
                    else -> throw error
                }
            }
        }
    } catch (error: ErrnoException) {
        Logger.w("TerminalSession", "PTY 输入写入失败", error)
    }
    return when {
        written == size -> TerminalWriteResult.WRITTEN
        written == 0 -> TerminalWriteResult.NOT_WRITTEN
        else -> TerminalWriteResult.UNCONFIRMED
    }
}

internal class PipeTerminalTransport(private val process: Process) : TerminalTransport {
    override fun read(buffer: ByteArray, active: () -> Boolean): Int {
        val stream = process.inputStream
        while (true) {
            val available = stream.available()
            if (available > 0) return stream.read(buffer, 0, minOf(available, buffer.size))
            if (!active()) return -1
            Thread.sleep(25)
        }
    }

    override fun write(buffer: ByteArray, active: () -> Boolean): TerminalWriteResult {
        if (!active()) return TerminalWriteResult.NOT_WRITTEN
        val stream = process.outputStream
        return try {
            stream.write(buffer)
            stream.flush()
            TerminalWriteResult.WRITTEN
        } catch (error: IOException) {
            Logger.w("TerminalSession", "管道输入写入结果未知", error)
            TerminalWriteResult.UNCONFIRMED
        }
    }

    override fun waitFor(): Int = process.waitFor()

    override fun stop() {
        process.destroyForcibly()
    }

    override fun close() {
        process.inputStream.use {
            process.errorStream.use {
                process.outputStream.close()
            }
        }
    }
}
