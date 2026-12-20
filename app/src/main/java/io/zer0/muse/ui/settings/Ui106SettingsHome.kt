package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.navigationItem

internal data class SettingsHomeValues(
    val startup: String? = null,
    val appearance: String? = null,
    val provider: String? = null,
    val language: String? = null,
    val showShortcuts: Boolean = false,
)

@Composable
internal fun SettingsHomeSection(section: SettingsDirectorySection, values: SettingsHomeValues, onNavigate: (Any) -> Unit) {
    val stackSummary = LocalDensity.current.fontScale >= SETTINGS_SUMMARY_STACK_FONT_SCALE ||
        LocalConfiguration.current.screenWidthDp <= 360
    CardGroup(title = { Text(stringResource(section.titleRes)) }) {
        section.rows.forEach { row ->
            when (row) {
                is SettingsDirectoryRow.Entry -> {
                    val entry = SettingsCatalog.entry(row.id)
                    val action = entry.action as? SettingsEntryAction.Navigate
                    if (entry.isAvailable() && action != null) {
                        val showShortcuts = values.showShortcuts && !stackSummary
                        val summary = when (row.id) {
                            SettingsEntryId.APPEARANCE -> if (showShortcuts) {
                                listOfNotNull(values.appearance, stringResource(R.string.desktop_pet_title)).joinToString(" · ")
                            } else {
                                values.appearance
                            }
                            SettingsEntryId.CHAT -> if (showShortcuts) stringResource(R.string.settings_chat_sticker_section) else null
                            SettingsEntryId.PROVIDER -> values.provider
                            else -> null
                        }
                        homeNavigationItem(
                            row = row,
                            title = stringResource(SettingsDirectory.title(row.id)),
                            icon = entry.icon,
                            summary = summary,
                            stackSummary = stackSummary,
                            onClick = { onNavigate(action.route) },
                        )
                    }
                }
                is SettingsDirectoryRow.Group -> navigationItem(
                    key = row.routeName,
                    title = stringResource(row.titleRes),
                    icon = row.icon,
                    modifier = Modifier.testTag(SETTINGS_GROUP_ROW_TAG),
                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                    onClick = { onNavigate(SettingsDirectory.route(row)) },
                )
                is SettingsDirectoryRow.Page -> {
                    val summary = when (row.titleRes) {
                        AppearanceSection.STARTUP.titleRes -> values.startup
                        AppearanceSection.LANGUAGE.titleRes -> values.language
                        else -> null
                    }
                    homeNavigationItem(
                        row = row,
                        title = stringResource(row.titleRes),
                        icon = row.icon,
                        summary = summary,
                        stackSummary = stackSummary,
                        onClick = { onNavigate(row.action.route) },
                    )
                }
            }
        }
    }
}

private fun CardGroupScope.homeNavigationItem(
    row: SettingsDirectoryRow,
    title: String,
    icon: ImageVector,
    summary: String?,
    stackSummary: Boolean,
    onClick: () -> Unit,
) {
    if (!stackSummary || summary == null) {
        navigationItem(
            key = row,
            title = title,
            icon = icon,
            value = summary,
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            onClick = onClick,
        )
        return
    }
    // A narrow row needs the full width for long provider names and translated values.
    item(
        key = row,
        onClick = onClick,
        leadingContent = { MuseSettingsIcon(icon) },
        trailingContent = { ChevronRight() },
    ) {
        Column {
            Text(title)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
