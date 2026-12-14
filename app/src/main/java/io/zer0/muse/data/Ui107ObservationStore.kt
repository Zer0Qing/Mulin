package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable
internal enum class Ui107ObservationVisibility { VISIBLE, NOT_VISIBLE, NOT_CHECKED }

@Serializable
internal data class Ui107ObservationReading(
    val timeMillis: Long,
    val search: Ui107ObservationVisibility,
    val profile: Ui107ObservationVisibility,
)

private val XPost = Regex(
    """(?i)https?://(?:www\.|mobile\.)?(?:x\.com|twitter\.com)/(?:[a-z0-9_]+/status|i/web/status)/[0-9]+(?![a-z0-9_])""",
)
private val XMention = Regex("""(?i)(?<![a-z0-9_])(?:x|twitter|推特)(?![a-z0-9_])""")
private val PostMention = Regex("""(?i)帖子|推文|投稿|게시물|\b(?:posts?|tweets?|publicaci[oó]n|postagem)\b|пост""")
private val SearchMention = Regex("""(?i)搜索|搜尋|検索|검색|\b(?:search|b[uú]squeda|busca|pesquisa)\b|поиск""")
private val ProfileMention = Regex("""(?i)主页|主頁|個人ページ|プロフィール|프로필|\b(?:profile|perfil|homepage)\b|профил""")

internal fun matchesUi107Observation(text: String): Boolean {
    if (XPost.replace(text, "").isSensitiveBriefingText()) return false
    val posts = XPost.findAll(text).map { it.value.substringAfterLast('/') }.distinct().take(2).toList()
    if (posts.size > 1) return false
    return SearchMention.containsMatchIn(text) && ProfileMention.containsMatchIn(text) &&
        (posts.isNotEmpty() || (XMention.containsMatchIn(text) && PostMention.containsMatchIn(text)))
}

internal fun DailyBriefingRecord.ui107ObservationKey(): String? {
    val origin = source ?: return null
    val assistant = assistantId ?: return null
    return briefingDigest(
        listOf(origin.spaceId, assistant, origin.sessionId, topicId.orEmpty(), origin.messageId, origin.contentDigest)
            .joinToString("\u0000"),
    )
}

internal class Ui107ObservationStore private constructor(context: Context) {
    private val store = PreferenceDataStoreFactory.create {
        File(context.noBackupFilesDir, "daily_observations.preferences_pb")
    }

    fun observe(key: String): Flow<Ui107ObservationReading?> = store.data.map { preferences ->
        preferences[stringPreferencesKey(key)]?.let(::decode)
    }

    suspend fun save(
        key: String,
        expected: Ui107ObservationReading?,
        search: Ui107ObservationVisibility,
        profile: Ui107ObservationVisibility,
        generation: Long,
        canWrite: suspend () -> Boolean,
    ): Boolean {
        val preference = stringPreferencesKey(key)
        var saved = false
        store.edit { preferences ->
            val current = preferences[preference]?.let(::decode)
            if (current != expected || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
                !canWrite() || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
            ) return@edit
            preferences[preference] = AppJson.encodeToString(
                Ui107ObservationReading.serializer(),
                Ui107ObservationReading(System.currentTimeMillis(), search, profile),
            )
            saved = true
        }
        return saved
    }

    private fun decode(encoded: String): Ui107ObservationReading =
        AppJson.decodeFromString(Ui107ObservationReading.serializer(), encoded)

    companion object {
        @Volatile private var instance: Ui107ObservationStore? = null

        fun get(context: Context): Ui107ObservationStore = instance ?: synchronized(this) {
            instance ?: Ui107ObservationStore(context.applicationContext).also { instance = it }
        }
    }
}
