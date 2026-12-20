package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.LocalIsDarkTheme

@Composable
internal fun ThemeDisplaySection(
    baseMode: BaseThemeMode,
    autoSwitching: Boolean,
    saveBaseMode: suspend (BaseThemeMode) -> Unit,
    readingPreferences: ChatPreferences = ChatPreferences(),
) {
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val title = stringResource(R.string.settings_paper_display_mode)
    var choosingMode by rememberSaveable { mutableStateOf(false) }
    var showReadingPreview by rememberSaveable { mutableStateOf(false) }

    val subtitle = if (autoSwitching) {
        stringResource(R.string.settings_theme_base_mode_explanation)
    } else if (baseMode == BaseThemeMode.SYSTEM) {
        val label = if (LocalIsDarkTheme.current) R.string.settings_theme_dark else R.string.settings_theme_light
        stringResource(R.string.settings_theme_current_appearance, stringResource(label))
    } else {
        null
    }
    CardGroup(title = { Text(stringResource(R.string.ui106_looks_theme)) }) {
        item(
            key = "theme_mode_choices",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.DisplayMode),
            onClick = { choosingMode = true },
            headlineContent = { Text(title) },
            supportingContent = {
                Column {
                    Text(stringResource(baseMode.settingsLabel))
                    subtitle?.let { Text(it) }
                }
            },
            leadingContent = { Icon(MuseIcons.palette, contentDescription = null) },
            trailingContent = { Icon(MuseIcons.chevronDown, contentDescription = null) },
        )
        navigationItem(
            key = "reading_preview",
            title = stringResource(R.string.settings141_chat_reading_preview),
            icon = MuseIcons.eye,
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            expanded = showReadingPreview,
            onClick = { showReadingPreview = !showReadingPreview },
        )
    }
    if (choosingMode) {
        val close = { choosingMode = false }
        MuseSelectionSheet(title = title, onDismissRequest = close) {
            val dismiss = LocalMuseSheetDismiss.current ?: close
            MuseSelectionGroup {
                BaseThemeMode.entries.forEach { mode ->
                    AppearanceChoiceRow(label = stringResource(mode.settingsLabel), selected = mode == baseMode) {
                        dismiss()
                        if (mode != baseMode) {
                            persistAppearanceChoice(scope, saveFailure) { saveBaseMode(mode) }
                        }
                    }
                }
            }
        }
    }
    if (showReadingPreview) ReadingPreviewCard(prefs = readingPreferences)
}
