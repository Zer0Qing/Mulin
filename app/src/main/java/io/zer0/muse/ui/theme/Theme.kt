package io.zer0.muse.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.core.view.WindowCompat
import io.zer0.common.Logger
import io.zer0.material3.LocalMuseDropdownWindowEffect
import io.zer0.muse.ui.common.feedback.MuseOverlayWindowExit

/**
 * v0.52: 从 Context 链中查找 Activity(用于操作 Window)。
 * Compose 里 LocalContext 可能是 ContextWrapper 包裹的,需向上回溯找到 Activity。
 */
private fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

/** The active manual theme, with no manual ID while the system supplies the palette. */
internal val LocalMuseThemeId = staticCompositionLocalOf<String?> { "mono" }

private data class ResolvedMusePalette(
    val manualThemeId: String?,
    val colors: ColorScheme,
    val accentColors: MuseAccentColors,
)

private data class MusePaletteSettings(
    val mainThemeId: String = "mono",
    val darkThemeId: String = "",
    val dynamicColor: Boolean = false,
    val customThemes: List<CustomTheme> = emptyList(),
    val highContrast: Boolean = false,
) {
    fun resolve(context: Context, dark: Boolean): ResolvedMusePalette {
        val resolved = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val dynamicScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            ResolvedMusePalette(
                manualThemeId = null,
                colors = dynamicScheme,
                accentColors = MuseAccentColors(
                    accent = dynamicScheme.primary,
                    onAccent = dynamicScheme.onPrimary,
                    accentSoft = dynamicScheme.primaryContainer,
                    onAccentSoft = dynamicScheme.onPrimaryContainer,
                ),
            )
        } else {
            val id = if (dark && darkThemeId.isNotBlank()) darkThemeId else mainThemeId
            val custom = customThemes.firstOrNull { it.id == id }
            if (custom != null) {
                val customScheme = custom.generateColorScheme(dark)
                ResolvedMusePalette(
                    manualThemeId = custom.id,
                    colors = customScheme,
                    accentColors = MuseAccentColors(
                        accent = customScheme.primary,
                        onAccent = customScheme.onPrimary,
                        accentSoft = customScheme.primaryContainer,
                        onAccentSoft = customScheme.onPrimaryContainer,
                    ),
                )
            } else {
                val preset = findPresetTheme(id)
                ResolvedMusePalette(
                    manualThemeId = preset.id,
                    colors = when {
                        dark -> preset.darkScheme
                        highContrast -> preset.lightScheme
                        else -> preset.lightScheme.lightControlSurfaces()
                    },
                    accentColors = if (dark) preset.darkAccent else preset.lightAccent,
                )
            }
        }
        return resolved.copy(colors = resolved.colors.forMuseAppearance(dark, highContrast))
    }
}

/** Lower the tint of controls on light preset pages while retaining the original action and text contrast. */
private fun ColorScheme.lightControlSurfaces(): ColorScheme {
    val control = androidx.compose.ui.graphics.lerp(surface, surfaceContainer, 0.44f)
    return copy(
        primaryContainer = control,
        secondaryContainer = control,
        tertiaryContainer = control,
        surfaceVariant = control,
        surfaceDim = control,
        surfaceContainer = control,
        surfaceContainerHigh = androidx.compose.ui.graphics.lerp(surface, surfaceContainerHigh, 0.48f),
        surfaceContainerHighest = androidx.compose.ui.graphics.lerp(surface, surfaceContainerHighest, 0.46f),
    )
}

internal fun ColorScheme.forMuseAppearance(dark: Boolean, highContrast: Boolean): ColorScheme =
    if (highContrast) toHighContrast(dark) else this

private val LocalMusePaletteSettings = staticCompositionLocalOf { MusePaletteSettings() }

internal val LocalMuseHighContrast = staticCompositionLocalOf { false }

@Composable
internal fun rememberMusePreviewColorScheme(dark: Boolean): ColorScheme {
    if (dark == LocalIsDarkTheme.current) return MaterialTheme.colorScheme
    val context = LocalContext.current
    val palette = LocalMusePaletteSettings.current
    val configuration = LocalConfiguration.current.takeIf { palette.dynamicColor }
    return remember(context, palette, dark, configuration) { palette.resolve(context, dark).colors }
}

/**
 * Muse 主题入口 (v0.22 重写)。
 *
 * 设计决策:
 *  - 用 [MaterialExpressiveTheme] 替代 MaterialTheme,启用 [MotionScheme.expressive]
 *    (CardGroup 按压动画、页面切换弹性动效均依赖此)
 *  - 6 套预设主题 (warm_paper / sakura / ocean / spring / autumn / amoled) 由 [themeId] 切换
 *  - v1.97 gap7: 支持自定义主题 ([customThemes]) — 用户基于种子色生成的 ColorScheme,
 *    优先级介于动态色与预设主题之间(动态色 > 自定义 > 预设)
 *  - 主题模式 (system / light / dark) 由 [darkTheme] 控制
 *  - 不启用 Material You 动态取色 (dynamicColor):品牌色不被系统壁纸污染
 *    (如未来需要,可在 settings 加开关,这里保留参数)
 *  - 字号缩放 [fontSizeScale] 通过 [MuseTypography.scaled] 应用到所有文字
 *
 * Safe Mode 说明 (L-13):各参数均带默认值(darkTheme 跟随系统、themeId=mono、
 * fontSizeScale=medium),故 `MuseTheme { content }` 即可独立运行。Safe Mode 设计目标
 * 是"最小可用":在 SettingsRepository 尚未就绪或读取失败的降级场景下,不依赖任何运行时
 * 状态即可渲染基本界面,因此刻意不接入动态色 / 自定义主题 / 字号缩放。
 *
 * @param darkTheme 是否深色模式 (由调用方据 SettingsRepository.themeModeFlow 决定)
 * @param themeId 预设主题 id (由调用方据 SettingsRepository.themeIdFlow 传入)
 * @param darkThemeId 深色模式独立主题 id (空字符串表示跟随亮色主题的暗色版)
 * @param fontSizeScale 已保存的界面字号档位或数值倍率
 * @param dynamicColor 是否启用 Material You 动态取色 (默认 false)
 * @param customThemes v1.97 gap7: 用户自定义主题列表(基于种子色生成 ColorScheme)
 * @param bodyFontFamily 由调用方加载的应用字体，默认使用系统字体。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
@Suppress(
    "LongParameterList",
    "CyclomaticComplexMethod",
    // 主题根组件:主题模式/动态色/自定义主题/字体等参数集合与取色回退分支为屏幕级固有结构
)
fun MuseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themeId: String = "mono",
    darkThemeId: String = "",
    fontSizeScale: String = "medium",
    dynamicColor: Boolean = false,
    customThemes: List<CustomTheme> = emptyList(),
    bodyFontFamily: FontFamily = FontFamily.Default,
    highContrast: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val composeDensity = LocalDensity.current
    val composeConfiguration = LocalConfiguration.current
    val palette = remember(themeId, darkThemeId, dynamicColor, customThemes, highContrast) {
        MusePaletteSettings(themeId, darkThemeId, dynamicColor, customThemes, highContrast)
    }
    val paletteConfiguration = composeConfiguration.takeIf { dynamicColor }
    val resolvedPalette = remember(context, palette, darkTheme, paletteConfiguration) { palette.resolve(context, darkTheme) }
    val effectiveColorScheme = resolvedPalette.colors

    // v0.52: 预染色状态栏 + 导航栏,避免主题切换闪烁(先白后黑 / 先黑后白)。
    val view = LocalView.current
    LaunchedEffect(
        composeDensity.density,
        composeDensity.fontScale,
        composeConfiguration.screenWidthDp,
        composeConfiguration.screenHeightDp,
        composeConfiguration.smallestScreenWidthDp,
    ) {
        // 实机“整套 UI 缩小”诊断：同时记录 Compose/Resources/View 三层缩放，
        // 用于区分系统显示大小、厂商兼容缩放与应用代码缩放。
        val resourceMetrics = context.resources.displayMetrics
        Logger.i(
            "MuseDensity",
            "composeDensity=${composeDensity.density}, composeFontScale=${composeDensity.fontScale}, " +
                "resourceDensity=${resourceMetrics.density}, resourceDensityDpi=${resourceMetrics.densityDpi}, " +
                "windowDp=${composeConfiguration.screenWidthDp}x${composeConfiguration.screenHeightDp}, " +
                "smallestWidthDp=${composeConfiguration.smallestScreenWidthDp}, " +
                "view=${view.width}x${view.height}, viewScale=${view.scaleX}x${view.scaleY}",
        )
    }
    if (!view.isInEditMode) {
        // The localized composition context supplies resources. The host view owns the window.
        val window = view.context.findActivity()?.window
        DisposableEffect(window, darkTheme, effectiveColorScheme.background) {
            val decor = window?.decorView
            val applyAppearance = Runnable {
                if (window != null && decor != null) {
                    val controller = WindowCompat.getInsetsController(window, decor)
                    controller.isAppearanceLightStatusBars = !darkTheme
                    controller.isAppearanceLightNavigationBars = !darkTheme
                }
            }
            if (window != null && decor != null) {
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                }
                decor.setBackgroundColor(effectiveColorScheme.background.toArgb())
                applyAppearance.run()
                // The window can reapply edge-to-edge appearance after the immediate update.
                decor.post(applyAppearance)
            }
            onDispose { decor?.removeCallbacks(applyAppearance) }
        }
    }

    // M-TP1: 按 fontSizeScale 缓存缩放后的 Typography,避免每次重组都 copy 整个 Typography。
    // E2: bodyFontFamily 变化(导入/清除字体)时一并重建,将自定义字体应用到全部样式。
    val scaledTypography = remember(fontSizeScale, bodyFontFamily) {
        val base = MuseTypography.scaled(fontSizeScale)
        if (bodyFontFamily == FontFamily.Default) base else base.withFontFamily(bodyFontFamily)
    }
    // L-TH2: MotionScheme.expressive() 缓存为单例,避免每次重组新建。
    val motionScheme = remember { MotionScheme.expressive() }

    MuseMotion.Provide {
        MaterialExpressiveTheme(
            colorScheme = effectiveColorScheme,
            typography = scaledTypography,
            shapes = MuseShapes,
            motionScheme = motionScheme,
        ) {
            // Foundation 控件保留轮廓内压感，关闭系统动画时静态切换。关闭 Material 涟漪。
            val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors
            val codeColors = if (darkTheme) DarkCodeColors else LightCodeColors
            val channelBrandColors = if (darkTheme) DarkChannelBrandColors else LightChannelBrandColors
            val constellationColors = MuseConstellationColors(
                observatory = ObservatoryConstellationPalette,
                paper = if (darkTheme) DarkPaperConstellationPalette else LightPaperConstellationPalette,
            )
            val voiceBubbleColors = if (darkTheme) DarkVoiceBubbleColors else LightVoiceBubbleColors
            CompositionLocalProvider(
                LocalMuseDropdownWindowEffect provides { MuseOverlayWindowExit() },
                LocalMuseThemeId provides resolvedPalette.manualThemeId,
                LocalMusePaletteSettings provides palette,
                LocalMuseHighContrast provides highContrast,
                LocalIndication provides edgeGlowIndication(darkTheme),
                LocalRippleConfiguration provides null,
                LocalStatusColors provides statusColors,
                LocalMuseAccentColors provides resolvedPalette.accentColors,
                LocalCodeColors provides codeColors,
                LocalChannelBrandColors provides channelBrandColors,
                LocalConstellationColors provides constellationColors,
                LocalVoiceBubbleColors provides voiceBubbleColors,
                // F3.3（用户批准推翻旧全局关闭决策）：不再 provide null，
                // 交回平台默认越界效果——API31+ 为低强度橡皮筋拉伸，更低版本
                // 平台本身无拉伸（自然降级为硬停）。真机验收含低帧率设备观察，
                // 不达标可单行回退。
                // v2.6.2（用户反馈）: 下传当前是否深色 —— 供聊天背景等需要
                // “浅/深两套”的消费方读取，而不是各自猜 isSystemInDarkTheme。
                io.zer0.muse.ui.theme.LocalIsDarkTheme provides darkTheme,
            ) {
                content()
            }
        }
    }
}

/** Neutral surfaces share readable text and outlines while preserving page and control boundaries. */
internal fun ColorScheme.toHighContrast(darkTheme: Boolean): ColorScheme = if (darkTheme) {
    copy(
        background = Color.Black,
        onBackground = Color.White,
        surface = Color(0xFF141414),
        onSurface = Color.White,
        surfaceDim = Color.Black,
        surfaceBright = Color(0xFF333333),
        surfaceContainerLowest = Color(0xFF0D0D0D),
        surfaceContainerLow = Color(0xFF191919),
        surfaceContainer = Color(0xFF212121),
        surfaceContainerHigh = Color(0xFF292929),
        surfaceContainerHighest = Color(0xFF333333),
        surfaceVariant = Color(0xFF262626),
        onSurfaceVariant = Color(0xFFE6E6E6),
        outline = Color(0xFFAAAAAA),
        outlineVariant = Color(0xFF808080),
    )
} else {
    copy(
        background = Color(0xFFF0F0F0),
        onBackground = Color.Black,
        surface = Color.White,
        onSurface = Color.Black,
        surfaceDim = Color(0xFFDCDCDC),
        surfaceBright = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF7F7F7),
        surfaceContainer = Color(0xFFECECEC),
        surfaceContainerHigh = Color(0xFFE4E4E4),
        surfaceContainerHighest = Color(0xFFDCDCDC),
        surfaceVariant = Color(0xFFE6E6E6),
        onSurfaceVariant = Color(0xFF1E1E1E),
        outline = Color(0xFF555555),
        outlineVariant = Color(0xFF777777),
    )
}

/**
 * v2.6.2（用户反馈）: 当前是否深色主题（已解析用户设置，不是系统值）。
 *
 * 供需要「浅/深两套」的消费方使用（如聊天背景深色覆盖）。
 * 默认 false，保证在 MuseTheme 之外渲染时不崩。
 */
val LocalIsDarkTheme = androidx.compose.runtime.staticCompositionLocalOf { false }
