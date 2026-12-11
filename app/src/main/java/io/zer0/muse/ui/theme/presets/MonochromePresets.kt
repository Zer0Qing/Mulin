package io.zer0.muse.ui.theme.presets

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import io.zer0.muse.R
import io.zer0.muse.ui.theme.Danger
import io.zer0.muse.ui.theme.DangerDarkContainer
import io.zer0.muse.ui.theme.DangerLightContainer
import io.zer0.muse.ui.theme.DarkAmberAccentColors
import io.zer0.muse.ui.theme.DarkBg
import io.zer0.muse.ui.theme.DarkDanger
import io.zer0.muse.ui.theme.DarkForestAccentColors
import io.zer0.muse.ui.theme.DarkHairline
import io.zer0.muse.ui.theme.DarkInk
import io.zer0.muse.ui.theme.DarkInkMuted
import io.zer0.muse.ui.theme.DarkInkQuiet
import io.zer0.muse.ui.theme.DarkOnAction
import io.zer0.muse.ui.theme.DarkPlumAccentColors
import io.zer0.muse.ui.theme.DarkSlateAccentColors
import io.zer0.muse.ui.theme.DarkSurface
import io.zer0.muse.ui.theme.DarkSurfaceHigh
import io.zer0.muse.ui.theme.DarkSurfaceSoft
import io.zer0.muse.ui.theme.DarkTerracottaAccentColors
import io.zer0.muse.ui.theme.Ink
import io.zer0.muse.ui.theme.LightAmberAccentColors
import io.zer0.muse.ui.theme.LightBg
import io.zer0.muse.ui.theme.LightForestAccentColors
import io.zer0.muse.ui.theme.LightHairline
import io.zer0.muse.ui.theme.LightInkMuted
import io.zer0.muse.ui.theme.LightPlumAccentColors
import io.zer0.muse.ui.theme.LightSlateAccentColors
import io.zer0.muse.ui.theme.LightSurface
import io.zer0.muse.ui.theme.LightSurfaceHigh
import io.zer0.muse.ui.theme.LightSurfaceSoft
import io.zer0.muse.ui.theme.LightTerracottaAccentColors
import io.zer0.muse.ui.theme.MuseAccentColors
import io.zer0.muse.ui.theme.PresetTheme
import io.zer0.muse.ui.theme.Secondary

/**
 * 统一的浅色黑白灰双平面骨架。
 *
 * 所有官方预设共享同一组画布（#F6F6F5）、纯白卡片（#FFFFFF）与深墨操作色（#18181B），
 * 防止不同主题间出现色温跳跃或大面积彩色铺底；差异仅体现在 [MuseAccentColors] 的 ≤ 5% 点睛色。
 */
internal fun monochromeLightColorScheme(): ColorScheme = lightColorScheme(
    primary = Ink,
    onPrimary = Color.White,
    primaryContainer = LightSurfaceSoft,
    onPrimaryContainer = Ink,
    inversePrimary = LightBg,
    secondary = LightInkMuted,
    onSecondary = Color.White,
    secondaryContainer = LightSurfaceSoft,
    onSecondaryContainer = Ink,
    tertiary = LightInkMuted,
    onTertiary = Color.White,
    tertiaryContainer = LightSurfaceSoft,
    onTertiaryContainer = Ink,
    background = LightBg,
    onBackground = Ink,
    surface = LightSurface,
    onSurface = Ink,
    surfaceVariant = LightSurfaceSoft,
    onSurfaceVariant = LightInkMuted,
    surfaceDim = LightSurfaceSoft,
    surfaceBright = LightSurface,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurfaceSoft,
    surfaceContainerHigh = LightSurfaceHigh,
    surfaceContainerHighest = Color(0xFFD8D8D5),
    surfaceTint = Color.Transparent,
    inverseSurface = Ink,
    inverseOnSurface = LightSurface,
    error = Danger,
    onError = Color.White,
    errorContainer = DangerLightContainer,
    onErrorContainer = Color(0xFF9F221C),
    outline = Secondary,
    outlineVariant = LightHairline,
    scrim = Color.Black,
)

/**
 * 统一的深色黑白灰双平面骨架。
 *
 * 画布（#0A0A0C）与暗炭卡片（#161619）自带清晰明度差，主操作使用高反差暖白（#F4F4F6）。
 */
internal fun monochromeDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = DarkInk,
    onPrimary = DarkOnAction,
    primaryContainer = DarkSurfaceSoft,
    onPrimaryContainer = DarkInk,
    inversePrimary = DarkBg,
    secondary = DarkInkMuted,
    onSecondary = DarkOnAction,
    secondaryContainer = DarkSurfaceSoft,
    onSecondaryContainer = DarkInk,
    tertiary = DarkInkMuted,
    onTertiary = DarkOnAction,
    tertiaryContainer = DarkSurfaceSoft,
    onTertiaryContainer = DarkInk,
    background = DarkBg,
    onBackground = DarkInk,
    surface = DarkSurface,
    onSurface = DarkInk,
    surfaceVariant = DarkSurfaceSoft,
    onSurfaceVariant = DarkInkMuted,
    surfaceDim = DarkBg,
    surfaceBright = DarkSurfaceHigh,
    surfaceContainerLowest = DarkBg,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceSoft,
    surfaceContainerHigh = DarkSurfaceHigh,
    surfaceContainerHighest = Color(0xFF35353C),
    surfaceTint = Color.Transparent,
    inverseSurface = DarkInk,
    inverseOnSurface = DarkOnAction,
    error = DarkDanger,
    onError = DarkOnAction,
    errorContainer = DangerDarkContainer,
    onErrorContainer = Color(0xFFFFB4AE),
    outline = DarkInkQuiet,
    outlineVariant = DarkHairline,
    scrim = Color.Black,
)

val ForestTheme = PresetTheme(
    id = "forest",
    nameResId = R.string.theme_v4_forest,
    lightScheme = monochromeLightColorScheme(),
    darkScheme = monochromeDarkColorScheme(),
    lightAccent = LightForestAccentColors,
    darkAccent = DarkForestAccentColors,
)

val SlateTheme = PresetTheme(
    id = "slate",
    nameResId = R.string.theme_v4_slate,
    lightScheme = monochromeLightColorScheme(),
    darkScheme = monochromeDarkColorScheme(),
    lightAccent = LightSlateAccentColors,
    darkAccent = DarkSlateAccentColors,
)

val AmberTheme = PresetTheme(
    id = "amber",
    nameResId = R.string.theme_v4_amber,
    lightScheme = monochromeLightColorScheme(),
    darkScheme = monochromeDarkColorScheme(),
    lightAccent = LightAmberAccentColors,
    darkAccent = DarkAmberAccentColors,
)

val PlumTheme = PresetTheme(
    id = "mulin.v4.plum",
    nameResId = R.string.theme_v4_plum,
    lightScheme = monochromeLightColorScheme(),
    darkScheme = monochromeDarkColorScheme(),
    lightAccent = LightPlumAccentColors,
    darkAccent = DarkPlumAccentColors,
)

val TerracottaTheme = PresetTheme(
    id = "mulin.v4.terracotta",
    nameResId = R.string.theme_v4_terracotta,
    lightScheme = monochromeLightColorScheme(),
    darkScheme = monochromeDarkColorScheme(),
    lightAccent = LightTerracottaAccentColors,
    darkAccent = DarkTerracottaAccentColors,
)
