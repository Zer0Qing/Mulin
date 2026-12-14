package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsDesktopPetRoute
import io.zer0.muse.ui.navigation.SettingsDirectoryGroupRoute
import io.zer0.muse.ui.navigation.StickerSettingsRoute

internal enum class AppearanceSection(@StringRes val titleRes: Int, val icon: ImageVector) {
    STARTUP(R.string.settings_directory_startup, MuseIcons.deviceMobile),
    DISPLAY(R.string.settings_directory_display, MuseIcons.palette),
    MATERIALS(R.string.settings_theme_liquid_glass, MuseIcons.sparkle),
    TEXT(R.string.settings_directory_text, MuseIcons.edit),
    LANGUAGE(R.string.settings_theme_language, MuseIcons.globe),
    CHAT_STYLE(R.string.settings_directory_chat_style, MuseIcons.chat),
    LAUNCHER(R.string.settings_launcher_icon_title, MuseIcons.square),
}

internal sealed interface SettingsDirectoryRow {
    data class Entry(val id: SettingsEntryId) : SettingsDirectoryRow
    data class Group(val kind: SettingsGroupKind) : SettingsDirectoryRow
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
            SettingsDirectoryRow.Page(
                R.string.desktop_pet_title,
                MuseIcons.sparkle,
                SettingsEntryAction.Navigate(SettingsDesktopPetRoute()),
            ),
        ),
        section(
            R.string.settings_directory_agent,
            entry(SettingsEntryId.CHAT),
            entry(SettingsEntryId.ASSISTANTS),
            entry(SettingsEntryId.AGENT),
            group(SettingsGroupKind.MEMORY),
            SettingsDirectoryRow.Page(
                R.string.settings_chat_sticker_section,
                MuseIcons.sticker,
                SettingsEntryAction.Navigate(StickerSettingsRoute),
            ),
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
            entry(SettingsEntryId.CHANNEL),
            group(SettingsGroupKind.CONNECTION),
            group(SettingsGroupKind.TOOLS),
            group(SettingsGroupKind.AUTOMATION),
            entry(SettingsEntryId.RUNTIME),
        ),
        section(
            R.string.settings_directory_data,
            entry(SettingsEntryId.BACKUP),
            group(SettingsGroupKind.DATA_STORAGE),
        ),
        section(
            R.string.settings_directory_me,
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
                is SettingsDirectoryRow.Group -> route(row.kind) == action.route
                is SettingsDirectoryRow.Page -> row.action == action
            }
        }
    }?.titleRes

    private val branches = mapOf(
        SettingsGroupKind.PRIVACY_SECURITY to listOf(
            branch(R.string.settings_directory_privacy, SettingsEntryId.DEVICE_CONTEXT, SettingsEntryId.PII_GUARD, SettingsEntryId.SHARE),
            branch(R.string.settings_directory_access, SettingsEntryId.PERMISSION_WIZARD, SettingsEntryId.AUDIT_LOG),
        ),
        SettingsGroupKind.ASSISTANTS to listOf(
            branch(null, SettingsEntryId.AGENT, SettingsEntryId.AGENT_DIRECTIVES, SettingsEntryId.ASSISTANT_RESOURCES, SettingsEntryId.MINIPHONE),
        ),
        SettingsGroupKind.MEMORY to SettingsCatalog.group(SettingsGroupKind.MEMORY).sections,
        SettingsGroupKind.MEDIA to SettingsCatalog.group(SettingsGroupKind.MEDIA).sections,
        SettingsGroupKind.CONNECTION to listOf(
            branch(null, SettingsEntryId.CONNECTOR, SettingsEntryId.BROWSER, SettingsEntryId.CONNECTION_SERVICE, SettingsEntryId.PROXY),
        ),
        SettingsGroupKind.TOOLS to listOf(
            branch(R.string.settings_directory_access, SettingsEntryId.TOOL_APPROVAL, SettingsEntryId.TOOLS),
            branch(R.string.settings_directory_extensions, SettingsEntryId.SKILLS, SettingsEntryId.MCP, SettingsEntryId.PROVIDER_PLUGINS),
        ),
        SettingsGroupKind.AUTOMATION to listOf(
            branch(R.string.settings_directory_alerts, SettingsEntryId.PROACTIVE, SettingsEntryId.NOTIFICATION_LISTENER),
            branch(R.string.settings_directory_device, SettingsEntryId.UI_AUTOMATION, SettingsEntryId.KEEP_ALIVE),
        ),
        SettingsGroupKind.DATA_STORAGE to listOf(
            branch(
                null,
                SettingsEntryId.DATA_MANAGEMENT,
                SettingsEntryId.DATA_IMPORT,
                SettingsEntryId.ARCHIVED_CHATS,
                SettingsEntryId.ARCHIVED_GROUP_CHATS,
                SettingsEntryId.RECENTLY_DELETED,
                SettingsEntryId.WORKSPACE,
            ),
        ),
        SettingsGroupKind.DEVELOPER to listOf(
            branch(null, SettingsEntryId.EXPERIMENTS),
            branch(R.string.settings_directory_troubleshoot, SettingsEntryId.DIAGNOSTICS, SettingsEntryId.DEBUG_LOG, SettingsEntryId.CRASH_REPORT),
            branch(R.string.settings_directory_advanced, SettingsEntryId.BOT_EXECUTION_DETAILS),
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
        SettingsEntryId.PROVIDER -> R.string.settings_paper_providers
        SettingsEntryId.ABOUT -> R.string.settings_paper_about
        SettingsEntryId.STATS -> R.string.settings_directory_usage
        SettingsEntryId.SHARE -> R.string.settings_security_share_template_section
        SettingsEntryId.RUNTIME -> R.string.settings_directory_runtime
        SettingsEntryId.TOOLS -> R.string.ui106_workspace_tools_title
        else -> SettingsCatalog.entry(id).titleRes
    }

    fun sections(kind: SettingsGroupKind): List<SettingsSectionSpec> = branches.getValue(kind)

    fun groupContaining(id: SettingsEntryId): SettingsGroupKind? =
        branches.entries.firstOrNull { (_, sections) -> sections.any { section -> section.entries.any { it.id == id } } }?.key

    fun breadcrumb(id: SettingsEntryId): Int? {
        if (id == SettingsEntryId.ASSISTANT_RESOURCES) return R.string.settings_screen_assistant
        groupContaining(id)?.let { return title(it) }
        val parent = when (id) {
            SettingsEntryId.USER_PROFILE -> R.string.settings_paper_profile
            SettingsEntryId.CHECK_UPDATE -> R.string.settings_paper_about
            else -> homeSection(SettingsDirectoryRow.Entry(id))
        }
        return parent
    }

    fun route(kind: SettingsGroupKind, focus: SettingsEntryId? = null) = SettingsDirectoryGroupRoute(kind.name, focus?.name.orEmpty())

    fun groupKind(value: String): SettingsGroupKind? = branches.keys.firstOrNull { it.name == value }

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
