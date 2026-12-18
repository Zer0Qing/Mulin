package io.zer0.muse.data.assistant

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import io.zer0.muse.data.HomeLayoutMode

internal fun AssistantOpeningOwner.homeVisibilityKey(): Preferences.Key<Boolean> =
    booleanPreferencesKey("assistant_home_visible/${createdAt}/$id")

internal fun assistantVisibleOnHome(layout: HomeLayoutMode, enabled: Boolean, override: Boolean?): Boolean =
    enabled && (override ?: (layout != HomeLayoutMode.CLASSIC))

internal fun assistantListedOnHome(layout: HomeLayoutMode, enabled: Boolean, override: Boolean?): Boolean =
    assistantVisibleOnHome(layout, enabled, override) ||
        (layout == HomeLayoutMode.DRAWER && !enabled && override != false)
