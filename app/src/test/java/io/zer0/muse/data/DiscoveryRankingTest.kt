package io.zer0.muse.data

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryRankingTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun story(
        id: String,
        title: String = "Title $id",
        topic: String = "",
        source: String = "source-$id",
        url: String = "https://example.com/$id",
        excerpt: String = "Excerpt for $id with enough detail",
        published: String = "",
        reason: String = "",
    ) = DiscoveryStory(
        id = id,
        source = source,
        title = title,
        excerpt = excerpt,
        url = url,
        published = published,
        topic = topic,
        reason = reason,
    )

    private fun topic(
        id: String,
        name: String,
        vararg keywords: String,
        blocked: Boolean = false,
        reducedUntil: Long = 0L,
    ) = Ui107DailyInterestTopic(
        id = id,
        name = name,
        keywords = keywords.toList(),
        blocked = blocked,
        reducedUntil = reducedUntil,
    )

    private fun profile(
        vararg topics: Ui107DailyInterestTopic,
        enabled: Boolean = true,
    ) = Ui107DailyInterestProfile(enabled = enabled, topics = topics.toList())

    @Test
    fun blockedTopicsAndSourcesAlwaysWin() {
        val stories = listOf(
            story("a", topic = "数电实验"),
            story("b", source = "X"),
            story("c", topic = "数电实验", source = "X"),
            story("d", topic = "Android", source = "Blog"),
        )
        val prefs = DiscoveryPrefs(
            count = 10,
            blockedTopics = setOf("数电实验"),
            blockedSources = setOf("x"),
        )
        val result = rankDiscovery(stories, prefs, profile(enabled = false), now)
        assertEquals(listOf("d"), result.map { it.id })
    }

    @Test
    fun profileBlockedTopicStaysBlockedWhenPersonalizationIsOff() {
        val blocked = topic("t1", "数电实验", "74LS151", blocked = true)
        val stories = listOf(
            story("a", title = "74LS151 选路", topic = ""),
            story("b", title = "别的", topic = "数电实验"),
            story("c", title = "Android tips", topic = "Android"),
        )
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 10), profile(blocked, enabled = false), now)
        assertEquals(listOf("c"), result.map { it.id })
    }

    @Test
    fun followedTopicIsMarkedInterestAndRanksFirst() {
        val prefs = DiscoveryPrefs(count = 2, exploration = 0)
        val stories = listOf(
            story("plain", title = "日常", topic = "生活", published = now.toString()),
            story(
                "match",
                title = "选路笔记",
                topic = "数电实验",
                published = (now - 5 * day).toString(),
            ),
        )
        val result = rankDiscovery(stories, prefs, profile(topic("t1", "数电实验", "74LS151")), now)
        assertEquals("match", result.first().id)
        assertEquals(DISCOVERY_REASON_INTEREST, result.first().reason)
        assertEquals(DISCOVERY_REASON_FRESH, result[1].reason)
    }

    @Test
    fun keywordMatchAndTopicIdMatchBothCountAsInterest() {
        val p = profile(topic("t1", "数电实验", "74LS151"))
        val byKeyword = story("kw", title = "74LS151 实验", published = now.toString())
        val byId = story("id", title = "随便", topic = "T1", published = now.toString())
        val result = rankDiscovery(
            listOf(byKeyword, byId),
            DiscoveryPrefs(count = 2, exploration = 0),
            p,
            now,
        )
        assertEquals(setOf("kw", "id"), result.map { it.id }.toSet())
        assertTrue(result.all { it.reason == DISCOVERY_REASON_INTEREST })
    }

    @Test
    fun likesProduceRelatedAndDecayWithAge() {
        val stories = listOf(
            story("a", title = "Android 更新", topic = "Android", published = now.toString()),
            story("b", title = "Android 历史", topic = "Android", published = now.toString()),
        )
        val freshPrefs = DiscoveryPrefs(
            count = 2,
            exploration = 0,
            likes = mapOf("Android" to DiscoveryVote("Android", now, "source-a")),
        )
        val fresh = rankDiscovery(stories, freshPrefs, profile(), now)
        assertTrue(fresh.all { it.reason == DISCOVERY_REASON_RELATED })

        val stalePrefs = freshPrefs.copy(
            likes = mapOf("Android" to DiscoveryVote("Android", now - 90 * day, "source-a")),
        )
        val stale = rankDiscovery(stories, stalePrefs, profile(), now)
        assertTrue(stale.all { it.reason == DISCOVERY_REASON_FRESH })
    }

    @Test
    fun newerLikeOutranksDecayedLike() {
        val p = profile()
        val prefs = DiscoveryPrefs(
            count = 2,
            exploration = 0,
            likes = mapOf(
                "Android" to DiscoveryVote("Android", now - 14 * day, "source-android"),
                "Rust" to DiscoveryVote("Rust", now, "source-rust"),
            ),
        )
        val stories = listOf(
            story("android", title = "Android 周刊", topic = "Android", published = now.toString()),
            story("rust", title = "Rust 周刊", topic = "Rust", published = now.toString()),
        )
        val result = rankDiscovery(stories, prefs, p, now)
        assertEquals(listOf("rust", "android"), result.map { it.id })
        assertTrue(result.all { it.reason == DISCOVERY_REASON_RELATED })
    }

    @Test
    fun disabledPersonalizationDropsInterestAndRelated() {
        val p = profile(topic("t1", "数电实验", "chip"), enabled = false)
        val prefs = DiscoveryPrefs(
            count = 2,
            exploration = 0,
            likes = mapOf("Android" to DiscoveryVote("Android", now, "source-a")),
        )
        val stories = listOf(
            story("chip", title = "chip design", source = "source-a", published = now.toString()),
            story("android", title = "Android 更新", topic = "Android", published = now.toString()),
        )
        val result = rankDiscovery(stories, prefs, p, now)
        assertEquals(2, result.size)
        assertTrue(result.all { it.reason == DISCOVERY_REASON_FRESH || it.reason == DISCOVERY_REASON_EXPLORE })
    }

    @Test
    fun reducedTopicIsLimitedUntilExpiry() {
        val p = profile(topic("t1", "数电实验"))
        val stories = listOf(
            story("r1", title = "数电实验 一", topic = "数电实验", published = now.toString()),
            story("r2", title = "数电实验 二", topic = "数电实验", published = now.toString()),
            story("n1", title = "其他 一", topic = "其他一", published = now.toString()),
            story("n2", title = "其他 二", topic = "其他二", published = now.toString()),
            story("n3", title = "其他 三", topic = "其他三", published = now.toString()),
        )
        val active = rankDiscovery(
            stories,
            DiscoveryPrefs(count = 4, exploration = 0, reduced = mapOf("数电实验" to now + day)),
            p,
            now,
        )
        assertEquals(4, active.size)
        assertEquals(1, active.count { it.topic == "数电实验" })
        assertEquals("数电实验", active.last().topic)

        val expired = rankDiscovery(
            stories,
            DiscoveryPrefs(count = 4, exploration = 0, reduced = mapOf("数电实验" to now - 1)),
            p,
            now,
        )
        assertEquals(4, expired.size)
        assertEquals(2, expired.count { it.topic == "数电实验" })
        assertTrue(expired.take(2).all { it.reason == DISCOVERY_REASON_INTEREST })
    }

    @Test
    fun profileReducedUntilAlsoLimitsTopic() {
        val p = profile(topic("t1", "数电实验", reducedUntil = now + day))
        val stories = listOf(
            story("r1", title = "数电实验 一", topic = "数电实验", published = now.toString()),
            story("r2", title = "数电实验 二", topic = "数电实验", published = now.toString()),
            story("n1", title = "其他 一", topic = "其他一", published = now.toString()),
            story("n2", title = "其他 二", topic = "其他二", published = now.toString()),
            story("n3", title = "其他 三", topic = "其他三", published = now.toString()),
        )
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 4, exploration = 0), p, now)
        assertEquals(1, result.count { it.topic == "数电实验" })
        assertEquals("数电实验", result.last().topic)
    }

    @Test
    fun dedupByTitleAndUrlKeepsBestCandidate() {
        val stories = listOf(
            story("a", title = "Digital Logic", url = "https://example.com/a?utm=1", published = now.toString()),
            story("b", title = " digital  logic ", url = "https://example.com/b", published = now.toString()),
            story("c", title = "Other", url = "http://www.example.com/a/", published = now.toString()),
            story("d", title = "Another", url = "https://example.com/d", published = now.toString()),
        )
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 10, exploration = 0), profile(), now)
        assertEquals(listOf("a", "d"), result.map { it.id })

        val qualityStories = listOf(
            story("low", title = "Same Title", excerpt = "", url = "https://example.com/low"),
            story(
                "high",
                title = "same title",
                excerpt = "A much longer excerpt that passes twenty four characters",
                url = "https://example.com/high",
            ),
        )
        val quality = rankDiscovery(qualityStories, DiscoveryPrefs(count = 10, exploration = 0), profile(), now)
        assertEquals(listOf("high"), quality.map { it.id })
    }

    @Test
    fun seenIdsAreExcluded() {
        val stories = (1..5).map { story("s$it", topic = "topic-$it", published = now.toString()) }
        val result = rankDiscovery(
            stories,
            DiscoveryPrefs(count = 10, exploration = 0, seen = listOf("s1", "s3", "unknown")),
            profile(),
            now,
        )
        assertEquals(listOf("s2", "s4", "s5"), result.map { it.id })
    }

    @Test
    fun emptyOrFullyBlockedInputsReturnNothing() {
        assertTrue(rankDiscovery(emptyList(), DiscoveryPrefs(), profile(), now).isEmpty())
        val stories = listOf(story("a", topic = "数电实验"))
        val prefs = DiscoveryPrefs(count = 0, blockedTopics = emptySet())
        assertTrue(rankDiscovery(stories, prefs, profile(), now).isEmpty())
        val blocked = DiscoveryPrefs(count = 4, blockedTopics = setOf("数电实验"))
        assertTrue(rankDiscovery(stories, blocked, profile(), now).isEmpty())
    }

    @Test
    fun moreSlotsThanCandidatesReturnsAllAvailable() {
        val stories = listOf(
            story("a", topic = "topic-a", published = now.toString()),
            story("b", topic = "topic-b", published = now.toString()),
        )
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 6, exploration = 0), profile(), now)
        assertEquals(2, result.size)
        assertTrue(result.all { it.reason == DISCOVERY_REASON_FRESH })
    }

    @Test
    fun noInterestProfileStillGetsABalancedBatch() {
        val stories = (1..6).map {
            story("s$it", title = "Title $it", topic = "topic-$it", published = now.toString())
        }
        val result = rankDiscovery(
            stories,
            DiscoveryPrefs(count = 4, exploration = 30),
            Ui107DailyInterestProfile(),
            now,
        )
        assertEquals(4, result.size)
        assertEquals(1, result.count { it.reason == DISCOVERY_REASON_EXPLORE })
        assertEquals(3, result.count { it.reason == DISCOVERY_REASON_FRESH })
    }

    @Test
    fun explorationZeroNeverEmitsExploreReason() {
        val stories = (1..8).map {
            story("s$it", title = "Title $it", topic = "topic-$it", published = now.toString())
        }
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 4, exploration = 0), profile(), now)
        assertEquals(4, result.size)
        assertTrue(result.all { it.reason == DISCOVERY_REASON_FRESH })
    }

    @Test
    fun explorationIsClampedToSixtyPercent() {
        val stories = (1..8).map {
            story("s$it", title = "Title $it", topic = "topic-$it", published = now.toString())
        }
        val atSixty = rankDiscovery(stories, DiscoveryPrefs(count = 4, exploration = 60), profile(), now)
        val atNinety = rankDiscovery(stories, DiscoveryPrefs(count = 4, exploration = 90), profile(), now)
        assertEquals(List(4) { i -> atSixty[i].reason }, List(4) { i -> atNinety[i].reason })
        assertEquals(2, atSixty.count { it.reason == DISCOVERY_REASON_EXPLORE })

        val negative = rankDiscovery(stories, DiscoveryPrefs(count = 4, exploration = -10), profile(), now)
        assertTrue(negative.all { it.reason == DISCOVERY_REASON_FRESH })
    }

    @Test
    fun exploreShareBalancesAcrossBatchesUsingHistory() {
        val p = profile(topic("t1", "数电实验"))
        val relevant = (1..8).map {
            story(
                "r$it",
                title = "数电实验 $it",
                topic = "topic-r$it",
                source = "source-r$it",
                url = "https://example.com/r$it",
                published = now.toString(),
            )
        }
        val discovery = (1..8).map {
            story(
                "d$it",
                title = "其他 $it",
                topic = "topic-d$it",
                source = "source-b$it",
                url = "https://example.com/d$it",
                published = now.toString(),
            )
        }
        val stories = relevant + discovery

        var history = emptyList<String>()
        val perBatch = ArrayList<Int>()
        repeat(8) {
            val result = rankDiscovery(
                stories,
                DiscoveryPrefs(count = 4, exploration = 30, history = history),
                p,
                now,
            )
            assertEquals(4, result.size)
            val reasons = result.map { it.reason }
            val explore = reasons.count { it == DISCOVERY_REASON_EXPLORE }
            perBatch.add(explore)
            history = (history + reasons).takeLast(40)
        }
        val total = perBatch.sum()
        assertTrue(total > 0)
        assertTrue(
            "expected cumulative explore share near 30%, got $perBatch",
            abs(total / (8.0 * 4) - 0.30) <= 0.06,
        )
    }

    @Test
    fun historyReasonsOtherThanExploreDoNotConsumeQuota() {
        val p = profile(topic("t1", "数电实验"))
        val stories = (1..4).map {
            story("r$it", title = "数电实验 $it", topic = "topic-r$it", published = now.toString())
        } + (1..4).map {
            story("d$it", title = "其他 $it", topic = "topic-d$it", published = now.toString())
        }
        val result = rankDiscovery(
            stories,
            DiscoveryPrefs(
                count = 4,
                exploration = 30,
                history = listOf("fresh", "fresh", "fresh", "fresh"),
            ),
            p,
            now,
        )
        assertEquals(2, result.count { it.reason == DISCOVERY_REASON_INTEREST })
        assertEquals(2, result.count { it.reason == DISCOVERY_REASON_EXPLORE })
    }

    @Test
    fun selectionSpreadsAcrossSourcesAndTopics() {
        val stories = listOf(
            story("a1", source = "src-a", topic = "ta1", published = now.toString()),
            story("a2", source = "src-a", topic = "ta2", published = now.toString()),
            story("a3", source = "src-a", topic = "ta3", published = now.toString()),
            story("b1", source = "src-b", topic = "tb1", published = now.toString()),
            story("c1", source = "src-c", topic = "tc1", published = now.toString()),
            story("d1", source = "src-d", topic = "td1", published = now.toString()),
        )
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 3, exploration = 0), profile(), now)
        assertEquals(3, result.size)
        assertEquals(setOf("src-a", "src-b", "src-c"), result.map { it.source }.toSet())
        assertEquals(3, result.map { it.topic }.toSet().size)
    }

    @Test
    fun resultIsDeterministicAndPreservesStoryFields() {
        val stories = (1..6).map {
            story(
                "s$it",
                title = "Title $it",
                topic = "topic-$it",
                published = (now - it * day).toString(),
                reason = "stale-reason",
            )
        }
        val prefs = DiscoveryPrefs(count = 4, exploration = 30)
        val first = rankDiscovery(stories, prefs, profile(), now)
        val second = rankDiscovery(stories, prefs, profile(), now)
        assertEquals(first, second)
        val allowed = setOf(
            DISCOVERY_REASON_INTEREST,
            DISCOVERY_REASON_RELATED,
            DISCOVERY_REASON_EXPLORE,
            DISCOVERY_REASON_FRESH,
        )
        assertTrue(first.all { it.reason in allowed })
        assertTrue(stories.all { it.reason == "stale-reason" })
        val original = stories.associateBy { it.id }
        first.forEach { picked ->
            val source = original.getValue(picked.id)
            assertEquals(source.copy(reason = picked.reason), picked)
            assertFalse(picked.reason == "stale-reason")
        }
    }

    @Test
    fun publishedLayoutsAreAccepted() {
        val stories = listOf(
            story("iso", topic = "t1", published = "2026-12-17T10:00:00Z"),
            story("date", topic = "t2", published = "2026-12-17"),
            story("space", topic = "t3", published = "2026-12-17 10:00:00"),
            story("garbage", topic = "t4", published = "not-a-date"),
        )
        val at = 1_800_000_000_000L
        val result = rankDiscovery(stories, DiscoveryPrefs(count = 10, exploration = 0), profile(), at)
        assertEquals(4, result.size)
        assertEquals(setOf("iso", "date", "space", "garbage"), result.map { it.id }.toSet())
    }
}
