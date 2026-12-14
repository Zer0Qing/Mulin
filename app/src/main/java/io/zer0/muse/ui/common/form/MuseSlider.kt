package io.zer0.muse.ui.common.form

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.accentColors

/**
 * v1.40: 滑块 — 替代 Material 默认 [androidx.compose.material3.Slider]。
 *
 * 视觉差异(对比 Material Slider):
 *  - 轨道更细(4dp vs Material 16dp),更符合系统设置风格
 *  - 拇指更小(20dp vs Material 24dp)+ 白色描边
 *  - 已填充部分用 primary，未填充用 onSurfaceVariant，确保在浅色卡片上也能辨认
 *  - 拖动时拇指带平滑缩放动画
 *
 * 用法与 Material Slider 完全兼容:
 * ```
 * MuseSlider(
 *     value = temperature,
 *     onValueChange = { v -> update { it.copy(temperature = v) } },
 *     valueRange = 0f..2f,
 * )
 * ```
 *
 * @param value 当前值
 * @param onValueChange 值变化回调(拖动中持续触发)
 * @param valueRange 取值范围(默认 0f..1f)
 * @param modifier Modifier
 * @param steps 离散步数(0 = 连续,>0 = 离散 N 步,与 Material Slider 一致)
 * @param showValueLabel 是否在右侧显示当前值文本(默认 true)
 * @param valueFormatter 值格式化函数(默认保留 2 位小数)
 * @param onValueChangeFinished 仅在提交时回调。拖动取消恢复手势开始前的值。
 *   P0-2: 用于支持 RagSettingsPage 等"松手时写 DataStore"的持久化优化场景。
 */
@Composable
fun MuseSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    showValueLabel: Boolean = true,
    valueFormatter: (Float) -> String = { "%.2f".format(it) },
    onValueChangeFinished: () -> Unit = {},
    accessibilityLabel: String? = null,
    accessibilityValue: String? = null,
    keyboardAdjustable: Boolean = true,
    enabled: Boolean = true,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val start = valueRange.start
    val end = valueRange.endInclusive
    val range = end - start
    val rawFraction = if (range > 0) ((value - start) / range).coerceIn(0f, 1f) else 0f
    // H-SL1: 对齐 Material3 Slider steps 语义 — steps=N 表示 start/end 之间有 N 个中间停点,
    // 共 N+2 个取值,离散分度 = N+1(而非旧的 N),旧实现少一个取值。
    val fraction = snapFraction(rawFraction, steps)
    val thumbSizePx = with(LocalDensity.current) { SliderThumbSize.toPx() }
    val trackHeightPx = with(LocalDensity.current) { SliderTrackHeight.toPx() }
    val latestValue by rememberUpdatedState(value)
    val changeValue by rememberUpdatedState(onValueChange)
    val finishChange by rememberUpdatedState(onValueChangeFinished)

    fun valueAt(x: Float, width: Int): Float {
        val usableWidth = width - thumbSizePx
        val offset = if (rtl) width - x else x
        val raw = if (usableWidth > 0f) (offset - thumbSizePx / 2) / usableWidth else 0f
        return (start + snapFraction(raw, steps) * range).coerceIn(start, end)
    }

    // 拖动时拇指放大动画。L-SL4: isDragging 用 Boolean 语义(旧实现误用 Float 0f/1f 当布尔)。
    var isDragging by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging) 1.1f else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
        label = "thumbScale",
    )
    val trackColorVal = trackColor()
    val filledColorVal = filledColor()
    val thumbFill = MaterialTheme.colorScheme.onSurface
    val thumbRim = MaterialTheme.colorScheme.surface
    val focusColor = MaterialTheme.colorScheme.primary
    // stringResource 需在 @Composable 直接调用位置提取,不能在 semantics{} 内使用。
    val sliderCd = accessibilityLabel ?: stringResource(R.string.common_slider_cd, valueFormatter(value))
    fun adjust(requested: Float): Boolean {
        if (!enabled) return false
        val next = sliderAdjustment(value, requested, valueRange, steps) ?: return false
        changeValue(next)
        finishChange()
        return true
    }

    val keyboardModifier = if (enabled && keyboardAdjustable) {
        Modifier.onFocusChanged { isFocused = it.isFocused }
            .onKeyEvent { event ->
                val step = range / if (steps > 0) steps + 1 else 20
                val next = when (event.key) {
                    Key.DirectionLeft -> if (rtl) value + step else value - step
                    Key.DirectionRight -> if (rtl) value - step else value + step
                    Key.DirectionDown -> value - step
                    Key.DirectionUp -> value + step
                    Key.MoveHome -> start
                    Key.MoveEnd -> end
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) {
                    adjust(next)
                }
                true
            }
            .focusable()
    } else {
        Modifier
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(MusePaddings.touchTarget)
                .pointerInput(valueRange, steps, thumbSizePx, rtl, enabled) {
                    if (!enabled) return@pointerInput
                    var rollback: (() -> Unit)? = null
                    fun cancelDrag() {
                        val restore = rollback
                        rollback = null
                        isDragging = false
                        restore?.invoke()
                    }
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val initial = latestValue
                                val preview = changeValue
                                rollback = { preview(initial) }
                                isDragging = true
                                changeValue(valueAt(offset.x, size.width))
                            },
                            onDragEnd = {
                                rollback = null
                                isDragging = false
                                finishChange()
                            },
                            onDragCancel = { cancelDrag() },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                changeValue(valueAt(change.position.x, size.width))
                            },
                        )
                    } finally {
                        // 离开页面或重建指针处理器也会终止拖动。
                        cancelDrag()
                    }
                }
                .pointerInput(valueRange, steps, thumbSizePx, rtl, enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        changeValue(valueAt(offset.x, size.width))
                        finishChange()
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(MusePaddings.touchTarget)
                    // M-SL2: progressSemantics 注册可调节语义动作 + 自动 stateDescription,
                    // TalkBack 可用音量键逐步调节滑块值(accessibility custom action)。
                    .progressSemantics(value, valueRange, steps)
                    .semantics {
                        contentDescription = sliderCd
                        if (accessibilityValue != null) {
                            stateDescription = accessibilityValue
                        } else if (accessibilityLabel != null && showValueLabel) stateDescription = valueFormatter(value)
                        if (enabled) setProgress { adjust(it) } else disabled()
                    }
                    .then(keyboardModifier),
            ) {
                val canvasWidth = size.width
                val canvasHeight = size.height
                val centerY = canvasHeight / 2
                val trackStart = thumbSizePx / 2
                val trackEnd = canvasWidth - thumbSizePx / 2
                val trackWidth = (trackEnd - trackStart).coerceAtLeast(0f)
                val filledWidth = fraction * trackWidth
                val thumbCenter = if (rtl) trackEnd - filledWidth else trackStart + filledWidth

                // 未填充轨道(灰色)
                drawRoundRect(
                    color = trackColorVal,
                    topLeft = Offset(trackStart, centerY - trackHeightPx / 2),
                    size = Size(trackWidth, trackHeightPx),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeightPx / 2, trackHeightPx / 2),
                )
                // 已填充轨道使用主题点睛色
                if (filledWidth > 0) {
                    drawRoundRect(
                        color = filledColorVal,
                        topLeft = Offset(if (rtl) thumbCenter else trackStart, centerY - trackHeightPx / 2),
                        size = Size(filledWidth, trackHeightPx),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackHeightPx / 2, trackHeightPx / 2),
                    )
                }
                val thumbRadius = (thumbSizePx / 2) * thumbScale
                if (isFocused) drawCircle(color = focusColor, radius = thumbRadius * 1.25f, center = Offset(thumbCenter, centerY))
                drawCircle(
                    color = thumbRim,
                    radius = thumbRadius,
                    center = Offset(thumbCenter, centerY),
                )
                drawCircle(
                    color = thumbFill,
                    radius = thumbRadius * 0.7f,
                    center = Offset(thumbCenter, centerY),
                )
            }
        }
        if (showValueLabel) {
            Spacer(Modifier.width(MusePaddings.itemGap))
            Text(
                text = valueFormatter(value),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.widthIn(min = MusePaddings.touchTarget, max = MusePaddings.maxInlineWidth),
            )
        }
    }
}

// L-SL3: 滑块专属尺寸抽为局部令牌,避免裸 22.dp / 6.dp 散落。
/** 滑块拇指视觉尺寸。 */
private val SliderThumbSize = 22.dp

/** 滑块轨道高度。 */
private val SliderTrackHeight = 6.dp

/**
 * H-SL1: 将连续 fraction 按 Material3 Slider steps 语义离散化。
 * steps=N 表示 start/end 之间有 N 个中间停点(共 N+2 个取值),
 * 离散分度 = N+1,返回 0..1 之间的吸附 fraction。
 */
private fun snapFraction(fraction: Float, steps: Int): Float {
    val bounded = fraction.coerceIn(0f, 1f)
    if (steps <= 0) return bounded
    val divisor = steps + 1
    return kotlin.math.round(bounded * divisor) / divisor
}

internal fun sliderAdjustment(current: Float, requested: Float, bounds: ClosedFloatingPointRange<Float>, steps: Int): Float? {
    val range = bounds.endInclusive - bounds.start
    if (!requested.isFinite() || range <= 0f) return null
    val next = if (steps > 0) {
        val interval = range / (steps + 1)
        val tick = kotlin.math.round((requested.coerceIn(bounds) - bounds.start) / interval)
        (bounds.start + tick * interval).coerceIn(bounds)
    } else {
        requested.coerceIn(bounds)
    }
    return next.takeUnless { it == current || (steps > 0 && kotlin.math.abs(it - current) < range / (steps + 1) * 0.0001f) }
}

@Composable
private fun trackColor(): Color = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun filledColor(): Color = MaterialTheme.accentColors.accent

// v1.48 (h20): 拇指颜色 — thumb 绘制在 primary 色填充轨道上,用 onPrimary 保证对比度
