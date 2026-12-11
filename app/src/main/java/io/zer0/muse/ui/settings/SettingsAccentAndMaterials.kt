package io.zer0.muse.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.settings.PresetThemePicker
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalMuseThemeId
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

@Composable
internal fun SettingsAccentAndMaterials(settings: SettingsRepository, onOpenMaterials: () -> Unit) {
    val highContrast by settings.highContrastFlow.collectAsStateWithLifecycle(initialValue = false)
    val glass by settings.liquidGlassFlow.collectAsStateWithLifecycle(initialValue = null)
    val themeId = LocalMuseThemeId.current
    val scope = rememberCoroutineScope()
    val failure = stringResource(R.string.settings_appearance_save_failed)

    CardGroup(title = { Text(stringResource(R.string.settings_paper_palette)) }) {
        content(key = "accent_choices") {
            PresetThemePicker(
                selectedThemeId = themeId,
                modifier = Modifier.padding(MusePaddings.cardInner),
            ) { id ->
                persistAppearanceChoice(scope, failure) { settings.appearance.selectManualTheme(id) }
            }
        }
        content(key = "accent_preview") { AccentPreview() }
        navigationItem(
            key = "floating_glass",
            title = stringResource(R.string.settings_theme_liquid_glass),
            value = glass?.let { stringResource(glassEffectiveStatusLabel(it)) },
            subtitle = if (glass?.highContrast == true && glass?.mode != LiquidGlassConfig.MODE_OFF) {
                stringResource(R.string.settings_glass_disabled_by_contrast)
            } else null,
            onClick = onOpenMaterials,
        )
        switchItem(
            key = "high_contrast",
            title = stringResource(R.string.settings_theme_high_contrast),
            checked = highContrast,
            onCheckedChange = { enabled -> persistAppearanceChoice(scope, failure) { settings.saveHighContrast(enabled) } },
        )
    }
}

@Composable
private fun AccentPreview() {
    val accent = MaterialTheme.accentColors
    val active = accent.accent
    val color = if (MuseMotion.isReducedMotion()) active else {
        animateColorAsState(active, MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS), label = "accent preview").value
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.settings_theme_font_preview_title),
            style = MaterialTheme.typography.labelMedium,
            color = accent.onAccentSoft,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.background(accent.accentSoft, MuseShapes.small)
                .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        )
        MuseProgressBar(
            progress = 0.65f,
            modifier = Modifier.weight(1f).clearAndSetSemantics {},
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}
