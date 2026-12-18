package io.zer0.muse.workspace

import android.os.ParcelFileDescriptor
import io.zer0.common.Logger
import io.zer0.muse.terminal.Pty

internal interface LegacyExportAppend {
    val available: Boolean
    fun check(handle: ParcelFileDescriptor, enable: Boolean): Boolean
}

internal object NativeExportAppend : LegacyExportAppend {
    // Resolve the symbol before showing a picker. A negative descriptor cannot change any file.
    override val available: Boolean by lazy {
        try {
            Pty.available && !append(-1, false)
        } catch (error: LinkageError) {
            Logger.w("WorkspaceExport", "安全追加写入不可用", error)
            false
        }
    }

    override fun check(handle: ParcelFileDescriptor, enable: Boolean): Boolean {
        if (!available) return false
        return try {
            // Only the caller owns the open handle. The integer never leaves this synchronous call.
            append(handle.fd, enable)
        } catch (error: IllegalStateException) {
            Logger.w("WorkspaceExport", "导出句柄已关闭", error)
            false
        } catch (error: LinkageError) {
            Logger.w("WorkspaceExport", "无法核实追加写入", error)
            false
        }
    }

    private external fun append(fd: Int, enable: Boolean): Boolean
}
