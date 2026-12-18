package io.zer0.muse.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isUnspecified
import io.zer0.muse.data.ChatPreferences

/**
 * 聊天正文用户自定义字号与字距安全边界。
 *
 * 字距区间收紧在 `-0.02em .. 0.06em`：下限守住紧致排布不粘连，上限防止过大字距破坏中文阅读节奏。
 */
internal object ChatBodyTypography {
    val fontScaleRange = 0.85f..1.30f
    val spacingRange = -0.02f..0.06f

    fun style(base: TextStyle, preferences: ChatPreferences, skinScale: Float = 1f): TextStyle {
        val scale = preferences.messageFontScale.coerceIn(fontScaleRange) * skinScale
        val clampedSpacing = preferences.messageLetterSpacingEm.coerceIn(spacingRange)
        return base.copy(
            fontSize = base.fontSize * scale,
            lineHeight = if (base.lineHeight.isUnspecified) base.lineHeight else base.lineHeight * scale,
            letterSpacing = clampedSpacing.em,
        )
    }
}
