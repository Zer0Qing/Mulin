package io.zer0.muse.ui.common.surface

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseGlowTokens
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpringTier

/**
 * 卡片按压效果 — 触觉交互核心组件。
 *
 * 按下时:
 *  - 背景颜色渐变 (200ms easeOutCubic): 浅色提亮 55%,深色模式轻微提亮 18%
 *  - 可选缩放 (0.98): 轻微缩小营造"陷入"感
 *    缩放取统一弹簧档位 BOUNCY(回弹档),按下与回弹自带轻微过冲;
 *    系统关闭动画时由档位工厂统一降级为即时完成
 *  - 可选触觉反馈: 轻击
 *
 * 无涟漪效果 (indication = null), 替代标准 `clickable {}` 的 Surface。
 *
 * 用法:
 * ```
 * MuseCardPress(onClick = { ... }) {
 *     Text("卡片内容")
 * }
 * ```
 *
 * @param onClick 点击回调
 * @param modifier 修饰符
 * @param shape 卡片形状 (默认 12dp 圆角)
 * @param containerColor 背景色 (默认 `surface`)
 * @param elevation 阴影高度 (默认 0dp, 平坦风格)
 * @param enableScale 是否启用按压缩放 (默认 false)
 * @param enableHaptic 是否启用触觉反馈 (默认 true)
 * @param content 卡片内容
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MuseCardPress(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(MuseCornerRadius.BUTTON.dp),
    containerColor: Color = MaterialTheme.colorScheme.surface,
    elevation: Dp = MuseElevation.none,
    enableScale: Boolean = false,
    enableHaptic: Boolean = true,
    /** v1.0.16: 可选长按回调,用于长按菜单等场景;为空时使用普通 clickable。 */
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current

    val focused by interactionSource.collectIsFocusedAsState()
    val dark = containerColor.luminance() < 0.5f
    val pressedColor = lerp(
        containerColor,
        (if (dark) Color.White else Color.Black).copy(alpha = containerColor.alpha),
        MuseGlowTokens.forTheme(dark).peakAlpha,
    )
    val highlighted = enabled && (isPressed || focused)
    val animatedColor by animateColorAsState(
        targetValue = if (highlighted) pressedColor else containerColor,
        animationSpec = MuseMotion.tween(if (highlighted) 0 else MuseAnimation.FAST_MS),
        label = "card_press_color",
    )

    val animatedScale by animateFloatAsState(
        targetValue = if (enabled && isPressed && enableScale && !MuseMotion.isReducedMotion()) 0.98f else 1f,
        animationSpec = MuseMotion.spring(MuseSpringTier.BOUNCY),
        label = "card_press_scale",
    )

    // v1.0.16: 根据是否有 onLongClick 选择 clickable/combinedClickable,两者均无 Material ripple 遮罩
    val pressModifier = if (!enabled) {
        Modifier.semantics { disabled() }
    } else if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null, // 无涟漪
            // v1.0.74 fix (前端审计 3.4): 补 role=Button,与 clickable 分支对齐
            // (原 combinedClickable 分支漏传 role,TalkBack 读不出按钮语义)
            role = Role.Button,
            onClick = {
                if (enableHaptic) {
                    MuseHaptics.light(haptic)
                }
                onClick()
            },
            onLongClick = onLongClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null, // 无涟漪
            role = Role.Button,
            onClick = {
                if (enableHaptic) {
                    MuseHaptics.light(haptic)
                }
                onClick()
            },
        )
    }

    Surface(
        modifier = modifier
            .scale(animatedScale)
            .then(pressModifier),
        shape = shape,
        color = if (enabled) animatedColor else containerColor,
        shadowElevation = elevation,
    ) {
        content()
    }
}
