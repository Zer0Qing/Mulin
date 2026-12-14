package io.zer0.muse.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.LocalIsDarkTheme

@Composable
internal fun ThemeDisplaySection(baseMode: BaseThemeMode, autoSwitching: Boolean, saveBaseMode: suspend (BaseThemeMode) -> Unit) {
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)

    val subtitle = if (autoSwitching) {
        stringResource(R.string.settings_theme_base_mode_explanation)
    } else if (baseMode == BaseThemeMode.SYSTEM) {
        val label = if (LocalIsDarkTheme.current) R.string.settings_theme_dark else R.string.settings_theme_light
        stringResource(R.string.settings_theme_current_appearance, stringResource(label))
    } else {
        null
    }
    CardGroup(title = { Text(stringResource(R.string.ui106_looks_theme)) }) {
        content(key = "theme_mode_choices", hasLeading = true) {
            SettingsSegmentedRow(
                icon = MuseIcons.palette,
                title = stringResource(R.string.settings_paper_display_mode),
                subtitle = subtitle,
                options = BaseThemeMode.entries.map { stringResource(it.settingsLabel) },
                selectedIndex = baseMode.ordinal,
                onSelectedChange = { index ->
                    persistAppearanceChoice(scope, saveFailure) { saveBaseMode(BaseThemeMode.entries[index]) }
                },
            )
        }
    }
}
