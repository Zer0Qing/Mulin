package io.zer0.muse.ui.translate

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelMediaUtils
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleMediumStrong
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateScreen(
    onBack: () -> Unit,
    onSendToNewChat: (String) -> Unit = {},
    openingChat: Boolean = false,
    viewModel: TranslateViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val historyDeletion by viewModel.historyDeletion.collectAsStateWithLifecycle()
    val activeSpeech by viewModel.activeSpeech.collectAsStateWithLifecycle(initialValue = null)
    DisposableEffect(viewModel) {
        onDispose { viewModel.stopSpeaking() }
    }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val pageScroll = rememberLazyListState()
    val historyScroll = rememberLazyListState()
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var historyDeleteTarget by remember { mutableStateOf<TranslateViewModel.TranslateHistoryItem?>(null) }
    var historyDeleteGeneration by remember { mutableLongStateOf(0L) }
    var deletingHistoryItem by remember { mutableStateOf(false) }
    var restoringHistoryItem by remember { mutableStateOf(false) }
    BackHandler(enabled = showHistory) { showHistory = false }
    val ocrManager: io.zer0.muse.doc.OcrManager = koinInject()
    var showBatchDialog by rememberSaveable { mutableStateOf(false) }
    var showStyleDialog by remember { mutableStateOf(false) }
    var showCustomStyleDialog by remember { mutableStateOf(false) }
    var showGlossaryDialog by remember { mutableStateOf(false) }
    var ocrRecognizing by remember { mutableStateOf(false) }
    var imageLoad by remember { mutableStateOf<Job?>(null) }
    var imageRequest by remember { mutableLongStateOf(0L) }
    // §11-6: 翻译历史“仅看收藏”筛选。用 rememberSaveable，旋转/切后台回来不丢。
    var showFavoritesOnly by rememberSaveable { mutableStateOf(false) }
    var historyQuery by rememberSaveable { mutableStateOf("") }
    var searchAttempt by remember { mutableIntStateOf(0) }
    val keyword = historyQuery.trim()
    val searching = showHistory && keyword.isNotEmpty()
    val searchResults = if (searching) {
        key(viewModel, keyword, showFavoritesOnly, searchAttempt) {
            val results by remember { viewModel.observeHistoryMatches(keyword, showFavoritesOnly) }
                .collectAsStateWithLifecycle(initialValue = null)
            results
        }
    } else {
        null
    }
    val history = if (searching) {
        searchResults?.getOrNull().orEmpty()
    } else {
        TranslateViewModel.historyForDisplay(state.history, state.favorites, showFavoritesOnly)
    }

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
                                if (source.request(MAX_TRANSLATION_IMAGE_BYTES + 1L)) {
                                    null
                                } else {
                                    ChannelMediaUtils.toCompactImageBase64(source.readByteArray())
                                }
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
        topBar = {
            MuseTopBar(
                title = stringResource(if (showHistory) R.string.ui106_files_translation_history else R.string.common_translate),
                onBack = { if (showHistory) showHistory = false else onBack() },
                actions = {
                    if (!showHistory) {
                        MuseTactileButton(
                            icon = MuseIcons.history,
                            contentDescription = stringResource(R.string.ui106_files_translation_history),
                            onClick = {
                                focusManager.clearFocus()
                                showHistory = true
                            },
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            state = if (showHistory) historyScroll else pageScroll,
            modifier = Modifier
                .fillMaxSize()
                .testTag(if (showHistory) "ui106-files-translation-history" else "ui106-files-translation")
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        ) {
            if (!showHistory) {
                item(key = "translation") {
                    Column(
                        modifier = Modifier.padding(bottom = MusePaddings.contentGap),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
                    ) {
                        Ui106TranslationPanel {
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
                                activeSpeech = activeSpeech,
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
                                    }
                                },
                                onSpeak = {
                                    if (!viewModel.speakSource()) {
                                        MuseToast.show(context.getString(R.string.translate_page_tts_not_ready))
                                    }
                                },
                                onTranslate = {
                                    focusManager.clearFocus()
                                    viewModel.translate()
                                },
                                onOcr = { imagePicker.launchSafely("image/*", context) },
                                ocrRecognizing = ocrRecognizing,
                                onBatch = { showBatchDialog = true },
                                onGlossary = {
                                    if (viewModel.refreshGlossary()) {
                                        showGlossaryDialog = true
                                    } else {
                                        MuseToast.show(context.getString(R.string.settings_fix_load_failed))
                                    }
                                },
                                styleLabel = TranslateViewModel.translationStyleLabelResId(state.translationStyle)
                                    ?.let { stringResource(it) }
                                    ?: state.translationStyle.ifBlank { stringResource(R.string.translate_page_style_label) },
                                onStyle = { showStyleDialog = true },
                                onStopSpeaking = viewModel::stopSpeaking,
                                // 2026-11-20(P1-16):多模态翻译的待翻译图片
                                imageBase64 = state.pendingImageBase64,
                                onRemoveImage = {
                                    cancelImageLoad()
                                    viewModel.clearImage()
                                },
                            )
                        }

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
                                }
                            },
                            onSpeak = {
                                if (!viewModel.speakTranslated()) {
                                    MuseToast.show(context.getString(R.string.translate_page_tts_not_ready))
                                }
                            },
                            speaking = activeSpeech == TranslationSpeechSource.RESULT,
                            onStopSpeaking = { viewModel.stopSpeaking(TranslationSpeechSource.RESULT) },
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
                    }
                }
            } else {
                fun restore(item: TranslateViewModel.TranslateHistoryItem, sourceOnly: Boolean) {
                    if (restoringHistoryItem) return
                    restoringHistoryItem = true
                    scope.launch {
                        try {
                            focusManager.clearFocus()
                            cancelImageLoad()
                            if (viewModel.restoreHistoryEntry(item, sourceOnly)) {
                                pageScroll.requestScrollToItem(0)
                                showHistory = false
                            } else {
                                MuseToast.show(context.getString(R.string.ui107_notes_translation_unavailable))
                            }
                        } finally {
                            restoringHistoryItem = false
                        }
                    }
                }
                item(key = "history_filters") {
                    TranslateHistorySection(
                        hasHistory = state.history.isNotEmpty(),
                        favoritesOnly = showFavoritesOnly,
                        onFavoritesOnlyChange = { showFavoritesOnly = it },
                        query = historyQuery,
                        onQueryChange = { historyQuery = it },
                        canPrepareDeletion = historyDeletion == TranslateHistoryDeletion.Idle,
                        onDeleteRequest = { deletionScope ->
                            focusManager.clearFocus()
                            viewModel.prepareHistoryDeletion(deletionScope)
                        },
                    )
                }
                when {
                    searching && searchResults == null -> item { MuseIndeterminateProgressBar() }
                    searchResults?.isFailure == true -> item {
                        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                            Text(stringResource(R.string.ux89_trans_search_failed))
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_retry),
                                onClick = { searchAttempt++ },
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                            )
                        }
                    }
                    history.isEmpty() -> item { TranslateHistoryEmpty(searching, showFavoritesOnly) }
                    else -> items(history, key = { it.id }) { item ->
                        TranslateHistoryItemCard(
                            item = item,
                            onClick = { restore(item, sourceOnly = false) },
                            onToggleFavorite = { viewModel.toggleFavorite(item) },
                            onReuseSource = { restore(item, sourceOnly = true) },
                            onDelete = {
                                historyDeleteGeneration = ProcessWriteGate.generation
                                historyDeleteTarget = item
                            },
                        )
                    }
                }
            }
            item(key = "bottom") { Spacer(Modifier.height(MusePaddings.screen)) }
        }
    }

    TranslateHistoryDeletionDialog(
        deletion = historyDeletion,
        onConfirm = viewModel::confirmHistoryDeletion,
        onDismiss = viewModel::dismissHistoryDeletion,
    )

    historyDeleteTarget?.let { item ->
        MuseDialog(
            title = stringResource(R.string.ui107_notes_translation_delete),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(item.sourceText, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.ui107_notes_translation_delete_confirm))
                }
            },
            confirmText = stringResource(R.string.common_delete),
            destructive = true,
            confirmEnabled = !deletingHistoryItem,
            onDismissRequest = { if (!deletingHistoryItem) historyDeleteTarget = null },
            onConfirm = {
                if (!deletingHistoryItem) {
                    deletingHistoryItem = true
                    scope.launch {
                        try {
                            val removed = viewModel.removeHistoryEntry(item, historyDeleteGeneration)
                            historyDeleteTarget = null
                            if (!removed) {
                                MuseToast.show(context.getString(R.string.ui107_notes_translation_unavailable))
                            }
                        } finally {
                            deletingHistoryItem = false
                        }
                    }
                }
            },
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
                val saved = viewModel.addGlossaryEntry(original, translated)
                MuseToast.show(
                    context.getString(
                        if (saved) R.string.translate_page_glossary_added else R.string.settings_fix_save_failed,
                    ),
                )
                saved
            },
            onRemove = { original ->
                if (viewModel.removeGlossaryEntry(original)) {
                    MuseToast.show(context.getString(R.string.translate_page_glossary_removed))
                } else {
                    MuseToast.show(context.getString(R.string.settings_fix_delete_failed))
                }
            },
        )
    }
}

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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val pairWidth = MusePaddings.maxInlineWidth * 2 + MuseIconSizes.touchTarget + MusePaddings.contentGap * 2
        if (maxWidth < pairWidth * fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                sourcePicker(Modifier.fillMaxWidth())
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    targetPicker(Modifier.weight(1f))
                    swap()
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                sourcePicker(Modifier.weight(1f))
                swap()
                targetPicker(Modifier.weight(1f))
            }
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
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(MusePaddings.cardInner),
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
                    style = MaterialTheme.typography.titleMediumStrong,
                    color = MaterialTheme.colorScheme.onSurface,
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
            val auto = stringResource(R.string.translate_source_auto)
            MuseSelectionGroup {
                options.forEach { option ->
                    MuseChoiceRow(
                        title = translateLanguageDisplay(option, auto),
                        modifier = Modifier.fillMaxWidth(),
                        selected = option == selected,
                        onClick = { onSelected(option) },
                    )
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

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SourceInputCard(
    text: String,
    translating: Boolean,
    activeSpeech: TranslationSpeechSource?,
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
    styleLabel: String,
    onStyle: () -> Unit,
    onStopSpeaking: (TranslationSpeechSource) -> Unit,
    /** 2026-11-20(P1-16):待翻译图片(JPEG base64,无 data: 前缀);null=纯文本翻译。 */
    imageBase64: String? = null,
    /** 移除待翻译图片。 */
    onRemoveImage: () -> Unit = {},
) {
    var expandedMore by remember { mutableStateOf(false) }
    val speaking = activeSpeech == TranslationSpeechSource.SOURCE

    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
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
                            .size(MusePaddings.previewThumb)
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
            label = { Text(stringResource(R.string.translate_page_source_text)) },
            minLines = 3,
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
                    icon = if (speaking) MuseIcons.stop else MuseIcons.volume,
                    contentDescription = stringResource(
                        if (speaking) R.string.translate_page_stop_speaking else R.string.translate_page_speak_source,
                    ),
                    onClick = translationSpeechAction(speaking, onSpeak) { onStopSpeaking(TranslationSpeechSource.SOURCE) },
                    enabled = speaking || text.isNotBlank(),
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
                        onStopSpeaking = activeSpeech?.let { source ->
                            {
                                expandedMore = false
                                onStopSpeaking(source)
                            }
                        },
                        onBatch = {
                            expandedMore = false
                            onBatch()
                        },
                        onGlossary = {
                            expandedMore = false
                            onGlossary()
                        },
                    )
                }
            }

            // 2026-11-20(P1-16):有图片时即使原文为空也可翻译（图片即输入）
            Ui106TranslationStyleAction(styleLabel, enabled = !translating, onClick = onStyle)
            TranslateButton(
                onClick = onTranslate,
                enabled = !translating && !ocrRecognizing && (text.isNotBlank() || imageBase64 != null),
            )
        }
    }
}

@Composable
private fun TranslateMoreMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onCopySource: (() -> Unit)?,
    onBatch: () -> Unit,
    onGlossary: () -> Unit,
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

@Composable
private fun TranslateButton(onClick: () -> Unit, enabled: Boolean) {
    MuseCapsuleButton(
        text = stringResource(R.string.common_translate),
        onClick = onClick,
        enabled = enabled,
        size = MuseButtonSize.Compact,
        fillWidth = false,
    )
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun TranslationResultCard(
    translatedText: String,
    translating: Boolean,
    openingChat: Boolean,
    onCancel: () -> Unit,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onUseAsInput: () -> Unit,
    onSendToNewChat: () -> Unit,
    speaking: Boolean = false,
    onStopSpeaking: () -> Unit = {},
) {
    val hasResult = translatedText.isNotBlank()
    val reducedMotion = MuseMotion.isReducedMotion()
    val resultMotion = if (reducedMotion) null else {
        val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS, MuseAnimation.EaseOutCubic)
        updateTransition(hasResult, label = "translationResult").animateFloat(
            transitionSpec = { if (targetState) spec else snap() },
            label = "translationTextAlpha",
        ) { if (it) 1f else MuseAlpha.mutedSurface }
    }
    AnimatedVisibility(
        visible = hasResult || translating || speaking,
        enter = if (reducedMotion) EnterTransition.None else MuseMotion.fadeEnter(MuseAnimation.FAST_MS),
        exit = if (reducedMotion) ExitTransition.None else MuseMotion.fadeExit(MuseAnimation.FAST_MS),
    ) {
        Ui106TranslationPanel {
            val canUseResult = !translating && hasResult
            var showResultActions by remember(canUseResult, speaking) { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.translation_result_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (canUseResult) {
                    ActionIconButton(
                        icon = MuseIcons.copy,
                        contentDescription = stringResource(R.string.translate_page_copy),
                        onClick = onCopy,
                        enabled = true,
                    )
                }
                if (canUseResult || speaking) {
                    Box {
                        ActionIconButton(
                            icon = MuseIcons.moreVertical,
                            contentDescription = stringResource(R.string.translate_page_more),
                            onClick = { showResultActions = true },
                            enabled = true,
                        )
                        MuseAnchoredMenu(showResultActions, { showResultActions = false }, alignEnd = true) {
                            MuseListItem(
                                onClick = {
                                    showResultActions = false
                                    translationSpeechAction(speaking, onSpeak, onStopSpeaking)()
                                },
                                headlineContent = {
                                    Text(
                                        stringResource(
                                            if (speaking) R.string.translate_page_stop_speaking else R.string.translate_page_speak_result,
                                        ),
                                    )
                                },
                            )
                            if (canUseResult) {
                                MuseListItem(
                                    onClick = {
                                        showResultActions = false
                                        onUseAsInput()
                                    },
                                    headlineContent = { Text(stringResource(R.string.translate_page_use_as_input)) },
                                )
                                MuseListItem(
                                    onClick = if (openingChat) null else {
                                        {
                                            showResultActions = false
                                            onSendToNewChat()
                                        }
                                    },
                                    headlineContent = { Text(stringResource(R.string.translation_open_chat_draft)) },
                                )
                            }
                        }
                    }
                }
            }
            if (translating || openingChat) {
                MuseIndeterminateProgressBar(modifier = Modifier.fillMaxWidth())
            }
            if (translating) {
                MuseCapsuleButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onCancel,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
            if (hasResult) {
                SelectionContainer {
                    Text(
                        text = translatedText,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = resultMotion?.value ?: 1f },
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
private fun readClipboardText(context: Context): String? = try {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = clipboard?.primaryClip
    if (clip == null || clip.itemCount == 0) null else clip.getItemAt(0).coerceToText(context)?.toString()
} catch (_: RuntimeException) {
    null
}

/** 将文本写入系统剪贴板。v2.4.6: 改为 internal 供翻译历史项复用。 */
internal fun copyToClipboard(context: Context, text: String, success: Int = R.string.translate_page_copied) {
    val copied = writeTranslationClipboard(context, text)
    MuseToast.show(context.getString(if (copied) success else R.string.chat_copy_failed))
}

internal fun writeTranslationClipboard(context: Context, text: String): Boolean = try {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    if (clipboard == null || text.isBlank()) {
        false
    } else {
        clipboard.setPrimaryClip(ClipData.newPlainText("translation", text))
        true
    }
} catch (_: RuntimeException) {
    false
}

internal fun translationSpeechAction(speaking: Boolean, speak: () -> Unit, stop: () -> Unit): () -> Unit =
    if (speaking) stop else speak
