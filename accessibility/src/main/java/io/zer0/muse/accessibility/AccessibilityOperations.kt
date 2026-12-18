package io.zer0.muse.accessibility

import io.zer0.common.Logger
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 临时文件必须与目标同目录，避免跨文件系统移动或原文件被提前截断。 */
internal fun saveCapture(target: File, encode: (OutputStream) -> Boolean): Boolean {
    val temporary = File.createTempFile("capture-", ".tmp", target.absoluteFile.parentFile)
    try {
        val saved = temporary.outputStream().use(encode)
        if (!saved || temporary.length() == 0L) return false
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return true
    } finally {
        if (temporary.exists() && !temporary.delete()) Logger.w("Accessibility", "Cannot remove incomplete capture")
    }
}

class GestureUnconfirmed(cause: Throwable? = null) : IllegalStateException("Gesture result unavailable", cause)

internal fun awaitDispatchedGesture(latch: CountDownLatch, timeoutMillis: Long) {
    try {
        if (!latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) throw GestureUnconfirmed()
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw GestureUnconfirmed(interrupted)
    }
}

/** 每个前台任务独立注销，避免旧任务清理掉新任务的急停。 */
object VolumeAbort {
    private val handlers = CopyOnWriteArrayList<() -> Boolean>()

    fun subscribe(handler: () -> Boolean): AutoCloseable {
        handlers.add(handler)
        return AutoCloseable { handlers.remove(handler) }
    }

    internal fun press(): Boolean {
        var handled = false
        for (handler in handlers) {
            try {
                if (handler()) handled = true
            } catch (error: Exception) {
                Logger.w("Accessibility", "Cannot deliver stop request", error)
            }
        }
        return handled
    }
}
