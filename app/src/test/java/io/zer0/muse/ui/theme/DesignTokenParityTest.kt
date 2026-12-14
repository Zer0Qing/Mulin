package io.zer0.muse.ui.theme

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.zer0.muse.ui.theme.presets.MonoTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** 检测 Android 设计令牌与测试基线之间的意外偏移。 */
class DesignTokenParityTest {

    private val tokens: JsonObject by lazy { loadTokens() }

    // ── 加载 ────────────────────────────────────────────────────────────

    @Test
    fun `tokens json is reachable from the repository root`() {
        val file = File(repoRoot(), TOKENS_RELATIVE_PATH)
        assertTrue(
            "找不到设计令牌基线文件：${file.absolutePath}（当前工作目录 ${File(".").absolutePath}）。" +
                "请确认 tokens.json 仍在 ${TOKENS_RELATIVE_PATH}，不要静默跳过本测试。",
            file.isFile,
        )
    }

    // ── 颜色 ────────────────────────────────────────────────────────────

    @Test
    fun `palette colours match the kotlin palette`() {
        val pairs = listOf(
            "colors.brand.primary" to LaurelGreen,
            "colors.brand.primaryBright" to LaurelGreenBright,
            "colors.brand.primaryContainer" to LaurelGreenLightContainer,
            "colors.brand.onPrimaryContainerDeep" to LaurelGreenDark,
            "colors.brand.onPrimaryContainerLight" to LaurelGreenLight,
            "colors.brand.primaryContainerDark" to LaurelGreenDarkContainer,
            "colors.brand.starGold" to StarGold,
            "colors.accent.mono.light" to LightMonoAccentColors.accent,
            "colors.accent.mono.dark" to DarkMonoAccentColors.accent,
            "colors.accent.forest.light" to LightForestAccentColors.accent,
            "colors.accent.forest.dark" to DarkForestAccentColors.accent,
            "colors.accent.slate.light" to LightSlateAccentColors.accent,
            "colors.accent.slate.dark" to DarkSlateAccentColors.accent,
            "colors.accent.amber.light" to LightAmberAccentColors.accent,
            "colors.accent.amber.dark" to DarkAmberAccentColors.accent,
            "colors.accent.plum.light" to LightPlumAccentColors.accent,
            "colors.accent.plum.dark" to DarkPlumAccentColors.accent,
            "colors.accent.terracotta.light" to LightTerracottaAccentColors.accent,
            "colors.accent.terracotta.dark" to DarkTerracottaAccentColors.accent,
            "colors.light.bg" to LightBg,
            "colors.light.surface" to LightSurface,
            "colors.light.surfaceSoft" to LightSurfaceSoft,
            "colors.light.surfaceHigh" to LightSurfaceHigh,
            "colors.light.aiBubble" to LightAiBubble,
            "colors.light.ink" to Ink,
            "colors.light.inkMuted" to LightInkMuted,
            "colors.light.secondary" to Secondary,
            "colors.light.divider" to Divider,
            "colors.light.danger" to Danger,
            "colors.light.dangerContainer" to DangerLightContainer,
            "colors.dark.bg" to DarkBg,
            "colors.dark.surface" to DarkSurface,
            "colors.dark.surfaceSoft" to DarkSurfaceSoft,
            "colors.dark.surfaceHigh" to DarkSurfaceHigh,
            "colors.dark.aiBubble" to DarkAiBubble,
            "colors.dark.ink" to DarkInk,
            "colors.dark.onAction" to DarkOnAction,
            "colors.dark.inkMuted" to DarkInkMuted,
            "colors.dark.inkQuiet" to DarkInkQuiet,
            "colors.dark.divider" to DarkDivider,
            "colors.dark.danger" to DarkDanger,
            "colors.dark.dangerContainer" to DangerDarkContainer,
            "colors.emotion.coralWhisper" to CoralWhisper,
            "colors.emotion.lavenderDream" to LavenderDream,
            "colors.emotion.amberWarmth" to AmberWarmth,
            "colors.emotion.sageCalm" to SageCalm,
            "colors.emotion.mistGray" to MistGray,
        )
        pairs.forEach { (path, color) -> assertColor(path, color) }
        assertColor("colors.light.hairlineArgb", LightHairline)
        assertColor("colors.dark.hairlineArgb", DarkHairline)
    }

    @Test
    fun `default preset colour scheme matches the token file`() {
        val light = MonoTheme.lightScheme
        listOf(
            "background" to light.background,
            "surface" to light.surface,
            "surfaceContainer" to light.surfaceContainer,
            "surfaceContainerLow" to light.surfaceContainerLow,
            "surfaceContainerHigh" to light.surfaceContainerHigh,
            "surfaceDim" to light.surfaceDim,
            "surfaceBright" to light.surfaceBright,
            "surfaceVariant" to light.surfaceVariant,
            "onSurface" to light.onSurface,
            "onSurfaceVariant" to light.onSurfaceVariant,
            "outline" to light.outline,
            "outlineVariant" to light.outlineVariant,
            "primary" to light.primary,
            "onPrimary" to light.onPrimary,
            "primaryContainer" to light.primaryContainer,
            "onPrimaryContainer" to light.onPrimaryContainer,
            "error" to light.error,
            "onError" to light.onError,
            "errorContainer" to light.errorContainer,
        ).forEach { (slot, color) -> assertColor("colors.scheme.light.$slot", color) }

        val dark = MonoTheme.darkScheme
        listOf(
            "background" to dark.background,
            "surface" to dark.surface,
            "surfaceContainer" to dark.surfaceContainer,
            "surfaceContainerLow" to dark.surfaceContainerLow,
            "surfaceContainerHigh" to dark.surfaceContainerHigh,
            "surfaceDim" to dark.surfaceDim,
            "surfaceBright" to dark.surfaceBright,
            "surfaceVariant" to dark.surfaceVariant,
            "onSurface" to dark.onSurface,
            "onSurfaceVariant" to dark.onSurfaceVariant,
            "outline" to dark.outline,
            "outlineVariant" to dark.outlineVariant,
            "primary" to dark.primary,
            "onPrimary" to dark.onPrimary,
            "primaryContainer" to dark.primaryContainer,
            "onPrimaryContainer" to dark.onPrimaryContainer,
            "error" to dark.error,
            "onError" to dark.onError,
            "errorContainer" to dark.errorContainer,
        ).forEach { (slot, color) -> assertColor("colors.scheme.dark.$slot", color) }
    }

    @Test
    fun `derived scheme veils are derived from their scheme colour`() {
        // alpha 来源见 tokens.json 的 colors.scheme._note（MuseDivider 13% / MuseListItem 6% /
        // SectionLabel 80% / CardGroup 标题 85% / MuseSwitch 拇指内圈 20%）。
        assertVeil("light", "dividerHairline", MonoTheme.lightScheme.onSurface, 0.13)
        assertVeil("light", "pressedVeil", MonoTheme.lightScheme.onSurface, 0.06)
        assertVeil("light", "onSurfaceVeil80", MonoTheme.lightScheme.onSurface, 0.80)
        assertVeil("light", "onSurfaceVeil85", MonoTheme.lightScheme.onSurface, 0.85)
        assertVeil("light", "primaryVeil20", MonoTheme.lightScheme.primary, 0.20)
        assertVeil("dark", "dividerHairline", MonoTheme.darkScheme.onSurface, 0.13)
        assertVeil("dark", "pressedVeil", MonoTheme.darkScheme.onSurface, 0.06)
        assertVeil("dark", "onSurfaceVeil80", MonoTheme.darkScheme.onSurface, 0.80)
        assertVeil("dark", "onSurfaceVeil85", MonoTheme.darkScheme.onSurface, 0.85)
        assertVeil("dark", "primaryVeil20", MonoTheme.darkScheme.primary, 0.20)
        assertNumber("colors.alpha.rowPressed", MuseAlpha.rowPressed.toDouble())
        assertNumber("colors.alpha.pressedOverlay", MuseAlpha.pressedOverlay.toDouble())
        assertNumber("colors.alpha.hairline", MuseAlpha.hairline.toDouble())
        assertNumber("colors.alpha.hairlineDark", MuseAlpha.hairlineDark.toDouble())
        assertNumber("colors.alpha.hairlineStrong", MuseAlpha.hairlineStrong.toDouble())
        assertNumber("colors.alpha.divider", MuseAlpha.divider.toDouble())
        assertNumber("colors.alpha.statusTint", MuseAlpha.statusTint.toDouble())
        assertNumber("colors.alpha.handle", MuseAlpha.handle.toDouble())
        assertNumber("colors.alpha.actionDisabled", MuseActionColors.disabledAlpha.toDouble())
        assertNumber("colors.alpha.mutedSurface", MuseAlpha.mutedSurface.toDouble())
        assertNumber("colors.alpha.subtleBorder", MuseAlpha.subtleBorder.toDouble())
        assertNumber("colors.alpha.actionContentDisabled", MuseAlpha.disabledContent.toDouble())
        assertNumber("colors.alpha.glassSurface", MuseAlpha.glassSurface.toDouble())
        assertNumber("colors.alpha.titleMuted", MuseAlpha.titleMuted.toDouble())
        assertNumber("colors.alpha.edgeGlowLight", MuseGlowTokens.Light.peakAlpha.toDouble())
        assertNumber("colors.alpha.edgeGlowDark", MuseGlowTokens.Dark.peakAlpha.toDouble())
    }

    @Test
    fun `colour groups expose exactly the expected keys`() {
        assertKeySet(
            "colors.brand",
            setOf(
                "primary",
                "primaryBright",
                "primaryContainer",
                "onPrimaryContainerDeep",
                "onPrimaryContainerLight",
                "primaryContainerDark",
                "starGold",
            ),
        )
        assertKeySet("colors.accent", setOf("mono", "forest", "slate", "amber", "plum", "terracotta"))
        assertKeySet(
            "colors.light",
            setOf(
                "bg", "surface", "surfaceSoft", "surfaceHigh", "aiBubble",
                "ink", "inkMuted", "secondary", "divider", "hairlineArgb", "danger", "dangerContainer",
            ),
        )
        assertKeySet(
            "colors.dark",
            setOf(
                "bg", "surface", "surfaceSoft", "surfaceHigh", "aiBubble",
                "ink", "onAction", "inkMuted", "inkQuiet", "divider", "hairlineArgb", "danger", "dangerContainer",
            ),
        )
        assertKeySet(
            "colors.emotion",
            setOf("coralWhisper", "lavenderDream", "amberWarmth", "sageCalm", "mistGray"),
        )
        assertKeySet(
            "colors.alpha",
            setOf(
                "rowPressed", "pressedOverlay", "hairline", "hairlineDark", "hairlineStrong", "divider", "statusTint", "handle",
                "actionDisabled", "mutedSurface", "subtleBorder", "actionContentDisabled",
                "glassSurface", "titleMuted", "edgeGlowLight", "edgeGlowDark",
            ),
        )
        val schemeKeys = setOf(
            "background", "surface", "surfaceContainer", "surfaceContainerLow", "surfaceContainerHigh", "surfaceDim",
            "surfaceBright", "surfaceVariant", "onSurface", "onSurfaceVariant", "outline", "outlineVariant",
            "primary", "onPrimary", "primaryContainer", "onPrimaryContainer", "error", "onError",
            "errorContainer", "dividerHairline", "pressedVeil", "onSurfaceVeil80", "onSurfaceVeil85",
            "primaryVeil20", "shadow", "switchTrackOff",
        )
        assertKeySet("colors.scheme.light", schemeKeys)
        assertKeySet("colors.scheme.dark", schemeKeys)
        assertKeySet("colors.web.light", webLightKeys)
        assertKeySet("colors.web.dark", webDarkKeys)
        assertKeySet("colors.web.alpha", setOf("light", "dark"))
    }

    // ── 字号阶梯 ────────────────────────────────────────────────────────

    @Test
    fun `type scale matches MuseTypography`() {
        listOf(
            "displayLarge" to MuseTypography.displayLarge,
            "displayMedium" to MuseTypography.displayMedium,
            "displaySmall" to MuseTypography.displaySmall,
            "displayGreeting" to MuseTypography.museDisplayGreeting,
            "headlineLarge" to MuseTypography.headlineLarge,
            "headlineMedium" to MuseTypography.headlineMedium,
            "headlineSmall" to MuseTypography.headlineSmall,
            "titleLarge" to MuseTypography.titleLarge,
            "titleMedium" to MuseTypography.titleMedium,
            "titleSmall" to MuseTypography.titleSmall,
            "bodyLarge" to MuseTypography.bodyLarge,
            "bodyMedium" to MuseTypography.bodyMedium,
            "bodySmall" to MuseTypography.bodySmall,
            "labelLarge" to MuseTypography.labelLarge,
            "labelMedium" to MuseTypography.labelMedium,
            "labelSmall" to MuseTypography.labelSmall,
        ).forEach { (key, style) -> assertTextStyle(key, style) }

        assertNumber("typography.chatBodyRange.fontScaleMin", ChatBodyTypography.fontScaleRange.start.toDouble())
        assertNumber("typography.chatBodyRange.fontScaleMax", ChatBodyTypography.fontScaleRange.endInclusive.toDouble())
        assertNumber("typography.chatBodyRange.letterSpacingEmMin", ChatBodyTypography.spacingRange.start.toDouble())
        assertNumber("typography.chatBodyRange.letterSpacingEmMax", ChatBodyTypography.spacingRange.endInclusive.toDouble())
    }

    @Test
    fun `typography discipline covers all 15 material slots without native fallback gaps`() {
        val allSlots = listOf(
            "displayLarge" to MuseTypography.displayLarge,
            "displayMedium" to MuseTypography.displayMedium,
            "displaySmall" to MuseTypography.displaySmall,
            "headlineLarge" to MuseTypography.headlineLarge,
            "headlineMedium" to MuseTypography.headlineMedium,
            "headlineSmall" to MuseTypography.headlineSmall,
            "titleLarge" to MuseTypography.titleLarge,
            "titleMedium" to MuseTypography.titleMedium,
            "titleSmall" to MuseTypography.titleSmall,
            "bodyLarge" to MuseTypography.bodyLarge,
            "bodyMedium" to MuseTypography.bodyMedium,
            "bodySmall" to MuseTypography.bodySmall,
            "labelLarge" to MuseTypography.labelLarge,
            "labelMedium" to MuseTypography.labelMedium,
            "labelSmall" to MuseTypography.labelSmall,
        )
        allSlots.forEach { (name, style) ->
            assertTrue("$name 必须显式指定字号且 >= 12sp", style.fontSize.isSp && style.fontSize >= 12.sp)
            assertTrue("$name 必须显式指定行高", style.lineHeight.isSp && style.lineHeight > style.fontSize)
            assertTrue("$name 必须显式指定字距", style.letterSpacing.isSp)
            assertTrue("$name 禁止孤立衬线体", style.fontFamily != FontFamily.Serif)
        }
        assertTrue("大标题使用微负字距", MuseTypography.displayLarge.letterSpacing.value < 0f)
        assertTrue("正文使用零字距", MuseTypography.bodyLarge.letterSpacing == 0.sp && MuseTypography.bodyMedium.letterSpacing == 0.sp)
        assertTrue("最小标签保持轻微正字距", MuseTypography.labelSmall.letterSpacing.value > 0f)
    }

    // ── 圆角 ────────────────────────────────────────────────────────────

    @Test
    fun `corner radii match MuseCornerRadius`() {
        listOf(
            "tiny" to MuseCornerRadius.TINY,
            "bubbleTail" to MuseCornerRadius.BUBBLE_TAIL,
            "small" to MuseCornerRadius.SMALL,
            "button" to MuseCornerRadius.BUTTON,
            "menuRow" to MuseCornerRadius.MENU_ROW,
            "semiLarge" to MuseCornerRadius.SEMI_LARGE,
            "bubble" to MuseCornerRadius.BUBBLE,
            "card" to MuseCornerRadius.CARD,
            "sheet" to MuseCornerRadius.SHEET,
            "largeCard" to MuseCornerRadius.LARGE_CARD,
            "mega" to MuseCornerRadius.MEGA,
            "composer" to MuseCornerRadius.COMPOSER,
        ).forEach { (key, value) -> assertNumber("radii.$key", value.toDouble()) }
        assertEquals(
            "圆角 pill 应为百分比圆角 ${MuseCornerRadius.PILL}%",
            "${MuseCornerRadius.PILL}%",
            tokens.text("radii.pill"),
        )
    }

    // ── 动效 ────────────────────────────────────────────────────────────

    @Test
    fun `motion durations and distances match MuseAnimation`() {
        listOf(
            "glyphCycle" to MuseAnimation.GLYPH_CYCLE_MS,
            "glyphTravel" to MuseAnimation.GLYPH_TRAVEL_MS,
            "fast" to MuseAnimation.FAST_MS,
            "fastNormal" to MuseAnimation.FAST_NORMAL_MS,
            "normal" to MuseAnimation.NORMAL_MS,
            "tactile" to MuseAnimation.TACTILE_MS,
            "slow" to MuseAnimation.SLOW_MS,
            "extraSlow" to MuseAnimation.EXTRA_SLOW_MS,
            "loopNormal" to MuseAnimation.LOOP_NORMAL_MS,
            "loopSlow" to MuseAnimation.LOOP_SLOW_MS,
            "loopExtraSlow" to MuseAnimation.LOOP_EXTRA_SLOW_MS,
            "navHorizontal" to MuseAnimation.NAV_HORIZONTAL_MS,
            "navVerticalEnter" to MuseAnimation.NAV_VERTICAL_ENTER_MS,
            "navVerticalExit" to MuseAnimation.NAV_VERTICAL_EXIT_MS,
            "enter" to MuseAnimation.ENTER_MS,
            "exit" to MuseAnimation.EXIT_MS,
            "contentEnter" to MuseAnimation.CONTENT_ENTER_MS,
            "contentExit" to MuseAnimation.CONTENT_EXIT_MS,
            "staggerStep" to MuseAnimation.STAGGER_STEP_MS,
        ).forEach { (key, value) -> assertNumber("motion.durations.$key", value.toDouble()) }

        assertNumber("motion.stagger.maxIndex", MuseAnimation.STAGGER_MAX_INDEX.toDouble())
        assertNumber("motion.slide.page", MuseAnimation.SLIDE_FRACTION_PAGE.toDouble())
        assertNumber("motion.slide.secondary", MuseAnimation.SLIDE_FRACTION_SECONDARY.toDouble())
        assertNumber("motion.slide.content", MuseAnimation.SLIDE_FRACTION_CONTENT.toDouble())
        assertNumber("motion.slide.navPage", MuseAnimation.SLIDE_FRACTION_NAV_PAGE.toDouble())
        assertNumber("motion.slide.navUnder", MuseAnimation.SLIDE_FRACTION_NAV_UNDER.toDouble())
        assertKeySet(
            "motion.easings",
            setOf("standard", "easeOutCubic", "easeOutBack", "easeInCubic", "emphasized", "growEase"),
        )
    }

    @Test
    fun `motion springs match MuseAnimation`() {
        listOf(
            "responsive" to MuseSpringTier.RESPONSIVE,
            "bouncy" to MuseSpringTier.BOUNCY,
            "steady" to MuseSpringTier.STEADY,
        ).forEach { (key, tier) ->
            assertNumber("motion.springs.$key.dampingRatio", MuseAnimation.dampingRatio(tier).toDouble())
            assertNumber("motion.springs.$key.stiffness", MuseAnimation.stiffness(tier).toDouble())
        }
        assertKeySet("motion.springs", setOf("responsive", "bouncy", "steady"))
    }

    // ── 间距 / 高程 / 图标 ──────────────────────────────────────────────

    @Test
    fun `spacing tokens match MusePaddings`() {
        listOf(
            "xxs" to MuseSpacing.xxs,
            "xs" to MuseSpacing.xs,
            "smTight" to MuseSpacing.smTight,
            "sm" to MuseSpacing.sm,
            "mdTight" to MuseSpacing.mdTight,
            "md" to MuseSpacing.md,
            "lg" to MuseSpacing.lg,
            "xl" to MuseSpacing.xl,
            "xxl" to MuseSpacing.xxl,
            "xxxl" to MuseSpacing.xxxl,
        ).forEach { (key, dp) -> assertNumber("spacing.scale.$key", dp.value.toDouble()) }

        listOf(
            "screen" to MusePaddings.screen,
            "pageMargin" to MusePaddings.pageMargin,
            "sectionGap" to MusePaddings.sectionGap,
            "cardGap" to MusePaddings.cardGap,
            "searchBarHeight" to MusePaddings.searchBarHeight,
            "itemGap" to MusePaddings.itemGap,
            "contentGap" to MusePaddings.contentGap,
            "tightGap" to MusePaddings.tightGap,
            "tinyGap" to MusePaddings.tinyGap,
            "labelVerticalGap" to MusePaddings.labelVerticalGap,
            "auxGap" to MusePaddings.auxGap,
            "largeGap" to MusePaddings.largeGap,
            "emptyStateGap" to MusePaddings.emptyStateGap,
            "touchTarget" to MusePaddings.touchTarget,
            "inputPadding" to MusePaddings.inputPadding,
            "inputHorizontal" to MusePaddings.inputHorizontal,
            "inputVertical" to MusePaddings.inputVertical,
            "inputStackGap" to MusePaddings.inputStackGap,
            "previewThumb" to MusePaddings.previewThumb,
            "removeDotPadding" to MusePaddings.removeDotPadding,
            "maxInlineWidth" to MusePaddings.maxInlineWidth,
            "compactChipVertical" to MusePaddings.compactChipVertical,
            "inputIslandHorizontal" to MusePaddings.inputIslandHorizontal,
            "inputIslandVertical" to MusePaddings.inputIslandVertical,
            "inputIslandBottomGap" to MusePaddings.inputIslandBottomGap,
            "inputIslandInnerHorizontal" to MusePaddings.inputIslandInnerHorizontal,
            "inputIslandRowVertical" to MusePaddings.inputIslandRowVertical,
            "maxMessageFieldHeight" to MusePaddings.maxMessageFieldHeight,
            "dividerWidth" to MusePaddings.dividerWidth,
            "dividerThickness" to MusePaddings.dividerThickness,
            "maxToolSheetListHeight" to MusePaddings.maxToolSheetListHeight,
            "iconPadding" to MusePaddings.iconPadding,
            "messageGap" to MusePaddings.messageGap,
            "listBottomClearance" to MusePaddings.listBottomClearance,
            "sectionTitleIndent" to MusePaddings.sectionTitleIndent,
        ).forEach { (key, dp) -> assertNumber("spacing.$key", dp.value.toDouble()) }
    }

    @Test
    fun `elevation and icon sizes match their token objects`() {
        listOf(
            "none" to MuseElevation.none,
            "micro" to MuseElevation.micro,
            "low" to MuseElevation.low,
            "card" to MuseElevation.card,
            "medium" to MuseElevation.medium,
            "high" to MuseElevation.high,
            "modal" to MuseElevation.modal,
            "floating" to MuseElevation.floating,
            "overlay" to MuseElevation.overlay,
        ).forEach { (key, dp) -> assertNumber("elevation.$key", dp.value.toDouble()) }

        listOf(
            "touchTarget" to MuseIconSizes.touchTarget,
            "iconEmpty" to MuseIconSizes.iconEmpty,
            "iconLarge" to MuseIconSizes.iconLarge,
            "icon" to MuseIconSizes.icon,
            "iconMedium" to MuseIconSizes.iconMedium,
            "iconSmall" to MuseIconSizes.iconSmall,
            "iconTiny" to MuseIconSizes.iconTiny,
            "iconSmallTiny" to MuseIconSizes.iconSmallTiny,
            "iconVideo" to MuseIconSizes.iconVideo,
            "controlTouch" to MuseIconSizes.controlTouch,
            "stopButton" to MuseIconSizes.stopButton,
            "topBarSolid" to MuseIconSizes.topBarSolid,
            "progressStroke" to MuseIconSizes.progressStroke,
            "inputMinHeight" to MuseIconSizes.inputMinHeight,
            "fab" to MuseIconSizes.fab,
            "waveformHeight" to MuseIconSizes.waveformHeight,
            "waveformBarWidth" to MuseIconSizes.waveformBarWidth,
            "waveformBarRadius" to MuseIconSizes.waveformBarRadius,
        ).forEach { (key, dp) -> assertNumber("iconSizes.$key", dp.value.toDouble()) }
        assertNumber("iconSizes.strokeWidth", MuseIconSizes.strokeWidth.toDouble())
    }

    @Test
    fun `component geometry matches the compose components`() {
        // 卡片：MusePaddings.cardInner / cardGap / contentGap / dividerThickness、MuseCornerRadius。
        assertNumber("component.card.innerPaddingX", paddingX(MusePaddings.cardInner))
        assertNumber("component.card.innerPaddingY", paddingY(MusePaddings.cardInner))
        assertNumber("component.card.groupGap", MusePaddings.cardGap.value.toDouble())
        assertNumber("component.card.contentGap", MusePaddings.contentGap.value.toDouble())
        assertNumber("component.card.radius", MuseCornerRadius.CARD.toDouble())
        assertNumber("component.card.groupRadius", MuseCornerRadius.LARGE_CARD.toDouble())
        assertNumber("component.card.borderWidth", MusePaddings.dividerThickness.value.toDouble())

        // 列表行：MuseListItemSizes（原先字面量在组件默认参数里）+ MusePaddings.screen / inputPadding。
        assertNumber("component.listRow.minHeight", MuseListItemSizes.minHeight.value.toDouble())
        assertNumber("component.listRow.minHeightCompact", MuseListItemSizes.compactMinHeight.value.toDouble())
        assertNumber("component.listRow.paddingX", MusePaddings.screen.value.toDouble())
        assertNumber("component.listRow.paddingY", MusePaddings.inputPadding.value.toDouble())

        // 开关：MuseSwitchSizes。
        assertNumber("component.switch.trackWidth", MuseSwitchSizes.trackWidth.value.toDouble())
        assertNumber("component.switch.trackHeight", MuseSwitchSizes.trackHeight.value.toDouble())
        assertNumber("component.switch.thumbSize", MuseSwitchSizes.thumbSize.value.toDouble())
        assertNumber("component.switch.trackInset", MuseSwitchSizes.trackPadding.value.toDouble())

        // 按钮：默认中档 38dp（MuseButtonSizes.mediumHeight）+ 三档完整规格 + 紧凑浮钮 44dp。
        assertNumber("component.button.capsuleMinHeight", MuseButtonSizes.mediumHeight.value.toDouble())
        assertNumber("component.button.capsuleRadius", MuseCornerRadius.SHEET.toDouble())
        assertNumber("component.button.capsulePressScale", MuseCapsuleButtonSizes.pressScale.toDouble())
        assertNumber("component.button.minHeight", MuseDialogSizes.buttonVisualHeight.value.toDouble())
        assertNumber("component.button.largeHeight", MuseButtonSizes.largeHeight.value.toDouble())
        assertNumber("component.button.mediumHeight", MuseButtonSizes.mediumHeight.value.toDouble())
        assertNumber("component.button.compactHeight", MuseButtonSizes.compactHeight.value.toDouble())
        assertNumber("component.button.largePaddingX", MuseButtonSizes.largePaddingH.value.toDouble())
        assertNumber("component.button.mediumPaddingX", MuseButtonSizes.mediumPaddingH.value.toDouble())
        assertNumber("component.button.compactPaddingX", MuseButtonSizes.compactPaddingH.value.toDouble())
        assertNumber("component.button.largePaddingY", MuseButtonSizes.largePaddingV.value.toDouble())
        assertNumber("component.button.mediumPaddingY", MuseButtonSizes.mediumPaddingV.value.toDouble())
        assertNumber("component.button.compactPaddingY", MuseButtonSizes.compactPaddingV.value.toDouble())
        assertNumber("component.button.fabCompact", MuseButtonSizes.fabCompact.value.toDouble())

        // 标签胶囊：MuseChipSizes。
        assertNumber("component.chip.visualHeight", MuseChipSizes.visualHeight.value.toDouble())
        assertNumber("component.chip.minTouchHeight", MuseChipSizes.minTouchHeight.value.toDouble())
        assertNumber("component.chip.paddingX", MuseChipSizes.paddingH.value.toDouble())
        assertNumber("component.chip.paddingY", MuseChipSizes.paddingV.value.toDouble())
        assertNumber("component.chip.pressScale", MuseChipSizes.pressScale.toDouble())

        // 胶囊 Tab：MuseTabSizes。
        assertNumber("component.tab.minHeight", MuseTabSizes.minHeight.value.toDouble())
        assertNumber("component.tab.maxHeight", MuseTabSizes.maxHeight.value.toDouble())
        assertNumber("component.tab.minSegmentWidth", MuseTabSizes.minSegmentWidth.value.toDouble())

        // 底部抽屉把手与阻尼：MuseSheetSizes。
        assertNumber("component.sheet.handleBandHeight", MuseSheetSizes.handleBandHeight.value.toDouble())
        assertNumber("component.sheet.handleWidth", MuseSheetSizes.handleWidth.value.toDouble())
        assertNumber("component.sheet.handleHeight", MuseSheetSizes.handleHeight.value.toDouble())
        assertNumber("component.sheet.handleRadius", MuseSheetSizes.handleCornerRadius.value.toDouble())
        assertNumber("component.sheet.dragDismissThreshold", MuseSheetSizes.dragDismissThreshold.value.toDouble())
        assertNumber("component.sheet.rubberBandMax", MuseSheetSizes.rubberBandMax.value.toDouble())

        // 边框厚度：MuseBorderWidth。
        assertNumber("component.borderWidth.hairline", MuseBorderWidth.hairline.value.toDouble())
        assertNumber("component.borderWidth.thin", MuseBorderWidth.thin.value.toDouble())
        assertNumber("component.borderWidth.medium", MuseBorderWidth.medium.value.toDouble())
        assertNumber("component.borderWidth.thick", MuseBorderWidth.thick.value.toDouble())

        // 气泡：MuseBubbleStyles / MuseCornerRadius / MusePaddings.bubbleInner / messageGap。
        assertNumber("component.bubble.maxWidthRatio", MuseBubbleStyles.MAX_WIDTH_FRACTION.toDouble())
        assertNumber("component.bubble.userConversationWidth", MuseBubbleStyles.USER_CONVERSATION_WIDTH.toDouble())
        assertNumber("component.bubble.assistantConversationWidth", MuseBubbleStyles.ASSISTANT_CONVERSATION_WIDTH.toDouble())
        assertNumber("component.bubble.radius", MuseCornerRadius.BUBBLE.toDouble())
        assertNumber("component.bubble.tailRadius", MuseCornerRadius.BUBBLE_TAIL.toDouble())
        assertNumber("component.bubble.innerPaddingX", paddingX(MusePaddings.bubbleInner))
        assertNumber("component.bubble.innerPaddingY", paddingY(MusePaddings.bubbleInner))
        assertNumber("component.bubble.gap", MusePaddings.messageGap.value.toDouble())

        // 输入岛（InputBar）：高度由 48dp 触控区决定，内/外边距取 MusePaddings.inputIsland*。
        assertNumber("component.inputBar.height", MuseIconSizes.touchTarget.value.toDouble())
        assertNumber("component.inputBar.innerPaddingX", MusePaddings.inputIslandInnerHorizontal.value.toDouble())
        assertNumber("component.inputBar.innerPaddingY", MusePaddings.inputIslandRowVertical.value.toDouble())
        assertNumber("component.inputBar.outerPaddingX", MusePaddings.inputIslandHorizontal.value.toDouble())
        assertNumber("component.inputBar.outerPaddingY", MusePaddings.inputIslandVertical.value.toDouble())
        assertNumber("component.inputBar.bottomGap", MusePaddings.inputIslandBottomGap.value.toDouble())

        // 顶栏（MuseTopBar）：行内边距 = chipInnerTight，标题内边距 = bubbleInner；
        // 高度是推导值（行上下 1×2 + 标题上下 8×2 + titleLarge 行高 26 = 44），不另存字面量。
        assertNumber("component.topBar.rowPaddingX", paddingX(MusePaddings.chipInnerTight))
        assertNumber("component.topBar.rowPaddingY", paddingY(MusePaddings.chipInnerTight))
        assertNumber("component.topBar.titlePaddingX", paddingX(MusePaddings.bubbleInner))
        assertNumber("component.topBar.titlePaddingY", paddingY(MusePaddings.bubbleInner))
        assertNumber(
            "component.topBar.height",
            paddingY(MusePaddings.chipInnerTight) * 2 +
                paddingY(MusePaddings.bubbleInner) * 2 +
                MuseTypography.titleLarge.lineHeight.value.toDouble(),
        )

        // 浮岛与双钮条：MuseFloatingIslandSizes。
        assertNumber("component.floatingIsland.circleSize", MuseFloatingIslandSizes.circleSize.value.toDouble())
        assertNumber("component.floatingIsland.pillHeight", MuseFloatingIslandSizes.pillHeight.value.toDouble())
        assertNumber("component.floatingIsland.dualPaddingH", MuseFloatingIslandSizes.dualPaddingH.value.toDouble())
        assertNumber("component.floatingIsland.dualButtonSize", MuseFloatingIslandSizes.dualButtonSize.value.toDouble())

        // BOT 居中头部与专属详情页：MuseBotHeaderSizes。
        assertNumber("component.botHeader.centerAvatar", MuseBotHeaderSizes.centerAvatar.value.toDouble())
        assertNumber("component.botHeader.namePillHeight", MuseBotHeaderSizes.namePillHeight.value.toDouble())
        assertNumber("component.botHeader.namePillOverlap", MuseBotHeaderSizes.namePillOverlap.value.toDouble())
        assertNumber("component.botHeader.detailAvatar", MuseBotHeaderSizes.detailAvatar.value.toDouble())
        assertNumber("component.botHeader.envStageHeight", MuseBotHeaderSizes.envStageHeight.value.toDouble())
        assertNumber("component.botHeader.envStageRadius", MuseBotHeaderSizes.envStageRadius.value.toDouble())
        assertNumber("component.botHeader.statusDot", MuseBotHeaderSizes.statusDot.value.toDouble())
        assertNumber("component.botHeader.capabilityBadgeSize", MuseBotHeaderSizes.capabilityBadgeSize.value.toDouble())
        assertNumber("component.botHeader.capabilityDash", MuseBotHeaderSizes.capabilityDash.value.toDouble())
        assertNumber("component.botHeader.namePillFontSize", MuseTypography.botNamePill.fontSize.value.toDouble())
        assertNumber("component.botHeader.detailNameFontSize", MuseTypography.botDetailName.fontSize.value.toDouble())
        assertNumber("component.botHeader.envCtaHeight", MuseBotHeaderSizes.envCtaHeight.value.toDouble())
        assertNumber("component.botHeader.capabilityTileHeight", MuseBotHeaderSizes.capabilityTileHeight.value.toDouble())
        assertNumber("component.botHeader.capabilityTileRadius", MuseBotHeaderSizes.capabilityTileRadius.value.toDouble())

        // 抽屉侧栏：MuseDrawerSizes。
        assertNumber("component.drawer.widthFraction", MuseDrawerSizes.widthFraction.toDouble())
        assertNumber("component.drawer.navRowHeight", MuseDrawerSizes.navRowHeight.value.toDouble())
        assertNumber("component.drawer.agentCardRadius", MuseDrawerSizes.agentCardRadius.value.toDouble())
        assertNumber("component.drawer.briefingCardRadius", MuseDrawerSizes.briefingCardRadius.value.toDouble())
        assertNumber("component.drawer.newChatPillHeight", MuseDrawerSizes.newChatPillHeight.value.toDouble())

        // 底部导航坞：MuseBottomDockSizes。
        assertNumber("component.bottomDock.dockHeight", MuseBottomDockSizes.dockHeight.value.toDouble())
        assertNumber("component.bottomDock.innerPadding", MuseBottomDockSizes.innerPadding.value.toDouble())
        assertNumber("component.bottomDock.fabWidth", MuseBottomDockSizes.fabWidth.value.toDouble())
        assertNumber("component.bottomDock.fabHeight", MuseBottomDockSizes.fabHeight.value.toDouble())
        assertNumber("component.bottomDock.maxWidth", MuseBottomDockSizes.maxWidth.value.toDouble())
        assertNumber("component.bottomDock.bottomOffset", MuseBottomDockSizes.bottomOffset.value.toDouble())

        // 聊天输入栏：MuseComposerSizes。
        assertNumber("component.composer.height", MuseComposerSizes.height.value.toDouble())
        assertNumber("component.composer.cornerRadius", MuseComposerSizes.cornerRadius.value.toDouble())
        assertNumber("component.composer.iconButtonSize", MuseComposerSizes.iconButtonSize.value.toDouble())
        assertNumber("component.toolSheet.mediaTile", MuseToolSheetSizes.mediaTile.value.toDouble())
        assertNumber("component.toolSheet.featuredHeight", MuseToolSheetSizes.featuredHeight.value.toDouble())
        assertNumber("component.toolSheet.featuredIconTray", MuseToolSheetSizes.featuredIconTray.value.toDouble())
        assertNumber("component.toolSheet.toolHeight", MuseToolSheetSizes.toolHeight.value.toDouble())
        assertNumber("component.toolSheet.selectionBadge", MuseToolSheetSizes.selectionBadge.value.toDouble())

        // 锚点浮层菜单：MuseFloatingMenuSizes。
        val floatShadows = mapOf(
            "lightMain" to MuseFloatShadow.lightMain,
            "lightEdge" to MuseFloatShadow.lightEdge,
            "darkMain" to MuseFloatShadow.darkMain,
            "darkEdge" to MuseFloatShadow.darkEdge,
        )
        floatShadows.forEach { (name, shadow) ->
            val path = "component.floatShadow.$name"
            assertNumber("$path.radius", shadow.radius.value.toDouble())
            assertNumber("$path.offsetY", shadow.offset.y.value.toDouble())
            assertNumber("$path.alpha", shadow.alpha.toDouble())
            assertNumber("$path.spread", shadow.spread.value.toDouble())
        }
        assertNumber("component.floatShadow.popupInset", MuseFloatShadow.popupInset.value.toDouble())
        assertNumber("component.floatingMenu.minWidth", MuseFloatingMenuSizes.minWidth.value.toDouble())
        assertNumber("component.floatingMenu.maxWidth", MuseFloatingMenuSizes.maxWidth.value.toDouble())
        assertNumber("component.floatingMenu.cornerRadius", MuseFloatingMenuSizes.cornerRadius.value.toDouble())
        assertNumber("component.floatingMenu.rowHeight", MuseFloatingMenuSizes.rowHeight.value.toDouble())
        assertNumber("component.floatingMenu.iconSize", MuseFloatingMenuSizes.iconSize.value.toDouble())
        assertNumber("component.floatingMenu.contentPadding", MuseFloatingMenuSizes.contentPadding.value.toDouble())

        // 引用块几何：MuseQuoteTokens。
        assertNumber("component.quote.barWidth", MuseQuoteTokens.barWidth.value.toDouble())
        assertNumber("component.quote.barGap", MuseQuoteTokens.barGap.value.toDouble())
        assertNumber("component.quote.paddingVertical", MuseQuoteTokens.paddingVertical.value.toDouble())
        assertNumber("component.quote.paddingEnd", MuseQuoteTokens.paddingEnd.value.toDouble())
        assertNumber("component.quote.cornerRadius", MuseQuoteTokens.cornerRadius.value.toDouble())
        assertNumber("component.quote.contentAlpha", MuseQuoteTokens.contentAlpha.toDouble())

        // 设置域几何：MuseSettingsSizes。
        assertNumber("component.settings.horizontalPadding", MuseSettingsSizes.horizontalPadding.value.toDouble())
        assertNumber("component.settings.groupGap", MuseSettingsSizes.groupGap.value.toDouble())
        assertNumber("component.settings.groupCornerRadius", MuseSettingsSizes.groupCornerRadius.value.toDouble())
        assertNumber("component.settings.rowMinHeight", MuseSettingsSizes.rowMinHeight.value.toDouble())
        assertNumber("component.settings.compactRowMinHeight", MuseSettingsSizes.compactRowMinHeight.value.toDouble())
        assertNumber("component.settings.leadingIconSize", MuseSettingsSizes.leadingIconSize.value.toDouble())
        assertNumber("component.settings.dividerIndentWithIcon", MuseSettingsSizes.dividerIndentWithIcon.value.toDouble())
        assertNumber("component.settings.paletteOptionMinWidth", MuseSettingsSizes.paletteOptionMinWidth.value.toDouble())
        assertNumber("component.settings.dividerIndentNoIcon", MuseSettingsSizes.dividerIndentNoIcon.value.toDouble())
        assertNumber("component.settings.sectionHeaderTopGap", MuseSettingsSizes.sectionHeaderTopGap.value.toDouble())
        assertNumber("component.settings.sectionHeaderBottomGap", MuseSettingsSizes.sectionHeaderBottomGap.value.toDouble())
        assertNumber("component.settings.footerTopGap", MuseSettingsSizes.footerTopGap.value.toDouble())
        assertNumber("component.settings.summaryMaxWidthFraction", MuseSettingsSizes.summaryMaxWidthFraction.toDouble())
        assertNumber("component.settings.maxInlineSegmentedOptions", MuseSettingsSizes.maxInlineSegmentedOptions.toDouble())

        // 触控目标：MusePaddings.touchTarget 委托 MuseIconSizes.touchTarget。
        assertNumber("component.touchTarget", MuseIconSizes.touchTarget.value.toDouble())

        // 头像五档：MuseAvatarSize。
        assertNumber("component.avatar.inline", MuseAvatarSize.inline.value.toDouble())
        assertNumber("component.avatar.list", MuseAvatarSize.list.value.toDouble())
        assertNumber("component.avatar.botHeader", MuseAvatarSize.botHeader.value.toDouble())
        assertNumber("component.avatar.detail", MuseAvatarSize.detail.value.toDouble())
        assertNumber("component.avatar.botDetail", MuseAvatarSize.botDetail.value.toDouble())
    }

    @Test
    fun `component groups expose exactly the expected keys`() {
        assertKeySet(
            "component",
            setOf(
                "card", "listRow", "switch", "button", "chip", "tab", "sheet",
                "borderWidth", "bubble", "inputBar", "topBar",
                "floatingIsland", "botHeader", "drawer", "bottomDock", "composer", "toolSheet", "floatingMenu", "floatShadow", "quote", "settings",
                "touchTarget", "avatar",
            ),
        )
        assertKeySet(
            "component.card",
            setOf("innerPaddingX", "innerPaddingY", "groupGap", "contentGap", "radius", "groupRadius", "borderWidth"),
        )
        assertKeySet("component.listRow", setOf("minHeight", "minHeightCompact", "paddingX", "paddingY"))
        assertKeySet("component.switch", setOf("trackWidth", "trackHeight", "thumbSize", "trackInset"))
        assertKeySet(
            "component.button",
            setOf(
                "capsuleMinHeight", "capsuleRadius", "capsulePressScale", "minHeight",
                "largeHeight", "mediumHeight", "compactHeight",
                "largePaddingX", "mediumPaddingX", "compactPaddingX",
                "largePaddingY", "mediumPaddingY", "compactPaddingY",
                "fabCompact",
            ),
        )
        assertKeySet("component.chip", setOf("visualHeight", "minTouchHeight", "paddingX", "paddingY", "pressScale"))
        assertKeySet("component.tab", setOf("minHeight", "maxHeight", "minSegmentWidth"))
        assertKeySet(
            "component.sheet",
            setOf("handleBandHeight", "handleWidth", "handleHeight", "handleRadius", "dragDismissThreshold", "rubberBandMax"),
        )
        assertKeySet("component.borderWidth", setOf("hairline", "thin", "medium", "thick"))
        assertKeySet(
            "component.bubble",
            setOf(
                "maxWidthRatio",
                "userConversationWidth",
                "assistantConversationWidth",
                "radius",
                "tailRadius",
                "innerPaddingX",
                "innerPaddingY",
                "gap",
            ),
        )
        assertKeySet(
            "component.inputBar",
            setOf("height", "innerPaddingX", "innerPaddingY", "outerPaddingX", "outerPaddingY", "bottomGap"),
        )
        assertKeySet(
            "component.topBar",
            setOf("height", "rowPaddingX", "rowPaddingY", "titlePaddingX", "titlePaddingY"),
        )
        assertKeySet("component.floatingIsland", setOf("circleSize", "pillHeight", "dualPaddingH", "dualButtonSize"))
        assertKeySet(
            "component.botHeader",
            setOf(
                "centerAvatar", "namePillHeight", "namePillOverlap", "detailAvatar",
                "envStageHeight", "envStageRadius", "statusDot", "capabilityBadgeSize", "capabilityDash",
                "namePillFontSize", "detailNameFontSize", "envCtaHeight", "capabilityTileHeight", "capabilityTileRadius",
            ),
        )
        assertKeySet(
            "component.drawer",
            setOf("widthFraction", "navRowHeight", "agentCardRadius", "briefingCardRadius", "newChatPillHeight"),
        )
        assertKeySet("component.bottomDock", setOf("dockHeight", "innerPadding", "fabWidth", "fabHeight", "maxWidth", "bottomOffset"))
        assertKeySet("component.composer", setOf("height", "cornerRadius", "iconButtonSize"))
        assertKeySet("component.toolSheet", setOf("mediaTile", "featuredHeight", "featuredIconTray", "toolHeight", "selectionBadge"))
        assertKeySet("component.floatingMenu", setOf("minWidth", "maxWidth", "cornerRadius", "rowHeight", "iconSize", "contentPadding"))
        assertKeySet("component.quote", setOf("barWidth", "barGap", "paddingVertical", "paddingEnd", "cornerRadius", "contentAlpha"))
        assertKeySet(
            "component.settings",
            setOf(
                "horizontalPadding", "groupGap", "groupCornerRadius", "rowMinHeight", "compactRowMinHeight",
                "leadingIconSize", "paletteOptionMinWidth", "dividerIndentWithIcon", "dividerIndentNoIcon",
                "sectionHeaderTopGap", "sectionHeaderBottomGap", "footerTopGap",
                "summaryMaxWidthFraction", "maxInlineSegmentedOptions",
            ),
        )
        assertKeySet("component.avatar", setOf("inline", "list", "botHeader", "detail", "botDetail"))
    }

    @Test
    fun `spacing hierarchy and button tiers stay ordered and compact`() {
        assertTrue(
            "列表项间距必须小于节间距，确保组内紧、组间松",
            MusePaddings.itemGap < MusePaddings.sectionGap,
        )
        assertEquals(
            "设置页边距应与通用屏幕边距一致，不额外挤压小屏内容宽度",
            MusePaddings.screen,
            MusePaddings.pageMargin,
        )
        assertTrue(
            "胶囊按钮三档高度必须严格递增：Compact < Medium < Large",
            MuseButtonSizes.compactHeight < MuseButtonSizes.mediumHeight &&
                MuseButtonSizes.mediumHeight < MuseButtonSizes.largeHeight,
        )
        assertTrue(
            "胶囊按钮三档水平内边距必须严格递增：Compact < Medium < Large",
            MuseButtonSizes.compactPaddingH < MuseButtonSizes.mediumPaddingH &&
                MuseButtonSizes.mediumPaddingH < MuseButtonSizes.largePaddingH,
        )
        assertTrue(
            "Chip 视觉高度必须小于 48dp 触控红线，避免厚砖观感",
            MuseChipSizes.visualHeight < MuseIconSizes.touchTarget,
        )
        assertTrue(
            "浅色与深色状态容器色应各自区分于前景色",
            LightStatusColors.successContainer != LightStatusColors.success &&
                DarkStatusColors.successContainer != DarkStatusColors.success &&
                LightStatusColors.warningContainer != LightStatusColors.warning &&
                DarkStatusColors.warningContainer != DarkStatusColors.warning &&
                LightStatusColors.errorContainer != LightStatusColors.error &&
                DarkStatusColors.errorContainer != DarkStatusColors.error &&
                LightStatusColors.infoContainer != LightStatusColors.info &&
                DarkStatusColors.infoContainer != DarkStatusColors.info,
        )
    }

    // ── 断言工具 ────────────────────────────────────────────────────────

    private fun assertColor(path: String, color: Color) {
        val android = "#%08X".format(color.toArgb())
        val web = tokens.text(path).trim().uppercase()
        val expected = if (web.length == 7) "#FF" + web.drop(1) else web
        assertEquals("颜色令牌 $path 漂移：Android=$android, tokens.json=$web", expected, android)
    }

    private fun assertVeil(mode: String, key: String, source: Color, alpha: Double) {
        val path = "colors.scheme.$mode.$key"
        val parts = parseRgba(tokens.text(path))
        val argb = source.toArgb()
        assertEquals("$path 的红色分量应派生自 ${source.hexString()}", argb shr 16 and 0xFF, parts[0].toInt())
        assertEquals("$path 的绿色分量应派生自 ${source.hexString()}", argb shr 8 and 0xFF, parts[1].toInt())
        assertEquals("$path 的蓝色分量应派生自 ${source.hexString()}", argb and 0xFF, parts[2].toInt())
        assertTrue("$path 的 alpha 应为 $alpha，实际 ${parts[3]}", abs(parts[3] - alpha) <= 0.005)
    }

    private fun assertTextStyle(key: String, style: TextStyle) {
        assertNumber("typography.scale.$key.fontSize", style.fontSize.value.toDouble())
        assertNumber("typography.scale.$key.lineHeight", style.lineHeight.value.toDouble())
        assertNumber("typography.scale.$key.weight", (style.fontWeight?.weight ?: 400).toDouble())
        if (style.letterSpacing != TextUnit.Unspecified) {
            assertNumber("typography.scale.$key.letterSpacing", style.letterSpacing.value.toDouble())
        }
    }

    /** PaddingValues 的水平内边距（Compose 只暴露 calculate*Padding）。 */
    private fun paddingX(values: PaddingValues): Double = values.calculateLeftPadding(LayoutDirection.Ltr).value.toDouble()

    /** PaddingValues 的垂直内边距。 */
    private fun paddingY(values: PaddingValues): Double = values.calculateTopPadding().value.toDouble()

    private fun assertNumber(path: String, expected: Double, tolerance: Double = 0.0001) {
        val actual = tokens.number(path)
        assertEquals("令牌 $path 漂移：Android=$expected, tokens.json=$actual", expected, actual, tolerance)
    }

    private fun assertKeySet(path: String, expected: Set<String>) {
        val node = tokens.at(path) as? JsonObject ?: throw AssertionError("tokens.json 的 $path 不是对象")
        val actual = node.keys.filterNot { it.startsWith("_") }.toSet()
        assertEquals("令牌键集 $path 与预期不一致（新增/删除令牌需同步本测试）", expected, actual)
    }

    private fun JsonObject.at(path: String): JsonElement {
        var node: JsonElement = this
        for (segment in path.split('.')) {
            val current = node as? JsonObject ?: throw AssertionError("tokens.json 的 $path 不是对象（$segment 处）")
            node = current[segment] ?: throw AssertionError("tokens.json 缺少 $path")
        }
        return node
    }

    private fun JsonObject.number(path: String): Double {
        val primitive = at(path) as? JsonPrimitive
        return primitive?.doubleOrNull ?: throw AssertionError("tokens.json 的 $path 不是数字")
    }

    private fun JsonObject.text(path: String): String {
        val primitive = at(path) as? JsonPrimitive
        return primitive?.content ?: throw AssertionError("tokens.json 的 $path 不是字符串")
    }

    private fun Color.hexString(): String = "#%06X".format(toArgb() and 0xFFFFFF)

    private fun parseRgba(value: String): List<Double> {
        val match = rgbaPattern.find(value.trim()) ?: throw AssertionError("tokens.json 中的 $value 不是 rgba() 值")
        val parts = match.groupValues[1].split(',').map { it.trim().toDouble() }
        if (parts.size != 4) throw AssertionError("rgba() 需要 4 个分量，实际 $value")
        return parts
    }

    private fun loadTokens(): JsonObject {
        val file = File(repoRoot(), TOKENS_RELATIVE_PATH)
        if (!file.isFile) {
            throw AssertionError(
                "找不到设计令牌基线文件：${file.absolutePath}（当前工作目录 ${File(".").absolutePath}）。" +
                    "本测试不允许静默跳过：请确认 tokens.json 位于仓库根的 $TOKENS_RELATIVE_PATH。",
            )
        }
        return Json.parseToJsonElement(file.readText()).jsonObjectSafely()
    }

    private fun JsonElement.jsonObjectSafely(): JsonObject = this as? JsonObject
        ?: throw AssertionError("tokens.json 顶层必须是对象")

    private fun repoRoot(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var current: File? = start
        while (current != null) {
            if (File(current, TOKENS_RELATIVE_PATH).isFile) return current
            current = current.parentFile
        }
        throw AssertionError(
            "找不到仓库根：从 $start 向上任何一层都没有 $TOKENS_RELATIVE_PATH。" +
                "请从仓库根或 app 模块目录运行单元测试。",
        )
    }

    private companion object {
        const val TOKENS_RELATIVE_PATH = "app/src/test/resources/design/tokens.json"
        val rgbaPattern = Regex("^rgba\\(([^)]*)\\)$")
        val webLightKeys = setOf(
            "bg", "bgDeep", "surface", "surfaceRaised", "surfaceMuted", "ink", "inkSoft", "inkMuted",
            "accent", "accentStrong", "accentHover", "success", "danger", "dangerHover", "warning",
            "warningText", "steel", "steelDeep", "borderInk", "shadowInk", "scrimInk", "white", "black",
            "codeBg", "codeInk", "toastInk",
        )
        val webDarkKeys = setOf(
            "bg", "bgDeep", "surface", "surfaceRaised", "surfaceMuted", "ink", "inkSoft", "inkMuted",
            "accent", "accentStrong", "warningText", "white", "black", "codeBg", "toastBg",
        )
    }
}
