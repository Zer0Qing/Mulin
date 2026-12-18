package io.zer0.muse.ui.artifact

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.screen.HtmlPreviewScreen
import io.zer0.muse.util.ShareIntentHelper
import io.zer0.muse.util.copyImageTo
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 富内容预览语言判定(svg / html / chart / mermaid) — type 与 language 双查。
 */
fun richPreviewLanguage(type: String, language: String?): String? {
    val richTypes = listOf("svg", "html", "chart", "mermaid")
    return when {
        type.lowercase() in richTypes -> type.lowercase()
        language?.lowercase() in richTypes -> language?.lowercase()
        else -> null
    }
}

/** 另存为时，标题清洗后为空的兜底文件名。 */
internal const val DEFAULT_ARTIFACT_FILE_NAME = "artifact"

/**
 * 生成安全的导出文件名：把标题里的路径分隔符/特殊字符替换成下划线，截断并拼接扩展名。
 */
internal fun artifactExportFileName(title: String, extension: String = ".txt"): String {
    val sanitized = title.trim()
        .map { ch -> if (ch.isLetterOrDigit() || ch in "-_") ch else '_' }
        .joinToString("")
        .trim('_')
        .take(40)
    return "${sanitized.ifBlank { DEFAULT_ARTIFACT_FILE_NAME }}$extension"
}

/** 按产物类型与语言决定导出扩展名，正确处理 `rich_card` 与 `image`。 */
internal fun artifactExportExtension(type: String, language: String?): String =
    artifactExportExtensionWithContent(type, language, content = null)

internal fun artifactExportExtensionWithContent(type: String, language: String?, content: String?): String {
    val byType = mapOf(
        "table" to ".md",
        "markdown" to ".md",
        "json" to ".json",
        "csv" to ".csv",
        "html" to ".html",
        "svg" to ".svg",
        "chart" to ".json",
        "mermaid" to ".mmd",
    )
    val byLanguage = mapOf(
        "kotlin" to ".kt",
        "kt" to ".kt",
        "python" to ".py",
        "py" to ".py",
        "javascript" to ".js",
        "js" to ".js",
        "typescript" to ".ts",
        "ts" to ".ts",
        "java" to ".java",
        "json" to ".json",
        "xml" to ".xml",
        "html" to ".html",
        "svg" to ".svg",
        "chart" to ".json",
        "mermaid" to ".mmd",
        "mmd" to ".mmd",
        "sql" to ".sql",
        "bash" to ".sh",
        "sh" to ".sh",
        "shell" to ".sh",
        "yaml" to ".yml",
        "yml" to ".yml",
        "css" to ".css",
        "cpp" to ".cpp",
        "c" to ".c",
        "h" to ".h",
        "go" to ".go",
        "rust" to ".rs",
        "rs" to ".rs",
        "dart" to ".dart",
        "swift" to ".swift",
        "php" to ".php",
        "ruby" to ".rb",
        "rb" to ".rb",
        "toml" to ".toml",
        "md" to ".md",
        "markdown" to ".md",
    )
    val normalizedType = type.lowercase().trim()
    val normalizedLang = language?.lowercase()?.trim()
    if (normalizedType == "image") {
        val raw = content?.trim().orEmpty()
        return when {
            raw.startsWith("data:image/jpeg", ignoreCase = true) ||
                raw.endsWith(".jpg", true) ||
                raw.endsWith(".jpeg", true) -> ".jpg"
            raw.startsWith("data:image/webp", ignoreCase = true) || raw.endsWith(".webp", true) -> ".webp"
            raw.startsWith("data:image/gif", ignoreCase = true) || raw.endsWith(".gif", true) -> ".gif"
            else -> ".png"
        }
    }
    if (normalizedType == "rich_card") {
        return byLanguage[normalizedLang] ?: ".html"
    }
    return byType[normalizedType]
        ?: (if (normalizedType == "code") byLanguage[normalizedLang] else null)
        ?: ".txt"
}

/** 导出与分享 MIME；支持双查 `rich_card` 与 `image`。 */
internal fun artifactExportMime(type: String, language: String? = null): String {
    val normType = type.lowercase().trim()
    val effective = if (normType == "rich_card") {
        language?.lowercase()?.trim().orEmpty()
    } else {
        normType
    }
    return when (effective) {
        "table", "markdown" -> "text/markdown"
        "json", "chart" -> "application/json"
        "csv" -> "text/csv"
        "html" -> "text/html"
        "svg" -> "image/svg+xml"
        "image" -> "image/*"
        else -> "text/plain"
    }
}

private const val MAX_ARTIFACT_IMAGE_BYTES = 64 * 1024 * 1024

internal fun artifactImageStream(content: String): InputStream? {
    val marker = content.indexOf("base64,")
    if (!content.startsWith("data:") || marker < 0) return null
    // 流式解码器在填充符处停止，仍须拒绝其后夹带的第二段有效载荷。
    val padding = content.indexOf('=', marker)
    if (padding >= 0) {
        for (index in padding + 1 until content.length) {
            val c = content[index]
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/') return null
        }
    }
    val encoded = object : InputStream() {
        private var index = marker + "base64,".length
        override fun read(): Int = if (index == content.length) -1 else content[index++].code.coerceAtMost(255)
    }
    return java.util.Base64.getMimeDecoder().wrap(encoded)
}

internal suspend fun writeArtifactContent(context: Context, artifact: ArtifactEntity, mode: ArtifactRenderMode, output: OutputStream) {
    if (mode != ArtifactRenderMode.Image) {
        val writer = output.bufferedWriter()
        writer.write(artifact.content)
        writer.flush()
        return
    }
    val source = artifact.content.trim()
    suspend fun copy(input: InputStream?) {
        if (input == null) throw IOException(context.getString(R.string.chat_attachment_preview_failed))
        input.use { it.copyImageTo(output, MAX_ARTIFACT_IMAGE_BYTES) { context.getString(R.string.chat_image_too_large) } }
    }
    when {
        source.startsWith("data:") -> copy(artifactImageStream(source))
        source.startsWith("file://") || source.startsWith("/") -> copy(File(source.removePrefix("file://")).inputStream())
        source.startsWith("content://") -> copy(context.contentResolver.openInputStream(Uri.parse(source)))
        source.startsWith("http://") || source.startsWith("https://") -> {
            val connection = URL(source).openConnection() as? HttpURLConnection
                ?: throw IOException(context.getString(R.string.chat_attachment_preview_failed))
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                copy(connection.inputStream)
            } finally {
                connection.disconnect()
            }
        }
        else -> throw IOException(context.getString(R.string.chat_attachment_preview_failed))
    }
}

/** 外部打开产物：URL 直接 ACTION_VIEW；其余落到 cacheDir 后经 FileProvider 授权打开。 */
internal suspend fun openArtifactExternal(context: Context, artifact: ArtifactEntity) {
    val mode = artifactRenderMode(artifact.type, artifact.language)
    resultOf {
        val content = artifact.content.trim()
        val url = if (content.startsWith("http://") || content.startsWith("https://")) {
            runCatching { java.net.URI(content) }.getOrNull()
        } else {
            null
        }
        val intent = if (url?.host != null) {
            Intent(Intent.ACTION_VIEW, Uri.parse(content))
        } else {
            val ext = artifactExportExtensionWithContent(artifact.type, artifact.language, artifact.content)
            val mime = artifactExportMime(artifact.type, artifact.language)
            val file = writeArtifactExternalCopy(context, artifactExportFileName(artifact.title, ext)) {
                writeArtifactContent(context, artifact, mode, it)
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onError { reason, error ->
        Logger.w("ArtifactViewer", "外部打开失败", error)
        MuseToast.show(context.getString(R.string.artifact_open_failed_with_reason, reason))
    }
}

internal suspend fun shareArtifact(context: Context, artifact: ArtifactEntity, mode: ArtifactRenderMode) {
    val subject = artifact.title.ifBlank { context.getString(R.string.artifact_untitled) }
    val error = resultOf {
        val textBytes = if (mode == ArtifactRenderMode.Image) {
            null
        } else {
            withContext(Dispatchers.IO) {
                artifact.content.encodeToByteArray()
            }
        }
        val shareIntent = if (mode == ArtifactRenderMode.Image || mode == ArtifactRenderMode.RichWeb ||
            ShareIntentHelper.requiresFileForText(textBytes?.size ?: 0)
        ) {
            val ext = artifactExportExtensionWithContent(artifact.type, artifact.language, artifact.content)
            val mime = artifactExportMime(artifact.type, artifact.language)
            val file = writeArtifactExternalCopy(context, artifactExportFileName(subject, ext)) {
                if (textBytes != null) it.write(textBytes) else writeArtifactContent(context, artifact, mode, it)
            }
            ShareIntentHelper.buildFileIntent(context, file, mime, subject)
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, artifact.content)
            }
        }
        ShareIntentHelper.startChooserSafely(context, shareIntent, context.getString(R.string.artifact_share_chooser))
    }
    error.onError { _, cause ->
        Logger.w("ArtifactViewer", "分享产物失败", cause)
        MuseToast.show(context.getString(R.string.tool_share_failed))
    }
}

/**
 * 产物全屏查看器 —— 使用统一 [FullScreenDocumentReader] 替代旧弹窗，
 * 并按类型分流图片（[FullScreenMediaViewer]）与富网页（[HtmlPreviewScreen]）。
 */
@Composable
fun ArtifactViewerDialog(
    artifact: ArtifactEntity,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onOpenSession: ((String) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onRename: ((String) -> Unit)? = null,
    versionLabel: String? = null,
    onOpenVersions: (() -> Unit)? = null,
    onOpenSource: (() -> Unit)? = null,
    onUseDraft: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val scope = rememberCoroutineScope()
    val mode = remember(artifact.type, artifact.language) { artifactRenderMode(artifact.type, artifact.language) }
    var fullscreenWeb by remember(artifact.id) { mutableStateOf(false) }
    var fullscreenImage by remember(artifact.id) { mutableStateOf(false) }
    var customPreviewHtml by remember(artifact.id) { mutableStateOf<String?>(null) }

    val exportExtension = remember(artifact.type, artifact.language, artifact.content) {
        artifactExportExtensionWithContent(artifact.type, artifact.language, artifact.content)
    }
    val exportMime = remember(artifact.type, artifact.language, exportExtension) {
        when (val mime = artifactExportMime(artifact.type, artifact.language)) {
            "image/*" -> when (exportExtension) {
                ".jpg" -> "image/jpeg"
                ".gif" -> "image/gif"
                ".webp" -> "image/webp"
                else -> "image/png"
            }
            else -> mime
        }
    }
    val exportFileName = remember(artifact.title, exportExtension) {
        artifactExportFileName(artifact.title, exportExtension)
    }

    var preparingExport by remember(artifact.id) { mutableStateOf(false) }
    var pendingExport by rememberSaveable(artifact.id) { mutableStateOf<String?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(exportMime),
    ) { uri ->
        val preparedPath = pendingExport
        pendingExport = null
        if (preparedPath != null) {
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resultOf {
                    consumeArtifactSave(context, preparedPath) { file ->
                        if (uri != null) {
                            file.inputStream().use { input ->
                                requireNotNull(context.contentResolver.openOutputStream(uri)).use { input.copyTo(it) }
                            }
                        }
                    }
                }.onSuccess {
                    if (uri != null) MuseToast.show(context.getString(R.string.artifact_saved))
                }.onError { _, error ->
                    Logger.w("ArtifactViewer", "无法写入产物副本", error)
                    MuseToast.show(context.getString(R.string.artifact_save_failed))
                }
            }
        } else if (uri != null) {
            MuseToast.show(context.getString(R.string.artifact_save_failed))
        }
    }

    fun prepareExport() {
        if (preparingExport || pendingExport != null) return
        preparingExport = true
        scope.launch {
            try {
                resultOf {
                    val file = writeArtifactExternalCopy(context, exportFileName, forSave = true) {
                        writeArtifactContent(context, artifact, mode, it)
                    }
                    pendingExport = file.absolutePath
                    var launched = false
                    try {
                        launched = saveLauncher.launchSafely(exportFileName, context)
                    } finally {
                        if (!launched) {
                            pendingExport = null
                            consumeArtifactSave(context, file.absolutePath) { }
                        }
                    }
                }.onError { reason, error ->
                    Logger.w("ArtifactViewer", "无法准备产物副本", error)
                    MuseToast.show(localizedResources.getString(R.string.artifact_save_failed_with_reason, reason))
                }
            } finally {
                preparingExport = false
            }
        }
    }

    if (fullscreenImage && mode == ArtifactRenderMode.Image) {
        FullScreenMediaViewer(
            images = listOf(artifact.content.trim()),
            initialIndex = 0,
            onDismiss = { fullscreenImage = false },
            onSaveImage = { _, _ -> prepareExport() },
            onShareImage = { _, _ -> scope.launch { shareArtifact(context, artifact, mode) } },
        )
        return
    }

    if (fullscreenWeb) {
        val richLang = richPreviewLanguage(artifact.type, artifact.language) ?: "html"
        Dialog(
            onDismissRequest = { fullscreenWeb = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            MuseDialogWindowEffect(forceFullScreen = true)
            HtmlPreviewScreen(
                html = artifact.content,
                language = richLang,
                title = artifact.title.ifBlank { null },
                onBack = { fullscreenWeb = false },
            )
        }
        return
    }

    customPreviewHtml?.let { previewHtml ->
        Dialog(
            onDismissRequest = { customPreviewHtml = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            MuseDialogWindowEffect(forceFullScreen = true)
            HtmlPreviewScreen(
                html = previewHtml,
                title = artifact.title.ifBlank { null },
                onBack = { customPreviewHtml = null },
            )
        }
        return
    }

    val extraActions = buildList {
        if (onOpenVersions != null) {
            add(ReaderExtraAction(stringResource(R.string.ui107_notes_artifact_versions), MuseIcons.history, onClick = onOpenVersions))
        }
        if (onUseDraft != null) {
            add(ReaderExtraAction(stringResource(R.string.ui107_notes_artifact_use_draft), MuseIcons.chat, onClick = onUseDraft))
        }
        if (onRename != null) {
            add(
                ReaderExtraAction(
                    label = stringResource(R.string.artifact_rename),
                    icon = MuseIcons.edit,
                    onClick = { onRename(artifact.title) },
                ),
            )
        }
        if (onDelete != null) {
            add(
                ReaderExtraAction(
                    label = stringResource(R.string.common_delete),
                    icon = MuseIcons.trash,
                    destructive = true,
                    onClick = onDelete,
                ),
            )
        }
    }

    val metaSubtitle = listOfNotNull(artifactMetaLabel(artifact.type, artifact.language), versionLabel).joinToString(" · ")
    val readerLanguage = artifact.language
        ?.takeIf { it.isNotBlank() }
        ?: artifact.type.lowercase().takeIf { it == "json" }

    FullScreenDocumentReader(
        title = artifact.title.ifBlank { stringResource(R.string.artifact_untitled) },
        subtitle = metaSubtitle,
        content = artifact.content,
        mode = mode,
        language = readerLanguage,
        onDismiss = onDismiss,
        onCopy = if (mode == ArtifactRenderMode.Image) null else onCopy,
        onSave = ::prepareExport,
        onShare = { scope.launch { shareArtifact(context, artifact, mode) } },
        onOpenExternal = { scope.launch { openArtifactExternal(context, artifact) } },
        onOpenFullscreenWeb = if (mode == ArtifactRenderMode.RichWeb) {
            { fullscreenWeb = true }
        } else {
            null
        },
        onOpenSession = onOpenSource ?: if (onOpenSession != null && artifact.sessionId.isNotBlank()) {
            {
                val sid = artifact.sessionId
                onDismiss()
                onOpenSession(sid)
            }
        } else {
            null
        },
        onOpenImageFullscreen = if (mode == ArtifactRenderMode.Image) {
            { fullscreenImage = true }
        } else {
            null
        },
        onHtmlPreview = { customPreviewHtml = it },
        extraActions = extraActions,
    )
}
