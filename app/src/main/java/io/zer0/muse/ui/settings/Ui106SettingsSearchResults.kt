package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsExperimentsRoute
import org.koin.compose.koinInject

internal val ui106SettingsSearchSuggestions = listOf(
    R.string.settings_chat_show_timestamp,
    R.string.settings_screen_entry_font_size,
    R.string.settings_paper_providers,
    R.string.settings_screen_data_backup,
    R.string.settings_asr_local_model_entry_title,
)

internal val ui106MemoryExperimentRecord = SettingsSearchRecord(
    titleRes = R.string.settings_experiments_long_memory_compression,
    keywords = listOf("长记忆压缩", "memory compression"),
    group = SettingsGroupKind.DEVELOPER,
    action = SettingsEntryAction.Navigate(SettingsExperimentsRoute),
    icon = MuseIcons.flask,
    breadcrumbRes = R.string.settings_experiments_features,
)

@Composable
internal fun Ui106SettingsSearchResults(
    results: List<SettingsSearchRecord>,
    busyAction: SettingsActionId?,
    onSelect: (SettingsSearchRecord) -> Unit,
) {
    val values = ui106SettingsResultValues(results)
    CardGroup(title = {
        Text(
            text = stringResource(R.string.ui106_settings_search_count, results.size),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }) {
        results.forEachIndexed { index, record ->
            val action = record.action
            val group = stringResource(record.breadcrumbRes ?: SettingsDirectory.title(record.group))
            val homeSection = settingsSearchHomeSection(record)
            val path = homeSection?.let { stringResource(it) }?.takeUnless { it == group }
                ?.let { settingsBreadcrumb(it, group) } ?: group
            val busy = action is SettingsEntryAction.Action && action.id == busyAction
            val enabled = action !is SettingsEntryAction.Action || busyAction == null
            val value = if (busy) stringResource(R.string.ui106_settings_working) else values[record.titleRes]
            item(
                key = index,
                modifier = Modifier.testTag("ui106-settings-result")
                    .semantics { if (!enabled) disabled() },
                headlineContent = { Text(record.installedPluginName ?: stringResource(record.displayTitleRes)) },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                        Text(path)
                        if (value != null) {
                            Text(value, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                },
                leadingContent = { MuseSettingsIcon(record.icon) },
                trailingContent = { if (busy) MuseSpinner() else ChevronRight() },
                onClick = if (enabled) ({ onSelect(record) }) else null,
            )
        }
    }
}

internal fun settingsSearchHomeSection(record: SettingsSearchRecord): Int? {
    val entryId = record.entryId
    if (entryId != null) {
        SettingsDirectory.homeSection(SettingsDirectoryRow.Entry(entryId))?.let { return it }
    }

    val group = entryId?.let(SettingsDirectory::groupContaining) ?: record.group
    SettingsDirectory.homeSection(SettingsDirectoryRow.Group(group))?.let { return it }
    val action = record.action as? SettingsEntryAction.Navigate
    return action?.let(SettingsDirectory::homeSectionForAction)
}

internal fun ui106SettingsSearchArea(record: SettingsSearchRecord): Int? =
    when ((record.action as? SettingsEntryAction.Navigate)?.route) {
        SettingsChatRoute -> R.string.settings_paper_chat
        SettingsExperimentsRoute -> R.string.ui106_settings_advanced
        SettingsAboutRoute -> R.string.settings_paper_about
        else -> when (record.group) {
            SettingsGroupKind.ASSISTANTS, SettingsGroupKind.MEMORY -> R.string.ui106_settings_assistants
            SettingsGroupKind.MODELS, SettingsGroupKind.MEDIA -> R.string.ui106_settings_models
            SettingsGroupKind.TOOLS, SettingsGroupKind.CHANNELS, SettingsGroupKind.AUTOMATION, SettingsGroupKind.CONNECTION ->
                R.string.ui106_settings_tools
            SettingsGroupKind.DATA_STORAGE, SettingsGroupKind.PRIVACY_SECURITY -> R.string.ui106_settings_data
            SettingsGroupKind.DEVELOPER -> R.string.ui106_settings_advanced
            SettingsGroupKind.GENERAL, SettingsGroupKind.ABOUT -> null
        }
    }

@Composable
private fun ui106SettingsResultValues(results: List<SettingsSearchRecord>): Map<Int, String> {
    val settings: SettingsRepository = koinInject()
    val titles = results.map { it.titleRes }.toSet()
    val on = stringResource(R.string.ui106_settings_on)
    val off = stringResource(R.string.ui106_settings_off)
    fun state(enabled: Boolean) = if (enabled) on else off

    val chatTitles = setOf(
        R.string.settings_screen_entry_timestamps,
        R.string.settings_screen_entry_enter_send,
        R.string.settings_screen_entry_auto_scroll,
        R.string.settings_chat_streaming,
    )
    val values = mutableMapOf<Int, String>()
    if (titles.any(chatTitles::contains)) {
        val chat by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
        chat?.let {
            values[R.string.settings_screen_entry_timestamps] = state(it.showTimestamp)
            values[R.string.settings_screen_entry_enter_send] = state(it.enterToSend)
            values[R.string.settings_screen_entry_auto_scroll] = state(it.autoScrollToBottom)
            values[R.string.settings_chat_streaming] = state(it.streamResponse)
        }
    }
    if (R.string.settings_about_auto_update in titles) {
        val enabled by settings.updateCheckEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
        enabled?.let { values[R.string.settings_about_auto_update] = state(it) }
    }
    if (ui106MemoryExperimentRecord.titleRes in titles) {
        val experiments by settings.experimentsFlow.collectAsStateWithLifecycle(initialValue = null)
        experiments?.let { values[ui106MemoryExperimentRecord.titleRes] = state(it.longMemoryCompression) }
    }
    results.forEach { record ->
        val toggle = record.action as? SettingsEntryAction.Toggle
        if (toggle != null) {
            key(record.titleRes) {
                val flow = remember(toggle, settings) { toggle.flow(settings) }
                val value by flow.collectAsStateWithLifecycle(initialValue = null)
                value?.let { values[record.titleRes] = state(it) }
            }
        }
    }
    return values
}
