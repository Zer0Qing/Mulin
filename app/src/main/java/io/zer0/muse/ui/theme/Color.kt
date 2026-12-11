package io.zer0.muse.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Mulin 墨白原感配色令牌。
 *
 * 设计原则：95% 黑白灰精密层级 + ≤ 5% 克制点睛色。
 * 浅色以微暖中性画布（#F6F6F5）承托纯白卡片（#FFFFFF），主操作与用户气泡使用深墨（#18181B）；
 * 深色以深邃近黑画布（#0A0A0C）承托暗炭卡片（#161619），主操作与用户气泡使用暖白（#F4F4F6）。
 * 点睛色集中在 [MuseAccentColors]，仅用于开关开启、细进度条、在线圆点与激活微标。
 */

// ── 点睛色（≤ 5% 面积）────────────────────────────────────────
val AccentMonoLight = Color(0xFF18181B)
val AccentMonoDark = Color(0xFFF4F4F6)
val AccentForestLight = Color(0xFF2E6F52)
val AccentForestDark = Color(0xFF58B387)
val AccentSlateLight = Color(0xFF3F647E)
val AccentSlateDark = Color(0xFF74A9CE)
val AccentAmberLight = Color(0xFF9A6628)
val AccentAmberDark = Color(0xFFDDA458)
val AccentPlumLight = Color(0xFF754966)
val AccentPlumDark = Color(0xFFD5A3C3)
val AccentTerracottaLight = Color(0xFF9E4436)
val AccentTerracottaDark = Color(0xFFF0A28B)

// ── 品牌兼容色常量（与森木点睛色对齐，保持既有调用编译稳定）────────────
val LaurelGreen = AccentForestLight
val LaurelGreenBright = AccentForestDark
val LaurelGreenLightContainer = Color(0xFFE7F0EC)
val LaurelGreenDark = Color(0xFF1B4A35)
val LaurelGreenLight = Color(0xFFA7DFC2)
val LaurelGreenDarkContainer = Color(0xFF1A2E25)
val StarGold = Color(0xFFD4A24C)

// ── 浅色黑白灰双平面色板 ────────────────────────────────────────────────
/** 页面根底色：克制中性微暖白。 */
val LightBg = Color(0xFFF6F6F5)

/** 卡片 / 浮岛 / 弹层 / AI 气泡表面：纯白。 */
val LightSurface = Color(0xFFFFFFFF)

/** 柔和中性层：抽屉常驻 Agent 卡、次级胶囊、3-Tab 选中滑块、快选宫格。 */
val LightSurfaceSoft = Color(0xFFECECEB)

/** 高阶中性层：按压态、Sheet 把手、关闭态开关轨道。 */
val LightSurfaceHigh = Color(0xFFE2E2E0)

/** 浅色 AI 气泡表面：与纯白卡片同源，在 #F6F6F5 画布上自然分层。 */
val LightAiBubble = LightSurface

/** 主文字与高反差操作墨黑。 */
val Ink = Color(0xFF18181B)

/** 辅助文字与次级图标（在浅色画布上对比度 > 5.1:1）。 */
val LightInkMuted = Color(0xFF68686E)

/** 时间戳、占位提示与分组小标。 */
val Secondary = Color(0xFF929298)

/** 极细发丝分隔线与描边。 */
val Divider = Color(0xFFE5E5E3)

/** 危险色：仅用于危险项文字、图标与错误反馈。 */
val Danger = Color(0xFFC9362E)
val DangerLightContainer = Color(0xFFFBEAE9)

// ── 深色黑白灰双平面色板 ────────────────────────────────────────────────
/** 深色页面根底色：深邃近黑。 */
val DarkBg = Color(0xFF0A0A0C)

/** 深色卡片 / 浮岛 / 弹层 / AI 气泡表面：克制暗炭。 */
val DarkSurface = Color(0xFF161619)

/** 深色柔和中性层：抽屉 Agent 卡、次级胶囊、3-Tab 滑块。 */
val DarkSurfaceSoft = Color(0xFF222226)

/** 深色高阶中性层：按压态、Sheet 把手、关闭态开关轨道。 */
val DarkSurfaceHigh = Color(0xFF2C2C32)

/** 深色 AI 气泡表面。 */
val DarkAiBubble = DarkSurface

/** 深色主文字与高反差操作暖白。 */
val DarkInk = Color(0xFFF4F4F6)

/** 深色暖白主操作上的反相深墨文字。 */
val DarkOnAction = Color(0xFF111113)

/** 深色辅助文字与次级图标（在深色卡片上对比度 > 6.8:1）。 */
val DarkInkMuted = Color(0xFF9E9EA7)

/** 深色时间戳、占位提示与分组小标。 */
val DarkInkQuiet = Color(0xFF6E6E77)

/** 深色发丝分隔线与描边。 */
val DarkDivider = Color(0xFF252529)

/** 深色危险色与容器。 */
val DarkDanger = Color(0xFFF06A63)
val DangerDarkContainer = Color(0xFF3B1A19)

// ── 语义图表辅助色（低饱和，仅用于记忆时间轴与统计可视化）────────────────
val CoralWhisper = Color(0xFFD16D6A)
val LavenderDream = Color(0xFF8B82A8)
val AmberWarmth = Color(0xFFC89242)
val SageCalm = Color(0xFF5D9476)
val MistGray = Color(0xFFA8A8AE)

/** 会话列表单色头像托盘：保持黑白灰克制，不输出多色循环。 */
@Composable
fun avatarColors(): List<Color> = buildList {
    val scheme = MaterialTheme.colorScheme
    add(scheme.surfaceContainer)
    add(scheme.surfaceContainerHigh)
    add(scheme.surfaceVariant)
    add(scheme.surfaceContainerHighest)
}

internal val LightHairline = Color(0x1418181B)
internal val DarkHairline = Color(0x16FFFFFF)
