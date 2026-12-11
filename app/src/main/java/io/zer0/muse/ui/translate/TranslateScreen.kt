package io.zer0.muse.ui.translate

import io.zer0.muse.ui.common.surface.MuseDivider
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelMediaUtils
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/**
 * v1.0.31: 翻译页按新设计重写。
 *
 * 主要变化:
 *  - 顶部栏大标题居中
 *  - 语言选择器改为左右两个大胶囊,小标签 + 大语言名,中间交换按钮
 *  - 原文输入卡片:绿色"源语言"标签 + 字数统计 + 圆角输入区 + 底部操作栏
 *  - 译文结果卡片:绿色"目标语言"标签 + 译文文本 + 复制/朗读/交换/发送到会话
 *  - 翻译历史:标题行带时钟图标与清空按钮,记录项按设计使用"原/译"双行 + 语言流向 chip + 时间 + 收藏星标
 *  - 保留批量翻译、自定义风格、术语表、OCR 拍照翻译等能力,收纳在"更多"菜单中
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateScreen(
    onBack: () -> Unit,
    onSendToNewChat: (String) -> Unit = {},
    openingChat: Boolean = false,
    viewModel: TranslateViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pageScroll = rememberScrollState()
    val ocrManager: io.zer0.muse.doc.OcrManager = koinInject()
    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var showBatchDialog by rememberSaveable { mutableStateOf(false) }
    var showStyleDialog by remember { mutableStateOf(false) }
    var showCustomStyleDialog by remember { mutableStateOf(false) }
    var showGlossaryDialog by remember { mutableStateOf(false) }
    var ocrRecognizing by remember { mutableStateOf(false) }
    var imageLoad by remember { mutableStateOf<Job?>(null) }
    var imageRequest by remember { mutableLongStateOf(0L) }
    // §11-6: 翻译历史“仅看收藏”筛选。用 rememberSaveable，旋转/切后台回来不丢。
    var showFavoritesOnly by rememberSaveable { mutableStateOf(false) }

    val imageOpenError = stringResource(R.string.translation_image_open_failed)

    fun cancelImageLoad() {
        imageRequest++
        imageLoad?.cancel()
        imageLoad = null
        ocrRecognizing = false
    }

    // 2026-11-20(P1-16):选图 → 直接挂成待翻译图片(多模态),不再只走本地 OCR。
    // 旧实现选完图只做 OCR:OCR 不可用或识别为空时,用户回到页面看到的是空原文框,
    // 像是"选了图但没生效"(真机审计 P0)。现在图片本身进状态并显示缩略图,
    // 翻译时随 USER 消息发给视觉模型;OCR 若可用,额外把文字填进原文框当可编辑草稿。
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        cancelImageLoad()
        val request = imageRequest
        ocrRecognizing = true
        imageLoad = scope.launch {
            try {
                val base64 = withContext(Dispatchers.IO) {
                    io.zer0.common.resultOf {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            stream.source().buffer().use { source ->
                                if (source.request(MAX_TRANSLATION_IMAGE_BYTES + 1L)) null
                                else ChannelMediaUtils.toCompactImageBase64(source.readByteArray())
                            }
                        }
                    }.getOrNull()
                }
                if (request != imageRequest) return@launch
                if (base64 == null) {
                    MuseToast.show(imageOpenError)
                    return@launch
                }
                viewModel.attachImage(base64)
                val ocrText = withContext(Dispatchers.IO) {
                    io.zer0.common.resultOf { ocrManager.recognize(uri, context) }.getOrNull()
                }
                if (request == imageRequest && !ocrText.isNullOrBlank()) viewModel.applyOcrText(ocrText)
            } finally {
                if (request == imageRequest) {
                    ocrRecognizing = false
                    imageLoad = null
                }
            }
        }
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = { TranslateTopBar(onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(pageScroll)
                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
        ) {
            // ── 源/目标语言选择条 ──
            LanguageSelectorBar(
                sourceLanguage = state.sourceLanguage,
                targetLanguage = state.targetLanguage,
                onSourceChange = { viewModel.updateSourceLanguage(it) },
                onTargetChange = { viewModel.updateTargetLanguage(it) },
                onSwap = {
                    // P3-12:源语言是「自动检测」时没有可交换的对象,给一句明确提示
                    if (!viewModel.swapLanguages()) {
                        MuseToast.show(context.getString(R.string.translate_page_swap_needs_source))
                    }
                },
                enabled = !state.translating,
            )

            // ── 原文输入区 ──
            SourceInputCard(
                text = state.inputText,
                translating = state.translating,
                onTextChange = { viewModel.updateInput(it) },
                onPaste = {
                    val clipText = readClipboardText(context)
                    if (viewModel.paste(clipText)) {
                        MuseToast.show(context.getString(R.string.translate_page_pasted))
                    } else {
                        MuseToast.show(context.getString(R.string.translate_page_clipboard_empty))
                    }
                },
                onClear = {
                    cancelImageLoad()
                    viewModel.clear()
                },
                onCopy = {
                    if (state.inputText.isNotBlank()) {
                        copyToClipboard(context, state.inputText)
                        MuseToast.show(context.getString(R.string.translate_page_copied))
                    }
                },
                onSpeak = {
                    if (!viewModel.speakSource()) {
                        MuseToast.show(context.getString(R.string.translate_page_tts_not_ready))
                    }
                },
                onTranslate = viewModel::translate,
                onOcr = { imagePicker.launchSafely("image/*", context) },
                ocrRecognizing = ocrRecognizing,
                onBatch = { showBatchDialog = true },
                onGlossary = { showGlossaryDialog = true },
                onStyle = { showStyleDialog = true },
                // v2.6.7: 停止朗读 —— stopSpeaking 之前零调用，长文念起来停不下
                onStopSpeaking = { viewModel.stopSpeaking() },
                // 2026-11-20(P1-16):多模态翻译的待翻译图片
                imageBase64 = state.pendingImageBase64,
                onRemoveImage = {
                    cancelImageLoad()
                    viewModel.clearImage()
                },
            )

            state.errorMessage?.let { error ->
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            // ── 译文结果区 ──
            TranslationResultCard(
                translatedText = state.translatedText,
                translating = state.translating,
                openingChat = openingChat,
                onCancel = viewModel::cancelTranslation,
                onCopy = {
                    if (state.translatedText.isNotBlank()) {
                        copyToClipboard(context, state.translatedText)
                        MuseToast.show(context.getString(R.string.translate_page_copied))
                    }
                },
                onSpeak = {
                    if (!viewModel.speakTranslated()) {
                        MuseToast.show(context.getString(R.string.translate_page_tts_not_ready))
                    }
                },
                onUseAsInput = {
                    cancelImageLoad()
                    viewModel.swapResultToInput()
                },
                onSendToNewChat = {
                    if (state.translatedText.isNotBlank()) {
                        if (!state.translating && !openingChat) onSendToNewChat(state.translatedText)
                    }
                },
            )

            // ── 翻译历史区 ──
            // §11-6: 收藏筛选在本地过，不改 state.history（“全部”还要能回得去），
            // 与朋友圈 favoritesOnly 同型。
            TranslateHistorySection(
                history = TranslateViewModel.historyForDisplay(
                    history = state.history,
                    favorites = state.favorites,
                    favoritesOnly = showFavoritesOnly,
                ),
                // 开关按完整历史判断是否显示（收藏为空时仍能切回全部）
                totalHistoryCount = state.history.size,
                favoritesOnly = showFavoritesOnly,
                onFavoritesOnlyChange = { showFavoritesOnly = it },
                onItemClick = { item ->
                    cancelImageLoad()
                    viewModel.loadHistoryItem(item)
                    scope.launch { pageScroll.animateScrollTo(0) }
                },
                onClearClick = { showClearHistoryDialog = true },
                onToggleFavorite = viewModel::toggleFavorite,
            )

            Spacer(Modifier.height(24.dp))
        }
    }

    // 清空历史二次确认弹窗
    if (showClearHistoryDialog) {
        MuseDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            title = stringResource(R.string.translate_page_history_clear_confirm),
            content = {
                Text(
                    text = stringResource(R.string.translation_clear_history_scope),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.translate_page_history_clear),
            onConfirm = {
                viewModel.clearHistory()
                showClearHistoryDialog = false
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showClearHistoryDialog = false },
            destructive = true,
        )
    }

    // 翻译风格选择弹窗
    if (showStyleDialog) {
        StylePickerDialog(
            currentStyle = state.translationStyle,
            customStyles = state.customStyles,
            onDismiss = { showStyleDialog = false },
            onSelect = { style ->
                viewModel.updateTranslationStyle(style)
                showStyleDialog = false
            },
            onManageCustomStyles = {
                showStyleDialog = false
                showCustomStyleDialog = true
            },
        )
    }

    // 批量翻译对话框
    if (showBatchDialog) {
        BatchTranslateDialog(
            translating = state.batchTranslating,
            results = state.batchResults,
            error = state.batchErrorMessage,
            targetLanguage = state.targetLanguage,
            onCancel = viewModel::cancelBatchTranslation,
            onInputChange = viewModel::clearBatchResults,
            onDismiss = {
                viewModel.cancelBatchTranslation()
                viewModel.clearBatchResults()
                showBatchDialog = false
            },
            onTranslate = { texts ->
                viewModel.translateBatch(texts, state.targetLanguage)
            },
            onCopyResults = { results ->
                val merged = results.joinToString("\n\n") { it.translated }
                copyToClipboard(context, merged)
                MuseToast.show(context.getString(R.string.translate_page_copied))
            },
        )
    }

    // 自定义风格管理对话框
    if (showCustomStyleDialog) {
        CustomStyleDialog(
            customStyles = state.customStyles,
            onDismiss = { showCustomStyleDialog = false },
            onAdd = { name, prompt ->
                if (name.isBlank()) {
                    MuseToast.show(context.getString(R.string.translate_page_custom_style_empty_name))
                } else {
                    viewModel.addCustomStyle(name, prompt)
                    MuseToast.show(context.getString(R.string.translate_page_custom_style_added))
                }
            },
            onRemove = { name ->
                if (viewModel.removeCustomStyle(name)) {
                    MuseToast.show(context.getString(R.string.translate_page_custom_style_removed))
                }
            },
        )
    }

    // 术语表管理对话框
    if (showGlossaryDialog) {
        GlossaryDialog(
            glossary = state.glossary,
            onDismiss = { showGlossaryDialog = false },
            onAdd = { original, translated ->
                viewModel.addGlossaryEntry(original, translated)
                MuseToast.show(context.getString(R.string.translate_page_glossary_added))
            },
            onRemove = { original ->
                if (viewModel.removeGlossaryEntry(original)) {
                    MuseToast.show(context.getString(R.string.translate_page_glossary_removed))
                }
            },
        )
    }
}

/**
 * 翻译页顶栏 — 大标题居中 + 返回。
 */
@Composable
private fun TranslateTopBar(onBack: () -> Unit) {
    MuseTopBar(
        title = stringResource(R.string.common_translate),
        onBack = onBack,
        largeTitle = false,
    )
}

/**
 * 顶部语言选择条 — 左右两个大胶囊,中间交换按钮。
 */
@Composable
private fun LanguageSelectorBar(
    sourceLanguage: String,
    targetLanguage: String,
    onSourceChange: (String) -> Unit,
    onTargetChange: (String) -> Unit,
    onSwap: () -> Unit,
    enabled: Boolean,
) {
    var showSourcePicker by rememberSaveable { mutableStateOf(false) }
    var showTargetPicker by rememberSaveable { mutableStateOf(false) }

    val sourcePicker: @Composable (Modifier) -> Unit = { modifier ->
        LanguageSelectorButton(
            label = stringResource(R.string.translate_page_source_language),
            value = translateLanguageDisplay(sourceLanguage, stringResource(R.string.translate_source_auto)),
            onClick = { showSourcePicker = true },
            enabled = enabled,
            modifier = modifier,
        )
    }
    val targetPicker: @Composable (Modifier) -> Unit = { modifier ->
        LanguageSelectorButton(
            label = stringResource(R.string.translate_page_target_language),
            value = translateLanguageDisplay(targetLanguage, stringResource(R.string.translate_source_auto)),
            onClick = { showTargetPicker = true },
            enabled = enabled,
            modifier = modifier,
        )
    }
    val swap: @Composable () -> Unit = {
        Surface(
            onClick = onSwap,
            enabled = enabled,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.size(MuseIconSizes.touchTarget),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    MuseIcons.swapHorizontal,
                    contentDescription = stringResource(R.string.translate_page_swap),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            }
        }
    }
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            sourcePicker(Modifier.fillMaxWidth())
            swap()
            targetPicker(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            sourcePicker(Modifier.weight(1f))
            swap()
            targetPicker(Modifier.weight(1f))
        }
    }

    if (showSourcePicker) {
        LanguagePickerDialog(
            title = stringResource(R.string.translate_page_source_language),
            selected = sourceLanguage,
            options = TranslateViewModel.SOURCE_LANGUAGES,
            onSelected = {
                onSourceChange(it)
                showSourcePicker = false
            },
            onDismiss = { showSourcePicker = false },
        )
    }

    if (showTargetPicker) {
        LanguagePickerDialog(
            title = stringResource(R.string.translate_page_target_language),
            selected = targetLanguage,
            options = TranslateViewModel.TARGET_LANGUAGES,
            onSelected = {
                onTargetChange(it)
                showTargetPicker = false
            },
            onDismiss = { showTargetPicker = false },
        )
    }
}

/**
 * 语言选择胶囊按钮 — 小标签 + 大语言名 + 下拉箭头。
 */
@Composable
private fun LanguageSelectorButton(label: String, value: String, onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    Surface(
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.surface,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = MuseIcons.chevronDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
    }
}

/**
 * 语言选择弹窗 — 复用 MuseDialog 保持整体风格。
 */
@Composable
private fun LanguagePickerDialog(
    title: String,
    selected: String,
    options: List<String>,
    onSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = title,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { option ->
                    val isSelected = option == selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelected(option) }
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = translateLanguageDisplay(option, stringResource(R.string.translate_source_auto)),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            // LAYOUT-01: 选项名取剩余宽度 + 限行(语言名可能较长),
                            // 防止被右侧勾选图标挤成一列。
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isSelected) {
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = MuseIcons.check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                    }
                }
            }
        },
        confirmText = stringResource(R.string.common_cancel),
        onConfirm = onDismiss,
        onDismiss = onDismiss,
        // 选语言只需要一个出口：MuseDialog 的 dismissText 默认也是一颗 Cancel，
        // 两颗同名按钮并排等于让用户猜哪颗才是"不选"
        dismissText = null,
    )
}

/**
 * 原文输入大卡片 — 按设计图展示源语言标签、字数、输入区与底部操作栏。
 *
 * 批量翻译、术语表、翻译风格、OCR 等高级能力收纳在"更多"菜单中。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SourceInputCard(
    text: String,
    translating: Boolean,
    onTextChange: (String) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onTranslate: () -> Unit,
    onOcr: () -> Unit,
    ocrRecognizing: Boolean,
    onBatch: () -> Unit,
    onGlossary: () -> Unit,
    onStyle: () -> Unit,
    /** v2.6.7: 停止朗读（由外层传入，本组件拿不到 viewModel）。 */
    onStopSpeaking: () -> Unit = {},
    /** 2026-11-20(P1-16):待翻译图片(JPEG base64,无 data: 前缀);null=纯文本翻译。 */
    imageBase64: String? = null,
    /** 移除待翻译图片。 */
    onRemoveImage: () -> Unit = {},
) {
    var expandedMore by remember { mutableStateOf(false) }

    Surface(
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            // 标题行：源语言标签 + 字数
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // LAYOUT-01: 标题取剩余宽度 + 限行,字数标注是定宽短文本,限 1 行。
                Text(
                    // 这里是输入原文的框，不是"源语言"——同一屏已经出现过两次源语言标签
                    text = stringResource(R.string.translate_page_source_text),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${text.length}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }

            // 2026-11-20(P1-16):待翻译图片缩略图。选图后立刻可见,
            // 解决"选完图回到页面一片空白、不知道有没有选上"的问题。
            if (imageBase64 != null) {
                val preview = remember(imageBase64) {
                    runCatching {
                        val bytes = android.util.Base64.decode(imageBase64, android.util.Base64.NO_WRAP)
                        android.graphics.BitmapFactory
                            .decodeByteArray(bytes, 0, bytes.size)
                            ?.asImageBitmap()
                    }.getOrNull()
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                ) {
                    if (preview != null) {
                        Image(
                            bitmap = preview,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(64.dp)
                                .clip(MuseShapes.medium),
                        )
                    }
                    Text(
                        text = stringResource(R.string.translate_page_image_attached),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        onClick = onRemoveImage,
                        contentDescription = stringResource(R.string.translate_page_image_remove),
                    )
                }
            }

            // 输入框
            MuseTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.translate_page_input_placeholder)) },
                minLines = 4,
                maxLines = 10,
                enabled = !translating,
            )

            // OCR 识别中提示
            AnimatedVisibility(
                visible = ocrRecognizing,
                enter = MuseMotion.fadeEnter(),
                exit = MuseMotion.fadeExit(),
            ) {
                Column {
                    MuseIndeterminateProgressBar(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Spacer(Modifier.height(MusePaddings.tightGap))
                    Text(
                        text = stringResource(R.string.translate_page_ocr_recognizing),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            MuseDivider(
                startIndent = 0.dp,
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )

            // 底部工具栏 + 主翻译按钮
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    ActionIconButton(
                        icon = MuseIcons.clipboard,
                        contentDescription = stringResource(R.string.translate_page_paste),
                        onClick = onPaste,
                        enabled = !translating,
                    )
                    ActionIconButton(
                        icon = MuseIcons.x,
                        contentDescription = stringResource(R.string.common_clear),
                        onClick = onClear,
                        enabled = !translating && (text.isNotEmpty() || imageBase64 != null),
                    )
                    ActionIconButton(
                        icon = MuseIcons.volume,
                        contentDescription = stringResource(R.string.translate_page_speak_source),
                        onClick = onSpeak,
                        enabled = !translating && text.isNotBlank(),
                    )
                    ActionIconButton(
                        icon = MuseIcons.camera,
                        contentDescription = stringResource(R.string.translate_page_ocr),
                        onClick = onOcr,
                        enabled = !translating && !ocrRecognizing,
                    )
                    Box {
                        ActionIconButton(
                            icon = MuseIcons.moreVertical,
                            contentDescription = stringResource(R.string.translate_page_more),
                            onClick = { expandedMore = true },
                            enabled = !translating,
                        )
                        TranslateMoreMenu(
                            expanded = expandedMore,
                            onDismiss = { expandedMore = false },
                            onCopySource = if (text.isNotBlank()) {
                                {
                                    expandedMore = false
                                    onCopy()
                                }
                            } else {
                                null
                            },
                            // v2.6.7: 停止朗读（stopSpeaking 之前零调用）
                            onStopSpeaking = {
                                expandedMore = false
                                onStopSpeaking()
                            },
                            onBatch = {
                                expandedMore = false
                                onBatch()
                            },
                            onGlossary = {
                                expandedMore = false
                                onGlossary()
                            },
                            onStyle = {
                                expandedMore = false
                                onStyle()
                            },
                        )
                    }
                }

                // 2026-11-20(P1-16):有图片时即使原文为空也可翻译（图片即输入）
                TranslateButton(
                    onClick = onTranslate,
                    enabled = !translating && !ocrRecognizing && (text.isNotBlank() || imageBase64 != null),
                )
            }
        }
    }
}

/**
 * "更多"下拉菜单 — 批量翻译、术语表、翻译风格。
 */
@Composable
private fun TranslateMoreMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onCopySource: (() -> Unit)?,
    onBatch: () -> Unit,
    onGlossary: () -> Unit,
    onStyle: () -> Unit,
    /** v2.6.7: 停止正在进行的朗读。 */
    onStopSpeaking: (() -> Unit)? = null,
) {
    MuseAnchoredMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        if (onCopySource != null) {
            MuseListItem(
                onClick = onCopySource,
                leadingContent = {
                    Icon(MuseIcons.copy, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                },
                headlineContent = { Text(stringResource(R.string.translation_copy_source)) },
            )
        }
        MuseListItem(
            onClick = onStyle,
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.languages,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            },
            headlineContent = { Text(stringResource(R.string.translate_page_style_label)) },
        )
        MuseListItem(
            onClick = onBatch,
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.calculator,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            },
            headlineContent = { Text(stringResource(R.string.translate_page_batch_translate)) },
        )
        MuseListItem(
            onClick = onGlossary,
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.bookOpen,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            },
            headlineContent = { Text(stringResource(R.string.translate_page_glossary)) },
        )
        // v2.6.7: 停止朗读 —— stopSpeaking 之前零调用，念长文时停不下来
        if (onStopSpeaking != null) {
            MuseListItem(
                onClick = onStopSpeaking,
                leadingContent = {
                    Icon(
                        imageVector = MuseIcons.stop,
                        contentDescription = null,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                },
                headlineContent = { Text(stringResource(R.string.translate_page_stop_speaking)) },
            )
        }
    }
}

/**
 * 主翻译按钮 — 胶囊主色按钮。
 */
@Composable
private fun TranslateButton(onClick: () -> Unit, enabled: Boolean) {
    MuseCapsuleButton(
        text = stringResource(R.string.common_translate),
        onClick = onClick,
        enabled = enabled,
        leadingIcon = MuseIcons.languages,
        fillWidth = false,
    )
}

/**
 * 译文结果大卡片 — 按设计图展示目标语言标签、译文与操作栏。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun TranslationResultCard(
    translatedText: String,
    translating: Boolean,
    openingChat: Boolean,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onUseAsInput: () -> Unit,
    onSendToNewChat: () -> Unit,
) {
    AnimatedVisibility(
        visible = translatedText.isNotBlank() || translating,
        enter = MuseMotion.fadeEnter(),
        exit = MuseMotion.fadeExit(),
    ) {
        Surface(
            shape = MuseShapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.translation_result_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )

                if (translating) {
                    MuseIndeterminateProgressBar(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_cancel),
                        onClick = onCancel,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }

                SelectionContainer {
                    Text(
                        text = translatedText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                MuseDivider(
                    startIndent = 0.dp,
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                        ActionIconButton(
                            icon = MuseIcons.copy,
                            contentDescription = stringResource(R.string.translate_page_copy),
                            onClick = onCopy,
                            enabled = !translating && translatedText.isNotBlank(),
                        )
                        ActionIconButton(
                            icon = MuseIcons.volume,
                            contentDescription = stringResource(R.string.translate_page_speak_result),
                            onClick = onSpeak,
                            enabled = !translating && translatedText.isNotBlank(),
                        )
                        ActionIconButton(
                            icon = MuseIcons.swapHorizontal,
                            contentDescription = stringResource(R.string.translate_page_use_as_input),
                            onClick = onUseAsInput,
                            enabled = !translating && translatedText.isNotBlank(),
                        )
                    }

                    MuseCapsuleButton(
                        text = stringResource(R.string.translation_open_chat_draft),
                        onClick = onSendToNewChat,
                        leadingIcon = MuseIcons.chat,
                        fillWidth = false,
                        loading = openingChat,
                        enabled = !translating && translatedText.isNotBlank(),
                    )
                }
            }
        }
    }
}

private const val MAX_TRANSLATION_IMAGE_BYTES = 32L * 1024 * 1024

@Composable
private fun ActionIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean,
) {
    MuseTactileButton(
        icon = icon,
        onClick = onClick,
        contentDescription = contentDescription,
        tint = if (enabled) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            // v1.0.28 修复: outline.copy(alpha=0.5f) 与背景过于接近,
            // 在浅色主题下看起来像空方框。改用 onSurfaceVariant 并保留 0.5f alpha,
            // 既表达 disabled 状态,又不会让用户误以为是无用占位。
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        },
        enabled = enabled,
        size = MuseIconSizes.touchTarget,
        iconSize = MuseIconSizes.iconMedium,
    )
}

// ── 剪贴板辅助函数 ──

/** 从系统剪贴板读取纯文本(可能为空)。 */
private fun readClipboardText(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = clipboard?.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

/** 将文本写入系统剪贴板。v2.4.6: 改为 internal 供翻译历史项复用。 */
internal fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("translation", text))
}
