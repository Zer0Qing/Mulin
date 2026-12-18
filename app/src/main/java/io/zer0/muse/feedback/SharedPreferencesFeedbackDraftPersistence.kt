package io.zer0.muse.feedback

import android.content.Context
import android.content.SharedPreferences
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.IOException

class SharedPreferencesFeedbackDraftPersistence(
    private val preferences: SharedPreferences,
    private val legacyPreferences: SharedPreferences,
) : FeedbackDraftPersistence {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("settings_feedback_v2", Context.MODE_PRIVATE),
        context.applicationContext.getSharedPreferences("settings_feedback_draft", Context.MODE_PRIVATE),
    )

    override suspend fun load(type: FeedbackType): StoredFeedbackDraft = withContext(Dispatchers.IO) {
        val raw = preferences.getString(keyFor(type), null)
        if (raw != null) {
            try {
                return@withContext AppJson.decodeFromString(StoredFeedbackDraft.serializer(), raw)
            } catch (error: SerializationException) {
                throw IOException("Unable to read feedback draft", error)
            }
        }
        if (type == FeedbackType.EXPERIENCE) {
            val legacy = legacyPreferences.getString(LEGACY_KEY, "").orEmpty()
            if (legacy.isNotEmpty()) {
                val draft = StoredFeedbackDraft(message = legacy)
                if (!saveBlocking(type, draft)) Logger.w(TAG, "Legacy feedback draft remains in its original storage")
                return@withContext draft
            }
        }
        StoredFeedbackDraft()
    }

    override suspend fun save(type: FeedbackType, draft: StoredFeedbackDraft): Boolean =
        withContext(Dispatchers.IO) { saveBlocking(type, draft) }

    private fun saveBlocking(type: FeedbackType, draft: StoredFeedbackDraft): Boolean {
        val raw = AppJson.encodeToString(StoredFeedbackDraft.serializer(), draft)
        if (!preferences.edit().putString(keyFor(type), raw).commit()) return false
        if (type == FeedbackType.EXPERIENCE && legacyPreferences.contains(LEGACY_KEY) &&
            !legacyPreferences.edit().remove(LEGACY_KEY).commit()
        ) {
            Logger.w(TAG, "Could not remove the migrated legacy feedback draft")
        }
        return true
    }

    private fun keyFor(type: FeedbackType): String = "draft_${type.wireName}"

    private companion object {
        const val TAG = "FeedbackDraft"
        const val LEGACY_KEY = "draft"
    }
}
