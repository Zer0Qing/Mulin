package io.zer0.muse.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast

internal fun copyFileText(context: Context, text: String, success: Int) {
    val copied = runCatching {
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText("text", text))
    }.onFailure { Logger.w("FileClipboard", "Clipboard unavailable", it) }.isSuccess
    MuseToast.show(context.getString(if (copied) success else R.string.chat_copy_failed))
}
