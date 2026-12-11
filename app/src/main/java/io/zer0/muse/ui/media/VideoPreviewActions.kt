package io.zer0.muse.ui.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.videoMimeType
import io.zer0.muse.ui.common.feedback.MuseToast
import java.io.File

internal fun videoSourceUri(source: String): Uri {
    val trimmed = source.trim()
    return if (trimmed.startsWith('/')) Uri.fromFile(File(trimmed)) else Uri.parse(trimmed)
}

internal suspend fun saveVideoToGallery(context: Context, storage: MediaAssetStorage, source: Uri) {
    val file = storage.prepareVideoFile(source)
    val saved = file?.let {
        storage.saveToSystemGallery(it, isVideo = true)
            .onFailure { error -> Logger.w("VideoPreview", "无法将视频保存到相册", error) }
    }
    val message = if (saved?.isSuccess == true) {
        R.string.media_studio_saved_to_gallery
    } else {
        R.string.media_studio_video_save_failed
    }
    MuseToast.show(context.getString(message))
}

internal suspend fun shareVideo(context: Context, storage: MediaAssetStorage, source: Uri) {
    val file = storage.prepareVideoFile(source)
    if (file == null || !storage.shareLocalFile(context, file, videoMimeType(file))) {
        MuseToast.show(context.getString(R.string.chat_share_failed_no_uri))
    }
}

internal fun openVideoExternally(context: Context, source: Uri) {
    try {
        val scheme = source.scheme?.lowercase()
        val file = if (scheme == "file") File(requireNotNull(source.path)) else null
        val target = when (scheme) {
            "file" -> {
                require(file != null && file.isFile && file.canRead() && file.length() > 0)
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
            "content", "http", "https" -> source
            else -> error("Unsupported video URI")
        }
        val mimeType = file?.let(::videoMimeType) ?: "video/*"
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(target, mimeType)
                if (target.scheme == "content") addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    } catch (error: ActivityNotFoundException) {
        Logger.w("VideoPreview", "没有可接收视频的外部播放器", error)
        MuseToast.show(context.getString(R.string.video_gen_no_app))
    } catch (error: Exception) {
        Logger.w("VideoPreview", "无法启动外部播放器", error)
        MuseToast.show(context.getString(R.string.media_studio_external_player_failed))
    }
}
