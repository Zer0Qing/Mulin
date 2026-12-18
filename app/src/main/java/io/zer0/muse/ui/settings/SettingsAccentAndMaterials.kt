package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.settings.PresetThemePicker
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalMuseThemeId
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes

@Composable
internal fun SettingsAccentAndMaterials(
    settings: SettingsRepository,
    onOpenMaterials: () -> Unit,
    showSystemPalette: Boolean = false,
) {
    val highContrast by settings.highContrastFlow.collectAsStateWithLifecycle(initialValue = false)
    val glass by settings.liquidGlassFlow.collectAsStateWithLifecycle(initialValue = null)
    val themeId = LocalMuseThemeId.current
    val scope = rememberCoroutineScope()
    val failure = stringResource(R.string.settings_appearance_save_failed)

    Column(verticalArrangement = Arrangement.spacedBy(MuseSettingsSizes.groupGap)) {
        CardGroup(title = { Text(stringResource(R.string.ui106_looks_accent_colors)) }) {
            content(key = "accent_choices") {
                PresetThemePicker(
                    selectedThemeId = themeId,
                    modifier = Modifier.padding(MusePaddings.cardInner),
                ) { id ->
                    persistAppearanceChoice(scope, failure) { settings.appearance.selectManualTheme(id) }
                }
            }
            if (showSystemPalette) Ui106SystemPaletteRow(settings::saveDynamicColor)
        }
        CardGroup(title = { Text(stringResource(R.string.ui106_looks_materials_and_contrast)) }) {
            navigationItem(
                key = "floating_glass",
                title = stringResource(R.string.settings_theme_liquid_glass),
                value = glass?.let { stringResource(glassEffectiveStatusLabel(it)) },
                subtitle = if (glass?.highContrast == true && glass?.mode != LiquidGlassConfig.MODE_OFF) {
                    stringResource(R.string.settings_glass_disabled_by_contrast)
                } else {
                    null
                },
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                onClick = onOpenMaterials,
            )
            switchItem(
                key = "high_contrast",
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.HighContrast),
                title = stringResource(R.string.settings_theme_high_contrast),
                checked = highContrast,
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                onCheckedChange = { enabled -> persistAppearanceChoice(scope, failure) { settings.saveHighContrast(enabled) } },
            )
        }
    }
}
