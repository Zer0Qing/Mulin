@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseMotion

@Composable
internal fun TelegramActionCard(
    onQuote: () -> Unit,
    onCopy: (() -> Unit)?,
    onCopyReasoning: (() -> Unit)?,
    onSelectText: (() -> Unit)?,
    onShare: (() -> Unit)?,
    checklistLabel: String,
    onChecklist: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onMore: () -> Unit,
    // F-2: 跨会话转发
    onForward: (() -> Unit)? = null,
) {
    // D4 (CHAT-05): 长按菜单跟随主题 — 去写死黑白配色,改用 colorScheme 语义色,
    // 自定义主题/深色下不再出戏。
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val textColor = MaterialTheme.colorScheme.onSurface
    val iconBlock = MaterialTheme.colorScheme.surfaceVariant
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)

    // 进场动画:scale 0.92 → 1 + fade
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS, easing = FastOutSlowInEasing),
        label = "menuScale",
    )
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "menuAlpha",
    )
    Surface(
        color = bg,
        shape = RoundedCornerShape(MuseCornerRadius.BUBBLE.dp),
        shadowElevation = 10.dp,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 170.dp, max = 210.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }
                .verticalScroll(rememberScrollState())
                .padding(vertical = 5.dp),
        ) {
            FixedColorActionRow(MuseIcons.reply, stringResource(R.string.message_action_quote), textColor, iconBlock, onQuote)
            if (onCopy != null) FixedColorActionRow(MuseIcons.copy, stringResource(R.string.common_copy), textColor, iconBlock, onCopy)
            if (onCopyReasoning != null) {
                FixedColorActionRow(MuseIcons.atom, stringResource(R.string.message_quick_copy_reasoning), textColor, iconBlock, onCopyReasoning)
            }
            if (onSelectText != null) FixedColorActionRow(MuseIcons.square, stringResource(R.string.action_select_text), textColor, iconBlock, onSelectText)
            if (onShare != null) {
                FixedColorActionRow(MuseIcons.share, stringResource(R.string.chat_share_message_text), textColor, iconBlock, onShare)
            }
            if (onChecklist != null) {
                FixedColorActionRow(MuseIcons.check, checklistLabel, textColor, iconBlock, onChecklist)
            }
            // F-2: 跨会话转发(与分享并列)
            if (onForward != null) {
                FixedColorActionRow(MuseIcons.swapHorizontal, stringResource(R.string.chat_forward_action), textColor, iconBlock, onForward)
            }
            if (onEdit != null) {
                FixedColorActionRow(MuseIcons.edit, stringResource(R.string.common_edit), textColor, iconBlock, onEdit)
            }
            // 固定色细分割线
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .height(0.5.dp)
                    .background(divider),
            )
            FixedColorActionRow(MuseIcons.moreHorizontal, stringResource(R.string.action_more), textColor, iconBlock, onMore)
        }
    }
}

/** v1.0.72: 固定配色菜单行(紧凑:小图标底块 + 小行高 + 按压 scale)。 */
@Composable
private fun FixedColorActionRow(icon: ImageVector, text: String, textColor: Color, iconBlockColor: Color, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isPressed) 0.95f else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "rowScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(MuseCornerRadius.BUTTON.dp))
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 小图标底块
        Surface(
            shape = RoundedCornerShape(MuseCornerRadius.SMALL.dp),
            color = iconBlockColor,
            modifier = Modifier.size(30.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = text,
                    modifier = Modifier.size(16.dp),
                    tint = textColor,
                )
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
        )
    }
}

/** 用户头像未设置、加载中或加载失败时的首字占位。 */
