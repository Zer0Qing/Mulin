package io.zer0.muse.tools

import android.os.Build
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.PageDisplaySettings.Option
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.flow.first

internal object AppUiSurfaceOptions {
    private const val DISPLAY_SETTINGS = "设置 → 外观 → 显示与配色"
    private const val PAGE_DISPLAY_SETTINGS = "$DISPLAY_SETTINGS → 页面显示"
    private const val GLASS_SETTINGS = "$DISPLAY_SETTINGS → 液态玻璃效果"
    private const val GLASS_DETAILS = "$GLASS_SETTINGS → 效果细节"

    val options: List<AppUiVisibilityOption> = listOf(
        AppUiVisibilityOption(
            id = "high_contrast",
            name = "高对比度",
            scope = "当前应用的界面配色",
            recovery = "$DISPLAY_SETTINGS → 高对比度",
            read = { it.highContrastFlow.first() },
            write = { settings, visible -> settings.saveHighContrast(visible) },
        ),
        AppUiVisibilityOption(
            id = "dynamic_color",
            name = "动态取色",
            scope = "当前应用的界面配色",
            recovery = "$DISPLAY_SETTINGS → 动态取色",
            read = { it.dynamicColorFlow.first() },
            write = { settings, visible -> settings.saveDynamicColor(visible) },
            unavailableReason = {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) "动态取色需要 Android 12 或以上。" else null
            },
        ),
        AppUiVisibilityOption(
            id = "liquid_glass",
            name = "液态玻璃效果",
            scope = "支持液态玻璃的浮动导航、输入栏与弹层控件",
            recovery = "$GLASS_SETTINGS → 玻璃样式",
            read = { it.liquidGlassFlow.first().enabled },
            write = { settings, visible -> settings.appearance.saveLiquidGlassVisible(visible) },
            unavailableReason = {
                if (it.highContrastFlow.first()) "高对比度开启时，液态玻璃不可用。" else null
            },
        ),
        AppUiVisibilityOption(
            id = "liquid_glass_highlights",
            name = "边缘高光",
            scope = "支持液态玻璃的浮动控件",
            recovery = "$GLASS_DETAILS → 边缘高光",
            read = { it.liquidGlassFlow.first().highlightsEnabled },
            write = { settings, visible -> settings.appearance.saveLiquidGlassHighlights(visible) },
            unavailableReason = { glassTuningUnavailable(it.liquidGlassFlow.first()) },
        ),
        AppUiVisibilityOption(
            id = "liquid_glass_refraction",
            name = "背景折射",
            scope = "支持背景采样的液态玻璃浮动控件",
            recovery = "$GLASS_DETAILS → 背景折射",
            read = { it.liquidGlassRefractionFlow.first() },
            write = { settings, visible -> settings.saveLiquidGlassRefraction(visible) },
            unavailableReason = {
                when {
                    !it.appearance.supportsGlassRefractionOnDevice() -> "此设备使用简化玻璃效果。"
                    MuseMotion.isReducedMotionForTransition() -> "系统动画关闭时，背景折射暂停。"
                    else -> glassTuningUnavailable(it.liquidGlassFlow.first())
                }
            },
        ),
        AppUiVisibilityOption(
            id = "home_tabs_at_top",
            name = "顶部三页导航",
            scope = "三页首页的导航布局及配套标题栏",
            recovery = "设置 → 启动页面 → 首页布局",
            read = { it.homeLayoutModeFlow.first() == HomeLayoutMode.MUSE_CLASSIC },
            write = { settings, visible -> settings.appearance.saveHomeTabsAtTop(visible) },
            unavailableReason = {
                if (it.homeLayoutModeFlow.first().usesHomeTabs) null else "抽屉首页不使用三页导航。"
            },
        ),
        AppUiVisibilityOption(
            id = "home_briefing_unread_marker",
            name = "今日拾光未读标记",
            scope = "三页首页和抽屉的今日拾光入口及抽屉按钮",
            recovery = "$PAGE_DISPLAY_SETTINGS → 今日拾光未读标记",
            read = { it.appearance.pageDisplay.briefingUnreadMarkers.first() },
            write = { settings, visible -> settings.appearance.pageDisplay.save(Option.BRIEFING_UNREAD_MARKERS, visible) },
        ),
        AppUiVisibilityOption(
            id = "workspace_file_type_icons",
            name = "工作区文件类型图标",
            scope = "工作区文件列表中的文件和文件夹图标",
            recovery = "$PAGE_DISPLAY_SETTINGS → 工作区文件类型图标",
            read = { it.appearance.pageDisplay.workspaceFileTypeIcons.first() },
            write = { settings, visible -> settings.appearance.pageDisplay.save(Option.WORKSPACE_FILE_TYPE_ICONS, visible) },
        ),
        AppUiVisibilityOption(
            id = "settings_appearance_summaries",
            name = "设置中的外观摘要",
            scope = "设置首页和外观目录中的启动页面、显示模式摘要",
            recovery = "$PAGE_DISPLAY_SETTINGS → 设置中的外观摘要",
            read = { it.appearance.pageDisplay.settingsAppearanceSummaries.first() },
            write = { settings, visible -> settings.appearance.pageDisplay.save(Option.SETTINGS_APPEARANCE_SUMMARIES, visible) },
        ),
    )

    private fun glassTuningUnavailable(config: LiquidGlassConfig): String? = when {
        config.highContrast -> "高对比度开启时，液态玻璃不可用。"
        !config.enabled -> "液态玻璃已关闭。"
        !config.needsBackdrop -> "完全不透明时，此玻璃效果不可用。"
        else -> null
    }
}
