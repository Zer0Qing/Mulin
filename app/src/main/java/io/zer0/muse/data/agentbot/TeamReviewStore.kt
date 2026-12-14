package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.tools.TeamReplyComparison
import io.zer0.muse.tools.TeamReplyExcerpt
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

private val Context.teamReviewData by preferencesDataStore("team_reply_comparisons")

@Serializable
private data class StoredTeamReview(val digest: String, val reviewedAt: Long, val review: TeamReplyComparison)

internal class TeamReviewStore(context: Context) {
    private val data = context.applicationContext.teamReviewData

    suspend fun get(runId: String, digest: String, replies: List<TeamReplyExcerpt>): TeamReplyComparison? {
        val state = data.data.first()
        val saved = state[key(runId)]?.let(::decode)
        val raw = if (saved?.digest == digest) {
            AppJson.encodeToString(TeamReplyComparison.serializer(), saved.review)
        } else {
            state[stringPreferencesKey(digest)]
        }
        return raw?.let { TeamReplyComparison.decode(it, replies) }
    }

    suspend fun save(runId: String, digest: String, comparison: TeamReplyComparison) {
        val generation = ProcessWriteGate.generation
        data.edit { preferences ->
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val key = key(runId)
            preferences.remove(stringPreferencesKey(digest))
            if (preferences[key] == null && preferences.asMap().size >= LIMIT) {
                val oldest = preferences.asMap().entries.minByOrNull { entry ->
                    val raw = entry.value as? String
                    if (entry.key.name.startsWith(PREFIX) && raw != null) {
                        runCatching { decode(raw).reviewedAt }.getOrDefault(0L)
                    } else {
                        0L
                    }
                }
                oldest?.let { preferences.remove(it.key) }
            }
            preferences[key] = AppJson.encodeToString(
                StoredTeamReview.serializer(), StoredTeamReview(digest, System.currentTimeMillis(), comparison),
            )
        }
    }

    suspend fun backupSnapshot(): String {
        val entries = data.data.first().asMap().mapNotNull { (key, value) ->
            val text = value as? String
            if (text != null && key.name.startsWith(PREFIX)) key.name.removePrefix(PREFIX) to decode(text) else null
        }
        return AppJson.encodeToString(SERIALIZER, entries.toMap())
    }

    suspend fun restoreSnapshot(raw: String) {
        require(raw.length <= 4_000_000)
        val entries = AppJson.decodeFromString(SERIALIZER, raw)
        require(entries.size <= LIMIT && entries.keys.all { it.length in 1..128 })
        data.edit { preferences ->
            preferences.asMap().keys.filter { it.name.startsWith(PREFIX) }.forEach { preferences.remove(it) }
            entries.forEach { (runId, review) ->
                preferences[key(runId)] = AppJson.encodeToString(StoredTeamReview.serializer(), review)
            }
        }
    }

    private companion object {
        const val PREFIX = "run:"
        const val LIMIT = 64
        val SERIALIZER = MapSerializer(String.serializer(), StoredTeamReview.serializer())
        fun key(runId: String) = stringPreferencesKey(PREFIX + runId)
        fun decode(raw: String) = AppJson.decodeFromString(StoredTeamReview.serializer(), raw)
    }
}
