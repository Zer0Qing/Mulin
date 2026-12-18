package io.zer0.muse.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 强调变体与语义排版角色。
 *
 * 所有角色均以 [Typography] 扩展属性实现，确保随 `Typography.scaled()` 字号档位与
 * `withFontFamily()` 自定义字体自动联动，杜绝内联 `.copy(fontSize = ...)` 或静态常量漏缩。
 */

/** `labelLarge` 的强调档：列表项标题、卡片动作标签。 */
val Typography.labelLargeStrong: TextStyle
    get() = labelLarge.copy(fontWeight = FontWeight.SemiBold)

/** `bodyMedium` 的强调档：正文键名、计数前缀、提醒行。 */
val Typography.bodyMediumStrong: TextStyle
    get() = bodyMedium.copy(fontWeight = FontWeight.Medium)

/** `titleSmall` 的强调档：分组与抽屉强标题（严格重于基础 SemiBold）。 */
val Typography.titleSmallStrong: TextStyle
    get() = titleSmall.copy(fontWeight = FontWeight.Bold)

/** `bodyLarge` 的强调档：会话正文引导句。 */
val Typography.bodyLargeStrong: TextStyle
    get() = bodyLarge.copy(fontWeight = FontWeight.Medium)

/** `bodySmall` 的强调档：说明行中需强调的短句。 */
val Typography.bodySmallStrong: TextStyle
    get() = bodySmall.copy(fontWeight = FontWeight.SemiBold)

/** `labelSmall` 的强调档：微徽章、脚注标签词。 */
val Typography.labelSmallStrong: TextStyle
    get() = labelSmall.copy(fontWeight = FontWeight.SemiBold)

/** `titleMedium` 的强调档：强标题。 */
val Typography.titleMediumStrong: TextStyle
    get() = titleMedium.copy(fontWeight = FontWeight.Bold)

/** `bodyLarge` 的再强调档。 */
val Typography.bodyLargeEmphasis: TextStyle
    get() = bodyLarge.copy(fontWeight = FontWeight.SemiBold)

/** `bodySmall` 的再强调档。 */
val Typography.bodySmallEmphasis: TextStyle
    get() = bodySmall.copy(fontWeight = FontWeight.Bold)

val Typography.headlineMediumStrong: TextStyle
    get() = headlineMedium.copy(fontWeight = FontWeight.Bold)

internal val Typography.classicHomeTitle: TextStyle
    get() = displaySmall.copy(fontWeight = FontWeight.Bold)

/** 顶栏与抽屉品牌字标：与全站系统无衬线体统一，不使用孤立衬线字体。 */
internal val Typography.classicHomeWordmark: TextStyle
    get() = titleLarge.copy(fontWeight = FontWeight.Bold)

val Typography.bodyMediumEmphasis: TextStyle
    get() = bodyMedium.copy(fontWeight = FontWeight.SemiBold)

val Typography.bodySmallMedium: TextStyle
    get() = bodySmall.copy(fontWeight = FontWeight.Medium)

val Typography.labelMediumStrong: TextStyle
    get() = labelMedium.copy(fontWeight = FontWeight.SemiBold)

val Typography.labelMediumRegular: TextStyle
    get() = labelMedium.copy(fontWeight = FontWeight.Normal)

val Typography.labelSmallEmphasis: TextStyle
    get() = labelSmall.copy(fontWeight = FontWeight.Bold)

// ── 业务语义排版角色（消灭页面内零散裸样式）─────────────────────────────

/** 首页与抽屉每日问候大字（25sp SemiBold，微负字距）。 */
val Typography.briefingGreeting: TextStyle
    get() = displaySmall

/** 每日总结正文（14sp / 22sp 行高；展示层严禁设 maxLines 截断）。 */
val Typography.briefingSummary: TextStyle
    get() = bodyMedium

/** 抽屉侧栏顶栏品牌字标（21sp Bold）。 */
val Typography.drawerWordmark: TextStyle
    get() = headlineMedium.copy(fontWeight = FontWeight.Bold)

/** 抽屉 5 项功能导航文字（15sp SemiBold）。 */
val Typography.drawerNavLabel: TextStyle
    get() = titleSmall

/** BOT 详情页居中大名（20sp SemiBold）。 */
val Typography.botDetailName: TextStyle
    get() = titleLarge

/** 助手对话页头像下方的名字胶囊。 */
val Typography.botNamePill: TextStyle
    get() = labelLargeStrong.let { it.copy(fontSize = it.fontSize * 1.2f, lineHeight = it.lineHeight * 1.2f) }

/** 引用块正文（统一 Markdown / 回复引用 / 知识摘录字体规格）。 */
val Typography.quoteBody: TextStyle
    get() = bodyMedium

/** 行内代码样式（等宽字族，继承 bodySmall 缩放）。 */
val Typography.codeInline: TextStyle
    get() = bodySmall.copy(fontFamily = MuseMonoFontFamily)

/** 设备验证码 / 短码展示样式（等宽加宽字距，便于逐字抄写）。 */
val Typography.deviceCode: TextStyle
    get() = headlineMedium.copy(
        fontWeight = FontWeight.SemiBold,
        fontFamily = MuseMonoFontFamily,
        letterSpacing = 2.sp,
    )

internal val TextStyle.mediumEmphasis: TextStyle
    get() = copy(fontWeight = FontWeight.Medium)

internal object MuseInlineTextStyles {
    val medium = SpanStyle(fontWeight = FontWeight.Medium)
    val strong = SpanStyle(fontWeight = FontWeight.SemiBold)
    val emphasis = SpanStyle(fontWeight = FontWeight.Bold)
}
