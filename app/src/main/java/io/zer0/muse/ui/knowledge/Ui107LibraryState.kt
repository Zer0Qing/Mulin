package io.zer0.muse.ui.knowledge

import android.content.SharedPreferences
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

internal const val LIBRARY_RECENTS_KEY = "recent_document_ids"
private const val LEGACY_RECENT_KEY = "last_document_id"
private const val RECENT_LIMIT = 6
private val recentsFormat = ListSerializer(String.serializer())

internal fun readLibraryRecents(preferences: SharedPreferences): List<String> =
    preferences.getString(LIBRARY_RECENTS_KEY, null)?.let { stored ->
        resultOf { AppJson.decodeFromString(recentsFormat, stored) }
            .onError { _, error -> Logger.w("KnowledgeLibrary", "Could not read recently opened documents", error) }
            .getOrNull()
    } ?: listOfNotNull(preferences.getString(LEGACY_RECENT_KEY, null))

internal fun recordLibraryRecent(preferences: SharedPreferences, id: String): List<String> = synchronized(preferences) {
    val ids = libraryRecentsAfterOpen(readLibraryRecents(preferences), id)
    preferences.edit().putString(LIBRARY_RECENTS_KEY, AppJson.encodeToString(recentsFormat, ids))
        .putString(LEGACY_RECENT_KEY, id).apply()
    ids
}

internal fun libraryRecentsAfterOpen(ids: List<String>, id: String): List<String> =
    (listOf(id) + ids).distinct().take(RECENT_LIMIT)
