package io.zer0.muse.util

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import java.io.File

/**
 * 分享/Chooser 启动安全工具。
 *
 * 崩溃背景: Compose 的 LocalContext 在部分容器内(如 Popup/悬浮窗/后台任务)拿到的是
 * 应用上下文而非 Activity。非 Activity context 启动 Activity 时若不携带
 * FLAG_ACTIVITY_NEW_TASK,Android 会抛 AndroidRuntimeException 崩溃。
 *
 * [startChooserSafely] 统一在非 Activity 场景下补 NEW_TASK,并自动附加
 * EXTRA_STREAM 读取权限(分享文件用)。所有分享入口都应走本方法。
 */
object ShareIntentHelper {

    private const val EXTRA_TEXT_MAX_BYTES = 96 * 1024

    internal fun requiresFileForText(byteCount: Int): Boolean = byteCount > EXTRA_TEXT_MAX_BYTES

    /**
     * 安全启动分享 Chooser。
     *
     * @param context 任意 context(Activity 或应用上下文均可)
     * @param shareIntent 已配置的 ACTION_SEND intent(可含 EXTRA_STREAM)
     * @param chooserTitle chooser 标题(可空)
     */
    fun startChooserSafely(context: Context, shareIntent: Intent, chooserTitle: String? = null) {
        if (!tryStartChooser(context, shareIntent, chooserTitle)) {
            MuseToast.show(context.getString(R.string.tool_share_failed))
        }
    }

    /** 只报告选择器是否启动，用户取消或最终是否发送均不可由此推断。 */
    internal fun tryStartChooser(context: Context, shareIntent: Intent, chooserTitle: String?): Boolean = try {
        if (shareIntent.action == Intent.ACTION_SENDTO && shareIntent.resolveActivity(context.packageManager) == null) {
            false
        } else {
            context.startActivity(buildChooserIntent(context, shareIntent, chooserTitle))
            true
        }
    } catch (error: RuntimeException) {
        Logger.w("ShareIntentHelper", "Chooser unavailable: " + error.javaClass.simpleName)
        false
    }

    /**
     * 安全分享文本：超过 Binder 事务安全阈值（96 KB）时自动落盘临时文件改走 EXTRA_STREAM，
     * 避免大段 Markdown/JSON 直接触发 TransactionTooLargeException 崩溃。
     */
    fun shareTextOrFileSafely(
        context: Context,
        mime: String,
        content: String,
        subject: String,
        chooserTitle: String? = null,
        filePrefix: String = "muse-share",
        fileExtension: String = "txt",
    ) {
        runCatching {
            buildTextOrFileIntent(context, mime, content, subject, filePrefix, fileExtension)
        }.onSuccess { intent ->
            startChooserSafely(context, intent, chooserTitle)
        }.onFailure { error ->
            Logger.w("ShareIntentHelper", "Could not prepare shared text: " + error.javaClass.simpleName)
            MuseToast.show(context.getString(R.string.chat_share_failed_no_uri))
        }
    }

    internal fun buildTextOrFileIntent(
        context: Context,
        mime: String,
        content: String,
        subject: String,
        filePrefix: String,
        fileExtension: String,
    ): Intent {
        val bytes = content.encodeToByteArray()
        if (!requiresFileForText(bytes.size)) {
            return Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_TEXT, content)
                putExtra(Intent.EXTRA_SUBJECT, subject)
            }
        }
        return buildFileIntent(context, writeShareFile(context, filePrefix, fileExtension, bytes), mime, subject)
    }

    internal fun writeShareFile(context: Context, prefix: String, extension: String, content: ByteArray): File {
        val directory = File(context.cacheDir, "export").apply { mkdirs() }
        // A recipient may read the URI after another share has already been started.
        return File.createTempFile("$prefix-", ".$extension", directory).apply { writeBytes(content) }
    }

    internal fun buildFileIntent(context: Context, file: File, mime: String, subject: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            clipData = ClipData.newRawUri(subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 构造带正确启动 flag 的 chooser，供调用方和 JVM 回归测试复用。 */
    internal fun buildChooserIntent(context: Context, shareIntent: Intent, chooserTitle: String? = null): Intent {
        // 分享文件需授予读取权限(EXTRA_STREAM 场景)
        if (shareIntent.hasExtra(Intent.EXTRA_STREAM)) {
            if (shareIntent.action == Intent.ACTION_SEND) {
                val source = androidx.core.content.IntentCompat.getParcelableExtra(
                    shareIntent,
                    Intent.EXTRA_STREAM,
                    android.net.Uri::class.java,
                )
                if (source != null && source.scheme == "file") {
                    val file = File(requireNotNull(source.path))
                    require(file.isFile)
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                    shareIntent.putExtra(Intent.EXTRA_STREAM, uri)
                    shareIntent.clipData = ClipData.newRawUri(file.name, uri)
                } else if (source != null && shareIntent.clipData == null) {
                    shareIntent.clipData = ClipData.newRawUri("file", source)
                }
            }
            shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = if (chooserTitle != null) {
            Intent.createChooser(shareIntent, chooserTitle)
        } else {
            Intent.createChooser(shareIntent, null)
        }
        // 非 Activity context 必须带 NEW_TASK,否则 AndroidRuntimeException 崩溃
        if (context !is Activity) {
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return chooser
    }
}

/**
 * 安全触发系统 ActivityResultLauncher：在阉割了文件选择器/语音识别/拍照 Activity 的 ROM 上
 * 捕获 ActivityNotFoundException / SecurityException 并弹轻提示，不让页面直接闪退。
 */
fun <I> ActivityResultLauncher<I>.launchSafely(input: I, context: Context, fallbackMessage: String? = null): Boolean = runCatching {
    launch(input)
    true
}.onFailure { error ->
    Logger.w("ActivityLauncher", "无法启动系统选择器或授权页: ${error.message}", error)
    val message = fallbackMessage ?: context.getString(
        R.string.chat_err_open_file_picker,
        error.localizedMessage ?: error.javaClass.simpleName,
    )
    MuseToast.show(message)
}.getOrDefault(false)
