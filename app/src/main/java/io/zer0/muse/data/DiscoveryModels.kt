package io.zer0.muse.data

import kotlinx.serialization.Serializable

@Serializable
internal data class DiscoveryStory(
    val id: String,
    val source: String,
    val title: String,
    val excerpt: String,
    val url: String,
    val published: String = "",
    val topic: String = "",
    val reason: String = "",
    val note: String = "",
)

@Serializable
internal data class DiscoveryVote(val topic: String, val at: Long, val source: String)

internal val discoveryChannels = listOf("culture", "history", "tech", "wiki")

@Serializable
internal data class DiscoveryPrefs(
    val exploration: Int = 30,
    val count: Int = 4,
    val likes: Map<String, DiscoveryVote> = emptyMap(),
    val reduced: Map<String, Long> = emptyMap(),
    val blockedTopics: Set<String> = emptySet(),
    val blockedSources: Set<String> = emptySet(),
    val seen: List<String> = emptyList(),
    val history: List<String> = emptyList(),
    val saved: List<DiscoveryStory> = emptyList(),
    val edition: List<DiscoveryStory> = emptyList(),
    val sources: Set<String> = discoveryChannels.toSet(),
    val day: String = "",
    val attempted: String = "",
    val edited: String = "",
    val automatic: Boolean = false,
    val commentary: Boolean = false,
    val wifiOnly: Boolean = true,
    val failures: Set<String> = emptySet(),
) {
    fun visible(story: DiscoveryStory, profile: Ui107DailyInterestProfile): Boolean =
        story.source in sources && story.source !in blockedSources && story.topic !in blockedTopics &&
            profile.match("${story.title} ${story.excerpt} ${story.topic}").none { it.blocked || it.id in profile.removedIds }

    fun like(story: DiscoveryStory, now: Long): DiscoveryPrefs {
        if (story.id in likes) return copy(likes = likes - story.id)
        val vote = DiscoveryVote(story.topic, now, story.source)
        return copy(
            likes = (likes + (story.id to vote)).entries.sortedByDescending { it.value.at }.take(500)
                .associate { it.key to it.value },
            reduced = reduced - story.topic,
        )
    }

    fun save(story: DiscoveryStory): DiscoveryPrefs = copy(
        saved = if (saved.any { it.id == story.id }) saved.filterNot { it.id == story.id } else listOf(story) + saved,
    )

    fun reduce(story: DiscoveryStory, now: Long): DiscoveryPrefs = if ((reduced[story.topic] ?: 0) > now) {
        copy(reduced = reduced - story.topic)
    } else {
        copy(
            reduced = reduced.filterValues { it > now } + (story.topic to (now + 7L * 86_400_000)),
            likes = likes - story.id,
        )
    }

    fun publish(stories: List<DiscoveryStory>, date: String, failed: Set<String>): DiscoveryPrefs = copy(
        edition = stories,
        day = date,
        attempted = date,
        failures = failed,
        seen = (seen + stories.map { it.id }).takeLast(100),
        history = (history + stories.map { it.reason }).takeLast(30),
    )
}
