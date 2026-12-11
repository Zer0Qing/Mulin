package io.zer0.muse.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.data.CustomFontReference
import io.zer0.muse.data.CustomFontStore
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LoadedCustomFont(val reference: CustomFontReference, val family: FontFamily?)

@Composable
internal fun rememberLoadedCustomFont(reference: CustomFontReference?): LoadedCustomFont? {
    val context = LocalContext.current.applicationContext
    val loaded by produceState<LoadedCustomFont?>(null, context, reference) {
        value = reference?.let {
            LoadedCustomFont(it, withContext(Dispatchers.IO) { CustomFontStore.selectedFamily(context, it) })
        }
    }
    return loaded
}

@Composable
internal fun rememberAppFontFamily(settings: SettingsRepository): FontFamily {
    val reference by settings.appearance.customFontFlow.collectAsStateWithLifecycle(initialValue = null)
    val loaded = rememberLoadedCustomFont(reference)
    return if (reference == null) FontFamily.Default else loaded?.family ?: FontFamily.Default
}
