package io.zer0.muse.workspace

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.ActivityResult
import io.zer0.common.Logger
import java.util.concurrent.atomic.AtomicBoolean

/** A single picker result authorizes writing to its exact document URI. */
internal class WorkspaceExportSelection private constructor(
    val source: WorkspaceManager.ExportSource,
    val uri: Uri,
) {
    private val consumed = AtomicBoolean()
    fun consume(): Boolean = consumed.compareAndSet(false, true)

    companion object {
        fun fromResult(source: WorkspaceManager.ExportSource, result: ActivityResult): WorkspaceExportSelection? {
            return try {
                parse(source, result)
            } catch (error: RuntimeException) {
                Logger.w("WorkspaceFileExport", "无法读取保存位置", error)
                null
            }
        }

        private fun parse(source: WorkspaceManager.ExportSource, result: ActivityResult): WorkspaceExportSelection? {
            if (result.resultCode != Activity.RESULT_OK) return null
            val data = result.data ?: return null
            val destination = data.data ?: return null
            val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            if (destination.scheme != "content" || destination.authority.isNullOrBlank() || DocumentsContract.isTreeUri(destination) ||
                data.clipData != null || data.flags and grants != grants
            ) return null
            return WorkspaceExportSelection(source, destination)
        }
    }
}
