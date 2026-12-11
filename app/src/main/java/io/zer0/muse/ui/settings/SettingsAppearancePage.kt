package io.zer0.muse.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalMuseThemeId
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.ThemeAutoPolicy
import io.zer0.muse.ui.theme.ThemeSettingsSnapshot
import org.koin.compose.koinInject

internal const val SETTINGS_APPEARANCE_TAG = "settings-appearance"

@Composable
internal fun SettingsAppearancePage(onBack: () -> Unit, onOpenSection: (AppearanceSection) -> Unit) {
    val settings: SettingsRepository = koinInject()
    val baseMode by settings.appearance.baseThemeModeFlow.collectAsStateWithLifecycle(initialValue = BaseThemeMode.SYSTEM)
    val stackSummary = LocalDensity.current.fontScale >= SETTINGS_SUMMARY_STACK_FONT_SCALE
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_theme_appearance),
        onBack = onBack,
        modifier = Modifier.testTag(SETTINGS_APPEARANCE_TAG),
    ) {
        item(key = "display") {
            CardGroup {
                listOf(AppearanceSection.DISPLAY, AppearanceSection.TEXT).forEach { section ->
                    val summary = if (section == AppearanceSection.DISPLAY) stringResource(baseMode.settingsLabel) else null
                    navigationItem(
                        title = stringResource(section.titleRes),
                        icon = section.icon,
                        value = summary.takeUnless { stackSummary },
                        subtitle = summary.takeIf { stackSummary },
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        onClick = { onOpenSection(section) },
                    )
                }
            }
        }
        item(key = "personalization") {
            CardGroup(title = { Text(stringResource(R.string.settings_paper_personalization)) }) {
                listOf(AppearanceSection.CHAT_STYLE, AppearanceSection.LAUNCHER).forEach { section ->
                    navigationItem(
                        title = stringResource(section.titleRes),
                        icon = section.icon,
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        leadingContent = if (section == AppearanceSection.LAUNCHER) {
                            { SettingsBrandMark(Modifier) }
                        } else null,
                        onClick = { onOpenSection(section) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsAppearanceSectionPage(
    section: AppearanceSection,
    onBack: () -> Unit,
    onOpenMaterials: () -> Unit,
) {
    val settings: SettingsRepository = koinInject()
    val previewSelection = remember { ThemePreviewSelection() }
    CompositionLocalProvider(LocalThemePreviewSelection provides previewSelection) {
        SettingsSubPageScaffold(title = stringResource(section.titleRes), onBack = onBack) {
            when (section) {
                AppearanceSection.STARTUP -> item(key = "startup") { StartupSettings(settings) }
                AppearanceSection.DISPLAY -> item(key = "theme") { DisplaySettings(settings, onOpenMaterials) }
                AppearanceSection.MATERIALS -> item(key = "glass") { LiquidGlassSection(settings) }
                AppearanceSection.TEXT -> {
                    item(key = "font_size") {
                        val scale by settings.fontSizeScaleFlow.collectAsStateWithLifecycle(initialValue = "medium")
                        InterfaceFontSizeSection(scale, settings::saveFontSizeScale)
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
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    var showPreview by rememberSaveable { mutableStateOf(false) }
    AppearanceSettingsColumn {
        CardGroup(title = { Text(stringResource(R.string.settings_home_layout_title)) }) {
            launch?.layout?.let { layout ->
                content(key = "layout_choices") {
                    AppearanceHomeLayoutChoices(
                        selectedMode = layout,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                    ) { target ->
                        persistAppearanceChoice(scope, saveFailure) { settings.saveHomeLayoutMode(target) }
                    }
                }
            }
            navigationItem(
                title = stringResource(R.string.settings_home_layout_preview),
                icon = MuseIcons.layoutColumns,
                expanded = showPreview,
                onClick = { showPreview = !showPreview },
            )
        }
        SettingsExpansion(launch?.layout == HomeLayoutMode.CLASSIC) { DefaultHomePageSection(settings) }
        SettingsExpansion(showPreview) { HomeLayoutSection(settings) }
    }
}

@Composable
private fun DisplaySettings(settings: SettingsRepository, onOpenMaterials: () -> Unit) {
    val theme by settings.appearance.themeSettingsFlow.collectAsStateWithLifecycle(
        initialValue = ThemeSettingsSnapshot(BaseThemeMode.SYSTEM, ThemeScheduleConfig()),
    )
    val highContrast by settings.highContrastFlow.collectAsStateWithLifecycle(initialValue = false)
    AppearanceSettingsColumn {
        ThemeDisplaySection(
            baseMode = theme.baseMode,
            autoSwitching = theme.schedule.autoPolicy != ThemeAutoPolicy.OFF,
            saveBaseMode = { settings.saveThemeMode(it.wireValue) },
        )
        ThemeScheduleSection(settings)
        SettingsAccentAndMaterials(settings, onOpenMaterials)
        ThemePaletteSection(saveSystemPalette = settings::saveDynamicColor)
        CustomThemeSection(
            appearance = settings.appearance,
            selectedThemeId = LocalMuseThemeId.current.orEmpty(),
            isDark = LocalIsDarkTheme.current,
            highContrast = highContrast,
        )
    }
}

@Composable
private fun ConversationAppearanceSettings(settings: SettingsRepository) {
    val prefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = ChatPreferences())
    val scope = rememberCoroutineScope()
    AppearanceSettingsColumn {
        BubbleStyleSection()
        BubbleSkinSection(chatPrefs = prefs, defaultDark = LocalIsDarkTheme.current)
        ChatTypographySection(prefs, scope, settings::updateChatPreferences)
        ChatBackgroundSection(settings = settings, scope = scope)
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
