package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons

internal enum class TutorialChapter(@StringRes val titleRes: Int, val icon: ImageVector) {
    START(R.string.settings_tutorial_start, MuseIcons.rocket),
    CHAT(R.string.settings_tutorial_chat, MuseIcons.chat),
    KNOWLEDGE_PRIVACY(R.string.settings_tutorial_knowledge_privacy, MuseIcons.bookOpen),
    FOLLOW_UP(R.string.settings_tutorial_follow_up, MuseIcons.inbox),
    SETTINGS(R.string.settings_tutorial_more_settings, MuseIcons.sliders),
    ;

    val topics: List<TutorialTopic> get() = TutorialTopic.entries.filter { it.chapter == this }

    companion object {
        val directory = entries.filterNot { it == START }
    }
}

internal enum class TutorialTopic(
    val chapter: TutorialChapter,
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
    val icon: ImageVector,
    vararg val destinations: TutorialDestination,
) {
    MODEL(
        TutorialChapter.START,
        R.string.settings_tutorial_model,
        R.string.settings_tutorial_model_body,
        MuseIcons.provider,
        TutorialDestination.MODELS,
    ),
    FIRST_CHAT(
        TutorialChapter.START,
        R.string.settings_tutorial_first_chat,
        R.string.settings_tutorial_first_chat_body,
        MuseIcons.chat,
        TutorialDestination.DEMO,
    ),
    ASSISTANTS(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_assistants,
        R.string.settings_tutorial_assistants_body,
        MuseIcons.users,
        TutorialDestination.ASSISTANTS,
    ),
    GROUP(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_group,
        R.string.settings_tutorial_group_body,
        MuseIcons.messages,
    ),
    ATTACHMENTS(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_attachments,
        R.string.settings_tutorial_attachments_body,
        MuseIcons.plus,
    ),
    MESSAGE(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_message,
        R.string.settings_tutorial_message_body,
        MuseIcons.edit,
    ),
    MESSAGE_HISTORY(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_message_history,
        R.string.settings_tutorial_message_history_body,
        MuseIcons.history,
    ),
    RETRY(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_retry,
        R.string.settings_tutorial_retry_body,
        MuseIcons.refresh,
    ),
    REACTIONS(
        TutorialChapter.CHAT,
        R.string.settings_tutorial_reactions,
        R.string.settings_tutorial_reactions_body,
        MuseIcons.heart,
    ),
    KNOWLEDGE(
        TutorialChapter.KNOWLEDGE_PRIVACY,
        R.string.settings_tutorial_knowledge,
        R.string.settings_tutorial_knowledge_body,
        MuseIcons.book,
        TutorialDestination.KNOWLEDGE,
    ),
    PRIVACY(
        TutorialChapter.KNOWLEDGE_PRIVACY,
        R.string.settings_tutorial_privacy,
        R.string.settings_tutorial_privacy_body,
        MuseIcons.shieldCheck,
        TutorialDestination.DEVICE_CONTEXT,
    ),
    BRIEFING(
        TutorialChapter.FOLLOW_UP,
        R.string.settings_tutorial_briefing,
        R.string.settings_tutorial_briefing_body,
        MuseIcons.fileText,
        TutorialDestination.BRIEFING,
    ),
    INBOX(
        TutorialChapter.FOLLOW_UP,
        R.string.settings_tutorial_inbox,
        R.string.settings_tutorial_inbox_body,
        MuseIcons.inbox,
        TutorialDestination.INBOX,
    ),
    SCHEDULES(
        TutorialChapter.FOLLOW_UP,
        R.string.settings_tutorial_schedules,
        R.string.settings_tutorial_schedules_body,
        MuseIcons.calendarTime,
        TutorialDestination.SCHEDULES,
    ),
    MODELS_AND_TOOLS(
        TutorialChapter.SETTINGS,
        R.string.settings_tutorial_model_tools,
        R.string.settings_tutorial_model_tools_body,
        MuseIcons.sliders,
        TutorialDestination.ROUTING,
        TutorialDestination.SEARCH,
        TutorialDestination.SPEECH,
        TutorialDestination.MEDIA,
    ),
    DATA(
        TutorialChapter.SETTINGS,
        R.string.settings_tutorial_data,
        R.string.settings_tutorial_data_body,
        MuseIcons.database,
        TutorialDestination.MEMORY,
        TutorialDestination.BACKUP,
        TutorialDestination.IMPORT,
    ),
    CONNECTIONS(
        TutorialChapter.SETTINGS,
        R.string.settings_tutorial_connections,
        R.string.settings_tutorial_connections_body,
        MuseIcons.plug,
        TutorialDestination.CHANNELS,
        TutorialDestination.CONNECTORS,
        TutorialDestination.PLUGINS,
        TutorialDestination.BROWSER,
    ),
    ;

    companion object {
        fun fromRoute(topicId: String): TutorialTopic? = entries.firstOrNull { it.name == topicId }
    }
}

internal enum class TutorialDestination(@StringRes val titleRes: Int) {
    DEMO(R.string.quick_task_try_sample),
    MODELS(R.string.settings_paper_providers),
    ROUTING(R.string.settings_task_routing_title),
    SEARCH(R.string.settings_screen_web_search),
    MEMORY(R.string.settings_screen_memory_notification),
    SPEECH(R.string.settings_screen_asr),
    KNOWLEDGE(R.string.home_drawer_hub_knowledge),
    MEDIA(R.string.media_studio_title),
    BACKUP(R.string.settings_nav_backup),
    IMPORT(R.string.settings_nav_import),
    CHANNELS(R.string.channel_page_title),
    CONNECTORS(R.string.settings_nav_connector),
    PLUGINS(R.string.muse_plugins_manage),
    BROWSER(R.string.settings_screen_browser),
    ASSISTANTS(R.string.settings_assistant_manage),
    DEVICE_CONTEXT(R.string.device_context_title),
    BRIEFING(R.string.daily_briefing_title),
    INBOX(R.string.native_drawer_inbox),
    SCHEDULES(R.string.schedule_title),
}

internal data class TutorialSearchEntry(val topic: TutorialTopic, val text: String)

internal fun tutorialSearchIndex(resolve: (Int) -> String): List<TutorialSearchEntry> = TutorialTopic.entries.map { topic ->
    val resourceIds = listOf(topic.titleRes, topic.bodyRes, topic.chapter.titleRes) +
        topic.destinations.map { it.titleRes }
    val aliases = when (topic) {
        TutorialTopic.DATA -> listOf(R.string.settings_screen_memory_notification, R.string.settings_screen_data_backup, R.string.settings_screen_data_import)
        TutorialTopic.CONNECTIONS -> listOf(R.string.connector_page_title, R.string.provider_plugins_title, R.string.settings_directory_network)
        TutorialTopic.MODEL -> listOf(R.string.common_provider)
        TutorialTopic.ASSISTANTS -> listOf(R.string.settings_screen_assistant)
        else -> emptyList()
    }
    TutorialSearchEntry(topic, (resourceIds + aliases).joinToString("\n", transform = resolve))
}

private val tutorialSearchWhitespace = Regex("\\s+")

internal fun List<TutorialSearchEntry>.matchingTopics(query: String): List<TutorialTopic> {
    if (query.isBlank()) return emptyList()
    val words = query.trim().split(tutorialSearchWhitespace)
    return filter { entry -> words.all { entry.text.contains(it, ignoreCase = true) } }.map { it.topic }
}
