package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal class PageDisplaySettings(context: Context) {
    private val store = context.museSettingsDataStore

    val briefingUnreadMarkers = observe(Option.BRIEFING_UNREAD_MARKERS)
    val workspaceFileTypeIcons = observe(Option.WORKSPACE_FILE_TYPE_ICONS)
    val settingsAppearanceSummaries = observe(Option.SETTINGS_APPEARANCE_SUMMARIES)
    val drawerTitleModelName = observe(Option.DRAWER_TITLE_MODEL_NAME)

    suspend fun save(option: Option, visible: Boolean) {
        store.edit { it[option.key] = visible }
    }

    private fun observe(option: Option): Flow<Boolean> =
        store.data.map { it[option.key] ?: option.defaultVisible }.distinctUntilChanged()

    enum class Option(storageKey: String, val defaultVisible: Boolean = DEFAULT_VISIBLE) {
        BRIEFING_UNREAD_MARKERS("mu316_uisurface_briefing_unread_markers"),
        WORKSPACE_FILE_TYPE_ICONS("mu316_uisurface_workspace_file_type_icons"),
        SETTINGS_APPEARANCE_SUMMARIES("mu316_uisurface_settings_appearance_summaries"),
        DRAWER_TITLE_MODEL_NAME("drawer_title_model_name", defaultVisible = false),
        ;

        internal val key = booleanPreferencesKey(storageKey)
    }

    companion object {
        const val DEFAULT_VISIBLE = true
    }
}
