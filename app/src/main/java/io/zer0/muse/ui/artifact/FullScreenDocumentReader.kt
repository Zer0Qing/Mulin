package io.zer0.muse.ui.artifact

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.markdown.CjkLatinSpacing
import io.zer0.muse.ui.markdown.CodeHighlighter
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.markdown.RichContentCard
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MuseSpacing

/** 顶栏菜单中的附加操作。 */
data class ReaderExtraAction(
    val label: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/** 根据文件名或扩展名推断适合的产物渲染形态。 */
fun inferRenderModeFromFileName(fileName: String): Pair<ArtifactRenderMode, String?> {
    val ext = fileName.substringAfterLast('.', "").lowercase().trim()
    return when (ext) {
        "html", "htm" -> ArtifactRenderMode.RichWeb to "html"
        "svg" -> ArtifactRenderMode.RichWeb to "svg"
        "chart" -> ArtifactRenderMode.RichWeb to "chart"
        "mermaid", "mmd" -> ArtifactRenderMode.RichWeb to "mermaid"
        "png", "jpg", "jpeg", "webp", "gif", "bmp" -> ArtifactRenderMode.Image to ext
        "md", "markdown" -> ArtifactRenderMode.Markdown to "markdown"
        "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx",
        "json", "xml", "yaml", "yml", "sh", "bash", "zsh", "css",
        "scss", "sql", "c", "cpp", "cc", "h", "hpp", "go", "rs",
        "dart", "swift", "php", "rb", "toml", "ini", "gradle", "properties",
        -> ArtifactRenderMode.Code to ext
        else -> ArtifactRenderMode.PlainText to ext.takeIf { it.isNotBlank() }
    }
}

/** 全屏阅读文档、代码、图像和富内容。 */
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun FullScreenDocumentReader(
    title: String,
    content: String,
    mode: ArtifactRenderMode,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    language: String? = null,
    citationUrls: List<String> = emptyList(),
    showSourceInitially: Boolean = false,
    bannerNote: String? = null,
    onCopy: ((String) -> Unit)? = null,
    onSave: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onOpenExternal: (() -> Unit)? = null,
    onOpenFullscreenWeb: (() -> Unit)? = null,
    onOpenSession: (() -> Unit)? = null,
    onOpenImageFullscreen: (() -> Unit)? = null,
    onHtmlPreview: ((String) -> Unit)? = null,
    extraActions: List<ReaderExtraAction> = emptyList(),
    showDocumentMetrics: Boolean = true,
    onOpenSource: (() -> Unit)? = null,
    openSourceEnabled: Boolean = true,
    copyEnabled: Boolean = true,
    headerActions: (@Composable () -> Unit)? = null,
) {
    val keepsVersionView = LocalArtifactPreviewArrival.current is ArtifactPreviewArrival.Version
    val viewTitle = title.takeUnless { keepsVersionView }
    var showSource by rememberSaveable(viewTitle, mode) { mutableStateOf(showSourceInitially) }
    var wordWrap by rememberSaveable { mutableStateOf(true) }
    // 0 = 标准(bodyMedium), 1 = 舒适大字(bodyLarge), 2 = 紧凑(bodySmall)
    var textScaleTier by rememberSaveable { mutableIntStateOf(0) }
    val renderedScroll = key(viewTitle, mode, false) { rememberScrollState() }
    val sourceScroll = key(viewTitle, mode, true) { rememberScrollState() }
    val scrollState = if (showSource) sourceScroll else renderedScroll
    val showText = mode != ArtifactRenderMode.Image && (mode != ArtifactRenderMode.RichWeb || showSource)

    val lineCount = remember(content) { content.lineSequence().count() }
    val computedSubtitle = subtitle?.takeIf { it.isNotBlank() } ?: if (!showDocumentMetrics) null else when (mode) {
        ArtifactRenderMode.Code -> stringResource(R.string.artifact_reader_meta_lines, lineCount, content.length)
        ArtifactRenderMode.Image -> null
        else -> stringResource(R.string.artifact_reader_meta_chars, content.length)
    }

    val activeTextStyle = when (textScaleTier) {
        1 -> MaterialTheme.typography.bodyLarge
        2 -> MaterialTheme.typography.bodySmall
        else -> MaterialTheme.typography.bodyMedium
    }

    val effectiveLanguage = language?.takeIf { it.isNotBlank() }
    val copyContent = onCopy?.let { copy -> { copy(content) } }
    val readerOptions = buildList {
        if (mode == ArtifactRenderMode.Markdown || mode == ArtifactRenderMode.RichWeb) {
            add(
                MuseFloatingActionItem(
                    "source",
                    if (showSource) MuseIcons.eye else MuseIcons.code,
                    stringResource(if (showSource) R.string.artifact_view_rendered else R.string.artifact_view_source),
                    onClick = { showSource = !showSource },
                ),
            )
        }
        if (mode == ArtifactRenderMode.Code || (showSource && mode != ArtifactRenderMode.Image)) {
            add(
                MuseFloatingActionItem(
                    "wrap", MuseIcons.fileText, stringResource(R.string.artifact_reader_word_wrap_on),
                    checked = wordWrap,
                    onClick = { wordWrap = !wordWrap },
                ),
            )
        }
        if (showText) {
            val sizeLabels = listOf(
                R.string.settings_theme_font_medium,
                R.string.settings_theme_font_large,
                R.string.settings_theme_font_small,
            )
            sizeLabels.forEachIndexed { tier, label ->
                add(
                    MuseFloatingActionItem(
                        "font_size_$tier",
                        MuseIcons.typography,
                        stringResource(R.string.ui106_workspace_reader_size, stringResource(label)),
                        checked = textScaleTier == tier,
                        onClick = { textScaleTier = tier },
                    ),
                )
            }
        }
        val fullscreen = when (mode) {
            ArtifactRenderMode.RichWeb -> onOpenFullscreenWeb
            ArtifactRenderMode.Image -> onOpenImageFullscreen
            ArtifactRenderMode.Markdown, ArtifactRenderMode.Code, ArtifactRenderMode.PlainText -> null
        }
        fullscreen?.let {
            add(
                MuseFloatingActionItem(
                    "fullscreen", MuseIcons.maximize, stringResource(R.string.artifact_fullscreen), onClick = it,
                ),
            )
        }
        if (onSave != null && copyContent != null && copyEnabled) {
            add(
                MuseFloatingActionItem("copy", MuseIcons.copy, stringResource(R.string.common_copy), onClick = copyContent),
            )
        }
        onShare?.let {
            add(MuseFloatingActionItem("share", MuseIcons.share, stringResource(R.string.common_share), onClick = it))
        }
        onOpenExternal?.let {
            add(
                MuseFloatingActionItem(
                    "external", MuseIcons.externalLink, stringResource(R.string.artifact_open_external), onClick = it,
                ),
            )
        }
        extraActions.forEachIndexed { index, action ->
            add(
                MuseFloatingActionItem(
                    "extra_$index",
                    action.icon,
                    action.label,
                    enabled = action.enabled,
                    destructive = action.destructive,
                    onClick = action.onClick,
                ),
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Ui106ReaderHeader(
                    title = title.ifBlank { stringResource(R.string.artifact_untitled) },
                    subtitle = computedSubtitle,
                    options = readerOptions,
                    onDismiss = onDismiss,
                )
                headerActions?.invoke()
                if (showText) Ui106ReaderProgress(scrollState)

                if (!bannerNote.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = bannerNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }

                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        modifier = (if (showText) Modifier.widthIn(max = MusePageWidths.list) else Modifier)
                            .fillMaxSize()
                            .revealArtifactPreview(),
                    ) {
                        when {
                            mode == ArtifactRenderMode.Image -> {
                                val imageClickModifier = if (onOpenImageFullscreen != null) {
                                    Modifier.clickable(onClick = onOpenImageFullscreen)
                                } else {
                                    Modifier
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(MusePaddings.screen)
                                        .then(imageClickModifier),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    SmartImage(
                                        model = content.trim(),
                                        contentDescription = title,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }

                            mode == ArtifactRenderMode.RichWeb && !showSource -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(MuseSpacing.sm),
                                ) {
                                    RichContentCard(
                                        language = richPreviewLanguage(effectiveLanguage.orEmpty(), effectiveLanguage)
                                            ?: effectiveLanguage
                                            ?: "html",
                                        content = content,
                                        onHtmlPreview = { previewHtml ->
                                            onHtmlPreview?.invoke(previewHtml) ?: onOpenFullscreenWeb?.invoke()
                                        },
                                        showPreviewButton = true,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }

                            mode == ArtifactRenderMode.Markdown && !showSource -> {
                                SelectionContainer {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(scrollState)
                                            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
                                    ) {
                                        MarkdownText(
                                            text = content,
                                            style = activeTextStyle,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            citationUrls = citationUrls,
                                            onHtmlPreview = onHtmlPreview ?: {},
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Spacer(Modifier.height(MuseSpacing.xxl))
                                    }
                                }
                            }

                            mode == ArtifactRenderMode.Code || showSource -> {
                                val highlighted = CodeHighlighter.highlight(content, effectiveLanguage)
                                val lines = remember(content) { content.lines() }
                                val lineNumberBlock = remember(lines.size) {
                                    (1..lines.size).joinToString("\n")
                                }
                                val monoStyle = activeTextStyle.copy(fontFamily = MuseMonoFontFamily)
                                val horizontalScrollState = rememberScrollState()
                                SelectionContainer {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(scrollState)
                                            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
                                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                                    ) {
                                        Text(
                                            text = lineNumberBlock,
                                            style = monoStyle,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        val contentModifier = if (wordWrap) {
                                            Modifier.weight(1f)
                                        } else {
                                            Modifier
                                                .weight(1f)
                                                .horizontalScroll(horizontalScrollState)
                                        }
                                        Text(
                                            text = highlighted,
                                            style = monoStyle,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = contentModifier,
                                        )
                                    }
                                }
                            }

                            else -> {
                                val displayPlain = remember(content) { CjkLatinSpacing.format(content) }
                                SelectionContainer {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(scrollState)
                                            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
                                    ) {
                                        Text(
                                            text = displayPlain,
                                            style = activeTextStyle,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Spacer(Modifier.height(MuseSpacing.xxl))
                                    }
                                }
                            }
                        }
                    }
                }

                Ui106ReaderFooter(
                    onSave = onSave,
                    onCopy = copyContent.takeIf { onSave == null },
                    onOpenSession = onOpenSession,
                    onOpenSource = onOpenSource,
                    openSourceEnabled = openSourceEnabled,
                    copyEnabled = copyEnabled,
                )
            }
        }
    }
}
