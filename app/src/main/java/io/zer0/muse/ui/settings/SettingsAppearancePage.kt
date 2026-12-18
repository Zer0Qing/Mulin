package io.zer0.muse.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.BubbleSkinLibrary
import io.zer0.muse.ui.theme.BubbleSkinStore
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalMuseThemeId
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.PluginSkinSource
import io.zer0.muse.ui.theme.ThemeAutoPolicy
import io.zer0.muse.ui.theme.ThemeSettingsSnapshot
import org.koin.compose.koinInject

internal const val SETTINGS_APPEARANCE_TAG = "settings-appearance"

@Composable
internal fun SettingsAppearancePage(onBack: () -> Unit, onOpenSection: (AppearanceSection) -> Unit) {
    var showPet by rememberSaveable { mutableStateOf(false) }
    val pageState = rememberSaveableStateHolder()
    BackHandler(enabled = showPet) { showPet = false }
    if (showPet) {
        pageState.SaveableStateProvider("appearance-pet") {
            DesktopPetPage(section = null, onBack = { showPet = false })
        }
    } else {
        pageState.SaveableStateProvider("appearance-overview") {
            Ui106AppearanceOverview(onBack, onOpenSection, onOpenPet = { showPet = true })
        }
    }
}

@Composable
internal fun SettingsAppearanceSectionPage(section: AppearanceSection, onBack: () -> Unit, onOpenMaterials: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val previewSelection = remember { ThemePreviewSelection() }
    CompositionLocalProvider(LocalThemePreviewSelection provides previewSelection) {
        val title = stringResource(
            if (section == AppearanceSection.STARTUP) R.string.ui106_looks_home_navigation else section.titleRes,
        )
        SettingsSubPageScaffold(title = title, onBack = onBack) {
            when (section) {
                AppearanceSection.STARTUP -> item(key = "startup") { StartupSettings(settings) }
                AppearanceSection.DISPLAY -> item(key = "theme") { DisplaySettings(settings, onOpenMaterials) }
                AppearanceSection.MATERIALS -> item(key = "glass") { LiquidGlassSection(settings) }
                AppearanceSection.TEXT -> {
                    item(key = "font_size") {
                        Ui106InterfaceFontSection(settings)
                    }
                    item(key = "custom_font") { CustomFontSection(settings.appearance) }
                }
                AppearanceSection.LANGUAGE -> item(key = "language") { LanguageSection(settings) }
                AppearanceSection.CHAT_STYLE -> item(key = "chat_style") { ConversationAppearanceSettings(settings) }
                AppearanceSection.LAUNCHER -> item(key = "launcher_icon") { LauncherIconSection() }
            }
        }
    }
}

@Composable
internal fun SettingsLiquidGlassPage(onBack: () -> Unit) {
    SettingsAppearanceSectionPage(
        section = AppearanceSection.MATERIALS,
        onBack = onBack,
        onOpenMaterials = {},
    )
}

@Composable
private fun StartupSettings(settings: SettingsRepository) {
    val launch by settings.appearance.homeLaunchPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    AppearanceSettingsColumn {
        HomeLayoutSection(settings, launch?.layout, defaultPage = launch?.defaultPage ?: 0)
        SettingsExpansion(launch?.layout?.usesHomeTabs == true) {
            DefaultHomePageSection(settings, museClassic = launch?.layout == HomeLayoutMode.MUSE_CLASSIC)
        }
    }
}

@Composable
private fun DisplaySettings(settings: SettingsRepository, onOpenMaterials: () -> Unit) {
    val theme by settings.appearance.themeSettingsFlow.collectAsStateWithLifecycle(
        initialValue = ThemeSettingsSnapshot(BaseThemeMode.SYSTEM, ThemeScheduleConfig()),
    )
    val highContrast by settings.highContrastFlow.collectAsStateWithLifecycle(initialValue = false)
    val savedPrefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    AppearanceSettingsColumn {
        Ui106AppearancePreview(settings)
        ThemeDisplaySection(
            baseMode = theme.baseMode,
            autoSwitching = theme.schedule.autoPolicy != ThemeAutoPolicy.OFF,
            saveBaseMode = { settings.saveThemeMode(it.wireValue) },
            readingPreferences = savedPrefs ?: ChatPreferences(),
        )
        SettingsAccentAndMaterials(settings, onOpenMaterials, showSystemPalette = true)
        ThemeScheduleSection(settings)
        CustomThemeSection(
            appearance = settings.appearance,
            selectedThemeId = LocalMuseThemeId.current.orEmpty(),
            isDark = LocalIsDarkTheme.current,
            highContrast = highContrast,
        )
        PageDisplaySection(settings.appearance.pageDisplay)
    }
}

@Composable
private fun ConversationAppearanceSettings(settings: SettingsRepository) {
    val savedPrefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    val prefs = savedPrefs ?: ChatPreferences()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val dark = LocalIsDarkTheme.current
    val pluginSkinSource: PluginSkinSource = koinInject()
    val store = remember(context, pluginSkinSource) { BubbleSkinStore(context, pluginSkinSource) }
    val library by store.libraryFlow.collectAsStateWithLifecycle(initialValue = BubbleSkinLibrary())
    val wallpaper by settings.chatBackgroundFlow.collectAsStateWithLifecycle(initialValue = null)
    val darkWallpaper by settings.chatBackgroundDarkFlow.collectAsStateWithLifecycle(initialValue = null)
    val gradient by settings.chatGradientFlow.collectAsStateWithLifecycle(initialValue = null)
    val effectiveWallpaper = darkWallpaper?.takeIf { dark && it.isNotBlank() } ?: wallpaper?.takeIf(String::isNotBlank)
    CompositionLocalProvider(
        LocalBubblePreviewEnvironment provides BubblePreviewEnvironment(library.selectedSkin, effectiveWallpaper, gradient),
    ) {
        AppearanceSettingsColumn {
            BubbleStyleSection(settings, savedPrefs)
            ChatTypographySection(prefs, scope, settings::updateChatPreferences)
            ChatBackgroundSection(settings = settings, scope = scope)
            BubbleSkinSection(chatPrefs = prefs, defaultDark = dark, store = store, library = library)
        }
    }
}

@Composable
private fun AppearanceSettingsColumn(content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSettingsSizes.groupGap)) { content() }
}

@Composable
private fun SettingsExpansion(visible: Boolean, content: @Composable () -> Unit) {
    if (MuseMotion.isReducedMotion()) {
        if (visible) content()
    } else {
        AnimatedVisibility(visible, enter = MuseMotion.expandEnter(), exit = MuseMotion.expandExit()) { content() }
    }
}
