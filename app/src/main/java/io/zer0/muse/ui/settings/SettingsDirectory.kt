package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsDirectoryGroupRoute

internal enum class AppearanceSection(@StringRes val titleRes: Int, val icon: ImageVector) {
    STARTUP(R.string.settings_directory_startup, MuseIcons.deviceMobile),
    DISPLAY(R.string.settings_directory_display, MuseIcons.palette),
    MATERIALS(R.string.settings_theme_liquid_glass, MuseIcons.sparkle),
    TEXT(R.string.settings_directory_text, MuseIcons.edit),
    LANGUAGE(R.string.settings_theme_language, MuseIcons.globe),
    CHAT_STYLE(R.string.settings_directory_chat_style, MuseIcons.chat),
    LAUNCHER(R.string.settings_launcher_icon_title, MuseIcons.square),
}

/** Both pages share the original CONNECTION catalog and its stable entry ids. */
internal enum class SettingsNetworkGroup(@StringRes val titleRes: Int, val icon: ImageVector) {
    BROWSER_PROXY(R.string.settings_nav_browser_proxy, MuseIcons.globe),
    APP_CONNECTIONS(R.string.settings_nav_connections, MuseIcons.router),
}

internal sealed interface SettingsDirectoryRow {
    data class Entry(val id: SettingsEntryId) : SettingsDirectoryRow
    data class Group(val kind: SettingsGroupKind, val network: SettingsNetworkGroup? = null) : SettingsDirectoryRow {
        val routeName: String get() = network?.name ?: kind.name
        val titleRes: Int get() = network?.titleRes ?: SettingsDirectory.title(kind)
        val icon: ImageVector get() = network?.icon ?: SettingsCatalog.group(kind).icon
    }
    data class Page(@StringRes val titleRes: Int, val icon: ImageVector, val action: SettingsEntryAction.Navigate) : SettingsDirectoryRow
}

internal data class SettingsDirectorySection(
    @StringRes val titleRes: Int,
    val rows: List<SettingsDirectoryRow>,
)

internal object SettingsDirectory {
    val home = listOf(
        section(
            R.string.settings_directory_app,
            page(AppearanceSection.STARTUP),
            entry(SettingsEntryId.APPEARANCE),
            page(AppearanceSection.LANGUAGE),
        ),
        section(
            R.string.settings_directory_agent,
            entry(SettingsEntryId.CHAT),
            entry(SettingsEntryId.ASSISTANTS),
            entry(SettingsEntryId.AGENT),
            entry(SettingsEntryId.PROACTIVE),
            group(SettingsGroupKind.MEMORY),
        ),
        section(
            R.string.settings_directory_models,
            entry(SettingsEntryId.PROVIDER),
            entry(SettingsEntryId.TASK_ROUTING),
            group(SettingsGroupKind.MEDIA),
        ),
        section(
            R.string.settings_directory_integrations,
            entry(SettingsEntryId.WEB_SEARCH),
            network(SettingsNetworkGroup.BROWSER_PROXY),
            entry(SettingsEntryId.CHANNEL),
            network(SettingsNetworkGroup.APP_CONNECTIONS),
        ),
        section(
            R.string.settings_nav_tools_automation,
            group(SettingsGroupKind.TOOLS),
            group(SettingsGroupKind.AUTOMATION),
            entry(SettingsEntryId.RUNTIME),
        ),
        section(
            R.string.settings_directory_data,
            entry(SettingsEntryId.BACKUP),
            group(SettingsGroupKind.DATA_STORAGE),
            group(SettingsGroupKind.PRIVACY_SECURITY),
            entry(SettingsEntryId.STATS),
        ),
        section(
            R.string.settings_directory_support,
            entry(SettingsEntryId.ABOUT),
            entry(SettingsEntryId.TUTORIAL),
            group(SettingsGroupKind.DEVELOPER),
        ),
    )

    @StringRes
    fun homeSection(row: SettingsDirectoryRow): Int? =
        home.firstOrNull { row in it.rows }?.titleRes

    @StringRes
    fun homeSectionForAction(action: SettingsEntryAction.Navigate): Int? = home.firstOrNull { section ->
        section.rows.any { row ->
            when (row) {
                is SettingsDirectoryRow.Entry -> SettingsCatalog.entry(row.id).action == action
                is SettingsDirectoryRow.Group -> route(row) == action.route
                is SettingsDirectoryRow.Page -> row.action == action
            }
        }
    }?.titleRes

    private val branches = mapOf(
        group(SettingsGroupKind.PRIVACY_SECURITY) to listOf(
            branch(R.string.settings_nav_sent, SettingsEntryId.DEVICE_CONTEXT, SettingsEntryId.PII_GUARD),
            branch(R.string.common_share, SettingsEntryId.SHARE),
            branch(
                R.string.settings_nav_access,
                SettingsEntryId.PERMISSION_WIZARD, SettingsEntryId.TOOL_APPROVAL, SettingsEntryId.AUDIT_LOG,
            ),
        ),
        group(SettingsGroupKind.ASSISTANTS) to listOf(
            branch(null, SettingsEntryId.AGENT, SettingsEntryId.AGENT_DIRECTIVES, SettingsEntryId.ASSISTANT_RESOURCES, SettingsEntryId.MINIPHONE),
        ),
        group(SettingsGroupKind.MEMORY) to listOf(
            branch(
                R.string.memory_screen_title,
                SettingsEntryId.MEMORY, SettingsEntryId.MEMORY_CONFIG, SettingsEntryId.PREFERENCES, SettingsEntryId.SESSION_TERMS,
            ),
            branch(R.string.knowledge_title, SettingsEntryId.KNOWLEDGE_MANAGE, SettingsEntryId.RAG),
        ),
        group(SettingsGroupKind.MEDIA) to listOf(
            branch(R.string.resource_model_filter_speech, SettingsEntryId.TTS, SettingsEntryId.ASR, SettingsEntryId.VOICE_CLONING),
            branch(R.string.settings_nav_images_video, SettingsEntryId.VISION, SettingsEntryId.IMAGE_VIDEO_GEN),
        ),
        // Existing saved links still reach all four entries and can focus any one of them.
        group(SettingsGroupKind.CONNECTION) to listOf(
            branch(null, SettingsEntryId.CONNECTOR, SettingsEntryId.BROWSER, SettingsEntryId.CONNECTION_SERVICE, SettingsEntryId.PROXY),
        ),
        network(SettingsNetworkGroup.BROWSER_PROXY) to listOf(
            branch(null, SettingsEntryId.BROWSER, SettingsEntryId.PROXY),
        ),
        network(SettingsNetworkGroup.APP_CONNECTIONS) to listOf(
            branch(null, SettingsEntryId.CONNECTOR, SettingsEntryId.CONNECTION_SERVICE),
        ),
        group(SettingsGroupKind.TOOLS) to listOf(
            branch(R.string.ui107_system_audit_tools, SettingsEntryId.TOOLS, SettingsEntryId.TOOL_APPROVAL),
            branch(R.string.assistant_detail_extensions, SettingsEntryId.SKILLS, SettingsEntryId.MCP, SettingsEntryId.PROVIDER_PLUGINS),
        ),
        group(SettingsGroupKind.AUTOMATION) to listOf(
            branch(null, SettingsEntryId.NOTIFICATION_LISTENER, SettingsEntryId.UI_AUTOMATION, SettingsEntryId.KEEP_ALIVE),
            branch(R.string.settings_nav_shortcuts, SettingsEntryId.PROACTIVE),
        ),
        group(SettingsGroupKind.DATA_STORAGE) to listOf(
            branch(
                R.string.settings_nav_history,
                SettingsEntryId.ARCHIVED_CHATS, SettingsEntryId.ARCHIVED_GROUP_CHATS, SettingsEntryId.RECENTLY_DELETED,
            ),
            branch(R.string.settings_nav_files, SettingsEntryId.WORKSPACE, SettingsEntryId.DATA_IMPORT),
            branch(null, SettingsEntryId.DATA_MANAGEMENT),
        ),
        group(SettingsGroupKind.DEVELOPER) to listOf(
            branch(R.string.settings_directory_troubleshoot, SettingsEntryId.DIAGNOSTICS, SettingsEntryId.DEBUG_LOG, SettingsEntryId.CRASH_REPORT),
            branch(null, SettingsEntryId.EXPERIMENTS),
            branch(R.string.settings_nav_shortcuts, SettingsEntryId.BOT_EXECUTION_DETAILS),
        ),
    )

    fun title(kind: SettingsGroupKind): Int = when (kind) {
        SettingsGroupKind.ASSISTANTS -> R.string.settings_directory_agent
        SettingsGroupKind.CONNECTION -> R.string.settings_directory_network
        SettingsGroupKind.DATA_STORAGE -> R.string.settings_directory_manage_data
        SettingsGroupKind.DEVELOPER -> R.string.settings_directory_diagnostics
        else -> SettingsCatalog.group(kind).titleRes
    }

    fun title(id: SettingsEntryId): Int = when (id) {
        SettingsEntryId.ASSISTANTS -> R.string.settings_assistant_manage
        SettingsEntryId.AGENT -> R.string.settings_nav_agent
        SettingsEntryId.AGENT_DIRECTIVES -> R.string.settings_nav_directives
        SettingsEntryId.SESSION_TERMS -> R.string.settings_nav_terms
        SettingsEntryId.VISION -> R.string.ui106_searchmodel_vision_title
        SettingsEntryId.CONNECTOR -> R.string.settings_nav_connector
        SettingsEntryId.CONNECTION_SERVICE -> R.string.settings_nav_device_service
        SettingsEntryId.TOOL_APPROVAL -> R.string.settings_nav_approval
        SettingsEntryId.MCP -> R.string.section_mcp
        SettingsEntryId.PROVIDER_PLUGINS -> R.string.muse_plugins_manage
        SettingsEntryId.NOTIFICATION_LISTENER -> R.string.settings_nav_read_notifications
        SettingsEntryId.UI_AUTOMATION -> R.string.settings_nav_screen
        SettingsEntryId.KEEP_ALIVE -> R.string.ui106_permissions_background
        SettingsEntryId.BACKUP -> R.string.settings_nav_backup
        SettingsEntryId.DATA_MANAGEMENT -> R.string.settings_nav_storage
        SettingsEntryId.DATA_IMPORT -> R.string.settings_nav_import
        SettingsEntryId.ARCHIVED_CHATS -> R.string.settings_nav_archived
        SettingsEntryId.EXPERIMENTS -> R.string.settings_experiments_features
        SettingsEntryId.BOT_EXECUTION_DETAILS -> R.string.settings_nav_execution
        SettingsEntryId.PROVIDER -> R.string.settings_paper_providers
        SettingsEntryId.ABOUT -> R.string.settings_paper_about
        SettingsEntryId.STATS -> R.string.settings_directory_usage
        SettingsEntryId.SHARE -> R.string.settings_security_share_template_section
        SettingsEntryId.RUNTIME -> R.string.settings_directory_runtime
        SettingsEntryId.TOOLS -> R.string.ui106_workspace_tools_title
        else -> SettingsCatalog.entry(id).titleRes
    }

    fun sections(row: SettingsDirectoryRow.Group): List<SettingsSectionSpec> = branches.getValue(row)

    fun sections(kind: SettingsGroupKind): List<SettingsSectionSpec> = sections(group(kind))

    private val primaryGroups = home.flatMap { it.rows }.filterIsInstance<SettingsDirectoryRow.Group>()

    private fun parent(id: SettingsEntryId): SettingsDirectoryRow.Group? = primaryGroups.firstOrNull { row ->
        sections(row).any { card -> card.entries.any { it.id == id } }
    }

    fun groupContaining(id: SettingsEntryId): SettingsGroupKind? =
        if (homeSection(entry(id)) != null || id == SettingsEntryId.SHARE || id == SettingsEntryId.BOT_EXECUTION_DETAILS) {
            null
        } else {
            parent(id)?.kind
        }

    /** Canonical visible path, excluding shortcuts, hidden entries and compatibility-only pages. */
    fun path(id: SettingsEntryId): List<Int> {
        val name = title(id)
        homeSection(entry(id))?.let { return listOf(it, name) }
        return when (id) {
            SettingsEntryId.MINIPHONE -> emptyList()
            SettingsEntryId.USER_PROFILE -> listOf(R.string.settings_directory_edit_profile, name)
            SettingsEntryId.CHECK_UPDATE -> path(SettingsEntryId.ABOUT) + name
            SettingsEntryId.ASSISTANT_RESOURCES -> listOf(R.string.settings_paper_search, name)
            SettingsEntryId.AGENT_DIRECTIVES, SettingsEntryId.BOT_EXECUTION_DETAILS -> path(SettingsEntryId.AGENT) + name
            SettingsEntryId.SHARE -> path(SettingsEntryId.CHAT) + name
            else -> {
                val row = parent(id) ?: return emptyList()
                listOfNotNull(homeSection(row), row.titleRes, name)
            }
        }
    }

    fun breadcrumb(id: SettingsEntryId): Int? = path(id).dropLast(1).lastOrNull()

    fun route(row: SettingsDirectoryRow.Group, focus: SettingsEntryId? = null) =
        SettingsDirectoryGroupRoute(row.routeName, focus?.name.orEmpty())

    fun route(kind: SettingsGroupKind, focus: SettingsEntryId? = null) = route(group(kind), focus)

    fun resolve(value: String): SettingsDirectoryRow.Group? = branches.keys.firstOrNull { it.routeName == value }

    fun groupKind(value: String): SettingsGroupKind? = resolve(value)?.kind

    private fun network(network: SettingsNetworkGroup) = SettingsDirectoryRow.Group(SettingsGroupKind.CONNECTION, network)

    private fun section(@StringRes title: Int, vararg rows: SettingsDirectoryRow) = SettingsDirectorySection(title, rows.toList())

    private fun branch(@StringRes title: Int?, vararg ids: SettingsEntryId) = SettingsSectionSpec(title, ids.map(SettingsCatalog::entry))

    private fun entry(id: SettingsEntryId) = SettingsDirectoryRow.Entry(id)
    private fun group(kind: SettingsGroupKind) = SettingsDirectoryRow.Group(kind)

    private fun page(section: AppearanceSection) = SettingsDirectoryRow.Page(
        section.titleRes,
        section.icon,
        SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(section.name)),
    )
}
