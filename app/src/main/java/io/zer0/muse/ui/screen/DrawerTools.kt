package io.zer0.muse.ui.screen

import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.R
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.ui.common.icons.MuseIcons

internal fun favoritesDrawerTool(onOpenDrawerDestination: ((DrawerDestination) -> Unit)?): DrawerTool? =
    onOpenDrawerDestination?.let { open ->
        DrawerTool(
            group = R.string.paper_home_tools_work,
            title = R.string.settings_assistant_favorites,
            icon = MuseIcons.bookmark,
            onClick = { open(DrawerDestination.FAVORITES) },
        )
    }

internal fun drawerTools(
    activeCanvas: DrawerHomeCanvas,
    onSelectAgent: (() -> Unit)?,
    onSwitchAssistant: (() -> Unit)?,
    onSelectGroupChats: (() -> Unit)?,
    onOpenAssistants: () -> Unit,
    onOpenAgentInbox: (() -> Unit)?,
    onOpenCollaboration: ((String?) -> Unit)?,
    onOpenScheduledTasks: () -> Unit,
    onOpenKnowledgeBase: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenQuickNotes: () -> Unit,
    onOpenArtifactCenter: (() -> Unit)?,
    onOpenWorkspace: () -> Unit,
    onOpenMediaStudio: () -> Unit,
    onOpenQuickTranslate: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenPromptTemplateManager: () -> Unit,
    onOpenMiniPhone: () -> Unit,
    onOpenArchivedChats: () -> Unit,
    onOpenArchivedGroupChats: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenDrawerDestination: ((DrawerDestination) -> Unit)?,
): List<DrawerTool> = buildList {
    fun link(group: Int, title: Int, icon: ImageVector, open: (() -> Unit)?, selected: Boolean = false) {
        if (open != null) add(DrawerTool(group, title, icon, open, selected))
    }
    fun destination(group: Int, title: Int, icon: ImageVector, target: DrawerDestination) {
        onOpenDrawerDestination?.let { open -> link(group, title, icon, { open(target) }) }
    }
    val library = R.string.paper_home_tools_work
    link(library, R.string.home_drawer_hub_workspace, MuseIcons.folderOpen, onOpenWorkspace)
    link(library, R.string.home_drawer_hub_artifacts, MuseIcons.packageIcon, onOpenArtifactCenter)
    link(library, R.string.home_drawer_hub_knowledge, MuseIcons.book, onOpenKnowledgeBase)
    link(library, R.string.settings_screen_memory_notification, MuseIcons.memoryChip, onOpenMemory)
    favoritesDrawerTool(onOpenDrawerDestination)?.let { add(it) }
    val create = R.string.paper_home_tools_create
    link(create, R.string.media_studio_title, MuseIcons.photoLibrary, onOpenMediaStudio)
    link(create, R.string.home_drawer_hub_notes, MuseIcons.note, onOpenQuickNotes)
    link(create, R.string.home_drawer_hub_translate, MuseIcons.languages, onOpenQuickTranslate)
    val extensions = R.string.paper_home_tools_assistants
    link(extensions, R.string.settings_assistant_manage, MuseIcons.user, onOpenAssistants)
    link(extensions, R.string.native_drawer_inbox, MuseIcons.inbox, onOpenAgentInbox)
    link(extensions, R.string.home_drawer_hub_schedules, MuseIcons.calendarTime, onOpenScheduledTasks)
    link(extensions, R.string.connection_skills_title, MuseIcons.wand, onOpenSkills)
    destination(extensions, R.string.connection_center_title, MuseIcons.plug, DrawerDestination.EXTENSIONS)
    link(extensions, R.string.prompt_template_manager_title, MuseIcons.edit, onOpenPromptTemplateManager)
    destination(extensions, R.string.connector_page_title, MuseIcons.plug, DrawerDestination.CONNECTORS)
    link(extensions, R.string.home_drawer_mode_agent, MuseIcons.robot, onSelectAgent, activeCanvas == DrawerHomeCanvas.AGENT)
    link(extensions, R.string.chat_switch_assistant, MuseIcons.users, onSwitchAssistant)
    link(extensions, R.string.home_drawer_mode_groups, MuseIcons.messages, onSelectGroupChats, activeCanvas == DrawerHomeCanvas.GROUP_CHATS)
    link(extensions, R.string.settings_agent_collab_team, MuseIcons.users, onOpenCollaboration?.let { open -> { open(null) } })
    destination(extensions, R.string.settings_screen_tools, MuseIcons.stack, DrawerDestination.TOOLS)
    destination(extensions, R.string.connection_service_title, MuseIcons.computer, DrawerDestination.CONNECTION_SERVICE)
    destination(extensions, R.string.settings_assistant_resources_title, MuseIcons.bookOpen, DrawerDestination.ASSISTANT_RESOURCES)
    destination(extensions, R.string.desktop_pet_title, MuseIcons.heart, DrawerDestination.DESKTOP_PET)
    if (FeatureFlags.MINI_PHONE && FeatureFlags.MINI_PHONE_ENTRY) {
        link(extensions, R.string.home_miniphone_cd, MuseIcons.deviceMobile, onOpenMiniPhone)
    }
    val history = R.string.quick_notes_history
    link(history, R.string.home_drawer_hub_archived, MuseIcons.archive, onOpenArchivedChats)
    link(history, R.string.groupchat_archived_title, MuseIcons.archive, onOpenArchivedGroupChats)
    link(history, R.string.recently_deleted_title, MuseIcons.trash, onOpenRecentlyDeleted)
}
