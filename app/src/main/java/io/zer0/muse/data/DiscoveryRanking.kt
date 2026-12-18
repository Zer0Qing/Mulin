package io.zer0.muse.data

import io.zer0.common.Logger
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val DISCOVERY_REASON_INTEREST = "interest"
internal const val DISCOVERY_REASON_RELATED = "related"
internal const val DISCOVERY_REASON_EXPLORE = "explore"
internal const val DISCOVERY_REASON_FRESH = "fresh"

private const val DISCOVERY_MAX_EXPLORATION_PERCENT = 60
private const val DISCOVERY_HISTORY_WINDOW = 40
private const val TAG = "DiscoveryRanking"

private const val DAY_MILLIS = 24L * 60 * 60 * 1000
private const val LIKE_HALF_LIFE_MILLIS = 14 * DAY_MILLIS
private const val LIKE_MIN_WEIGHT = 0.2
private const val LIKE_SOURCE_AFFINITY = 1.05
private const val FRESH_HALF_LIFE_MILLIS = 3 * DAY_MILLIS
private const val FRESH_UNKNOWN = 0.35
private const val FUTURE_PUBLISH_TOLERANCE_MILLIS = DAY_MILLIS

private const val RELEVANCE_WEIGHT = 0.62
private const val FRESHNESS_WEIGHT = 0.28
private const val QUALITY_WEIGHT = 0.10

private const val REDUCED_PENALTY = 0.25
private const val TOPIC_REPEAT_PENALTY = 0.45
private const val SOURCE_REPEAT_PENALTY = 0.72

/**
 * Orders one discovery batch without touching storage or the network.
 *
 * Blocking ([DiscoveryPrefs.blockedTopics], [DiscoveryPrefs.blockedSources] and blocked profile
 * topics) always applies, even when [Ui107DailyInterestProfile.enabled] is false. Blocked entries
 * never appear in the result. [DiscoveryPrefs.seen] ids and duplicate titles/urls are dropped.
 * Personalization (interest/related) only runs while the profile is enabled; otherwise every pick
 * is fresh or explore, so a batch still has content without any followed topic.
 *
 * [DiscoveryPrefs.reduced] topics are kept out of the top of the batch: at most one reduced pick
 * per batch, scored down, until its timestamp is no longer in the future. Topics with
 * [Ui107DailyInterestProfile] `reducedUntil` in the future behave the same way.
 *
 * Exploration covers both related and unfamiliar stories. When all pools have enough
 * stories, two out of three exploration slots go to related topics. Carry rounding across editions.
 *
 * Returned stories carry `reason` set to one of interest/related/explore/fresh for localization.
 */
internal fun rankDiscovery(
    stories: List<DiscoveryStory>,
    prefs: DiscoveryPrefs,
    profile: Ui107DailyInterestProfile,
    now: Long,
): List<DiscoveryStory> {
    val count = prefs.count.coerceAtLeast(0)
    if (count == 0 || stories.isEmpty()) return emptyList()

    val seenIds = prefs.seen.mapTo(HashSet<String>()) { it.trim() }
    val blockedTopics = blockedTopicKeys(prefs, profile)
    val blockedSources = prefs.blockedSources.mapTo(HashSet<String>()) { normalizeInterest(it) }
    val reducedTopics = reducedTopicKeys(prefs, profile, now)
    val personalized = profile.enabled
    val followed = if (personalized) {
        profile.topics.filter { !it.blocked && it.id !in profile.removedIds }
    } else {
        emptyList()
    }
    val followedIds = followed.mapTo(HashSet<String>()) { it.id }
    val followedKeys = buildSet {
        followed.forEach { topic ->
            val idKey = normalizeInterest(topic.id)
            val nameKey = normalizeInterest(topic.name)
            if (idKey.isNotEmpty()) add(idKey)
            if (nameKey.isNotEmpty()) add(nameKey)
        }
    }

    val candidates = ArrayList<DiscoveryCandidate>()
    stories.forEachIndexed { index, story ->
        if (story.id.trim() in seenIds) return@forEachIndexed
        val titleKey = discoveryTitleKey(story.title)
        val urlKey = discoveryUrlKey(story.url)
        if (titleKey.isEmpty() && urlKey.isEmpty()) return@forEachIndexed

        val sourceKey = normalizeInterest(story.source)
        if (sourceKey.isNotEmpty() && sourceKey in blockedSources) return@forEachIndexed

        val rawText = story.title + "\n" + story.excerpt + "\n" + story.topic
        val topicKey = normalizeInterest(story.topic)
        val matched = profile.match(rawText)
        val blockedByTopic = (topicKey.isNotEmpty() && topicKey in blockedTopics) || matched.any { topic ->
            topic.blocked ||
                normalizeInterest(topic.id) in blockedTopics ||
                normalizeInterest(topic.name) in blockedTopics
        }
        if (blockedByTopic) return@forEachIndexed

        val interested = personalized && (
            matched.any { it.id in followedIds } ||
                (topicKey.isNotEmpty() && topicKey in followedKeys)
            )
        val likeWeight = if (personalized && !interested) {
            maxLikeWeight(prefs.likes, rawText, topicKey, sourceKey, blockedTopics, now)
        } else {
            0.0
        }
        val kind = when {
            interested -> DiscoveryKind.INTEREST
            likeWeight >= LIKE_MIN_WEIGHT -> DiscoveryKind.RELATED
            else -> DiscoveryKind.NONE
        }
        val reduced = (topicKey.isNotEmpty() && topicKey in reducedTopics) || matched.any { topic ->
            normalizeInterest(topic.id) in reducedTopics || normalizeInterest(topic.name) in reducedTopics
        }

        val publishedAt = parsePublishedMillis(story.published)
            ?.takeIf { it <= now + FUTURE_PUBLISH_TOLERANCE_MILLIS }
        val freshness = freshnessScore(publishedAt, now)
        val quality = qualityScore(story, publishedAt != null)
        val relevance = when (kind) {
            DiscoveryKind.INTEREST -> 1.0
            DiscoveryKind.RELATED -> likeWeight
            DiscoveryKind.NONE -> 0.0
        }
        candidates.add(
            DiscoveryCandidate(
                index = index,
                story = story,
                titleKey = titleKey,
                urlKey = urlKey,
                topicKey = topicKey,
                sourceKey = sourceKey,
                kind = kind,
                baseScore = relevance * RELEVANCE_WEIGHT + freshness * FRESHNESS_WEIGHT + quality * QUALITY_WEIGHT,
                reduced = reduced,
            )
        )
    }
    if (candidates.isEmpty()) return emptyList()

    val ranked = candidates.sortedWith(
        compareByDescending<DiscoveryCandidate> { it.baseScore }.thenBy { it.index }
    )
    val unique = ArrayList<DiscoveryCandidate>(ranked.size)
    val seenTitles = HashSet<String>()
    val seenUrls = HashSet<String>()
    for (candidate in ranked) {
        if (candidate.titleKey.isNotEmpty() && !seenTitles.add(candidate.titleKey)) continue
        if (candidate.urlKey.isNotEmpty() && !seenUrls.add(candidate.urlKey)) continue
        unique.add(candidate)
    }

    val discoveryPool = unique.filter { it.kind == DiscoveryKind.NONE }
    val exploration = prefs.exploration.coerceIn(0, DISCOVERY_MAX_EXPLORATION_PERCENT) / 100.0
    val history = prefs.history.filter { it.isNotBlank() }.takeLast(DISCOVERY_HISTORY_WINDOW)
    val deliveredExplore = history.count { it == DISCOVERY_REASON_EXPLORE }
    val deliveredRelated = history.count { it == DISCOVERY_REASON_RELATED }
    val target = exploration * (history.size + count)
    val exploreSlots = (target.roundToInt() - deliveredExplore - deliveredRelated).coerceIn(0, count)
    val relatedPool = unique.filter { it.kind == DiscoveryKind.RELATED }
    val familiar = unique.filter { it.kind == DiscoveryKind.INTEREST }
    val relatedSlots = ((target * 2 / 3).roundToInt() - deliveredRelated).coerceIn(0, exploreSlots)
    val selection = DiscoverySelection()
    val picks = ArrayList<DiscoveryCandidate>()
    val explorePicks = HashSet<Int>()
    repeat(exploreSlots) { slot ->
        val next = if (slot < relatedSlots) {
            selection.pick(relatedPool) ?: selection.pick(discoveryPool)
        } else {
            selection.pick(discoveryPool) ?: selection.pick(relatedPool)
        } ?: return@repeat
        picks.add(next)
        explorePicks.add(next.index)
        selection.accept(next)
    }
    while (picks.size < count) {
        val next = selection.pick(familiar) ?: selection.pick(unique) ?: break
        picks.add(next)
        selection.accept(next)
    }

    return picks
        .sortedWith(
            compareByDescending<DiscoveryCandidate> { it.orderScore() }
                .thenByDescending { it.kind.priority }
                .thenBy { it.index }
        )
        .map { candidate ->
            candidate.story.copy(reason = reasonOf(candidate, explorePicks))
        }
}

private enum class DiscoveryKind(val priority: Int) {
    NONE(0),
    RELATED(1),
    INTEREST(2),
}

private data class DiscoveryCandidate(
    val index: Int,
    val story: DiscoveryStory,
    val titleKey: String,
    val urlKey: String,
    val topicKey: String,
    val sourceKey: String,
    val kind: DiscoveryKind,
    val baseScore: Double,
    val reduced: Boolean,
) {
    fun orderScore(): Double = if (reduced) baseScore * REDUCED_PENALTY else baseScore
}

private class DiscoverySelection {
    private val picked = HashSet<Int>()
    private val topicCounts = HashMap<String, Int>()
    private val sourceCounts = HashMap<String, Int>()
    private var reducedPicked = false

    fun pick(pool: List<DiscoveryCandidate>): DiscoveryCandidate? {
        var best: DiscoveryCandidate? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (candidate in pool) {
            if (candidate.index in picked) continue
            if (candidate.reduced && reducedPicked) continue
            val score = adjustedScore(candidate)
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    fun accept(candidate: DiscoveryCandidate) {
        picked.add(candidate.index)
        if (candidate.topicKey.isNotEmpty()) {
            topicCounts[candidate.topicKey] = (topicCounts[candidate.topicKey] ?: 0) + 1
        }
        if (candidate.sourceKey.isNotEmpty()) {
            sourceCounts[candidate.sourceKey] = (sourceCounts[candidate.sourceKey] ?: 0) + 1
        }
        if (candidate.reduced) reducedPicked = true
    }

    private fun adjustedScore(candidate: DiscoveryCandidate): Double {
        var score = candidate.baseScore
        if (candidate.topicKey.isNotEmpty()) {
            val repeats = topicCounts[candidate.topicKey] ?: 0
            if (repeats > 0) score *= TOPIC_REPEAT_PENALTY.pow(repeats)
        }
        if (candidate.sourceKey.isNotEmpty()) {
            val repeats = sourceCounts[candidate.sourceKey] ?: 0
            if (repeats > 0) score *= SOURCE_REPEAT_PENALTY.pow(repeats)
        }
        if (candidate.reduced) score *= REDUCED_PENALTY
        return score
    }
}

private fun reasonOf(candidate: DiscoveryCandidate, explorePicks: Set<Int>): String = when (candidate.kind) {
    DiscoveryKind.INTEREST -> DISCOVERY_REASON_INTEREST
    DiscoveryKind.RELATED -> DISCOVERY_REASON_RELATED
    DiscoveryKind.NONE -> if (candidate.index in explorePicks) DISCOVERY_REASON_EXPLORE else DISCOVERY_REASON_FRESH
}

private fun blockedTopicKeys(prefs: DiscoveryPrefs, profile: Ui107DailyInterestProfile): Set<String> {
    val keys = prefs.blockedTopics.mapTo(HashSet<String>()) { normalizeInterest(it) }
    for (topic in profile.topics) {
        val idKey = normalizeInterest(topic.id)
        val nameKey = normalizeInterest(topic.name)
        if (topic.blocked || idKey in keys || (nameKey.isNotEmpty() && nameKey in keys)) {
            if (idKey.isNotEmpty()) keys.add(idKey)
            if (nameKey.isNotEmpty()) keys.add(nameKey)
        }
    }
    keys.remove("")
    return keys
}

private fun reducedTopicKeys(
    prefs: DiscoveryPrefs,
    profile: Ui107DailyInterestProfile,
    now: Long,
): Set<String> {
    val keys = HashSet<String>()
    prefs.reduced.forEach { (topic, until) -> if (until > now) keys.add(normalizeInterest(topic)) }
    val activePrefs = keys.toSet()
    for (topic in profile.topics) {
        val idKey = normalizeInterest(topic.id)
        val nameKey = normalizeInterest(topic.name)
        if (topic.reducedUntil > now || idKey in activePrefs || (nameKey.isNotEmpty() && nameKey in activePrefs)) {
            if (idKey.isNotEmpty()) keys.add(idKey)
            if (nameKey.isNotEmpty()) keys.add(nameKey)
        }
    }
    keys.remove("")
    return keys
}

private fun maxLikeWeight(
    likes: Map<String, DiscoveryVote>,
    rawText: String,
    topicKey: String,
    sourceKey: String,
    blockedTopics: Set<String>,
    now: Long,
): Double {
    if (likes.isEmpty()) return 0.0
    val text = normalizeInterest(rawText)
    var best = 0.0
    for ((key, vote) in likes) {
        val term = normalizeInterest(vote.topic.ifBlank { key })
        if (term.isEmpty() || term in blockedTopics) continue
        val hit = (topicKey.isNotEmpty() && topicKey == term) || containsDiscoveryTerm(text, term)
        if (!hit) continue
        val age = (now - vote.at).coerceAtLeast(0L)
        var weight = 0.5.pow(age.toDouble() / LIKE_HALF_LIFE_MILLIS)
        val voteSource = normalizeInterest(vote.source)
        if (voteSource.isNotEmpty() && sourceKey.isNotEmpty() && voteSource == sourceKey) {
            weight *= LIKE_SOURCE_AFFINITY
        }
        if (weight > best) best = weight.coerceAtMost(1.0)
    }
    return best
}

private fun containsDiscoveryTerm(text: String, term: String): Boolean {
    if (term.isEmpty()) return false
    if (term.any { Character.UnicodeScript.of(it.code) in discoveryUnsegmentedScripts }) return text.contains(term)
    var start = text.indexOf(term)
    while (start >= 0) {
        val end = start + term.length
        if (text.getOrNull(start - 1)?.isDiscoveryWordChar() != true &&
            text.getOrNull(end)?.isDiscoveryWordChar() != true
        ) {
            return true
        }
        start = text.indexOf(term, start + 1)
    }
    return false
}

private fun Char.isDiscoveryWordChar(): Boolean =
    isLetterOrDigit() && Character.UnicodeScript.of(code) !in discoveryUnsegmentedScripts

private val discoveryUnsegmentedScripts = setOf(
    Character.UnicodeScript.HAN,
    Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL,
)

private fun freshnessScore(publishedAt: Long?, now: Long): Double {
    if (publishedAt == null) return FRESH_UNKNOWN
    val age = (now - publishedAt).coerceAtLeast(0L)
    return 0.5.pow(age.toDouble() / FRESH_HALF_LIFE_MILLIS)
}

private fun qualityScore(story: DiscoveryStory, knownPublished: Boolean): Double {
    var score = 0.30
    val excerpt = story.excerpt.trim()
    if (excerpt.isNotEmpty()) {
        score += 0.25
        if (excerpt.length >= 24) score += 0.10
    }
    if (story.url.isNotBlank()) score += 0.20
    if (story.topic.isNotBlank()) score += 0.10
    if (knownPublished) score += 0.05
    return score.coerceAtMost(1.0)
}

private fun parsePublishedMillis(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val numeric = text.toLongOrNull()
    if (numeric != null) {
        if (numeric <= 0L) return null
        return if (numeric < 100_000_000_000L) numeric * 1000L else numeric
    }
    val attempts: List<() -> Long> = listOf(
        { Instant.parse(text).toEpochMilli() },
        { OffsetDateTime.parse(text).toInstant().toEpochMilli() },
        { LocalDateTime.parse(text.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli() },
        { LocalDate.parse(text.replace('/', '-')).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() },
    )
    for (attempt in attempts) {
        try {
            return attempt()
        } catch (e: DateTimeParseException) {
            // Stored timestamp does not match this layout; try the next accepted shape.
            Logger.d(TAG, "published timestamp did not match layout, trying next (${e.javaClass.simpleName})")
        }
    }
    return null
}

private fun discoveryTitleKey(title: String): String =
    collapseWhitespace(title).filter { it.isLetterOrDigit() }

private fun discoveryUrlKey(url: String): String {
    var key = url.trim().lowercase(Locale.ROOT)
    if (key.isEmpty()) return ""
    key = key.substringBefore('#').substringBefore('?')
    key = key.removePrefix("https://").removePrefix("http://")
    key = key.removePrefix("www.")
    return key.trimEnd('/')
}

private val whitespacePattern = Regex("\\s+")

private fun collapseWhitespace(text: String): String =
    normalizeInterest(text).replace(whitespacePattern, " ").trim()
