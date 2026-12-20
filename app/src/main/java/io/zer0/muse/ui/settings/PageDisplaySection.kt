package io.zer0.muse.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.PageDisplaySettings.Option
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.switchItem

@Composable
internal fun PageDisplaySection(settings: PageDisplaySettings) {
    val scope = rememberCoroutineScope()
    val failure = stringResource(R.string.settings_appearance_save_failed)
    val briefingMarkers by settings.briefingUnreadMarkers.collectAsStateWithLifecycle(initialValue = null)
    val workspaceIcons by settings.workspaceFileTypeIcons.collectAsStateWithLifecycle(initialValue = null)
    val appearanceSummaries by settings.settingsAppearanceSummaries.collectAsStateWithLifecycle(initialValue = null)
    val drawerModelName by settings.drawerTitleModelName.collectAsStateWithLifecycle(initialValue = null)
    CardGroup(title = { Text(stringResource(R.string.mu316_uisurface_page_display)) }) {
        switchItem(
            key = Option.BRIEFING_UNREAD_MARKERS,
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.BriefingUnread, ready = briefingMarkers != null),
            title = stringResource(R.string.mu316_uisurface_briefing_unread_markers),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            checked = briefingMarkers == true,
            enabled = briefingMarkers != null,
            onCheckedChange = { visible ->
                persistAppearanceChoice(scope, failure) { settings.save(Option.BRIEFING_UNREAD_MARKERS, visible) }
            },
        )
        switchItem(
            key = Option.WORKSPACE_FILE_TYPE_ICONS,
            title = stringResource(R.string.mu316_uisurface_workspace_file_type_icons),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            checked = workspaceIcons == true,
            enabled = workspaceIcons != null,
            onCheckedChange = { visible ->
                persistAppearanceChoice(scope, failure) { settings.save(Option.WORKSPACE_FILE_TYPE_ICONS, visible) }
            },
        )
        switchItem(
            key = Option.SETTINGS_APPEARANCE_SUMMARIES,
            title = stringResource(R.string.mu316_uisurface_settings_appearance_summaries),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            checked = appearanceSummaries == true,
            enabled = appearanceSummaries != null,
            onCheckedChange = { visible ->
                persistAppearanceChoice(scope, failure) { settings.save(Option.SETTINGS_APPEARANCE_SUMMARIES, visible) }
            },
        )
        switchItem(
            key = Option.DRAWER_TITLE_MODEL_NAME,
            title = stringResource(R.string.drawer_title_model_name),
            subtitle = stringResource(R.string.drawer_title_model_name_scope),
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            checked = drawerModelName == true,
            enabled = drawerModelName != null,
            onCheckedChange = { visible ->
                persistAppearanceChoice(scope, failure) { settings.save(Option.DRAWER_TITLE_MODEL_NAME, visible) }
            },
        )
    }
}
