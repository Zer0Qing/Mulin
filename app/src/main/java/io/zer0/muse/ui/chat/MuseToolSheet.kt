package io.zer0.muse.ui.chat

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseToolSheetSizes
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** B7-07: 加号工具面板的数据驱动条目。 */
internal data class ToolEntry(
    val icon: ImageVector,
    val title: String,
    val subtitle: String? = null,
    val isActive: Boolean = false,
    val showArrow: Boolean = true,
    val onClick: () -> Unit,
    val onLongClick: (() -> Unit)? = null,
    val titleRes: Int? = null,
    val enabled: Boolean = true,
)

internal fun List<ToolEntry>.findToolEntry(titleRes: Int): ToolEntry? = firstOrNull { it.titleRes == titleRes }

/**
 * 输入栏加号工具面板(浮层式)。
 *
 * 布局:
 *  - 顶部媒体区:第一格 = 相机实时取景预览(点击调系统相机拍照),
 *    后面跟随相册最近图片(横向缩略图多选)与系统相册入口。
 *  - 核心主操作双胶囊(联网搜索 / 深度思考或工作台等)。
 *  - 其余功能入口横向胶囊行。
 */
@Composable
internal fun MuseToolSheet(
    hapticFeedback: HapticFeedback,
    onPickImage: (Boolean) -> Unit,
    onPickGalleryImages: (List<Uri>) -> Unit = {},
    onCapturePhoto: () -> Unit,
    entries: List<ToolEntry>,
    onDismiss: () -> Unit,
    featuredTitleRes: List<Int> = listOf(R.string.chat_web_search_cd, R.string.chat_deep_thinking_cd),
    galleryActionLabel: String = stringResource(R.string.action_send),
    captureWithoutPreview: Boolean = false,
) {
    val context = LocalContext.current
    val stackFeaturedTools = LocalDensity.current.fontScale >= 1.3f
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.78f,
        horizontalPadding = MusePaddings.screen,
        bottomContentSpacing = MuseElevation.none,
    ) {
        Text(
            text = stringResource(R.string.native_chat_tool_caption),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(MusePaddings.contentGap))

        val cameraPermission = Manifest.permission.CAMERA
        var cameraGranted by remember {
            mutableStateOf(
                ContextCompat.checkSelfPermission(context, cameraPermission) == PackageManager.PERMISSION_GRANTED,
            )
        }
        val cameraPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { cameraGranted = it }

        val galleryPermissions = remember {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                )
                else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        var galleryGranted by remember {
            mutableStateOf(hasGalleryReadAccess(context))
        }
        val galleryPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) {
            galleryGranted = hasGalleryReadAccess(context)
        }
        var recentImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
        var selectedGalleryImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
        LaunchedEffect(galleryGranted) {
            recentImages = if (galleryGranted) {
                withContext(Dispatchers.IO) {
                    queryRecentGalleryImages(context, maxCount = RECENT_GALLERY_LIMIT)
                }
            } else {
                emptyList()
            }
            selectedGalleryImages = selectedGalleryImages.filter { it in recentImages }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(MuseToolSheetSizes.mediaTile)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (cameraGranted) {
                Box(
                    modifier = Modifier
                        .size(MuseToolSheetSizes.mediaTile)
                        .clip(MuseShapes.extraLarge),
                ) {
                    CameraLivePreviewBox(
                        modifier = Modifier.fillMaxSize(),
                        onTap = {
                            MuseHaptics.light(hapticFeedback)
                            onCapturePhoto()
                        },
                    )
                }
            } else {
                ToolMediaCard(
                    icon = MuseIcons.camera,
                    label = stringResource(R.string.chat_tool_camera),
                    modifier = Modifier.size(MuseToolSheetSizes.mediaTile),
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        if (captureWithoutPreview) onCapturePhoto()
                        else cameraPermissionLauncher.launchSafely(cameraPermission, context)
                    },
                )
            }

            if (galleryGranted && recentImages.isNotEmpty()) {
                recentImages.forEach { uri ->
                    GalleryThumbnail(
                        uri = uri,
                        selectionIndex = selectedGalleryImages.indexOf(uri),
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            selectedGalleryImages = if (uri in selectedGalleryImages) {
                                selectedGalleryImages - uri
                            } else if (selectedGalleryImages.size < MAX_GALLERY_SELECTION) {
                                selectedGalleryImages + uri
                            } else {
                                selectedGalleryImages
                            }
                        },
                    )
                }
            } else if (!galleryGranted) {
                ToolMediaCard(
                    icon = MuseIcons.image,
                    label = stringResource(R.string.chat_authorize_gallery),
                    modifier = Modifier.size(MuseToolSheetSizes.mediaTile),
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        galleryPermissionLauncher.launchSafely(galleryPermissions, context)
                    },
                )
            }

            ToolMediaCard(
                icon = MuseIcons.photoLibrary,
                label = stringResource(R.string.native_chat_gallery),
                modifier = Modifier.size(MuseToolSheetSizes.mediaTile),
                onClick = {
                    MuseHaptics.light(hapticFeedback)
                    onPickImage(false)
                },
            )
        }

        if (selectedGalleryImages.isNotEmpty()) {
            Spacer(Modifier.height(MusePaddings.contentGap))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.code_gap_gallery_selected, selectedGalleryImages.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(MusePaddings.contentGap))
                MuseCapsuleButton(
                    text = galleryActionLabel,
                    onClick = {
                        MuseHaptics.medium(hapticFeedback)
                        val picked = selectedGalleryImages
                        selectedGalleryImages = emptyList()
                        onPickGalleryImages(picked)
                    },
                    variant = IosCapsuleButtonVariant.Primary,
                    size = MuseButtonSize.Compact,
                    leadingIcon = MuseIcons.arrowUp,
                    fillWidth = false,
                )
            }
        }

        Spacer(Modifier.height(MusePaddings.cardGap))

        val featuredEntries = featuredTitleRes.mapNotNull { entries.findToolEntry(it) }
        if (featuredEntries.isNotEmpty()) {
            val rowHeight = if (stackFeaturedTools) Modifier.height(IntrinsicSize.Min) else Modifier
            val pillHeight = if (stackFeaturedTools) Modifier.fillMaxHeight() else Modifier
            Row(
                modifier = Modifier.fillMaxWidth().then(rowHeight),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.mdTight),
            ) {
                for (entry in featuredEntries) {
                    ToolPill(
                        entry,
                        featured = true,
                        modifier = Modifier.weight(1f).then(pillHeight),
                        stacked = stackFeaturedTools,
                    )
                }
            }
            Spacer(Modifier.height(MusePaddings.cardGap))
        }

        val priorityTools = listOf(
            ComposerTool.ATTACHMENT.label,
            ComposerTool.KNOWLEDGE.label,
            ComposerTool.SKILLS.label,
            R.string.chat_tool_draw_mode,
            ComposerTool.PROMPT_TEMPLATES.label,
        )
        val secondaryEntries = entries.filterNot { it in featuredEntries }
        val orderedTools = priorityTools.mapNotNull { secondaryEntries.findToolEntry(it) }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            for (entry in orderedTools + secondaryEntries.filterNot { it in orderedTools }) {
                ToolPill(entry, featured = false)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolPill(entry: ToolEntry, featured: Boolean, modifier: Modifier = Modifier, stacked: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val shape = MuseShapes.pill
    val showLevel = featured && entry.titleRes == R.string.chat_deep_thinking_cd && entry.isActive
    val label = when (entry.titleRes) {
        R.string.chat_tool_knowledge -> stringResource(R.string.home_drawer_hub_knowledge)
        R.string.chat_tool_draw_mode -> stringResource(R.string.native_chat_draw)
        R.string.chat_prompt_templates_title -> stringResource(R.string.native_chat_prompts)
        else -> entry.title
    }
    val pillModifier = modifier
        .heightIn(min = if (featured) MuseToolSheetSizes.featuredHeight else MuseToolSheetSizes.toolHeight)
        .clip(shape)
        .alpha(if (entry.enabled) 1f else MuseAlpha.disabled)
        .background(if (entry.isActive) colors.surface else colors.surfaceContainer)
        .then(if (entry.isActive) Modifier.border(MuseBorderWidth.thin, colors.onSurface, shape) else Modifier)
        .combinedClickable(
            enabled = entry.enabled,
            role = Role.Button,
            onClick = entry.onClick,
            onLongClick = entry.onLongClick,
        )
        .semantics {
            selected = entry.isActive
            if (!showLevel) entry.subtitle?.let { stateDescription = it }
        }
        .padding(horizontal = if (featured) MuseSpacing.sm else MuseSpacing.md, vertical = MuseSpacing.xs)
    val level = entry.subtitle.takeIf { showLevel }
    if (stacked) {
        Column(
            modifier = pillModifier,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FeaturedToolIcon(entry)
            FeaturedToolLabel(label, level, Modifier.fillMaxWidth(), TextAlign.Center)
        }
        return
    }
    Row(
        modifier = pillModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (featured) {
            FeaturedToolIcon(entry)
            FeaturedToolLabel(label, level, Modifier.weight(1f), TextAlign.Start)
        } else {
            Icon(entry.icon, null, modifier = Modifier.size(MuseIconSizes.iconSmall))
            Text(label, color = colors.onSurface, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun FeaturedToolIcon(entry: ToolEntry) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (entry.isActive) colors.surfaceContainer else colors.surface,
        modifier = Modifier.size(MuseToolSheetSizes.featuredIconTray),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(entry.icon, null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        }
    }
}

@Composable
private fun FeaturedToolLabel(label: String, level: String?, modifier: Modifier, textAlign: TextAlign) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Text(
            label, Modifier.fillMaxWidth(),
            color = colors.onSurface, style = MaterialTheme.typography.labelLarge, textAlign = textAlign,
        )
        if (level != null) {
            Text(
                level, Modifier.fillMaxWidth(),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, textAlign = textAlign,
            )
        }
    }
}

/** B7-07: 工具菜单中的媒体快捷卡片。 */
@Composable
private fun ToolMediaCard(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconLarge),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(MusePaddings.auxGap))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMediumStrong,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** B7-07: 工具菜单中的列表行。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToolListRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    isActive: Boolean = false,
    showArrow: Boolean = true,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier.clickable(onClick = onClick)
                },
            )
            // 原为 listRowVertical(14dp)，与 cardInner 的垂直 12dp 差 2dp，肉眼无差别，
            // 统一到 cardInner 的垂直值，少一个只此一处使用的令牌。
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.screen),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.icon),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(MusePaddings.tinyGap))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (isActive) {
            Icon(
                imageVector = MuseIcons.check,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        } else if (showArrow) {
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val MAX_GALLERY_SELECTION = 4
private const val RECENT_GALLERY_LIMIT = 12

private fun hasGalleryReadAccess(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
    }
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun GalleryThumbnail(
    uri: Uri,
    selectionIndex: Int,
    onClick: () -> Unit,
) {
    val selected = selectionIndex >= 0
    Box(
        modifier = Modifier
            .size(MuseToolSheetSizes.mediaTile)
            .clip(MuseShapes.extraLarge)
            .then(
                if (selected) {
                    Modifier.border(MuseBorderWidth.thin, MaterialTheme.colorScheme.onSurface, MuseShapes.extraLarge)
                } else {
                    Modifier
                },
            )
            .clickable(role = Role.Checkbox, onClick = onClick)
            .semantics { this.selected = selected },
    ) {
        SmartImage(
            model = uri,
            contentDescription = stringResource(R.string.chat_gallery_image_cd),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (selected) {
            Surface(
                shape = CircleShape,
                color = MuseActionColors.container,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(MusePaddings.tightGap)
                    .size(MuseToolSheetSizes.selectionBadge),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = (selectionIndex + 1).toString(),
                        style = MaterialTheme.typography.labelSmallStrong,
                        color = MuseActionColors.content,
                    )
                }
            }
        }
    }
}

/**
 * 相机实时取景预览(CameraX)。
 * 生命周期绑定 LocalLifecycleOwner，面板关闭时自动解绑释放相机资源；
 * 设备无可用摄像头或绑定失败时平滑降级为拍照入口卡片。
 */
@Composable
private fun CameraLivePreviewBox(modifier: Modifier, onTap: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val currentOnTap by rememberUpdatedState(onTap)
    val binding = remember(context, lifecycleOwner) { CameraPreviewBinding() }
    val previewView = remember(binding) {
        PreviewView(context).apply {
            // The preview needs to stay clipped as its tile scrolls inside the sheet.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    var previewUnavailable by remember(binding) { mutableStateOf(false) }

    val capturePhoto = {
        binding.close()
        currentOnTap()
    }
    if (previewUnavailable) {
        ToolMediaCard(
            icon = MuseIcons.camera,
            label = stringResource(R.string.chat_tool_camera),
            modifier = modifier,
            onClick = capturePhoto,
        )
        return
    }

    LaunchedEffect(binding) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                val provider = awaitCameraProvider(context)
                if (!binding.isActive || !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    return@repeatOnLifecycle
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    previewUnavailable = true
                    return@repeatOnLifecycle
                }
                val selector = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                    .firstOrNull { provider.hasCamera(it) }
                if (selector == null) {
                    previewUnavailable = true
                    return@repeatOnLifecycle
                }
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                if (binding.bind(provider, lifecycleOwner, selector, preview)) awaitCancellation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("MuseToolSheet", "相机预览失败，显示拍照入口", e)
                previewUnavailable = true
            } finally {
                binding.unbind()
            }
        }
    }

    val captureLabel = stringResource(R.string.chat_tool_camera)
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainer)) {
        key(binding) {
            AndroidView(
                factory = {
                    previewView.apply {
                        contentDescription = captureLabel
                        setOnClickListener { capturePhoto() }
                    }
                },
                update = { it.contentDescription = captureLabel },
                onRelease = { binding.close() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        Surface(
            shape = CircleShape,
            color = MuseActionColors.container,
            contentColor = MuseActionColors.content,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(MusePaddings.tightGap)
                .size(MuseIconSizes.iconLarge),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MuseIcons.camera,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
    }
}

private suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            // 初始化进程级 provider 的 Future 不能撤回，已退出的面板无需处理结果。
            if (!continuation.isActive) return@addListener
            val result = runCatching { future.get() }
            result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
        }, ContextCompat.getMainExecutor(context))
    }

internal class CameraPreviewBinding {
    var isActive = true
        private set

    private var bound: Pair<ProcessCameraProvider, UseCase>? = null

    fun bind(provider: ProcessCameraProvider, owner: LifecycleOwner, selector: CameraSelector, preview: UseCase): Boolean {
        if (!isActive || owner.lifecycle.currentState != Lifecycle.State.RESUMED) return false
        bound = provider to preview
        provider.bindToLifecycle(owner, selector, preview)
        return true
    }

    fun close() {
        isActive = false
        unbind()
    }

    fun unbind() {
        val (provider, preview) = bound ?: return
        bound = null
        runCatching { provider.unbind(preview) }
            .onFailure { Logger.w("MuseToolSheet", "相机预览解绑失败", it) }
    }
}

/** 查询系统相册最近图片。每次打开面板都会重新读取，保证显示最新内容。 */
private fun queryRecentGalleryImages(context: Context, maxCount: Int): List<Uri> {
    return runCatching {
        val uris = mutableListOf<Uri>()
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            sortOrder,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (cursor.moveToNext() && uris.size < maxCount) {
                uris += ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    cursor.getLong(idColumn),
                )
            }
        }
        uris
    }.onFailure { e -> Logger.w("MuseToolSheet", "查询相册失败", e) }.getOrDefault(emptyList())
}
