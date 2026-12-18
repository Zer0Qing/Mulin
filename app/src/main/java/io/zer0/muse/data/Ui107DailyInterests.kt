package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val INFERRED_PREFIX = "inferred:"
private const val REDUCTION_MS = 7L * 24 * 60 * 60 * 1000
internal const val DAILY_INTEREST_NAME_LIMIT = 80
internal const val DAILY_INTEREST_KEYWORDS_LIMIT = 240

@Serializable
internal data class Ui107DailyInterestTopic(
    val id: String,
    val name: String,
    val keywords: List<String> = emptyList(),
    val blocked: Boolean = false,
    val reducedUntil: Long = 0,
    val webGrant: String? = null,
)

@Serializable
internal data class Ui107DailyInterestProfile(
    val enabled: Boolean = true,
    val topics: List<Ui107DailyInterestTopic> = emptyList(),
    val removedIds: Set<String> = emptySet(),
) {
    fun topic(id: String): Ui107DailyInterestTopic? = topics.firstOrNull { it.id == id }

    fun allows(id: String): Boolean {
        if (!enabled || id in removedIds) return false
        return topic(id)?.let { !it.blocked } ?: id.startsWith(INFERRED_PREFIX)
    }

    fun match(text: String): List<Ui107DailyInterestTopic> {
        val normalized = normalizeInterest(text)
        return topics.filter { topic -> (topic.keywords + topic.name).any { normalized.containsInterest(it) } }
    }
}

@Serializable
internal data class Ui107DailyInterestScope(val spaceId: String, val assistantId: String)

@Serializable
internal data class Ui107DailyInterestBookmark(
    val spaceId: String,
    val assistantId: String?,
    val entryId: String,
    val sourceVersion: List<String>,
)

@Serializable
internal data class Ui107DailyInterestState(
    private val profiles: List<Profile> = emptyList(),
    private val bookmarks: Set<Ui107DailyInterestBookmark> = emptySet(),
    val ready: Boolean = true,
    val failed: Boolean = false,
) {
    @Serializable
    internal data class Profile(val scope: Ui107DailyInterestScope, val value: Ui107DailyInterestProfile)

    fun profile(spaceId: String, assistantId: String): Ui107DailyInterestProfile =
        profiles.firstOrNull { it.scope.spaceId == spaceId && it.scope.assistantId == assistantId }?.value
            ?: Ui107DailyInterestProfile(enabled = ready && !failed)

    fun isSaved(spaceId: String, entry: DailyBriefingRecord): Boolean = bookmark(spaceId, entry) in bookmarks

    internal fun setSaved(spaceId: String, entry: DailyBriefingRecord, saved: Boolean): Ui107DailyInterestState {
        val key = bookmark(spaceId, entry)
        val remaining = bookmarks.filterNotTo(mutableSetOf()) {
            it.spaceId == key.spaceId && it.assistantId == key.assistantId && it.entryId == key.entryId
        }
        if (saved) remaining.add(key)
        return copy(bookmarks = remaining)
    }

    internal fun update(
        scope: Ui107DailyInterestScope,
        transform: (Ui107DailyInterestProfile) -> Ui107DailyInterestProfile,
    ): Ui107DailyInterestState {
        val current = profile(scope.spaceId, scope.assistantId)
        val next = transform(current)
        if (next == current) return this
        return copy(profiles = profiles.filterNot { it.scope == scope } + Profile(scope, next))
    }
}

internal class Ui107DailyInterests private constructor(context: Context) {
    private val store = PreferenceDataStoreFactory.create {
        context.preferencesDataStoreFile("daily_interests")
    }
    private val key = stringPreferencesKey("interest_state")
    private val codec = Json { ignoreUnknownKeys = true }

    val state: StateFlow<Ui107DailyInterestState> = store.data
        .map { decode(it[key]) }
        .catch {
            Logger.w("DailyInterests", "Could not load interest preferences")
            emit(Ui107DailyInterestState(failed = true))
        }
        .stateIn(
            CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler),
            SharingStarted.Eagerly,
            Ui107DailyInterestState(ready = false),
        )

    suspend fun snapshot(): Ui107DailyInterestState = decode(store.data.first()[key])

    suspend fun setEnabled(scope: Ui107DailyInterestScope, enabled: Boolean) = change(scope) { profile ->
        profile.copy(enabled = enabled, topics = profile.topics.map { topic ->
            if (enabled) topic else topic.copy(webGrant = null)
        })
    }

    suspend fun saveTopic(scope: Ui107DailyInterestScope, id: String?, name: String, keywords: String) {
        val label = name.trim()
        require(label.isNotEmpty() && label.length <= DAILY_INTEREST_NAME_LIMIT)
        val terms = interestKeywords(keywords)
        change(scope) { profile ->
            val old = id?.let(profile::topic)
            if (id != null && (old == null || id in profile.removedIds)) return@change profile
            require(profile.topics.none { it.id != id && normalizeInterest(it.name) == normalizeInterest(label) })
            val next = old?.copy(
                name = label,
                keywords = terms,
                webGrant = old.webGrant.takeIf { old.name == label && old.keywords == terms },
            ) ?: Ui107DailyInterestTopic(UUID.randomUUID().toString(), label, terms)
            profile.withTopic(next)
        }
    }

    suspend fun setReduced(scope: Ui107DailyInterestScope, id: String, reduced: Boolean, now: Long) =
        updateTopic(scope, id, inferredAllowed = reduced) { topic ->
            val until = when {
                !reduced -> 0
                topic.reducedUntil > now -> topic.reducedUntil
                else -> now + REDUCTION_MS
            }
            topic.copy(reducedUntil = until)
        }

    suspend fun setBlocked(scope: Ui107DailyInterestScope, id: String, blocked: Boolean) =
        updateTopic(scope, id, inferredAllowed = blocked) { topic ->
            topic.copy(blocked = blocked, webGrant = topic.webGrant.takeUnless { blocked })
        }

    suspend fun setWebAccess(
        scope: Ui107DailyInterestScope,
        expected: Ui107DailyInterestTopic,
        permitted: Boolean,
    ) = change(scope) { profile ->
        val current = profile.topic(expected.id)
        when {
            current == null -> profile
            !permitted -> profile.withTopic(current.copy(webGrant = null))
            current != expected -> error("Interest changed before confirmation")
            profile.enabled && !current.blocked && current.keywords.isNotEmpty() ->
                profile.withTopic(current.copy(webGrant = current.webGrant ?: UUID.randomUUID().toString()))
            else -> error("Interest is unavailable for public lookup")
        }
    }

    suspend fun remove(scope: Ui107DailyInterestScope, id: String) = change(scope) { profile ->
        val topic = profile.topic(id) ?: return@change profile
        profile.copy(topics = profile.topics - topic, removedIds = profile.removedIds + id)
    }

    suspend fun setSaved(spaceId: String, entry: DailyBriefingRecord, saved: Boolean) {
        require(entry.isInSpace(spaceId))
        edit { it.setSaved(spaceId, entry, saved) }
    }

    private fun decode(raw: String?): Ui107DailyInterestState {
        if (raw == null) return Ui107DailyInterestState()
        return try {
            codec.decodeFromString<Ui107DailyInterestState>(raw)
        } catch (error: SerializationException) {
            // Decoder diagnostics can contain the private keyword text.
            throw IOException("Could not decode interest preferences")
        }
    }

    private suspend fun updateTopic(
        scope: Ui107DailyInterestScope,
        id: String,
        inferredAllowed: Boolean,
        transform: (Ui107DailyInterestTopic) -> Ui107DailyInterestTopic,
    ) = change(scope) { profile ->
        if (id in profile.removedIds) return@change profile
        val topic = profile.topic(id) ?: Ui107DailyInterestTopic(id, "").takeIf {
            inferredAllowed && id.startsWith(INFERRED_PREFIX)
        } ?: return@change profile
        val next = transform(topic)
        if (next.name.isEmpty() && !next.blocked && next.reducedUntil == 0L) {
            profile.copy(topics = profile.topics - topic)
        } else {
            profile.withTopic(next)
        }
    }

    private suspend fun change(
        scope: Ui107DailyInterestScope,
        transform: (Ui107DailyInterestProfile) -> Ui107DailyInterestProfile,
    ) = edit { it.update(scope, transform) }

    private suspend fun edit(transform: (Ui107DailyInterestState) -> Ui107DailyInterestState) {
        store.edit { preferences ->
            val current = decode(preferences[key])
            val updated = transform(current)
            if (current != updated) preferences[key] = codec.encodeToString(Ui107DailyInterestState.serializer(), updated)
        }
    }

    companion object {
        @Volatile private var instance: Ui107DailyInterests? = null

        fun get(context: Context): Ui107DailyInterests = instance ?: synchronized(this) {
            instance ?: Ui107DailyInterests(context.applicationContext).also { instance = it }
        }
    }
}

private fun Ui107DailyInterestProfile.withTopic(topic: Ui107DailyInterestTopic): Ui107DailyInterestProfile =
    copy(topics = if (topics.any { it.id == topic.id }) {
        topics.map { if (it.id == topic.id) topic else it }
    } else {
        topics + topic
    })

private fun bookmark(spaceId: String, entry: DailyBriefingRecord): Ui107DailyInterestBookmark {
    val version = buildList {
        entry.source?.let { add(it.contentDigest) }
        entry.image?.let { add(it.digest) }
        entry.article?.localEvidence?.let { add(it.digest) }
        entry.article?.supportingSources.orEmpty().forEach { add(it.contentDigest) }
    }
    return Ui107DailyInterestBookmark(spaceId, entry.assistantId, entry.id, version)
}

internal fun interestKeywords(text: String): List<String> {
    require(text.length <= DAILY_INTEREST_KEYWORDS_LIMIT)
    return text.split(',', '，', '、', '\n').map(String::trim).filter(String::isNotEmpty)
        .distinctBy(::normalizeInterest)
}

internal fun normalizeInterest(text: String): String =
    Normalizer.normalize(text.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

private fun String.containsInterest(term: String): Boolean {
    val word = normalizeInterest(term).takeIf(String::isNotEmpty) ?: return false
    if (word.any { Character.UnicodeScript.of(it.code) in unsegmentedScripts }) return contains(word)
    var start = indexOf(word)
    while (start >= 0) {
        val end = start + word.length
        if (getOrNull(start - 1)?.isInterestWordChar() != true && getOrNull(end)?.isInterestWordChar() != true) {
            return true
        }
        start = indexOf(word, start + 1)
    }
    return false
}

private fun Char.isInterestWordChar(): Boolean =
    isLetterOrDigit() && Character.UnicodeScript.of(code) !in unsegmentedScripts

private val unsegmentedScripts = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL,
)
