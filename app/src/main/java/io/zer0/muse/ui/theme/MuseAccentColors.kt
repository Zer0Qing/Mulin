package io.zer0.muse.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 极克制点睛色令牌（占比 ≤ 5%）。
 *
 * 与 `colorScheme.primary`（黑白灰高反差主操作位）解耦：
 * 仅用于开关开启态、细进度条、在线/运行小圆点与少量激活微标，
 * 避免大面积彩色铺底破坏全站黑白灰骨架。
 */
@Immutable
data class MuseAccentColors(
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val onAccentSoft: Color,
)

val LightMonoAccentColors = MuseAccentColors(
    accent = AccentMonoLight,
    onAccent = Color.White,
    accentSoft = LightSurfaceSoft,
    onAccentSoft = Ink,
)

val DarkMonoAccentColors = MuseAccentColors(
    accent = AccentMonoDark,
    onAccent = DarkOnAction,
    accentSoft = DarkSurfaceSoft,
    onAccentSoft = DarkInk,
)

val LightForestAccentColors = MuseAccentColors(
    accent = AccentForestLight,
    onAccent = Color.White,
    accentSoft = Color(0xFFE7F0EC),
    onAccentSoft = Color(0xFF1B4A35),
)

val DarkForestAccentColors = MuseAccentColors(
    accent = AccentForestDark,
    onAccent = DarkOnAction,
    accentSoft = Color(0xFF1A2E25),
    onAccentSoft = Color(0xFFA7DFC2),
)

val LightSlateAccentColors = MuseAccentColors(
    accent = AccentSlateLight,
    onAccent = Color.White,
    accentSoft = Color(0xFFEAF0F4),
    onAccentSoft = Color(0xFF264255),
)

val DarkSlateAccentColors = MuseAccentColors(
    accent = AccentSlateDark,
    onAccent = DarkOnAction,
    accentSoft = Color(0xFF1A2833),
    onAccentSoft = Color(0xFFB3D3E9),
)

val LightAmberAccentColors = MuseAccentColors(
    accent = AccentAmberLight,
    onAccent = Color.White,
    accentSoft = Color(0xFFF5EFE6),
    onAccentSoft = Color(0xFF664215),
)

val DarkAmberAccentColors = MuseAccentColors(
    accent = AccentAmberDark,
    onAccent = DarkOnAction,
    accentSoft = Color(0xFF302619),
    onAccentSoft = Color(0xFFF0CB93),
)

val LightPlumAccentColors = MuseAccentColors(
    accent = AccentPlumLight,
    onAccent = Color.White,
    accentSoft = Color(0xFFF4E9F0),
    onAccentSoft = Color(0xFF5F3855),
)

val DarkPlumAccentColors = MuseAccentColors(
    accent = AccentPlumDark,
    onAccent = DarkOnAction,
    accentSoft = Color(0xFF362630),
    onAccentSoft = Color(0xFFF1CAE2),
)

val LightTerracottaAccentColors = MuseAccentColors(
    accent = AccentTerracottaLight,
    onAccent = Color.White,
    accentSoft = Color(0xFFF8EAE4),
    onAccentSoft = Color(0xFF712D24),
)

val DarkTerracottaAccentColors = MuseAccentColors(
    accent = AccentTerracottaDark,
    onAccent = DarkOnAction,
    accentSoft = Color(0xFF39241F),
    onAccentSoft = Color(0xFFFFD0C2),
)

val LocalMuseAccentColors = staticCompositionLocalOf { LightMonoAccentColors }

/** 便捷访问：`MaterialTheme.accentColors.accent`。 */
@Suppress("UnusedReceiverParameter")
val MaterialTheme.accentColors: MuseAccentColors
    @Composable
    @ReadOnlyComposable
    get() = LocalMuseAccentColors.current
