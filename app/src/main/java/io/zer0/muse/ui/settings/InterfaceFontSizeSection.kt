package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import io.zer0.muse.R
import io.zer0.muse.data.InterfaceFontSizePreset
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.scaledBy
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

@Composable
internal fun InterfaceFontSizeSection(fontSizeScale: String, saveFontSizeScale: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    val default = InterfaceFontSizePreset.MEDIUM.factor
    val saved = InterfaceFontSizePreset.factorFor(fontSizeScale) ?: default
    var draft by rememberSaveable { mutableStateOf<Float?>(null) }
    var pending by rememberSaveable { mutableStateOf<Float?>(null) }
    val shown = draft ?: saved
    val locale = LocalConfiguration.current.primaryLocale()
    val percentage = NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 1 }.format(shown.toDouble())
    val label = stringResource(R.string.settings_theme_font_size)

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
                saveFontSizeScale(factor.toString())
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
        content(key = "font_size_slider") {
            Column(Modifier.padding(MusePaddings.cardInner)) {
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
        content(key = "font_size_preview") { FontSizePreview(shown / saved) }
        actionItem(
            title = stringResource(R.string.settings_font_reset_size),
            enabled = shown != default,
            onClick = { save(default) },
        )
    }
}

@Composable
private fun FontSizePreview(previewFactor: Float) {
    val typography = MaterialTheme.typography.scaledBy(previewFactor)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MuseShapes.medium,
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(stringResource(R.string.settings_theme_font_preview_title), Modifier.fillMaxWidth(), style = typography.titleMedium)
            Text(stringResource(R.string.settings_theme_font_preview_body), Modifier.fillMaxWidth(), style = typography.bodyLarge)
        }
    }
}
