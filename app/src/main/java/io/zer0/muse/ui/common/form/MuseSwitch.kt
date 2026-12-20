package io.zer0.muse.ui.common.form

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSwitchSizes
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.edgeGlowIndication

/**
 * v1.51: 开关 — 替代 Material3 默认 [androidx.compose.material3.Switch]。
 *
 * 视觉差异(对比 Material Switch):
 *  - 胶囊轨道为 44×26dp，保留独立的触控区
 *  - 22dp 圆形拇指,开启时向右滑动,带平滑动画
 *  - 开启轨道使用点睛色，关闭轨道使用高灰表面色
 *  - 完整 a11y 语义:H-SW1 改用 Modifier.toggleable(Role.Switch),
 *    自动注册 toggleableState + onClick 无障碍动作;H-SW2 外层包 48dp 最小触摸目标。
 *
 * 用法:
 * ```
 * MuseSwitch(checked = enabled, onCheckedChange = { v -> update { it.copy(enabled = v) } })
 * ```
 */
@Composable
fun MuseSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .defaultMinSize(
                minWidth = MuseIconSizes.touchTarget,
                minHeight = MuseIconSizes.touchTarget,
            )
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = if (onCheckedChange == null) null else edgeGlowIndication(),
                onValueChange = { onCheckedChange?.invoke(it) },
                enabled = onCheckedChange != null,
                role = Role.Switch,
            )
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        MuseSwitchIndicator(checked)
    }
}

internal fun museSwitchThumbX(checked: Boolean, direction: LayoutDirection, start: Float, end: Float): Float =
    if (checked == (direction == LayoutDirection.Ltr)) end else start

@Composable
internal fun MuseSwitchIndicator(checked: Boolean) {
    // CMP-08: 几何全部走令牌 — 轨道/拇指规格见 MuseSwitchSizes,拇指内缩复用 MusePaddings.tinyGap。
    val trackWidth = MuseSwitchSizes.trackWidth
    val trackHeight = MuseSwitchSizes.trackHeight
    val thumbSize = MuseSwitchSizes.thumbSize
    val trackPadding = MuseSwitchSizes.trackPadding

    val density = LocalDensity.current
    val trackWidthPx = with(density) { trackWidth.toPx() }
    val trackHeightPx = with(density) { trackHeight.toPx() }
    val thumbSizePx = with(density) { thumbSize.toPx() }
    val trackPaddingPx = with(density) { trackPadding.toPx() }

    val targetThumbX = museSwitchThumbX(
        checked = checked,
        direction = LocalLayoutDirection.current,
        start = trackPaddingPx,
        end = trackWidthPx - thumbSizePx - trackPaddingPx,
    )
    val thumbX by animateFloatAsState(
        targetValue = targetThumbX,
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "iosSwitchThumb",
    )

    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors
    val trackColor by animateColorAsState(
        targetValue = if (checked) accent.accent else colors.surfaceContainerHigh,
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "museSwitchTrack",
    )
    val thumbColor = if (checked) accent.onAccent else Color.White

    Canvas(
        modifier = Modifier.size(width = trackWidth, height = trackHeight),
    ) {
        // 轨道(胶囊形)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = Size(trackWidthPx, trackHeightPx),
            cornerRadius = CornerRadius(trackHeightPx / 2, trackHeightPx / 2),
        )
        // 拇指(圆形)
        drawCircle(
            color = thumbColor,
            radius = thumbSizePx / 2,
            center = Offset(
                thumbX + thumbSizePx / 2,
                trackHeightPx / 2,
            ),
        )
    }
}
