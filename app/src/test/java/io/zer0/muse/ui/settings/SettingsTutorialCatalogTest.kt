package io.zer0.muse.ui.settings

import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsTutorialCatalogTest {
    @Test
    fun allTopicsHaveUniqueRouteIdsAndBelongToADirectoryChapter() {
        val topics = TutorialChapter.entries.flatMap { it.topics }
        assertEquals(TutorialTopic.entries.size, topics.size)
        assertEquals(TutorialTopic.entries.toSet(), topics.toSet())
        topics.forEach { topic ->
            assertEquals(topic, TutorialTopic.fromRoute(topic.name))
        }
        assertNull(TutorialTopic.fromRoute("missing"))
    }

    @Test
    fun searchMatchesWordsAcrossLocalizedChapterTitleBodyAndDestination() {
        val resources = mapOf(
            R.string.settings_tutorial_knowledge to "Cite documents",
            R.string.settings_tutorial_knowledge_body to "Check the excerpt",
            R.string.settings_tutorial_knowledge_privacy to "Sources and privacy",
            R.string.home_drawer_hub_knowledge to "Knowledge Base",
            R.string.settings_tutorial_model_body to "Use a custom endpoint",
            R.string.settings_tutorial_message_history_body to "Touch and hold the right edge of the message list",
            R.string.settings_tutorial_reactions to "Emoji reactions from assistants",
        )
        val index = tutorialSearchIndex { resources[it].orEmpty() }

        assertEquals(listOf(TutorialTopic.KNOWLEDGE), index.matchingTopics("  PRIVACY  cite\t excerpt knowledge  "))
        assertEquals(listOf(TutorialTopic.MODEL), index.matchingTopics("custom endpoint"))
        assertEquals(listOf(TutorialTopic.MESSAGE_HISTORY), index.matchingTopics("right edge"))
        assertEquals(listOf(TutorialTopic.REACTIONS), index.matchingTopics("emoji"))
        assertEquals(emptyList<TutorialTopic>(), index.matchingTopics("cite endpoint"))
        assertEquals(emptyList<TutorialTopic>(), index.matchingTopics("  "))
    }
}
