package io.zer0.muse.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 消息气泡共享样式。
 *
 * 单聊与群聊统一走黑白灰双平面语义：
 *  - 用户气泡：高反差实心 [MaterialTheme.colorScheme.primary]（浅墨黑 / 深暖白）配 [onPrimary] 文字；
 *  - 助手气泡：纯净 [MaterialTheme.colorScheme.surface]（浅纯白 / 深暗炭）配极细 [outlineVariant] 边界；
 *  - 圆角：主体 [MuseCornerRadius.BUBBLE]（18dp）+ 方向尾巴 [MuseCornerRadius.BUBBLE_TAIL]（6dp）。
 */
object MuseBubbleStyles {
    /** 气泡最大宽度占屏比例（70%，与群聊口径一致）。 */
    const val MAX_WIDTH_FRACTION = 0.70f
    const val USER_CONVERSATION_WIDTH = 0.80f
    const val ASSISTANT_CONVERSATION_WIDTH = 0.88f

    /** 当前是否官方黑白灰骨架预设。 */
    @Composable
    fun isMonoBubbleTheme(): Boolean = LocalMuseThemeId.current in PresetThemes.map { it.id }

    /** 用户气泡默认底色（无皮肤）：高反差实心不透明表面。 */
    @Composable
    fun userSurfaceColor(): Color = MaterialTheme.colorScheme.primary

    /** 用户气泡默认描边（无皮肤）：高反差实心底无需额外描边。 */
    @Composable
    fun userBorderColor(): Color = Color.Transparent

    /** 助手气泡默认底色（无皮肤）：纯净卡片表面，与画布靠明度差自然分层。 */
    @Composable
    fun assistantSurfaceColor(): Color = MaterialTheme.colorScheme.surface

    /** 助手气泡默认描边（无皮肤）：0.5dp 发丝边界。 */
    @Composable
    fun assistantBorderColor(): Color = MaterialTheme.colorScheme.outlineVariant

    /** 用户气泡默认文字色（无皮肤）：与 [userSurfaceColor] 严格成对的高对比前景。 */
    @Composable
    fun userContentColor(): Color = MaterialTheme.colorScheme.onPrimary

    /** 气泡最大宽度（70% 屏宽）。 */
    @Composable
    fun maxBubbleWidth(): Dp = with(LocalConfiguration.current) { (screenWidthDp * MAX_WIDTH_FRACTION).dp }

    /** 用户气泡形状：主体圆角 [radiusDp]（默认 18dp）+ 右下 6dp 尾巴。 */
    fun userBubbleShape(radiusDp: Float? = null): RoundedCornerShape {
        val r = (radiusDp ?: MuseCornerRadius.BUBBLE.toFloat()).dp
        if (radiusDp == 0f) return RoundedCornerShape(r)
        return RoundedCornerShape(r, r, MuseCornerRadius.BUBBLE_TAIL.dp, r)
    }

    /** 助手气泡形状：主体圆角 [radiusDp]（默认 18dp）+ 左下 6dp 尾巴。 */
    fun assistantBubbleShape(radiusDp: Float? = null): RoundedCornerShape {
        val r = (radiusDp ?: MuseCornerRadius.BUBBLE.toFloat()).dp
        if (radiusDp == 0f) return RoundedCornerShape(r)
        return RoundedCornerShape(r, r, r, MuseCornerRadius.BUBBLE_TAIL.dp)
    }
}
