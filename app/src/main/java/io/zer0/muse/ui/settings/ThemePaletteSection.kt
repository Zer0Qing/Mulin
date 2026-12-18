package io.zer0.muse.ui.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.LocalMuseThemeId

@Composable
internal fun ThemePaletteSection(saveSystemPalette: suspend (Boolean) -> Unit) {
    CardGroup { Ui106SystemPaletteRow(saveSystemPalette) }
}

@Composable
internal fun CardGroupScope.Ui106SystemPaletteRow(saveSystemPalette: suspend (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val manualThemeId = LocalMuseThemeId.current
    val systemPaletteActive = manualThemeId == null
    val systemPaletteSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    switchItem(
        key = "theme_dynamic_color",
        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.SystemPalette),
        title = stringResource(R.string.settings_theme_dynamic_color),
        subtitle = stringResource(
            when {
                !systemPaletteSupported -> R.string.settings_theme_dynamic_color_unsupported
                systemPaletteActive -> R.string.settings_theme_dynamic_color_active
                else -> R.string.settings_theme_dynamic_color_supported
            },
        ),
        checked = systemPaletteActive,
        enabled = systemPaletteSupported,
        onCheckedChange = { enabled ->
            persistAppearanceChoice(scope, saveFailure) { saveSystemPalette(enabled) }
        },
        icon = MuseIcons.palette,
        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
    )
}
