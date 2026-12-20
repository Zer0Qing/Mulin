package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.InterfaceFontSizePreset
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.theme.MusePaddings
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

@Composable
internal fun Ui106InterfaceFontSection(settings: SettingsRepository) {
    val load = rememberSettingsLoad()
    val fontSizeScale = load.observe(settings.fontSizeScaleFlow)
    if (fontSizeScale == null || load.failed) {
        load.Pending()
        return
    }
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val default = InterfaceFontSizePreset.MEDIUM.factor
    val saved = InterfaceFontSizePreset.factorFor(fontSizeScale) ?: default
    var draft by rememberSaveable { mutableStateOf<Float?>(null) }
    var pending by rememberSaveable { mutableStateOf<Float?>(null) }
    val shown = draft ?: saved
    val locale = LocalConfiguration.current.primaryLocale()
    val percentage = NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 1 }.format(shown.toDouble())
    val label = stringResource(R.string.settings141_chat_interface_size)

    LaunchedEffect(saved, pending) {
        if (pending == saved) {
            if (draft == pending) draft = null
            pending = null
        }
    }

    fun save(factor: Float) {
        draft = factor
        pending = factor
        persistAppearanceChoice(scope, saveFailure) {
            try {
                settings.saveFontSizeScale(factor.toString())
            } catch (error: java.io.IOException) {
                if (pending == factor) {
                    pending = null
                    if (draft == factor) draft = null
                }
                throw error
            }
        }
    }

    CardGroup(title = { Text(label) }) {
        content(key = "font_size_preview") { Ui106LiveAppearanceSample(settings, typographyScale = shown / saved) }
        content(key = "font_size_slider") {
            Column(Modifier.settingsSearchTarget(SettingsSearchFocus.InterfaceFontSize).padding(MusePaddings.cardInner)) {
                Text(percentage, style = MaterialTheme.typography.titleMedium)
                MuseSlider(
                    value = shown,
                    onValueChange = { draft = it },
                    onValueChangeFinished = { draft?.let(::save) },
                    valueRange = InterfaceFontSizePreset.MIN_NUMERIC_FACTOR..InterfaceFontSizePreset.MAX_NUMERIC_FACTOR,
                    showValueLabel = false,
                    accessibilityLabel = label,
                    accessibilityValue = percentage,
                    keyboardAdjustable = true,
                )
            }
        }
        actionItem(
            title = stringResource(R.string.settings_font_reset_size),
            enabled = shown != default,
            onClick = { save(default) },
        )
    }
}
