package io.zer0.muse.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import io.zer0.muse.R
import io.zer0.muse.ui.artifact.ArtifactPreviewArrival
import io.zer0.muse.ui.artifact.LocalArtifactPreviewArrival
import io.zer0.muse.ui.artifact.artifactExportExtension
import io.zer0.muse.ui.artifact.artifactExportFileName
import io.zer0.muse.ui.artifact.artifactExportMime
import io.zer0.muse.ui.artifact.revealArtifactPreview
import io.zer0.muse.ui.artifact.writeArtifactExternalCopy
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.LifecycleAwareWebViewContainer
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.markdown.CodeHighlighter
import io.zer0.muse.ui.markdown.RichContentWebViewClient
import io.zer0.muse.ui.markdown.prepareRichPreview
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun HtmlPreviewByIdScreen(previewId: String, onBack: () -> Unit, title: String? = null) {
    val context = LocalContext.current
    val initialHtml = remember(previewId) {
        HtmlPreviewStore.getCached(previewId)
    }
    val htmlState = androidx.compose.runtime.key(previewId) {
        androidx.compose.runtime.produceState(initialValue = initialHtml, key1 = previewId) {
            if (value == null) value = HtmlPreviewStore.loadOrNull(context, previewId).orEmpty()
        }
    }
    val loaded = htmlState.value
    if (!loaded.isNullOrBlank()) {
        HtmlPreviewScreen(
            html = loaded,
            onBack = onBack,
            title = title,
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column {
                MuseTopBar(
                    title = title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.html_preview_title),
                    onBack = onBack,
                )
                Box(Modifier.fillMaxSize().padding(MusePaddings.screen), contentAlignment = Alignment.Center) {
                    if (loaded == null) MuseLoadingState()
                    else Text(stringResource(R.string.media_preview_missing))
                }
            }
        }
    }
}

/**
 * 富内容全屏预览页（统一服务 HTML / SVG / Chart / Mermaid）。
 *
 * 自动注入与聊天卡片一致的主题 CSS 变量与安全拦截策略（[prepareRichPreview]），
 * 支持切换源码视图、刷新、FileProvider 外部浏览器打开、分享与异步导出。
 */
@Composable
fun HtmlPreviewScreen(
    html: String,
    onBack: () -> Unit,
    title: String? = null,
    language: String = "html",
    onSaveCopy: (() -> Unit)? = null,
    onEditSource: (() -> Unit)? = null,
    onOpenOrigin: (() -> Unit)? = null,
    renderedContent: (@Composable () -> Unit)? = null,
    renderedActions: (@Composable () -> Unit)? = null,
    versionLabel: String? = null,
    onOpenVersions: (() -> Unit)? = null,
    onUseDraft: (() -> Unit)? = null,
    creatingDraft: Boolean = false,
    @androidx.annotation.StringRes openVersionsLabel: Int = R.string.ui107_notes_artifact_versions,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val publicWrite = io.zer0.muse.ui.media.rememberPublicMediaWrite()
    val webViewRef = remember(html, language) { arrayOfNulls<WebView>(1) }
    var webX by rememberSaveable(html, language) { mutableIntStateOf(0) }
    var webY by rememberSaveable(html, language) { mutableIntStateOf(0) }
    val keepsVersionView = LocalArtifactPreviewArrival.current is ArtifactPreviewArrival.Version
    val viewHtml = html.takeUnless { keepsVersionView }
    var showSource by rememberSaveable(viewHtml, language) { mutableStateOf(false) }
    var showActions by remember { mutableStateOf(false) }
    val sourceScroll = key(html, language) { rememberScrollState() }
    val navigateBack = { if (showSource) showSource = false else onBack() }
    BackHandler(enabled = showSource, onBack = navigateBack)

    val colorScheme = MaterialTheme.colorScheme
    val errorPrefix = stringResource(R.string.markdown_chart_render_failed_prefix)
    val rawDataPrefix = stringResource(R.string.artifact_raw_data_prefix)
    val (assembledHtml, baseUrl) = remember(html, language, colorScheme, errorPrefix, rawDataPrefix) {
        prepareRichPreview(language, html, colorScheme, errorPrefix, rawDataPrefix)
    }
    val normalizedLang = language.lowercase().trim().ifBlank { "html" }
    val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.html_preview_title)

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            MuseTopBar(
                title = resolvedTitle,
                onBack = navigateBack,
                actions = {
                    if (onOpenOrigin != null) {
                        MuseTactileButton(
                            icon = MuseIcons.chat,
                            contentDescription = stringResource(R.string.artifact_checklist_source),
                            onClick = onOpenOrigin,
                        )
                    }
                    Box {
                        MuseTactileButton(
                            icon = MuseIcons.moreVertical,
                            contentDescription = stringResource(R.string.settings_mcp_more),
                            onClick = { showActions = true },
                        )
                        MuseAnchoredMenu(showActions, { showActions = false }, alignEnd = true) {
                            if (onOpenVersions != null) {
                                Ui106PreviewAction(openVersionsLabel) {
                                    showActions = false
                                    onOpenVersions()
                                }
                            }
                            if (onUseDraft != null && !creatingDraft) {
                                Ui106PreviewAction(R.string.ui107_notes_artifact_use_draft) {
                                    showActions = false
                                    onUseDraft()
                                }
                            }
                            if (onEditSource != null) {
                                Ui106PreviewAction(R.string.mermaid_edit_source) {
                                    showActions = false
                                    onEditSource()
                                }
                            } else if (!showSource && renderedContent == null) {
                                Ui106PreviewAction(R.string.browser_refresh) {
                                    showActions = false
                                    webViewRef[0]?.reload()
                                }
                            }
                            Ui106PreviewAction(R.string.common_share) {
                                showActions = false
                                scope.launch { shareRichContent(context, html, normalizedLang, resolvedTitle) }
                            }
                            if (onEditSource == null) {
                                Ui106PreviewAction(previewOpenLabel(normalizedLang)) {
                                    showActions = false
                                    scope.launch { openInExternalBrowser(context, html, normalizedLang, resolvedTitle) }
                                }
                            }
                            Ui106PreviewAction(
                                if (onSaveCopy == null) R.string.html_preview_download_cd else R.string.workspace_export,
                            ) {
                                showActions = false
                                if (onSaveCopy != null) onSaveCopy()
                                else publicWrite { scope.launch { downloadHtml(context, html, normalizedLang, resolvedTitle) } }
                            }
                            Ui106PreviewAction(R.string.html_preview_copy_source_cd) {
                                showActions = false
                                copyHtmlToClipboard(context, html)
                            }
                        }
                    }
                },
            )
            if (versionLabel != null) {
                Text(
                    text = versionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                )
            }
            MusePropertyOptions(
                title = stringResource(R.string.html_preview_title),
                options = listOf(
                    stringResource(R.string.ui106_files_preview),
                    stringResource(R.string.ui106_files_source_code),
                ),
                selectedIndex = if (showSource) 1 else 0,
                onSelect = { showSource = it == 1 },
                modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .revealArtifactPreview(),
            ) {
                if (showSource) {
                    val highlighted = CodeHighlighter.highlight(html, normalizedLang)
                    SelectionContainer {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(sourceScroll)
                                .padding(MusePaddings.screen),
                        ) {
                            Text(
                                text = highlighted,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MuseMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else if (renderedContent != null) {
                    renderedContent()
                } else key(html, language) {
                    var restorePending by remember { mutableStateOf(true) }
                    val owner = remember { arrayOfNulls<WebView>(1) }
                    val client = remember {
                        RichContentWebViewClient {
                            val target = owner[0]
                            target?.post {
                                if (restorePending && webViewRef[0] === target && target.isAttachedToWindow) {
                                    restorePending = false
                                    target.scrollTo(webX, webY)
                                }
                            }
                        }
                    }
                    LifecycleAwareWebViewContainer(
                        htmlContent = assembledHtml,
                        baseUrl = baseUrl,
                        javaScriptEnabled = true,
                        domStorageEnabled = true,
                        webViewClient = client,
                        scrollable = true,
                        onWebViewCreated = { webView ->
                            webView.settings.setSupportZoom(true)
                            webView.settings.builtInZoomControls = true
                            webView.settings.displayZoomControls = false
                            webView.settings.useWideViewPort = true
                            webView.settings.loadWithOverviewMode = true
                            owner[0] = webView
                            webViewRef[0] = webView
                            webView.setOnScrollChangeListener { _, x, y, _, _ ->
                                if (!restorePending && webViewRef[0] === webView) {
                                    webX = x
                                    webY = y
                                }
                            }
                        },
                        onWebViewReleased = { released ->
                            owner[0] = null
                            released.setOnScrollChangeListener(null)
                            if (webViewRef[0] === released) {
                                if (!restorePending && released.contentHeight > 0) {
                                    webX = released.scrollX
                                    webY = released.scrollY
                                }
                                webViewRef[0] = null
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                            .onPreviewKeyEvent {
                                restorePending = false
                                false
                            }
                            .pointerInput(owner) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val type = awaitPointerEvent(PointerEventPass.Initial).type
                                        if (type == PointerEventType.Press || type == PointerEventType.Scroll) {
                                            restorePending = false
                                        }
                                    }
                                }
                            },
                    )
                }
            }
            Box(Modifier.fillMaxWidth().navigationBarsPadding()) {
                if (!showSource) renderedActions?.invoke()
            }
        }
    }
}

private suspend fun writePreviewCacheFile(context: Context, content: String, language: String, title: String?): Pair<File, String> =
    withContext(Dispatchers.IO) {
        val lang = language.lowercase().trim()
        val ext = when (lang) {
            "svg" -> ".svg"
            "chart" -> ".json"
            "mermaid" -> ".mmd"
            else -> ".html"
        }
        val mime = when (lang) {
            "svg" -> "image/svg+xml"
            "chart" -> "application/json"
            "mermaid" -> "text/plain"
            else -> "text/html"
        }
        val name = artifactExportFileName(title ?: "muse_preview", ext)
        val file = writeArtifactExternalCopy(context, name, content.encodeToByteArray())
        file to mime
    }

internal fun previewOpenLabel(language: String): Int =
    if (language == "chart") R.string.media_open_chart_data else R.string.html_preview_open_in_browser_cd

private suspend fun openInExternalBrowser(context: Context, html: String, language: String, title: String?) {
    runCatching {
        val (file, mime) = writePreviewCacheFile(context, html, language, title)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure { e ->
        MuseToast.show(
            context.getString(R.string.html_preview_open_in_browser_failed, e.message ?: ""),
        )
    }
}

private suspend fun shareRichContent(context: Context, html: String, language: String, title: String?) {
    runCatching {
        val (file, mime) = writePreviewCacheFile(context, html, language, title)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_SUBJECT, title ?: context.getString(R.string.html_preview_title))
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ShareIntentHelper.startChooserSafely(
            context = context,
            shareIntent = shareIntent,
            chooserTitle = context.getString(R.string.artifact_share_chooser),
        )
    }.onFailure { e ->
        MuseToast.show(context.getString(R.string.artifact_open_failed_with_reason, e.message ?: ""))
    }
}

private fun copyHtmlToClipboard(context: Context, html: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("html", html))
    MuseToast.show(context.getString(R.string.html_preview_source_copied))
}

internal suspend fun downloadHtml(context: Context, html: String, language: String, title: String?) {
    val ext = artifactExportExtension("rich_card", language)
    val mime = artifactExportMime("rich_card", language)
    val fileName = artifactExportFileName(
        title?.takeIf { it.isNotBlank() } ?: "muse_artifact_${System.currentTimeMillis()}",
        ext,
    )
    val result = withContext(Dispatchers.IO) {
        io.zer0.common.resultOf {
            val bytes = html.toByteArray(Charsets.UTF_8)
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            val operation = kotlinx.coroutines.currentCoroutineContext()
            val verify: (java.io.InputStream?) -> Boolean = { stream ->
                stream?.use {
                    io.zer0.muse.workspace.matchesWorkspaceOutput(it, bytes.size.toLong(), digest) {
                        operation.ensureActive()
                    }
                } == true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error(context.getString(R.string.code_more_download_insert_failed))
                publishDownload(
                    write = {
                        resolver.openOutputStream(uri)?.use { it.write(bytes) }
                            ?: error(context.getString(R.string.code_more_output_stream_failed))
                    },
                    publish = {
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    },
                    remove = { resolver.delete(uri, null, null) },
                )
                val confirmed = downloadReadBack { verify(resolver.openInputStream(uri)) }
                if (confirmed) {
                    try {
                        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
                            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        io.zer0.common.Logger.w("HtmlPreview", "无法读取已保存文件的显示名称", error)
                        ""
                    }
                } else {
                    null
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val saved = io.zer0.muse.data.media.writeNewMediaFile(dir, fileName) { it.write(bytes) }
                saved.name.takeIf { downloadReadBack { verify(saved.inputStream()) } }
            }
        }
    }
    when (result) {
        is io.zer0.common.Result.Success -> {
            val name = result.data
            val message = when {
                name == null -> context.getString(R.string.workspace_export_incomplete)
                name.isBlank() -> context.getString(R.string.workspace_export_saved)
                else -> context.getString(R.string.html_preview_download_success, name)
            }
            MuseToast.show(message)
        }
        is io.zer0.common.Result.Error ->
            MuseToast.show(context.getString(R.string.html_preview_download_failed, result.message))
    }
}

private fun downloadReadBack(verify: () -> Boolean): Boolean = try {
    verify()
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (error: Exception) {
    io.zer0.common.Logger.w("HtmlPreview", "无法核对已输出的文件", error)
    false
}

internal fun publishDownload(write: () -> Unit, publish: () -> Int, remove: () -> Int) {
    try {
        write()
        check(publish() == 1)
    } catch (error: Exception) {
        runCatching { check(remove() == 1) }.onFailure { error.addSuppressed(it) }
        throw error
    }
}

internal fun publishCardDownload(write: () -> Unit, publish: () -> Int, discard: () -> Unit) = publishDownload(write, publish) {
    discard()
    1
}
