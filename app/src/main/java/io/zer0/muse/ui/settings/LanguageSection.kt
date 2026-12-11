package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.AppLocales

@Composable
internal fun LanguageSection(settings: SettingsRepository) {
    val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
    val selected = AppLocales.selection(language)
    val title = stringResource(R.string.settings_theme_language)
    val system = stringResource(R.string.settings_theme_follow_system)
    var open by rememberSaveable { mutableStateOf(false) }

    CardGroup {
        navigationItem(
            key = "interface_language",
            title = title,
            subtitle = selected?.let { stringResource(it.labelRes) } ?: system,
            onClick = { open = true },
            leadingContent = {
                Icon(MuseIcons.languages, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
            },
        )
    }

    if (open) LanguageChoiceDialog(settings, language, onClose = { open = false })
}

@Composable
internal fun LanguageChoiceDialog(settings: SettingsRepository, language: String, onClose: () -> Unit) {
    val selected = AppLocales.normalizeSelection(language)
    val saveFailed = stringResource(R.string.common_save_failed)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val system = stringResource(R.string.settings_theme_follow_system)
    val choices = listOf(AppLocales.SYSTEM to system) + AppLocales.Language.entries.map { it.code to stringResource(it.labelRes) }
    val close = { if (!saving) onClose() }
    MuseDialog(
        onDismissRequest = close,
        title = stringResource(R.string.settings_theme_language),
        onDismiss = close,
        content = {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                choices.forEach { (code, label) ->
                    LanguageChoice(label, selected = selected == code, enabled = !saving) {
                        if (selected == code) {
                            onClose()
                        } else if (!saving) {
                            saving = true
                            persistAppearanceChoice(scope, saveFailed, onSettled = { saving = false }) {
                                settings.saveLanguage(code)
                                onClose()
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun LanguageChoice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    MuseChoiceRow(
        title = label,
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    )
}
