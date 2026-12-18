package io.zer0.muse.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryModelsTest {
    private val story = DiscoveryStory("id", "culture", "Ancient pottery", "", "https://example.org/pot", topic = "pottery")
    private val defaults = DiscoveryPrefs()

    @Test fun noBackgroundPermissionByDefaultAndBookmarksAreNotVotes() {
        assertFalse(defaults.automatic)
        assertFalse(defaults.commentary)
        val saved = defaults.save(story)
        assertTrue(saved.likes.isEmpty())
        assertEquals(defaults, saved.save(story))
        val liked = saved.like(story, 100)
        assertEquals(saved, liked.like(story, 101))
        assertEquals(604800100L, liked.reduce(story, 100).reduced[story.topic])
        assertEquals(saved, liked.reduce(story, 100).reduce(story, 101))
        assertEquals(liked, Json.decodeFromString(DiscoveryPrefs.serializer(), Json.encodeToString(DiscoveryPrefs.serializer(), liked)))
    }

    @Test fun blockedEditionIsFilteredImmediatelyAndSavedCopyIsRetained() {
        val current = defaults.save(story).publish(listOf(story), "2026-11-01", emptySet())
        val blocked = current.copy(blockedTopics = setOf(story.topic))
        assertFalse(blocked.visible(story, Ui107DailyInterestProfile()))
        assertEquals(listOf(story), blocked.saved)
        assertFalse(current.copy(sources = emptySet()).visible(story, Ui107DailyInterestProfile()))
        assertEquals(listOf(story.id), current.seen)
    }

    @Test fun historyBalancesBothKindsOfExplorationWhenAllPoolsAreAvailable() {
        val profile = Ui107DailyInterestProfile(topics = listOf(Ui107DailyInterestTopic("t", "music")))
        var prefs = defaults.like(story, 500)
        val reasons = mutableListOf<String>()
        repeat(5) { batch ->
            val pool = listOf("music", "pottery", "plants").flatMap { topic ->
                (0..4).map { index ->
                    val id = "$topic-$batch-$index"
                    story.copy(id = id, title = id, url = "https://example.org/$id", topic = topic)
                }
            }
            val picked = rankDiscovery(pool, prefs, profile, 500)
            prefs = prefs.publish(picked, "2026-11-01", emptySet())
            reasons.addAll(picked.map { it.reason })
        }
        assertEquals(mapOf("interest" to 14, "related" to 4, "explore" to 2), reasons.groupingBy { it }.eachCount())
    }
}
