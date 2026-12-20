@file:Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")

package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.ai.image.ImageGenParams
import io.zer0.ai.image.ImageModelCatalog
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseCapsuleButtonSizes
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
internal fun VoiceRecordingInlineBar(
    asrStatus: ASRStatus,
    amplitudes: State<List<Float>>,
    isSlideCancelling: Boolean,
    cancelApproach: () -> Float,
    modifier: Modifier = Modifier,
    tapRecording: Boolean = false,
) {
    val captured by remember(asrStatus, amplitudes) {
        derivedStateOf(structuralEqualityPolicy()) { hasVoiceCapture(asrStatus, amplitudes.value) }
    }
    val reducedMotion = MuseMotion.isReducedMotion()
    val showCancellation = isSlideCancelling && asrStatus != ASRStatus.Stopping
    val colors = MaterialTheme.colorScheme
    val label = when {
        showCancellation -> R.string.voice_release_to_cancel
        asrStatus == ASRStatus.Stopping -> R.string.voice_recognizing
        asrStatus == ASRStatus.Reconnecting -> R.string.voice_reconnecting
        asrStatus == ASRStatus.Connecting -> R.string.voice_connecting
        tapRecording -> R.string.chat_voice_send_accessible
        else -> R.string.chat_voice_hold_send
    }
    Row(
        modifier = modifier
            .heightIn(min = MuseIconSizes.touchTarget)
            .drawBehind {
                val approach = if (reducedMotion) {
                    if (showCancellation) 1f else 0f
                } else {
                    cancelApproach()
                }
                drawRoundRect(
                    color = colors.errorContainer,
                    cornerRadius = CornerRadius(size.minDimension / 2f),
                    alpha = approach,
                )
            }
            .padding(horizontal = MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            text = stringResource(label),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (showCancellation) colors.onErrorContainer else colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (captured) {
            key(amplitudes) {
                VoiceRecordingElapsed(if (showCancellation) colors.onErrorContainer else colors.onSurfaceVariant)
                VoiceComposerWave(amplitudes, cancelApproach)
            }
        }
    }
}

@Composable
private fun VoiceRecordingElapsed(color: Color) {
    val startedAt = remember { SystemClock.elapsedRealtime() }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(startedAt) {
        while (true) {
            delay(1_000L - elapsedMs % 1_000L)
            elapsedMs = SystemClock.elapsedRealtime() - startedAt
        }
    }
    Text(
        text = formatVoiceDuration(elapsedMs.coerceAtLeast(1L)),
        color = color,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
    )
}

@Composable
internal fun VoiceRecordButtonVisual(
    isRecording: Boolean,
    isBusy: Boolean,
    isSlideCancelling: Boolean,
    pressed: Boolean,
    cancelApproach: () -> Float,
) {
    val colors = MaterialTheme.colorScheme
    val reducedMotion = MuseMotion.isReducedMotion()
    val scale = animateFloatAsState(
        targetValue = if (pressed && !isRecording) MuseCapsuleButtonSizes.pressScale else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "voicePress",
    )
    val baseColor = if (isRecording) MuseActionColors.container else MuseActionColors.neutralContainer
    val background = animateColorAsState(
        targetValue = baseColor,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "voiceButtonColor",
    )
    Box(
        modifier = Modifier
            .size(MuseIconSizes.stopButton)
            .graphicsLayer {
                if (!reducedMotion) {
                    scaleX = scale.value
                    scaleY = scale.value
                }
            }
            .drawBehind {
                val approach = if (reducedMotion) {
                    if (isSlideCancelling) 1f else 0f
                } else {
                    cancelApproach()
                }
                val circle = size.minDimension / 2f
                val corner = MuseCornerRadius.BUTTON.dp.toPx().coerceAtMost(circle)
                drawRoundRect(
                    color = lerp(if (reducedMotion) baseColor else background.value, colors.error, approach),
                    cornerRadius = CornerRadius(circle + (corner - circle) * approach),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = when {
                isSlideCancelling -> MuseIcons.x
                isBusy -> MuseIcons.moreHorizontal
                isRecording -> MuseIcons.waveSine
                else -> MuseIcons.microphone
            },
            contentDescription = null,
            tint = when {
                isSlideCancelling -> colors.onError
                isRecording -> MuseActionColors.content
                else -> MuseActionColors.mutedContent
            },
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
    }
}

/**
 * v0.35: 绘图模式参数面板 — 尺寸/质量/风格 + 参考图临时覆盖。
 */
@Composable
internal fun ImageGenParamsPanel(params: ImageGenParams, onParamsChange: (ImageGenParams) -> Unit, onOpenStudio: (() -> Unit)? = null) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val latest = androidx.compose.runtime.rememberUpdatedState(params)
    val pending = remember { androidx.compose.runtime.mutableStateOf<((ImageGenParams) -> Unit)?>(null) }
    val importVersion = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val imagePicker = rememberLauncherForActivityResult(
        contract = ChatReferenceImageContract(),
    ) { uri ->
        val commit = pending.value ?: return@rememberLauncherForActivityResult
        pending.value = null
        val version = importVersion.intValue
        uri?.let {
            scope.launch {
                // v1.79 (H-I4): 大图片读取 + Base64 编码移到 IO 线程,避免阻塞主线程
                // v1.140: 选图后自动压缩到 1024px 内 + JPEG 85,限制 base64 后 <= 4MB,
                //         避免原图 10MB+ 直传导致 OOM 和请求超时
                withContext(Dispatchers.IO) {
                    runCatching {
                        compressReferenceImageToDataUri(uri = it, context = context)
                    }
                }.onSuccess { result ->
                    if (version != importVersion.intValue || latest.value.model != params.model) return@onSuccess
                    commit(latest.value.withImportedReference(result.dataUri))
                    // UI 提示压缩后的尺寸(透明体验)
                    MuseToast.show(
                        localizedResources.getString(R.string.chat_ref_image_compressed, result.describe()),
                        2500,
                    )
                }.onFailure { e ->
                    // v1.79 (H-I4+M-I2): 加 onFailure 提示
                    MuseToast.show(localizedResources.getString(R.string.chat_ref_image_load_failed, e.message ?: ""))
                }
            }
        }
    }

    val model = remember(params.model) { ImageModelCatalog.resolveById(params.model) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = MusePaddings.contentGap)
            .clip(MuseShapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = MusePaddings.itemGap, vertical = MusePaddings.auxGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.chat_draw_params),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                // LAYOUT-01: Row 内文本取宽 + 限行，防放大字号下逐字换行
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            model?.let {
                Text(
                    text = it.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (onOpenStudio != null) {
                MuseChip(
                    chipRole = MuseChipRole.Button,
                    selected = false,
                    onClick = onOpenStudio,
                    label = stringResource(R.string.media_studio_title),
                    leadingIcon = {
                        Icon(
                            imageVector = MuseIcons.wand,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                        )
                    },
                    modifier = Modifier.padding(start = MusePaddings.contentGap),
                )
            }
        }

        // 尺寸 / 比例
        val sizes = model?.supportedSizes?.takeIf { it.isNotEmpty() }
            ?: listOf("1024x1024", "16:9", "9:16", "4:3")
        LazyRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(sizes, key = { it }) { value ->
                MuseChip(
                    chipRole = MuseChipRole.RadioButton,
                    selected = params.size == value,
                    onClick = { onParamsChange(params.copy(size = value)) },
                    label = value,
                )
            }
        }

        // 生成数量（模型支持多图时显示）
        val maxN = model?.maxN ?: 4
        if (maxN > 1) {
            val countOptions = listOf(1, 2, 4).filter { it <= maxN }
            LazyRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(countOptions, key = { it }) { count ->
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = params.n == count,
                        onClick = { onParamsChange(params.copy(n = count)) },
                        label = stringResource(R.string.media_studio_count_chip, count),
                    )
                }
            }
        }

        // 质量
        val qualities = model?.supportedQualities
        if (!qualities.isNullOrEmpty()) {
            LazyRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(qualities, key = { it }) { value ->
                    val label = when (value) {
                        "standard" -> stringResource(R.string.chat_quality_standard)
                        "hd" -> stringResource(R.string.chat_quality_hd)
                        "high" -> stringResource(R.string.chat_quality_high)
                        "medium" -> stringResource(R.string.chat_quality_medium)
                        "low" -> stringResource(R.string.chat_quality_low)
                        "auto" -> stringResource(R.string.chat_quality_auto)
                        else -> value
                    }
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = params.quality == value,
                        onClick = { onParamsChange(params.copy(quality = value)) },
                        label = label,
                    )
                }
            }
        }

        // 风格
        val styles = model?.supportedStyles
        if (!styles.isNullOrEmpty()) {
            LazyRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(styles, key = { it }) { value ->
                    val label = when (value) {
                        "vivid" -> stringResource(R.string.chat_style_vivid)
                        "natural" -> stringResource(R.string.chat_style_natural)
                        else -> value
                    }
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = params.style == value,
                        onClick = { onParamsChange(params.copy(style = value)) },
                        label = label,
                    )
                }
            }
        }

        // 参考图
        val supportsRef = model?.supportsReferenceImage == true
        if (params.referenceImageUri.isNullOrBlank()) {
            MuseChip(
                chipRole = MuseChipRole.Button,
                selected = false,
                onClick = {
                    if (supportsRef) {
                        importVersion.intValue++
                        pending.value = onParamsChange
                        imagePicker.launchSafely(referencePhotoRequest(), context)
                    }
                },
                enabled = supportsRef,
                label = if (supportsRef) {
                    stringResource(
                        R.string.chat_ref_image_add,
                    )
                } else {
                    stringResource(R.string.chat_ref_image_not_supported)
                },
                leadingIcon = {
                    Icon(
                        imageVector = MuseIcons.image,
                        // v1.79 (L-I3): 无障碍 contentDescription
                        contentDescription = stringResource(R.string.chat_ref_image_cd),
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                },
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = MusePaddings.maxInlineWidth)
                    .clip(MuseShapes.small),
            ) {
                SmartImage(
                    model = params.referenceImageUri,
                    contentDescription = stringResource(R.string.chat_ref_image_cd),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    onClick = { onParamsChange(params.copy(referenceImageUri = null)) },
                    contentDescription = stringResource(R.string.chat_ref_image_clear_cd),
                    size = MuseIconSizes.touchTarget,
                    iconSize = MuseIconSizes.iconSmallTiny,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .background(
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            shape = CircleShape,
                        ),
                )
            }
        }
    }
}

/**
 * v1.140: 参考图压缩结果。
 *
 * @property dataUri 形如 `data:image/jpeg;base64,...` 的 Data URI,可直接交给 ImageProvider
 * @property width 压缩后宽度
 * @property height 压缩后高度
 * @property byteCount 压缩后 JPEG 字节数(未 base64)
 */
private data class CompressedReferenceImage(
    val dataUri: String,
    val width: Int,
    val height: Int,
    val byteCount: Int,
) {
    /** 人类可读的尺寸/体积描述,用于 Toast 提示。 */
    fun describe(): String {
        val kb = byteCount / 1024
        return "${width}x$height, ${kb}KB"
    }
}

/**
 * v1.140: 把用户选中的参考图 URI 压缩为符合体积/尺寸约束的 Data URI。
 *
 * 处理流程:
 *  1. 先解码边界获取原始尺寸(API 28+ 用 ImageDecoder,低版本用 BitmapFactory)
 *  2. 计算 inSampleSize,使长边缩到 [maxSide] 附近(2 的幂次降采样)
 *  3. 解码得到 Bitmap 后,如长边仍 > [maxSide],用 Matrix 精确缩放
 *  4. JPEG 压缩质量 [quality],base64 后如仍超过 [maxBase64Bytes],则
 *     逐级降质量 / 缩尺寸,直到满足体积约束或降到下限
 *
 * 抛出 [IllegalStateException] 表示压缩失败(原图无法解码或压缩后仍过大)。
 */
private fun compressReferenceImageToDataUri(
    uri: Uri,
    context: android.content.Context,
    maxSide: Int = 1024,
    quality: Int = 85,
    maxBase64Bytes: Int = 4 * 1024 * 1024,
): CompressedReferenceImage {
    val resolver = context.contentResolver

    // 1. 解码原始尺寸
    val (origW, origH) = decodeImageBounds(resolver, uri)
    if (origW <= 0 || origH <= 0) {
        error("decode bounds failed for $uri")
    }

    // 2. 计算 inSampleSize(2 的幂次,使降采样后长边尽量接近 maxSide 但不超过 2 倍)
    var sample = 1
    while (origW / sample / 2 >= maxSide || origH / sample / 2 >= maxSide) sample *= 2

    // 3. 解码为 Bitmap(降采样后)
    var bitmap = decodeSampledBitmap(resolver, uri, sample)
        ?: error("decode bitmap failed for $uri")

    // 4. 精确缩放到 maxSide 内(保持宽高比)
    val scaled = scaleBitmapToMaxSide(bitmap, maxSide)
    if (scaled !== bitmap) {
        bitmap.recycle()
        bitmap = scaled
    }

    // 5. 逐级压缩,直到 base64 体积满足约束或降到下限
    var currentQuality = quality
    var currentBmp = bitmap
    var bytes = compressJpeg(currentBmp, currentQuality)
    var base64Len = base64Length(bytes.size)

    // 5.1 先尝试只降质量(75 → 65 → 55)
    val qualitySteps = listOf(75, 65, 55)
    var stepIndex = 0
    while (base64Len > maxBase64Bytes && stepIndex < qualitySteps.size) {
        currentQuality = qualitySteps[stepIndex++]
        bytes = compressJpeg(currentBmp, currentQuality)
        base64Len = base64Length(bytes.size)
    }

    // 5.2 仍超限则缩小尺寸(768 → 512 → 384)
    val sideSteps = listOf(768, 512, 384)
    var sideIndex = 0
    while (base64Len > maxBase64Bytes && sideIndex < sideSteps.size) {
        val newSide = sideSteps[sideIndex++]
        val shrunk = scaleBitmapToMaxSide(currentBmp, newSide)
        if (shrunk !== currentBmp) {
            currentBmp.recycle()
            currentBmp = shrunk
        }
        bytes = compressJpeg(currentBmp, currentQuality)
        base64Len = base64Length(bytes.size)
    }

    val width = currentBmp.width
    val height = currentBmp.height
    currentBmp.recycle()

    if (base64Len > maxBase64Bytes) {
        // 仍超限:拒绝上传,避免 OOM/超时
        error("image still too large after compression (${width}x$height, ${bytes.size / 1024}KB)")
    }

    val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    val dataUri = "data:image/jpeg;base64,$base64"
    return CompressedReferenceImage(
        dataUri = dataUri,
        width = width,
        height = height,
        byteCount = bytes.size,
    )
}

/** 解码原图边界(宽高),不将像素加载到内存。 */
private fun decodeImageBounds(resolver: android.content.ContentResolver, uri: Uri): Pair<Int, Int> {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, opts)
    }
    return opts.outWidth to opts.outHeight
}

/** 按 inSampleSize 解码 Bitmap。 */
private fun decodeSampledBitmap(resolver: android.content.ContentResolver, uri: Uri, sampleSize: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return resolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, opts)
    }
}

/** 把 Bitmap 等比缩放到长边 <= maxSide;若已满足则原样返回。 */
private fun scaleBitmapToMaxSide(src: Bitmap, maxSide: Int): Bitmap {
    val w = src.width
    val h = src.height
    val longSide = maxOf(w, h)
    if (longSide <= maxSide) return src
    val scale = maxSide.toFloat() / longSide
    val matrix = Matrix().apply { setScale(scale, scale) }
    return Bitmap.createBitmap(src, 0, 0, w, h, matrix, true)
}

/** JPEG 压缩为字节数组。 */
private fun compressJpeg(bmp: Bitmap, quality: Int): ByteArray {
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
    return out.toByteArray()
}

/** base64 编码后体积约为原字节 * 4/3,向上取整。 */
private fun base64Length(byteCount: Int): Int {
    // 每 3 字节 → 4 字符;不足 3 按 3 算。NO_WRAP 不加换行符。
    return ((byteCount + 2) / 3) * 4
}

internal fun ImageGenParams.withImportedReference(uri: String): ImageGenParams = copy(referenceImageUri = uri)
