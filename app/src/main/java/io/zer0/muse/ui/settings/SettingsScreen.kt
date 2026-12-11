package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.AccountState
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.account.UserProfilePortrait
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.screen.HomeTabs
import io.zer0.muse.util.AppLocales
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

internal const val SETTINGS_GROUP_ROW_TAG = "settings-group-row"
internal const val SETTINGS_HOME_TAG = "settings-home"
internal const val SETTINGS_DIRECTORY_TITLE_LINES = 3
internal const val SETTINGS_SUMMARY_STACK_FONT_SCALE = 1.3f

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenAccount: () -> Unit = {},
    onNavigate: (Any) -> Unit = {},
    onOpenSearch: () -> Unit,
) {
    val settings: SettingsRepository = koinInject()
    val account by settings.accountStateFlow.collectAsStateWithLifecycle(initialValue = null)
    val baseMode by settings.appearance.baseThemeModeFlow.collectAsStateWithLifecycle(initialValue = BaseThemeMode.SYSTEM)
    val launch by settings.appearance.homeLaunchPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    val provider by settings.providerConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
    val languageLabel = stringResource(AppLocales.selection(language)?.labelRes ?: R.string.settings_theme_follow_system)
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    val openRoute: (Any) -> Unit = { route ->
        if (route == SettingsAppearanceSectionRoute(AppearanceSection.LANGUAGE.name)) choosingLanguage = true
        else onNavigate(route)
    }
    val values = SettingsHomeValues(
        language = languageLabel,
        startup = launch?.let { current ->
            when (current.layout) {
                HomeLayoutMode.CLASSIC -> HomeTabs.getOrNull(current.defaultPage)?.let { stringResource(it) }
                HomeLayoutMode.DRAWER -> stringResource(R.string.home_drawer_navigation_title)
            }
        },
        appearance = stringResource(baseMode.settingsLabel),
        provider = provider?.displayName?.takeIf { it.isNotBlank() },
    )

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_screen_title),
        onBack = onBack,
        headerActions = {
            MuseTopBarIconButton(
                icon = MuseIcons.search,
                contentDescription = stringResource(R.string.settings_paper_search),
                onClick = onOpenSearch,
                solid = true,
            )
        },
        modifier = Modifier.testTag(SETTINGS_HOME_TAG),
    ) {
        item(key = "profile") {
            SettingsProfileHeader(account = account, onClick = onOpenAccount)
        }
        SettingsDirectory.home.forEach { section ->
            item(key = section.titleRes) {
                SettingsHomeSection(section, values, openRoute)
            }
        }
    }

    if (choosingLanguage) {
        LanguageChoiceDialog(settings, language, onClose = { choosingLanguage = false })
    }
}

@Composable
internal fun SettingsProfileHeader(account: AccountState?, onClick: () -> Unit) {
    val name = account?.profileName.orEmpty().trim()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings-profile-row")
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.settings_directory_edit_profile), onClick = onClick)
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        UserProfilePortrait(name, account?.avatarUri, Modifier.size(MuseAvatarSize.botDetail))
        Text(
            text = if (account == null) stringResource(R.string.settings_paper_profile)
            else name.ifBlank { stringResource(R.string.settings_directory_no_name) },
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(R.string.settings_directory_edit_profile),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

internal data class SettingsHomeValues(
    val startup: String? = null,
    val appearance: String? = null,
    val provider: String? = null,
    val language: String? = null,
)

@Composable
internal fun SettingsHomeSection(section: SettingsDirectorySection, values: SettingsHomeValues, onNavigate: (Any) -> Unit) {
    val stackSummary = LocalDensity.current.fontScale >= SETTINGS_SUMMARY_STACK_FONT_SCALE
    CardGroup(title = { Text(stringResource(section.titleRes)) }) {
        section.rows.forEach { row ->
            when (row) {
                is SettingsDirectoryRow.Entry -> {
                    val entry = SettingsCatalog.entry(row.id)
                    val action = entry.action as? SettingsEntryAction.Navigate
                    if (entry.isAvailable() && action != null) {
                        val summary = when (row.id) {
                            SettingsEntryId.APPEARANCE -> values.appearance
                            SettingsEntryId.PROVIDER -> values.provider
                            else -> null
                        }
                        navigationItem(
                            key = row.id,
                            title = stringResource(SettingsDirectory.title(row.id)),
                            icon = entry.icon,
                            value = summary.takeUnless { stackSummary },
                            subtitle = summary.takeIf { stackSummary },
                            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                            onClick = { onNavigate(action.route) },
                        )
                    }
                }
                is SettingsDirectoryRow.Group -> navigationItem(
                    key = row.kind,
                    title = stringResource(SettingsDirectory.title(row.kind)),
                    icon = SettingsCatalog.group(row.kind).icon,
                    modifier = Modifier.testTag(SETTINGS_GROUP_ROW_TAG),
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { onNavigate(SettingsDirectory.route(row.kind)) },
                )
                is SettingsDirectoryRow.Page -> {
                    val summary = when (row.titleRes) {
                        AppearanceSection.STARTUP.titleRes -> values.startup
                        AppearanceSection.LANGUAGE.titleRes -> values.language
                        else -> null
                    }
                    navigationItem(
                        key = row.titleRes,
                        title = stringResource(row.titleRes),
                        icon = row.icon,
                        value = summary.takeUnless { stackSummary },
                        subtitle = summary.takeIf { stackSummary },
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        onClick = { onNavigate(row.action.route) },
                    )
                }
            }
        }
    }
}

internal val BaseThemeMode.settingsLabel: Int
    get() = when (this) {
        BaseThemeMode.SYSTEM -> R.string.settings_theme_follow_system
        BaseThemeMode.LIGHT -> R.string.settings_theme_light
        BaseThemeMode.DARK -> R.string.settings_theme_dark
    }
