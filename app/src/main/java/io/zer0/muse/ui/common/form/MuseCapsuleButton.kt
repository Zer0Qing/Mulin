package io.zer0.muse.ui.common.form

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseButtonSizes
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.readableTextColor

/**
 * 胶囊形按钮 — 替代 Material3 [Button]/[OutlinedButton]/[TextButton]。
 *
 * 尺寸分三档（[MuseButtonSize]）：
 *  - [MuseButtonSize.Large]：46dp 视觉高，用于整页主 CTA / 引导主按钮；
 *  - [MuseButtonSize.Medium]（默认）：38dp 视觉高，常规表单与面板按钮；
 *  - [MuseButtonSize.Compact]：32dp 视觉高，卡片内联操作与次要小按钮。
 *
 * 所有档位统一使用 [MuseShapes.pill] 全胶囊圆角与专属按钮内边距令牌，不再借用列表间距。
 *
 * @param text 按钮文字
 * @param onClick 点击回调
 * @param modifier 修饰符
 * @param enabled 是否可点击
 * @param variant 按钮样式变体 [IosCapsuleButtonVariant.Primary]/[Secondary]/[Text]
 * @param fillWidth 是否填满可用宽度(默认 true)
 * @param leadingIcon 可选的前置图标
 * @param trailingIcon 可选的后置图标（选中勾选、状态指示等）
 * @param loading 进行中:显示小转圈并禁止点击
 * @param destructive 危险操作(删除/清除):容器走主题错误色，覆盖 [variant] 的底色
 * @param size 尺寸档位（默认 [MuseButtonSize.Medium]）
 * @param labelMaxLines 标签可换行的上限，用于需要完整展示的长操作名。
 */
@Composable
fun MuseCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: IosCapsuleButtonVariant = IosCapsuleButtonVariant.Primary,
    fillWidth: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    loading: Boolean = false,
    destructive: Boolean = false,
    size: MuseButtonSize = MuseButtonSize.Medium,
    labelMaxLines: Int = 1,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val reducedMotion = MuseMotion.isReducedMotion()

    val (backgroundColor, preferredContentColor) = when {
        destructive -> Color.Transparent to MaterialTheme.colorScheme.error
        variant == IosCapsuleButtonVariant.Primary -> MuseActionColors.container to MuseActionColors.content
        variant == IosCapsuleButtonVariant.Secondary -> MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurface
        else -> Color.Transparent to MaterialTheme.colorScheme.primary
    }
    val transparentContainer = variant == IosCapsuleButtonVariant.Text || destructive

    val clickable = enabled && !loading
    val containerAlpha = if (clickable || loading) 1f else MuseActionColors.disabledAlpha
    val contentAlpha = if (clickable || loading) 1f else MuseAlpha.disabledContent
    val pressScale by animateFloatAsState(
        targetValue = if (!reducedMotion && isPressed && clickable) 0.965f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 800f),
        label = "capsule_press_scale",
    )
    val pressSurface = if (transparentContainer) preferredContentColor else backgroundColor
    val pressedSurfaceColor by animateColorAsState(
        targetValue = if (isPressed && clickable) pressSurface.copy(alpha = 0.06f) else Color.Transparent,
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "capsule_press_surface",
    )
    val overlayColor = pressedSurfaceColor
    val contentColor = if (transparentContainer) {
        preferredContentColor
    } else {
        readableTextColor(preferredContentColor, overlayColor.compositeOver(backgroundColor))
    }

    val minHeight = when (size) {
        MuseButtonSize.Large -> MuseButtonSizes.largeHeight
        MuseButtonSize.Medium -> MuseButtonSizes.mediumHeight
        MuseButtonSize.Compact -> MuseButtonSizes.compactHeight
    }
    val padH = when {
        transparentContainer && size == MuseButtonSize.Compact -> MuseSpacing.sm
        transparentContainer -> MuseSpacing.md
        size == MuseButtonSize.Large -> MuseButtonSizes.largePaddingH
        size == MuseButtonSize.Medium -> MuseButtonSizes.mediumPaddingH
        else -> MuseButtonSizes.compactPaddingH
    }
    val padV = when (size) {
        MuseButtonSize.Large -> MuseButtonSizes.largePaddingV
        MuseButtonSize.Medium -> MuseButtonSizes.mediumPaddingV
        MuseButtonSize.Compact -> MuseButtonSizes.compactPaddingV
    }
    val iconSize = when (size) {
        MuseButtonSize.Large -> MuseIconSizes.iconSmall
        MuseButtonSize.Medium -> MuseIconSizes.iconSmallTiny
        MuseButtonSize.Compact -> MuseIconSizes.iconTiny
    }
    val iconGap = if (size == MuseButtonSize.Compact) MuseButtonSizes.compactIconGap else MuseButtonSizes.iconGap
    val textStyle = when (size) {
        MuseButtonSize.Compact -> MaterialTheme.typography.labelMediumStrong
        MuseButtonSize.Large,
        MuseButtonSize.Medium,
        -> MaterialTheme.typography.labelLargeStrong
    }

    val boxModifier = if (fillWidth) {
        modifier.fillMaxWidth()
    } else {
        modifier
    }

    Box(
        modifier = boxModifier
            .heightIn(min = minHeight)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(MuseShapes.pill)
            .background(
                color = if (transparentContainer) {
                    Color.Transparent
                } else {
                    backgroundColor.copy(alpha = containerAlpha)
                },
                shape = MuseShapes.pill,
            )
            .background(
                color = overlayColor,
                shape = MuseShapes.pill,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                enabled = clickable,
                onClick = onClick,
            )
            .padding(horizontal = padH, vertical = padV),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                MuseSpinner(
                    size = iconSize,
                    color = contentColor.copy(alpha = contentAlpha),
                )
                Spacer(Modifier.width(iconGap))
            } else if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = contentAlpha),
                    modifier = Modifier.size(iconSize),
                )
                Spacer(Modifier.width(iconGap))
            }
            Text(
                text = text,
                style = textStyle,
                color = contentColor.copy(alpha = contentAlpha),
                textAlign = TextAlign.Center,
                maxLines = labelMaxLines,
                softWrap = labelMaxLines > 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(iconGap))
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = contentAlpha),
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

enum class IosCapsuleButtonVariant {
    Primary,
    Secondary,
    Text,
}
