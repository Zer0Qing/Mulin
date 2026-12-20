package io.zer0.muse.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.InterfaceFontSizePreset
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.BaseThemeMode
import org.koin.compose.koinInject
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

@Composable
internal fun Ui106AppearanceOverview(
    onBack: () -> Unit,
    onOpenSection: (AppearanceSection) -> Unit,
    onOpenPet: () -> Unit,
) {
    val settings: SettingsRepository = koinInject()
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    val showSummaries by settings.appearance.pageDisplay.settingsAppearanceSummaries
        .collectAsStateWithLifecycle(initialValue = PageDisplaySettings.DEFAULT_VISIBLE)
    val baseMode by settings.appearance.baseThemeModeFlow.collectAsStateWithLifecycle(initialValue = BaseThemeMode.SYSTEM)
    val fontScale by settings.fontSizeScaleFlow.collectAsStateWithLifecycle(initialValue = "medium")
    val locale = LocalConfiguration.current.primaryLocale()
    val percentFormat = remember(locale) {
        NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 1 }
    }
    val stackSummary = LocalDensity.current.fontScale >= SETTINGS_SUMMARY_STACK_FONT_SCALE
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_theme_appearance),
        onBack = onBack,
        modifier = Modifier.testTag(SETTINGS_APPEARANCE_TAG),
    ) {
        item(key = "appearance_preview") { Ui106AppearancePreview(settings) }
        item(key = "display") {
            CardGroup(title = { Text(stringResource(R.string.settings_paper_display)) }) {
                listOf(AppearanceSection.DISPLAY, AppearanceSection.TEXT).forEach { section ->
                    val summary = if (showSummaries) {
                        if (section == AppearanceSection.DISPLAY) {
                            stringResource(baseMode.settingsLabel)
                        } else {
                            val factor = InterfaceFontSizePreset.factorFor(fontScale) ?: InterfaceFontSizePreset.MEDIUM.factor
                            percentFormat.format(factor.toDouble())
                        }
                    } else {
                        null
                    }
                    navigationItem(
                        key = section.name,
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
                listOf(
                    AppearanceSection.CHAT_STYLE,
                    AppearanceSection.STARTUP,
                    AppearanceSection.LAUNCHER,
                ).forEach { section ->
                    navigationItem(
                        key = section.name,
                        title = stringResource(
                            if (section == AppearanceSection.STARTUP) R.string.ui106_looks_home_navigation else section.titleRes,
                        ),
                        icon = section.icon,
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        leadingContent = if (section == AppearanceSection.LAUNCHER) {
                            { SettingsBrandMark(Modifier) }
                        } else {
                            null
                        },
                        onClick = { onOpenSection(section) },
                    )
                }
                navigationItem(
                    key = "desktop_pet",
                    title = stringResource(R.string.desktop_pet_title),
                    icon = MuseIcons.sparkle,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = onOpenPet,
                )
                val language = AppearanceSection.LANGUAGE
                navigationItem(
                    key = language.name,
                    title = stringResource(language.titleRes),
                    icon = language.icon,
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { choosingLanguage = true },
                )
            }
        }
        item(key = "page_display") { PageDisplaySection(settings.appearance.pageDisplay) }
    }
    if (choosingLanguage) {
        val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
        LanguageChoiceDialog(settings, language, onClose = { choosingLanguage = false })
    }
}
