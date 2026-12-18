package io.zer0.muse.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 边框厚度令牌，替代全仓零散借用高程值或硬编码 `0.5.dp / 1.dp`。
 */
object MuseBorderWidth {
    /** 发丝线（分隔线 / 细卡片描边）。 */
    val hairline: Dp = 0.5.dp

    /** 常规细边框（未选中 Chip / 描边按钮）。 */
    val thin: Dp = 1.dp

    /** 强调描边（焦点态 / 选中高亮）。 */
    val medium: Dp = 1.5.dp

    /** 粗描边（进度圆环 / 显著框线）。 */
    val thick: Dp = 2.dp
}

internal object MuseHomeLayoutPreviewSizes {
    val thumbnailHeight = 132.dp
    val minTwoColumnWidth = 312.dp
}

internal object MuseOnboardingSizes {
    val welcomePortraitMaxHeight = 252.dp
    val welcomeGreetingMinHeight = 64.dp
    const val welcomePortraitHeightFraction = 0.56f
}

internal object MuseThemePreviewSizes {
    val minColumnWidth = 100.dp
}

internal object MuseStickerSizes {
    val gridHeight = 360.dp
    val thumbnail = 80.dp
    val checkInset = 3.dp
}

internal object MusePageWidths {
    val list = 720.dp
    val memory = 820.dp
    val quickCapture = 360.dp
}

internal object MuseQuickActionSizes {
    val singleRowMinWidth = 360.dp
}

internal object MuseGlassPreviewSizes {
    val minHeight = 136.dp
    val firstBubbleHeight = 28.dp
    val secondBubbleHeight = 56.dp
}

/**
 * 胶囊按钮尺寸三档，避免全应用所有按钮被迫共用 52dp 大尺寸。
 */
enum class MuseButtonSize {
    /** 页面底部主 CTA / 引导确认按钮。 */
    Large,

    /** 常规表单 / 面板默认按钮。 */
    Medium,

    /** 卡片行内 / 快捷操作 / 次要小按钮。 */
    Compact,
}

/**
 * 按钮专属几何令牌（视觉高度与触控热区分层，彻底摆脱对列表间距令牌的借用）。
 */
object MuseButtonSizes {
    val largeHeight: Dp = 46.dp
    val mediumHeight: Dp = 38.dp
    val compactHeight: Dp = 32.dp

    val largePaddingH: Dp = 20.dp
    val mediumPaddingH: Dp = 16.dp
    val compactPaddingH: Dp = 12.dp

    val largePaddingV: Dp = 10.dp
    val mediumPaddingV: Dp = 8.dp
    val compactPaddingV: Dp = 6.dp

    val iconGap: Dp = MuseSpacing.smTight
    val compactIconGap: Dp = MuseSpacing.xs

    /** 轻量级悬浮操作按钮尺寸（默认主 FAB 仍走 [MuseIconSizes.fab] = 56dp）。 */
    val fabCompact: Dp = 44.dp
}

/**
 * 胶囊标签（[io.zer0.muse.ui.common.form.MuseChip]）专属几何令牌。
 * 视觉主体收紧至 32dp，外层点击盒维持 40dp 舒适热区。
 */
object MuseChipSizes {
    val visualHeight: Dp = 32.dp
    val minTouchHeight: Dp = 40.dp
    val paddingH: Dp = MuseSpacing.md
    val paddingV: Dp = MuseSpacing.smTight
    const val pressScale: Float = 0.95f
}

/**
 * 胶囊 Tab 选择器（[io.zer0.muse.ui.common.form.MuseCapsuleTab]）几何令牌。
 */
object MuseTabSizes {
    val minHeight: Dp = 38.dp
    val maxHeight: Dp = 42.dp
    val minSegmentWidth: Dp = 60.dp
    val homeMaxWidth: Dp = 172.dp
}

/**
 * 底部抽屉（[io.zer0.muse.ui.common.form.MuseBottomSheet]）拖拽把手与阻尼阈值令牌。
 */
object MuseSheetSizes {
    val handleBandHeight: Dp = 28.dp
    val handleWidth: Dp = 36.dp
    val handleHeight: Dp = 4.dp
    val handleCornerRadius: Dp = 2.dp
    val dragDismissThreshold: Dp = 32.dp
    val rubberBandMax: Dp = 24.dp
}

/**
 * Muse 设计令牌 — 组件专属尺寸(CMP-08)。
 *
 * 与 [MuseSpacing] / [MusePaddings] / [MuseCornerRadius] / [MuseIconSizes] 互补:
 * 通用间距 / 圆角 / 图标走那几套令牌,而少数**只属于某个组件**的尺寸集中在此定义,
 * 调整只需改这一处并由 `DesignTokenParityTest` 与 Web `tokens.json` 保持同源。
 */
object MuseDialogSizes {
    /** 紧凑弹窗内边距；系统安全区由外壳负责，不计入卡片。 */
    val contentPadding = 20.dp

    /** 小屏也保留侧边留白，大屏不拉伸。 */
    val maxWidth = 320.dp
    val edgePadding = 24.dp

    /** 内容超出后内部滚动，标题和操作保持可见。 */
    val contentMaxHeight = 520.dp
    val buttonVisualHeight = 40.dp
}

internal object MuseFloatingMenuSizes {
    val minWidth = 196.dp
    val maxWidth = 248.dp
    val cornerRadius = MuseCornerRadius.CARD.dp
    val rowHeight = 42.dp
    val iconSize = MuseIconSizes.iconSmall
    val contentPadding = MuseSpacing.smTight
    const val windowHeightFraction = 0.54f
}

/** 顶部悬浮圆岛与胶囊按钮几何令牌（3-Tab 与抽屉模式共享）。 */
object MuseFloatingIslandSizes {
    val circleSize = 42.dp
    val pillHeight = 42.dp
    val dualPaddingH = 6.dp
    val dualButtonSize = 36.dp
}

/** BOT 对话页居中头像胶囊与专属助手详情页几何令牌。 */
object MuseBotHeaderSizes {
    val centerAvatar = 65.dp
    val namePillHeight = 28.dp
    val namePillOverlap = 8.dp
    val detailAvatar = 76.dp
    val envStageHeight = 160.dp
    val envStageRadius = 22.dp
    val statusDot = 6.dp
    val capabilityBadgeSize = 18.dp
    val capabilityDash = 4.dp
    val envCtaHeight = 48.dp
    val capabilityTileHeight = 92.dp
    val capabilityTileRadius = MuseCornerRadius.BUBBLE.dp
}

/** 抽屉模式侧栏几何令牌。 */
object MuseDrawerSizes {
    const val widthFraction = 0.84f
    val navRowHeight = 40.dp
    val agentCardRadius = MuseCornerRadius.BUBBLE.dp
    val briefingCardRadius = MuseCornerRadius.BUBBLE.dp
    val newChatPillHeight = 44.dp
}

/** 3-Tab 经典首页底部悬浮胶囊栏几何令牌。 */
object MuseBottomDockSizes {
    val dockHeight = 48.dp
    val innerPadding = 5.dp
    val fabWidth = 72.dp
    val fabHeight = 42.dp
    val maxWidth = 392.dp
    val bottomOffset = 14.dp
}

/** 底部一体化悬浮输入胶囊几何令牌。 */
object MuseComposerSizes {
    val height = 52.dp
    val cornerRadius = MuseCornerRadius.COMPOSER.dp
    val iconButtonSize = 36.dp
}

internal object MuseToolSheetSizes {
    val mediaTile = 96.dp
    val featuredHeight = 60.dp
    val featuredIconTray = 34.dp
    val toolHeight = 44.dp
    val selectionBadge = 22.dp
}

object MuseSwitchSizes {
    /** 开关轨道宽度(开关标准规格)。 */
    val trackWidth = 44.dp

    /** 开关轨道高度(开关标准规格)。 */
    val trackHeight = 26.dp

    /** 开关拇指直径(轨道高度 − 2×inset)。 */
    val thumbSize = 22.dp

    /** 拇指与轨道的内缩(复用通用紧凑间距令牌,不引入新值)。 */
    val trackPadding = MusePaddings.tinyGap
}

/**
 * 列表行几何([io.zer0.muse.ui.common.surface.MuseListItem])。
 *
 * 与 `tokens.json` 的 `component.listRow.*` 同源。
 */
object MuseListItemSizes {
    /** 常规列表行最小高度（54dp 兼顾可点性与信息密度；双行由内容自然撑开）。 */
    val minHeight = 54.dp

    /** 紧凑列表(菜单 / 选择面板)的行最小高度。 */
    val compactMinHeight = 44.dp
}

/**
 * 胶囊按钮几何([io.zer0.muse.ui.common.form.MuseCapsuleButton])。
 *
 * 与 `tokens.json` 的 `component.button.capsulePressScale` 同源。
 */
object MuseCapsuleButtonSizes {
    /** 按压时的缩放比例(1f 为原尺寸)。 */
    const val pressScale = 0.97f
}

/**
 * 设置域统一几何令牌（与 `tokens.json` 的 `component.settings.*` 同源）。
 *
 * 全设置域（首页、外观页、分组页、表单子页）统一使用双平面 `CardGroup` 分组卡与五种标准行原子，
 * 不再保留无卡平铺的独立纸页体系。
 */
object MuseSettingsSizes {
    /** 页面左右安全边距。 */
    val horizontalPadding = MusePaddings.screen

    /** 相邻分组卡之间的垂直间距。 */
    val groupGap = MusePaddings.cardGap

    /** 分组卡外圆角（与 `MuseCornerRadius.LARGE_CARD` 同步）。 */
    val groupCornerRadius = MuseCornerRadius.LARGE_CARD.dp

    /** 常规设置行最小高度。 */
    val rowMinHeight = MuseListItemSizes.minHeight

    /** 紧凑设置行最小高度。 */
    val compactRowMinHeight = MuseListItemSizes.compactMinHeight

    /** 行首单色图标尺寸（禁止套 36dp 彩色圆角方砖）。 */
    val leadingIconSize = MuseIconSizes.iconMedium

    val paletteOptionMinWidth = 68.dp

    /** 含左图标分组的内部发丝线左缩进（14dp 内边距 + 20dp 图标 + 12dp 间距 = 46dp）。 */
    val dividerIndentWithIcon = 46.dp

    /** 无左图标分组的内部发丝线左缩进（对齐卡片水平内边距）。 */
    val dividerIndentNoIcon = 14.dp

    /** 卡片外部分组标题上间距。 */
    val sectionHeaderTopGap = MusePaddings.cardGap

    /** 卡片外部分组标题下间距。 */
    val sectionHeaderBottomGap = MusePaddings.contentGap

    /** 卡片底部说明文案上间距。 */
    val footerTopGap = MusePaddings.contentGap

    /** 行尾当前摘要值占整行的最大宽度比例。 */
    const val summaryMaxWidthFraction = 0.38f

    /** 行内分段选择器允许的最大互斥选项数（超出时改用子页或底部面板）。 */
    const val maxInlineSegmentedOptions = 4
}
