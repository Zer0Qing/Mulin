package io.zer0.muse.util

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.View
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection

internal fun Context.withAppLanguage(language: String): Context {
    val locale = AppLocales.parse(language) ?: return this
    val override = Configuration().apply {
        fontScale = 0f
        setLocales(LocaleList(locale))
    }
    return createConfigurationContext(override)
}

internal fun localeConfiguration(current: Configuration, defaultLocales: LocaleList, language: String): Configuration {
    val locales = AppLocales.parse(language)?.let { LocaleList(it) } ?: defaultLocales
    // Activity configuration is the authority for window size, font scale, and theme changes.
    return Configuration(current).apply { setLocales(locales) }
}

@Composable
internal fun RuntimeLocaleProvider(lang: String, content: @Composable () -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val current = LocalConfiguration.current
    val defaultLocales = appContext.resources.configuration.locales
    val registryOwner = checkNotNull(LocalActivityResultRegistryOwner.current)
    val localized = remember(current, defaultLocales, lang) { localeConfiguration(current, defaultLocales, lang) }
    val context = remember(appContext, localized) { LocaleContextWrapper.wrap(appContext.createConfigurationContext(localized)) }
    val direction = if (localized.layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr

    CompositionLocalProvider(
        LocalActivityResultRegistryOwner provides registryOwner,
        LocalConfiguration provides localized,
        LocalContext provides context,
        // Dialogs and popups supply their own Android view context. Pass the
        // selected resources explicitly so nested strings keep the app language.
        LocalResources provides context.resources,
        LocalLayoutDirection provides direction,
        content = content,
    )
}
