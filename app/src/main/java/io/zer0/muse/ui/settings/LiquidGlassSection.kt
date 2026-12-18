package io.zer0.muse.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseGlassPreviewSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import io.zer0.muse.ui.theme.supportsGlassBackdrop
import io.zer0.muse.ui.theme.usesSolidGlassFallback
import java.io.IOException
import kotlin.math.roundToInt

private val glassModes = listOf(LiquidGlassConfig.MODE_OFF, LiquidGlassConfig.MODE_FROST, LiquidGlassConfig.MODE_WATER)

internal fun glassStatusLabel(mode: String): Int = when (LiquidGlassConfig.modeFrom(mode)) {
    LiquidGlassConfig.MODE_FROST -> R.string.settings_glass_soft
    LiquidGlassConfig.MODE_WATER -> R.string.settings_glass_clear
    else -> R.string.settings_glass_off
}

internal fun glassEffectiveStatusLabel(config: LiquidGlassConfig): Int = if (config.effectiveMode == LiquidGlassConfig.MODE_OFF) {
    R.string.settings_glass_status_off
} else {
    glassStatusLabel(config.effectiveMode)
}

@Composable
internal fun LiquidGlassSection(settings: SettingsRepository) {
    val saved by settings.liquidGlassFlow.collectAsStateWithLifecycle(initialValue = null)
    val config = saved ?: return
    val scope = rememberCoroutineScope()
    val failure = stringResource(R.string.settings_appearance_save_failed)
    var pendingMode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(config.mode, pendingMode) {
        if (config.mode == pendingMode) pendingMode = null
    }
    var editingOpacity by remember { mutableStateOf<Int?>(null) }
    var editingBlur by remember { mutableStateOf<Int?>(null) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val glass = config.copy(
        strength = (editingOpacity ?: config.opacityPercent) / 100f,
        blurStrength = editingBlur ?: config.blurStrength,
    )
    val supportsBackdrop = supportsGlassBackdrop()
    val reducedMotion = MuseMotion.isReducedMotion()
    val refractionDescription = when {
        !supportsBackdrop -> R.string.settings_glass_refraction_unavailable
        !glass.needsBackdrop -> R.string.settings_glass_refraction_opaque
        reducedMotion -> R.string.settings_glass_refraction_paused
        else -> R.string.settings_glass_refraction_desc
    }
    val motion = MuseMotion.tween<IntSize>(MuseAnimation.NORMAL_MS)
    CardGroup(
        title = { Text(stringResource(R.string.settings_glass_preview)) },
        modifier = if (reducedMotion) Modifier else Modifier.animateContentSize(motion),
    ) {
        content(key = "liquid_glass_material") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                val preview = glass.copy(mode = pendingMode ?: config.mode)
                GlassPreview(preview, modifier = Modifier.themePreviewFeedback(mode = preview.mode))
                SettingsSegmentedRow(
                    title = stringResource(R.string.settings_glass_style),
                    options = glassModes.map { stringResource(glassStatusLabel(it)) },
                    selectedIndex = glassModes.indexOf(preview.mode).coerceAtLeast(0),
                    contentPadding = PaddingValues(),
                    onSelectedChange = { index ->
                        val mode = glassModes[index]
                        if (pendingMode == null && mode != config.mode) {
                            pendingMode = mode
                            persistAppearanceChoice(scope, failure) {
                                try {
                                    settings.saveLiquidGlassMode(mode)
                                } catch (error: IOException) {
                                    pendingMode = null
                                    throw error
                                }
                            }
                        }
                    },
                )
                if (!config.enabled && LiquidGlassConfig.modeFrom(config.mode) != LiquidGlassConfig.MODE_OFF) {
                    Text(
                        text = stringResource(R.string.settings_glass_disabled_by_contrast),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (glass.enabled) {
                    GlassTuningSlider(
                        title = stringResource(R.string.settings_glass_opacity),
                        value = glass.opacityPercent,
                        onChange = { editingOpacity = it },
                        onFinish = {
                            editingOpacity?.let { value ->
                                persistAppearanceChoice(scope, failure, onSettled = {
                                    if (editingOpacity == value) editingOpacity = null
                                }) { settings.saveLiquidGlassStrength(value) }
                            }
                        },
                    )
                    MuseCapsuleButton(
                        text = stringResource(if (showDetails) R.string.settings_glass_hide_details else R.string.settings_glass_details),
                        onClick = { showDetails = !showDetails },
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Compact,
                        leadingIcon = if (showDetails) MuseIcons.chevronUp else MuseIcons.chevronDown,
                        fillWidth = false,
                    )
                    if (showDetails) {
                        if (supportsBackdrop && glass.needsBackdrop) {
                            GlassTuningSlider(
                                title = stringResource(R.string.settings_glass_blur),
                                value = glass.blurStrength,
                                onChange = { editingBlur = it },
                                onFinish = {
                                    editingBlur?.let { value ->
                                        persistAppearanceChoice(scope, failure, onSettled = {
                                            if (editingBlur == value) editingBlur = null
                                        }) { settings.saveLiquidGlassBlur(value) }
                                    }
                                },
                            )
                        }
                        val switchPadding = PaddingValues(vertical = MuseSpacing.xs)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_glass_refraction),
                            subtitle = stringResource(refractionDescription),
                            checked = glass.refractionEnabled,
                            enabled = refractionDescription == R.string.settings_glass_refraction_desc,
                            subtitleColor = MaterialTheme.colorScheme.onSurface,
                            contentPadding = switchPadding,
                            onCheckedChange = { enabled ->
                                persistAppearanceChoice(scope, failure) { settings.saveLiquidGlassRefraction(enabled) }
                            },
                        )
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_glass_highlights),
                            checked = glass.highlightsEnabled,
                            enabled = glass.needsBackdrop,
                            contentPadding = switchPadding,
                            onCheckedChange = { enabled ->
                                persistAppearanceChoice(scope, failure) { settings.appearance.saveLiquidGlassHighlights(enabled) }
                            },
                        )
                    }
                    if (config.hasCustomTuning) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.settings_glass_reset),
                            onClick = { persistAppearanceChoice(scope, failure) { settings.resetLiquidGlassTuning() } },
                            variant = IosCapsuleButtonVariant.Text,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                            modifier = Modifier.align(Alignment.End),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassTuningSlider(title: String, value: Int, onChange: (Int) -> Unit, onFinish: () -> Unit) {
    SettingsSliderRow(
        title = title,
        value = value.toFloat(),
        valueRange = 0f..100f,
        steps = 99,
        valueText = stringResource(R.string.settings_glass_opacity_percent, value),
        onValueChange = { onChange(it.roundToInt()) },
        onValueChangeFinished = onFinish,
    )
}

@Composable
private fun GlassPreview(glass: LiquidGlassConfig, modifier: Modifier) {
    val solid = usesSolidGlassFallback(glass.highContrast, MuseMotion.isReducedMotion())
    val backdrop = rememberGlassBackdrop(glass)
    val colors = MaterialTheme.colorScheme
    val field = Brush.linearGradient(
        listOf(
            colors.surfaceContainerLow,
            lerp(colors.surface, colors.primaryContainer, 0.28f),
            colors.surfaceContainer,
        ),
    )
    val accentRibbon = Brush.horizontalGradient(
        listOf(
            colors.surfaceVariant,
            colors.primary.copy(alpha = 0.68f),
            colors.surfaceContainerHigh,
        ),
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseGlassPreviewSizes.minHeight)
            .clip(MuseShapes.large)
            .then(modifier),
    ) {
        // 预览底图特意铺设高对比色带与拟真聊天气泡，确保在通透/柔雾两档拖动不透明度与模糊时能直观感知透射与折射变化。
        if (solid) {
            Box(Modifier.matchParentSize().background(colors.surface))
        } else {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .recordGlassBackdrop(backdrop)
                    .background(field),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .height(MuseGlassPreviewSizes.firstBubbleHeight)
                        .background(accentRibbon),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = MuseSpacing.md, end = MuseSpacing.md)
                        .fillMaxWidth(0.52f)
                        .height(MuseGlassPreviewSizes.firstBubbleHeight)
                        .background(lerp(colors.primaryContainer, colors.primary, 0.56f), MuseShapes.large),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = MuseSpacing.md, bottom = MuseSpacing.xl)
                        .fillMaxWidth(0.64f)
                        .height(MuseGlassPreviewSizes.secondBubbleHeight)
                        .background(colors.surfaceContainerHigh, MuseShapes.large)
                        .padding(MuseSpacing.md),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Box(
                            Modifier.fillMaxWidth(
                                0.86f,
                            ).height(MuseSpacing.xs).background(colors.onSurface.copy(alpha = 0.34f), MuseShapes.pill),
                        )
                        Box(
                            Modifier.fillMaxWidth(
                                0.58f,
                            ).height(MuseSpacing.xs).background(colors.onSurface.copy(alpha = 0.24f), MuseShapes.pill),
                        )
                    }
                }
            }
        }
        CompositionLocalProvider(LocalLayerBackdrop provides backdrop) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIsland(
                        config = glass,
                        shape = MuseShapes.pill,
                        solidColor = if (glass.enabled && !solid) colors.surface else colors.surfaceContainerHigh,
                        role = GlassRole.CONTROL,
                        contentPadding = PaddingValues(horizontal = MuseSpacing.md, vertical = MuseSpacing.xs),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Icon(MuseIcons.sparkle, null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                            Text(
                                text = stringResource(
                                    if (solid) R.string.settings_glass_off else glassStatusLabel(glass.mode),
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                            )
                        }
                    }
                    GlassIsland(
                        config = glass,
                        shape = MuseShapes.pill,
                        solidColor = if (glass.enabled && !solid) colors.surface else colors.surfaceContainerHigh,
                        role = GlassRole.CONTROL,
                        modifier = Modifier.size(MuseIconSizes.stopButton),
                        contentPadding = PaddingValues(),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(MuseIcons.plus, null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                        }
                    }
                }
                GlassIsland(
                    config = glass,
                    shape = MuseShapes.pill,
                    solidColor = if (glass.enabled && !solid) colors.surface else colors.surfaceContainerHigh,
                    role = GlassRole.COMPOSER,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(MuseIcons.plus, null, modifier = Modifier.size(MuseIconSizes.iconMedium))
                        Text(
                            stringResource(R.string.settings_glass_preview),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .size(MuseIconSizes.stopButton)
                                .background(colors.primary, MuseShapes.pill),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(MuseIcons.arrowUp, null, modifier = Modifier.size(MuseIconSizes.iconSmall), tint = colors.onPrimary)
                        }
                    }
                }
            }
        }
    }
}
