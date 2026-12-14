package io.zer0.muse.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem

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
