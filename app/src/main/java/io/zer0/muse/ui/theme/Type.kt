package io.zer0.muse.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.zer0.common.Logger
import io.zer0.muse.data.InterfaceFontSizePreset

/**
 * Mulin 墨白原感全量字型规范。
 *
 * 覆盖 Material 3 全部 15 个 Typography 槽位，不留任何原生默认回退缺口：
 *  - 字族：默认系统无衬线字体（清晰、加载零开销、支持用户导入自定义字体），代码走 Monospace；
 *  - 字距：大标题与页头采用微负字距（-0.4sp ~ -0.1sp）收紧重心；正文与按钮保持 0sp 自然排布；
 *    极小标签保持 +0.1sp 防粘连；
 *  - 行高：对话长文正文维持 1.6 倍行高（16sp → 25.6sp），每日总结与辅文维持 1.57 倍（14sp → 22sp）；
 *  - 可读底线：全站无低于 12sp 的字号。
 */
val MuseTypography: Typography = Typography(
    // ── 展示层（大标题微负字距）─────────────────────────────────────────
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.4).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 25.sp,
        lineHeight = 31.sp,
        letterSpacing = (-0.4).sp,
    ),

    // ── 页首标题层 ──────────────────────────────────────────────────────
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp,
    ),

    // ── 组件与列表标题层 ────────────────────────────────────────────────
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp,
    ),

    // ── 正文层（长文与每日总结自然换行，零多余正字距）────────────────────
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 25.6.sp,
        letterSpacing = 0.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.sp,
    ),

    // ── 标签与操作层（全站不低于 12sp）──────────────────────────────────
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
    ),
)

/** 代码块与行内代码等宽字体（系统 Monospace）。 */
val MuseMonoFontFamily: FontFamily = FontFamily.Monospace

private val DisplayGreeting = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.SemiBold,
    fontSize = 30.sp,
    lineHeight = 37.sp,
    letterSpacing = (-0.4).sp,
)

/** 展示问候：与全站无衬线体系同源，并随应用字号档位和自定义字族联动。 */
internal val Typography.museDisplayGreeting: TextStyle
    get() {
        val factor = displayLarge.fontSize.value / MuseTypography.displayLarge.fontSize.value
        val scaled = if (factor == 1f) DisplayGreeting else DisplayGreeting.scale(factor)
        val activeFamily = bodyLarge.fontFamily ?: FontFamily.Default
        return if (activeFamily == FontFamily.Default) scaled else scaled.copy(fontFamily = activeFamily)
    }

/**
 * 将 Typography 全部 15 个样式的字体族替换为指定字体。
 * 仅替换 fontFamily，保留字号、行高、字重与字距；代码块显式使用 [MuseMonoFontFamily]。
 */
fun Typography.withFontFamily(family: FontFamily): Typography = copy(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

/**
 * 字号缩放：按档位或合法数值倍率等比缩放全部 15 个样式。
 * 4 档预设：small=0.85x / medium=1.0x / large=1.15x / xlarge=1.3x。
 */
fun Typography.scaled(scale: String): Typography {
    val factor = InterfaceFontSizePreset.factorFor(scale) ?: run {
        Logger.w("MuseTypography", "未知 fontSizeScale=$scale,回退 medium")
        InterfaceFontSizePreset.MEDIUM.factor
    }
    return scaledBy(factor)
}

internal fun Typography.scaledBy(factor: Float): Typography {
    if (factor == 1.0f) return this
    return copy(
        displayLarge = displayLarge.scale(factor),
        displayMedium = displayMedium.scale(factor),
        displaySmall = displaySmall.scale(factor),
        headlineLarge = headlineLarge.scale(factor),
        headlineMedium = headlineMedium.scale(factor),
        headlineSmall = headlineSmall.scale(factor),
        titleLarge = titleLarge.scale(factor),
        titleMedium = titleMedium.scale(factor),
        titleSmall = titleSmall.scale(factor),
        bodyLarge = bodyLarge.scale(factor),
        bodyMedium = bodyMedium.scale(factor),
        bodySmall = bodySmall.scale(factor),
        labelLarge = labelLarge.scale(factor),
        labelMedium = labelMedium.scale(factor),
        labelSmall = labelSmall.scale(factor),
    )
}

/** 单个 TextStyle 按比例缩放 fontSize / lineHeight / letterSpacing。 */
private fun TextStyle.scale(factor: Float): TextStyle {
    val scaledLetterSpacing = if (letterSpacing != TextUnit.Unspecified) {
        letterSpacing * factor
    } else {
        letterSpacing
    }
    val scaledFontSize = if (fontSize != TextUnit.Unspecified) fontSize * factor else fontSize
    val scaledLineHeight = if (lineHeight != TextUnit.Unspecified) lineHeight * factor else lineHeight
    return copy(
        fontSize = scaledFontSize,
        lineHeight = scaledLineHeight,
        letterSpacing = scaledLetterSpacing,
    )
}
