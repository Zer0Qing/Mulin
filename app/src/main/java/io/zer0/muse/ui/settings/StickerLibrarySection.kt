package io.zer0.muse.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.STICKER_FREQ_FREQUENT
import io.zer0.muse.data.STICKER_FREQ_NORMAL
import io.zer0.muse.data.STICKER_FREQ_OCCASIONALLY
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.sticker.STICKER_DEFAULT_CATEGORY
import io.zer0.muse.data.sticker.StickerDraft
import io.zer0.muse.data.sticker.StickerItem
import io.zer0.muse.data.sticker.StickerLibraryRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseStickerSizes
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import androidx.compose.foundation.lazy.items as lazyItems

/**
 * v1.95: 表情包库管理区 — 启用开关 + 发送概率 + 导入 zip + 分类筛选 + 预览网格。
 *
 * 外层是 LazyColumn,这里用 FlowRow(而非 LazyVerticalGrid)布局预览网格,
 * 避免嵌套滚动冲突。表情包库存储独立于 Room,通过 [StickerLibraryRepository]
 * 读写 filesDir/stickers 目录。
 *
 * 交互:
 *  - 启用开关:控制 AI 回复时是否可发送表情包
 *  - 发送概率:0-100 连续滑块,AI 每次回复时有此概率调用 send_sticker
 *  - 导入 zip:通过 SAF 选取 zip,按文件夹结构自动分类
 *  - 分类胶囊:首个为"全部",其余为各分类;点击切换筛选
 *  - 预览网格:80x80dp 缩略图,长按弹删除确认对话框
 *  - 空态:灰色图标 + 标题 + 副标题
 *
 * @param settings 设置仓库(读写 sticker_enabled / sticker_frequency)
 * @param scope 协程作用域(发起导入/删除/保存操作)
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun StickerLibrarySection(settings: SettingsRepository, scope: CoroutineScope) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val stickerRepo: StickerLibraryRepository = koinInject()
    val stickerEnabled by settings.stickerEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    // v2.x: 发送频率档位(标记链路;替代旧发送概率)
    val stickerFrequency by settings.stickerFrequencyFlow.collectAsStateWithLifecycle(initialValue = STICKER_FREQ_NORMAL)

    // 刷新触发器:导入/删除后自增以重新加载分类与列表
    var refreshTrigger by remember { mutableStateOf(0) }
    // 当前选中分类;空字符串表示"全部"
    var selectedCategory by rememberSaveable { mutableStateOf("") }
    // 待删除的表情包项(非 null 时弹删除确认对话框)
    var pendingDelete by remember { mutableStateOf<StickerItem?>(null) }
    // v1.0.52: 点击预览的表情包项(非 null 时弹全屏查看器)
    var previewItem by remember { mutableStateOf<StickerItem?>(null) }
    // v1.112 (F1-F2): 批量删除模式
    var batchDeleteMode by remember { mutableStateOf(false) }
    val selectedIds = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    // v1.112: 批量删除/清空确认
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    var categories by remember { mutableStateOf<List<String>>(emptyList()) }
    var stickers by remember { mutableStateOf<List<StickerItem>>(emptyList()) }
    var catalogLoading by remember { mutableStateOf(true) }
    var catalogFailed by remember { mutableStateOf(false) }
    LaunchedEffect(refreshTrigger, selectedCategory) {
        catalogLoading = true
        catalogFailed = false
        try {
            val refreshedCategories = stickerRepo.listCategories()
            val category = selectedCategory.takeIf { it in refreshedCategories }
            val refreshedStickers = stickerRepo.listStickers(category)
            categories = refreshedCategories
            stickers = refreshedStickers
            val existingIds = refreshedStickers.mapTo(HashSet()) { it.id }
            selectedIds.keys.toList().filterNot { it in existingIds }.forEach { selectedIds.remove(it) }
            if (selectedCategory.isNotBlank() && category == null) selectedCategory = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("StickerLibrary", "Could not load sticker library", e)
            catalogFailed = true
        } finally {
            catalogLoading = false
        }
    }
    LaunchedEffect(selectedCategory) {
        batchDeleteMode = false
        selectedIds.clear()
    }
    BackHandler(enabled = batchDeleteMode) {
        batchDeleteMode = false
        selectedIds.clear()
    }

    // 导入选择器：不再用 MIME 挡路（表情包重做 P2）。
    // 市面素材的形态是 docx / pptx / pdf / zip / 图片，而各家文件管理器对 Office 与
    // 新式图片报的 MIME 五花八门（octet-stream、甚至空），一旦过滤器挡住，
    // 用户连"选中它试试"的机会都没有。类型判定交给 importUri 按魔数判，错误信息更准。
    // v1.0.54: 改用 importUri(自动识别 zip/图片) + 进度回调,老设备导入大包需要可见反馈
    var importingSticker by remember { mutableStateOf(false) }
    var importingFromGallery by remember { mutableStateOf(false) }
    var stickerImportProgress by remember { mutableStateOf<Float?>(null) }
    var stickerImportText by remember { mutableStateOf("") }
    // 重命名此包：只有正在看某个包时才有意义（包=分类=目录）
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    // 长按某张：一个面板里给出配文、挪包、删除三件事
    var itemActions by remember { mutableStateOf<StickerItem?>(null) }
    var actionCaption by remember { mutableStateOf("") }
    var actionTarget by remember { mutableStateOf("") }
    // 整包导出（表情包重做 P4）：保存位置交给 SAF，用户选哪儿就写哪儿，
    // 不需要"所有文件访问"那种大权限
    val exportCategory = rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/zip"),
        ) { uri ->
            val category = exportCategory.value
            exportCategory.value = null
            if (uri == null) return@rememberLauncherForActivityResult
            if (category.isNullOrBlank()) {
                MuseToast.show(localizedResources.getString(R.string.deck_export_failed), 3500)
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stickerRepo.exportCategoryZip(category, stream).getOrThrow()
                    } ?: error(localizedResources.getString(R.string.settings_sticker_export_location_failed))
                }.onSuccess { count ->
                    MuseToast.show(localizedResources.getString(R.string.settings_sticker_export_done, category, count))
                }.onFailure { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    MuseToast.show(localizedResources.getString(R.string.deck_export_failed), 3500)
                }
            }
        }

    // 导入预览：文档/PDF 先解析成草稿，勾过再入库（表情包重做 P3）
    var reviewDraft by remember { mutableStateOf<StickerDraft?>(null) }
    var pendingFile by remember { mutableStateOf<StickerFilePreview?>(null) }
    var pendingGallery by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val importLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null || importingFromGallery || importingSticker) return@rememberLauncherForActivityResult
            importingSticker = true
            stickerImportProgress = null
            stickerImportText = ""
            scope.launch {
                // 文档与 PDF：先解析成草稿给用户看（自动挑图与自动切格都可能出错，
                // 而"错"是数字判不出来的，只能让人勾一下）
                val prepared = stickerRepo.prepareUri(uri)
                if (prepared.isSuccess) {
                    val draft = prepared.getOrNull()
                    if (draft != null) {
                        reviewDraft = draft
                        importingSticker = false
                        stickerImportProgress = null
                        return@launch
                    }
                }
                pendingFile = stickerFilePreview(context, uri)
                importingSticker = false
                stickerImportProgress = null
            }
        }

    val galleryLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isNullOrEmpty() || importingFromGallery || importingSticker) return@rememberLauncherForActivityResult
            pendingGallery = uris
        }

    pendingFile?.let { file ->
        StickerSelectionReview(
            title = stringResource(R.string.settings_sticker_upload),
            summary = file.name ?: stringResource(R.string.settings141_chat_sticker_file),
            images = if (file.image) listOf(file.uri) else emptyList(),
            onClose = { pendingFile = null },
            onImport = {
                if (pendingFile == file) {
                    pendingFile = null
                    importingSticker = true
                    scope.launch {
                        val uri = file.uri
                        try {
                            stickerRepo.importUri(uri) { phase, done, total ->
                                stickerImportProgress =
                                    if (total != null && total > 0) {
                                        (done.toFloat() / total).coerceIn(0f, 1f)
                                    } else {
                                        null
                                    }
                                stickerImportText =
                                    if (total != null && total > 0) {
                                        "$phase $done/$total"
                                    } else {
                                        localizedResources.getString(R.string.settings_sticker_import_progress, phase, done)
                                    }
                            }
                                .onSuccess { count ->
                                    MuseToast.show(localizedResources.getString(R.string.settings_sticker_imported, count))
                                    refreshTrigger++
                                }
                                .onError { msg, _ ->
                                    MuseToast.show(localizedResources.getString(R.string.settings_sticker_import_failed, msg), 3500)
                                }
                        } finally {
                            importingSticker = false
                            stickerImportProgress = null
                        }
                    }
                }
            },
        )
    }
    if (pendingGallery.isNotEmpty()) {
        val images = pendingGallery
        val category = selectedCategory.ifBlank { null }
        StickerSelectionReview(
            title = stringResource(R.string.settings_sticker_review_title, images.size),
            summary = stringResource(
                R.string.settings141_chat_sticker_pack,
                stickerCategoryDisplay(category ?: STICKER_DEFAULT_CATEGORY, stringResource(R.string.sticker_category_default)),
            ),
            images = images,
            onClose = { pendingGallery = emptyList() },
            onImport = {
                if (pendingGallery.isNotEmpty()) {
                    pendingGallery = emptyList()
                    importingFromGallery = true
                    scope.launch {
                        try {
                            stickerRepo.importImages(images, category)
                                .onSuccess { count ->
                                    MuseToast.show(localizedResources.getString(R.string.settings_sticker_imported, count))
                                    refreshTrigger++
                                }
                                .onError { msg, _ ->
                                    MuseToast.show(localizedResources.getString(R.string.settings_sticker_import_failed, msg), 3500)
                                }
                        } finally {
                            importingFromGallery = false
                        }
                    }
                }
            },
        )
    }

    var libraryMenuOpen by remember { mutableStateOf(false) }
    val importBusy = importingSticker || importingFromGallery
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        CardGroup(title = { Text(stringResource(R.string.ui106_conversation_sticker_usage)) }) {
            switchItem(
                key = "sticker_enabled",
                title = stringResource(R.string.settings_sticker_enabled),
                checked = stickerEnabled,
                onCheckedChange = { v -> scope.launch { settings.saveStickerEnabled(v) } },
                leadingContent = {
                    Icon(
                        imageVector = MuseIcons.sticker,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                    )
                },
            )
            content(key = "sticker_frequency") {
                val frequencies = listOf(
                    STICKER_FREQ_OCCASIONALLY to R.string.settings_sticker_freq_occasional,
                    STICKER_FREQ_NORMAL to R.string.settings_sticker_freq_normal,
                    STICKER_FREQ_FREQUENT to R.string.settings_sticker_freq_frequent,
                )
                if (!stickerEnabled) {
                    Ui106SearchModelNote(
                        stringResource(R.string.settings141_chat_sticker_frequency),
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        announce = true,
                    )
                }
                SettingsSegmentedRow(
                    icon = MuseIcons.sliders,
                    title = stringResource(R.string.settings_sticker_frequency),
                    options = frequencies.map { (_, label) -> stringResource(label) },
                    selectedIndex = frequencies.indexOfFirst { (value, _) -> value == stickerFrequency }
                        .takeIf { it >= 0 } ?: 1,
                    onSelectedChange = { index ->
                        scope.launch {
                            settings.saveStickerFrequency(frequencies[index].first)
                            if (!stickerEnabled) settings.saveStickerEnabled(true)
                        }
                    },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.ui106_conversation_sticker_library),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                if (!catalogLoading && !catalogFailed && stickers.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.ui106_conversation_sticker_count, stickers.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (batchDeleteMode) {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_sticker_batch_done),
                    onClick = {
                        batchDeleteMode = false
                        selectedIds.clear()
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            } else if ((categories.isNotEmpty() || stickers.isNotEmpty()) && !catalogLoading && !catalogFailed) {
                Box {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        contentDescription = stringResource(R.string.ui106_conversation_sticker_manage),
                        onClick = { libraryMenuOpen = true },
                        size = MuseIconSizes.touchTarget,
                    )
                    MuseAnchoredMenu(
                        expanded = libraryMenuOpen,
                        onDismissRequest = { libraryMenuOpen = false },
                        alignEnd = true,
                    ) {
                        MuseActionSheetRow(
                            icon = MuseIcons.trash,
                            text = stringResource(R.string.settings141_chat_sticker_clear),
                            contentColor = MaterialTheme.colorScheme.error,
                            onClick = {
                                libraryMenuOpen = false
                                showClearAllConfirm = true
                            },
                        )
                    }
                }
            }
        }
        if (!batchDeleteMode) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_sticker_upload),
                    onClick = { importLauncher.launchSafely(arrayOf("*/*"), context) },
                    enabled = !importBusy,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_sticker_add_from_gallery),
                    onClick = { galleryLauncher.launchSafely(arrayOf("image/*"), context) },
                    enabled = !importBusy,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
                if (stickers.isNotEmpty() && !catalogLoading && !catalogFailed) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_sticker_batch_delete),
                        onClick = { batchDeleteMode = true },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }
            }
        }
        if (importBusy) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                val progress = stickerImportProgress
                if (progress != null) {
                    MuseProgressBar(progress)
                } else {
                    MuseIndeterminateProgressBar()
                }
                if (importingSticker && stickerImportText.isNotBlank()) {
                    Text(
                        text = stickerImportText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }

        // 分类胶囊标签(仅当有表情包时才显示)。
        // 分类数量来自导入内容，必须有界；否则会把下方预览网格推出可视区域。
        if (categories.isNotEmpty() || selectedCategory.isNotBlank()) {
            LazyRow(
                modifier = Modifier
                    .selectableGroup()
                    .fillMaxWidth()
                    .heightIn(min = MusePaddings.touchTarget),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                item(key = "all") {
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = selectedCategory.isBlank(),
                        onClick = { selectedCategory = "" },
                        label = stringResource(R.string.common_all),
                    )
                }
                lazyItems(categories, key = { "cat:$it" }) { cat ->
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = stickerCategoryDisplay(cat, stringResource(R.string.sticker_category_default)),
                    )
                }
            }
        }

        if (selectedCategory in categories && !batchDeleteMode && !catalogFailed) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_sticker_rename_pack),
                    onClick = {
                        renameText = selectedCategory
                        showRenameDialog = true
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_sticker_export_pack),
                    onClick = {
                        exportCategory.value = selectedCategory
                        exportLauncher.launchSafely(selectedCategory + ".zip", context)
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        }

        // 预览网格 / 空态
        if (catalogFailed) {
            MuseErrorStateBox(
                message = stringResource(R.string.ui106_conversation_sticker_load_failed),
                onRetry = { refreshTrigger++ },
            )
        } else if (catalogLoading) {
            MuseLoadingState()
        } else if (stickers.isEmpty()) {
            Box(
                modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        // 空态说的是"这个包里还没有贴纸",图形就该是贴纸而不是图片。
                        imageVector = MuseIcons.sticker,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(MuseIconSizes.touchTarget),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_sticker_empty_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.settings_sticker_empty_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            // v1.112 (F5): 用 LazyVerticalGrid 替代 FlowRow,懒加载 600 张不卡顿
            // 高度固定为 3 行(240dp),内部可滚动;加 key 让 Compose 精准重组
            val gridColumns = GridCells.Adaptive(MuseStickerSizes.thumbnail)
            LazyVerticalGrid(
                columns = gridColumns,
                modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = MuseStickerSizes.gridHeight),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(
                    items = stickers,
                    key = { it.id },
                ) { item ->
                    val file = stickerRepo.getStickerFileByPath(item.relativePath)
                    val isSelected = selectedIds[item.id] == true
                    Box(
                        modifier =
                        Modifier
                            .size(MuseStickerSizes.thumbnail)
                            .clip(MuseShapes.medium)
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                            )
                            .semantics {
                                if (batchDeleteMode) selected = isSelected
                            }
                            .combinedClickable(
                                onClick = {
                                    if (batchDeleteMode) {
                                        if (isSelected) selectedIds.remove(item.id) else selectedIds[item.id] = true
                                    } else {
                                        // v1.0.52: 非批量模式点击预览大图
                                        previewItem = item
                                    }
                                },
                                onLongClickLabel = stringResource(R.string.settings_sticker_actions_title),
                                onLongClick = if (batchDeleteMode) null else ({
                                    itemActions = item
                                    actionCaption = item.caption.orEmpty()
                                    actionTarget = item.category
                                }),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model =
                            coil.request.ImageRequest.Builder(context)
                                .data(file)
                                // v1.112 (F5): 限制解码尺寸为 80dp,避免大图全分辨率解码浪费内存
                                .size(160)
                                .crossfade(false)
                                .build(),
                            contentDescription = item.fileName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        // v1.112 (F1-F2): 批量删除模式下的选中蒙层
                        if (batchDeleteMode && isSelected) {
                            Box(
                                modifier =
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = MuseIcons.check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    }
                }
            }
            // v1.112 (F1-F2): 批量删除模式下,底部显示删除按钮
            if (batchDeleteMode && selectedIds.isNotEmpty()) {
                Surface(
                    onClick = { showBatchDeleteConfirm = true },
                    color = MaterialTheme.colorScheme.error,
                    shape = MuseShapes.pill,
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_sticker_delete_selected, selectedIds.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onError,
                        textAlign = TextAlign.Center,
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                    )
                }
            }
        }
    }

    // 删除确认对话框(长按表情包后弹出)
    pendingDelete?.let { item ->
        MuseDialog(
            onDismissRequest = { pendingDelete = null },
            title = stringResource(R.string.settings_sticker_delete_confirm),
            content = { Text(item.fileName) },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                scope.launch {
                    pendingDelete = null
                    if (!stickerRepo.deleteSticker(item.id)) {
                        MuseToast.show(localizedResources.getString(R.string.chat_message_delete_failed))
                    }
                    refreshTrigger++
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { pendingDelete = null },
            destructive = true,
        )
    }

    // v1.0.52: 点击大图预览(复用聊天消息的全屏媒体查看器)
    previewItem?.let { item ->
        val file = stickerRepo.getStickerFileByPath(item.relativePath)
        FullScreenMediaViewer(
            images = listOf("file://${file.absolutePath}"),
            initialIndex = 0,
            onDismiss = { previewItem = null },
        )
    }

    // v1.112 (F1-F2): 批量删除确认
    if (showBatchDeleteConfirm && selectedIds.isNotEmpty()) {
        val count = selectedIds.size
        MuseDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = stringResource(R.string.settings_sticker_batch_confirm_title),
            content = { Text(stringResource(R.string.settings_sticker_batch_confirm_content, count)) },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                scope.launch {
                    val ids = selectedIds.keys.toSet()
                    showBatchDeleteConfirm = false
                    val deleted = stickerRepo.deleteStickers(ids)
                    val message = if (deleted == ids.size) {
                        localizedResources.getString(R.string.settings_sticker_deleted_toast, deleted)
                    } else {
                        localizedResources.getString(R.string.theme_sticker_delete_incomplete, deleted)
                    }
                    MuseToast.show(message)
                    selectedIds.clear()
                    batchDeleteMode = false
                    refreshTrigger++
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showBatchDeleteConfirm = false },
            destructive = true,
        )
    }

    // v1.112 (F1-F2): 清空全部确认
    if (showClearAllConfirm) {
        MuseDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = stringResource(R.string.settings_sticker_clear_all_title),
            content = { Text(stringResource(R.string.settings_sticker_clear_all_confirm_content)) },
            confirmText = stringResource(R.string.settings141_chat_sticker_clear),
            onConfirm = {
                scope.launch {
                    showClearAllConfirm = false
                    val result = stickerRepo.clearWithResult()
                    val message = if (result.failed == 0) {
                        localizedResources.getString(R.string.settings_sticker_cleared_toast, result.deleted)
                    } else {
                        localizedResources.getString(R.string.theme_sticker_delete_incomplete, result.deleted)
                    }
                    MuseToast.show(message)
                    selectedIds.clear()
                    batchDeleteMode = false
                    refreshTrigger++
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showClearAllConfirm = false },
            destructive = true,
        )
    }

    // 重命名表情包（改的是分类名 = 目录名）
    if (showRenameDialog) {
        val from = selectedCategory
        MuseDialog(
            onDismissRequest = { showRenameDialog = false },
            title = stringResource(R.string.settings_sticker_rename_title),
            content = {
                MuseTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text(stringResource(R.string.settings_sticker_rename_pack)) },
                    singleLine = true,
                )
            },
            confirmText = stringResource(R.string.common_confirm),
            confirmEnabled = renameText.trim('.', ' ').isNotBlank() && stickerRepo.safeCategoryName(renameText) != from,
            onConfirm = {
                val name = stickerRepo.safeCategoryName(renameText)
                showRenameDialog = false
                scope.launch {
                    stickerRepo.renameCategory(from, name)
                        .onSuccess {
                            selectedCategory = name
                            MuseToast.show(localizedResources.getString(R.string.settings_sticker_action_saved))
                            refreshTrigger++
                        }
                        .onError { msg, _ ->
                            MuseToast.show(localizedResources.getString(R.string.settings_sticker_action_failed, msg), 3500)
                        }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showRenameDialog = false },
        )
    }

    // 导入预览（表情包重做 P3）：把自动挑出来/切出来的图摊开给人勾
    reviewDraft?.let { draft ->
        StickerReviewDialog(
            draft = draft,
            stickerRepo = stickerRepo,
            scope = scope,
            onDraftChange = { if (reviewDraft?.id == draft.id) reviewDraft = it },
            onImported = { refreshTrigger++ },
        )
    }

    // 单张操作：改配文、挪到别的包（填新名字等于新建包）、删除
    itemActions?.let { target ->
        MuseDialog(
            onDismissRequest = { itemActions = null },
            title = stringResource(R.string.settings_sticker_actions_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.settings_sticker_actions_hint,
                            stickerCategoryDisplay(target.category, stringResource(R.string.sticker_category_default)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MuseTextField(
                        value = actionCaption,
                        onValueChange = { actionCaption = it },
                        label = { Text(stringResource(R.string.settings_sticker_caption_label)) },
                        singleLine = true,
                    )
                    MuseTextField(
                        value = actionTarget,
                        onValueChange = { actionTarget = it },
                        label = { Text(stringResource(R.string.settings_sticker_move_target_label)) },
                        singleLine = true,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 包内顺序（表情包重做 P4 最后一项）：改完就收面板，让用户在网格里看到新位置
                        MuseCapsuleButton(
                            text = stringResource(R.string.settings_sticker_move_up),
                            onClick = {
                                itemActions = null
                                scope.launch {
                                    stickerRepo.moveStickerInCategory(target.id, -1)
                                    refreshTrigger++
                                }
                            },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            modifier = Modifier.weight(1f),
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.settings_sticker_move_down),
                            onClick = {
                                itemActions = null
                                scope.launch {
                                    stickerRepo.moveStickerInCategory(target.id, 1)
                                    refreshTrigger++
                                }
                            },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_delete),
                        onClick = {
                            itemActions = null
                            pendingDelete = target
                        },
                        destructive = true,
                        fillWidth = true,
                    )
                }
            },
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = {
                val destination = actionTarget.trim().takeIf { it.isNotEmpty() && it != target.category }
                val caption = actionCaption
                itemActions = null
                scope.launch {
                    val saved = stickerRepo.editSticker(target.id, caption, destination)
                    val message = if (saved) R.string.settings_sticker_action_saved else R.string.theme_sticker_update_failed
                    MuseToast.show(localizedResources.getString(message))
                    refreshTrigger++
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { itemActions = null },
        )
    }
}

/**
 * 贴纸设置整块：分组标题 + 库管理。
 *
 * 包成单个 composable，调用方只需一个 item，避免把页面方法撑长。
 */
@Composable
internal fun StickerSettingsSection(settings: SettingsRepository, scope: CoroutineScope) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        Text(
            text = stringResource(R.string.settings_chat_sticker_section),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StickerLibrarySection(settings = settings, scope = scope)
    }
}

/** 分类名要和目录、清单里的值对得上，所以只在展示这一步换成当前语言的默认标签。 */
private fun stickerCategoryDisplay(category: String, defaultLabel: String): String =
    if (category == STICKER_DEFAULT_CATEGORY) defaultLabel else category

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StickerReviewDialog(
    draft: StickerDraft,
    stickerRepo: StickerLibraryRepository,
    scope: CoroutineScope,
    onDraftChange: (StickerDraft?) -> Unit,
    onImported: () -> Unit,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var downloadingOriginals by remember(draft.id) { mutableStateOf(false) }
    var reviewKept by remember(draft.id) { mutableStateOf(draft.items.map { it.token }.toSet()) }
    val kept = reviewKept
    MuseDialog(
        onDismissRequest = {
            stickerRepo.cancelDraft(draft.id)
            onDraftChange(null)
        },
        title = stringResource(R.string.settings_sticker_review_title, draft.items.size),
        content = {
            Column {
                Text(
                    text = stringResource(
                        R.string.settings_sticker_review_hint,
                        stickerCategoryDisplay(draft.category, stringResource(R.string.sticker_category_default)),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(MuseSpacing.sm))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(MuseStickerSizes.gridHeight),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                ) {
                    items(draft.items, key = { it.token }) { entry ->
                        val selected = entry.token in kept
                        Box(
                            modifier = Modifier
                                .size(MuseStickerSizes.thumbnail)
                                .clip(MuseShapes.medium)
                                .background(
                                    if (selected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    },
                                )
                                .combinedClickable(
                                    onClick = {
                                        reviewKept = if (selected) {
                                            kept - entry.token
                                        } else {
                                            kept + entry.token
                                        }
                                    },
                                ),
                            contentAlignment = Alignment.BottomEnd,
                        ) {
                            AsyncImage(
                                model = coil.request.ImageRequest.Builder(context)
                                    .data(entry.file)
                                    .size(160)
                                    .crossfade(false)
                                    .build(),
                                contentDescription = entry.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (selected) {
                                Icon(
                                    imageVector = MuseIcons.check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(MuseStickerSizes.checkInset)
                                        .size(MuseIconSizes.iconSmallTiny),
                                )
                            }
                        }
                    }
                }
                val linkCount = draft.items.count { it.token in kept && it.sourceUrl != null }
                    .coerceAtMost(io.zer0.muse.data.sticker.StickerUrlFetch.MAX_BATCH_ITEMS)
                if (linkCount > 0) {
                    Spacer(Modifier.height(MuseSpacing.sm))
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_sticker_download_originals, linkCount),
                        onClick = {
                            downloadingOriginals = true
                            scope.launch {
                                stickerRepo.downloadDraftOriginals(draft.id, kept)
                                    .onSuccess { (replaced, failures) ->
                                        MuseToast.show(
                                            localizedResources.getString(
                                                R.string.settings_sticker_download_result,
                                                replaced,
                                                failures.size,
                                            ),
                                            3000,
                                        )
                                        // 重新加载草稿：缩略图要换成刚下的原图
                                        onDraftChange(stickerRepo.draftOf(draft.id))
                                    }
                                    .onError { msg, _ ->
                                        MuseToast.show(
                                            localizedResources.getString(R.string.settings_sticker_import_failed, msg),
                                            3500,
                                        )
                                    }
                                downloadingOriginals = false
                            }
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        enabled = !downloadingOriginals,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.settings_sticker_review_import, kept.size),
        confirmEnabled = kept.isNotEmpty() && !downloadingOriginals,
        onConfirm = {
            onDraftChange(null)
            scope.launch {
                stickerRepo.commitDraft(draft.id, kept)
                    .onSuccess { count ->
                        MuseToast.show(localizedResources.getString(R.string.settings_sticker_imported, count))
                        onImported()
                    }
                    .onError { msg, _ ->
                        MuseToast.show(localizedResources.getString(R.string.settings_sticker_import_failed, msg), 3500)
                    }
            }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = {
            stickerRepo.cancelDraft(draft.id)
            onDraftChange(null)
        },
    )
}

private data class StickerFilePreview(val uri: Uri, val name: String?, val image: Boolean)

private suspend fun stickerFilePreview(context: Context, uri: Uri): StickerFilePreview = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    try {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index)?.takeIf(String::isNotBlank) else null
        }
        StickerFilePreview(uri, name, resolver.getType(uri)?.startsWith("image/") == true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: RuntimeException) {
        // Some document providers cannot supply metadata. Keep import available after explicit confirmation.
        Logger.w("StickerLibrary", "File metadata unavailable")
        StickerFilePreview(uri, name = null, image = false)
    }
}

@Composable
internal fun StickerSelectionReview(
    title: String,
    summary: String,
    images: List<Uri>,
    onClose: () -> Unit,
    onImport: () -> Unit,
) {
    MuseDialog(
        title = title,
        onDismissRequest = onClose,
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onClose,
        confirmText = stringResource(R.string.import_review_import),
        onConfirm = onImport,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(summary)
                if (images.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        lazyItems(images) { uri ->
                            AsyncImage(
                                model = uri,
                                contentDescription = null,
                                modifier = Modifier.size(MuseStickerSizes.thumbnail),
                                contentScale = ContentScale.Fit,
                            )
                        }
                    }
                }
            }
        },
    )
}
