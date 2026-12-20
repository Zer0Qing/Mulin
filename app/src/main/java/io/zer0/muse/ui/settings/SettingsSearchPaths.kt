package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.data.settings.SettingsSearchTerms
import io.zer0.muse.ui.navigation.AccountRoute
import io.zer0.muse.ui.navigation.AssistantsRoute
import io.zer0.muse.ui.navigation.ComponentGalleryRoute
import io.zer0.muse.ui.navigation.DailyBriefingRoute
import io.zer0.muse.ui.navigation.DataManagementRoute
import io.zer0.muse.ui.navigation.FavoritesRoute
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.navigation.KeepAliveSettingsRoute
import io.zer0.muse.ui.navigation.LicensesRoute
import io.zer0.muse.ui.navigation.LorebooksRoute
import io.zer0.muse.ui.navigation.PluginManageRoute
import io.zer0.muse.ui.navigation.PromptInjectionsRoute
import io.zer0.muse.ui.navigation.PromptTemplateManagerRoute
import io.zer0.muse.ui.navigation.QuickMessagesRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAgentRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsBrowserRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
import io.zer0.muse.ui.navigation.SettingsDesktopPetRoute
import io.zer0.muse.ui.navigation.SettingsExperimentsRoute
import io.zer0.muse.ui.navigation.SettingsLiquidGlassRoute
import io.zer0.muse.ui.navigation.SettingsLocalModelsRoute
import io.zer0.muse.ui.navigation.SettingsMediaRoute
import io.zer0.muse.ui.navigation.SettingsMemoryConfigRoute
import io.zer0.muse.ui.navigation.SettingsMemorySpaceRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsMultiAgentRoute
import io.zer0.muse.ui.navigation.SettingsOfflineSpeechModelsRoute
import io.zer0.muse.ui.navigation.SettingsPermissionWizardRoute
import io.zer0.muse.ui.navigation.SettingsProactiveRoute
import io.zer0.muse.ui.navigation.SettingsProxyRoute
import io.zer0.muse.ui.navigation.SettingsRagRoute
import io.zer0.muse.ui.navigation.SettingsTaskRoutingRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchProviderRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import io.zer0.muse.ui.navigation.StickerSettingsRoute
import io.zer0.muse.ui.navigation.TerminalRoute
import io.zer0.muse.ui.navigation.WorldbookRoute

internal fun withSearchNames(record: SettingsSearchRecord): SettingsSearchRecord {
    fun named(terms: List<String>) = record.copy(preferred = terms)
    return when (record.entryId) {
        SettingsEntryId.PROVIDER -> named(SettingsSearchTerms.providerNames)
        SettingsEntryId.TASK_ROUTING -> named(SettingsSearchTerms.taskRoutingNames)
        SettingsEntryId.MEMORY_CONFIG -> named(SettingsSearchTerms.memoryConfigNames)
        SettingsEntryId.MEMORY -> named(SettingsSearchTerms.memoryNames)
        SettingsEntryId.AGENT -> named(SettingsSearchTerms.agentNames)
        SettingsEntryId.TOOL_APPROVAL -> named(SettingsSearchTerms.toolApprovalNames)
        SettingsEntryId.NOTIFICATION_LISTENER -> named(SettingsSearchTerms.notificationListenerNames)
        SettingsEntryId.PERMISSION_WIZARD -> named(SettingsSearchTerms.permissionWizardNames)
        SettingsEntryId.PROACTIVE -> named(SettingsSearchTerms.proactiveNames).copy(
            focus = SettingsSearchFocus.ProactiveEnabled,
            keywords = record.keywords + SettingsSearchTerms.notification,
            legacyTitles = listOf(R.string.ux89_settings_allow_proactive_reminders),
        )
        SettingsEntryId.BOT_EXECUTION_DETAILS -> named(SettingsSearchTerms.botExecutionDetailsNames).copy(focus = SettingsSearchFocus.Details)
        SettingsEntryId.PII_GUARD -> named(SettingsSearchTerms.piiGuardNames)
        SettingsEntryId.PROXY -> named(SettingsSearchTerms.proxyNames)
        SettingsEntryId.KEEP_ALIVE -> named(SettingsSearchTerms.keepAliveNames)
        SettingsEntryId.RUNTIME -> named(SettingsSearchTerms.runtimeNames)
        SettingsEntryId.SKILLS -> named(SettingsSearchTerms.skillsNames)
        SettingsEntryId.DATA_IMPORT -> named(SettingsSearchTerms.dataImportNames)
        SettingsEntryId.BACKUP -> named(SettingsSearchTerms.backupNames)
        SettingsEntryId.DIAGNOSTICS -> named(SettingsSearchTerms.diagnosticsNames)
        SettingsEntryId.EXPERIMENTS -> named(SettingsSearchTerms.experimentsNames)
        SettingsEntryId.MCP -> named(SettingsSearchTerms.mcpNames).copy(
            legacyTitles = listOf(R.string.settings_mcp_title),
            keywords = record.keywords + listOf("ModelContextProtocol", "fwq"),
        )
        SettingsEntryId.PROVIDER_PLUGINS -> named(SettingsSearchTerms.providerPluginsNames).copy(
            legacyTitles = listOf(R.string.muse_plugins_manage),
            keywords = record.keywords + SettingsSearchTerms.pluginAliases,
        )
        SettingsEntryId.TTS -> named(SettingsSearchTerms.ttsNames).copy(
            legacyTitles = listOf(R.string.settings_screen_entry_tts_playback),
            keywords = record.keywords + SettingsSearchTerms.speechAliases,
        )
        else -> record
    }
}

private fun parent(id: SettingsEntryId) = SettingsDirectory.path(id)

private fun chatSection(target: SettingsSearchFocus?): Int = when (target) {
    SettingsSearchFocus.SendNotice, SettingsSearchFocus.ReplyNotification, SettingsSearchFocus.QuickActions,
    SettingsSearchFocus.EnterSend, SettingsSearchFocus.Haptic, SettingsSearchFocus.PredictiveBack,
    SettingsSearchFocus.AutoScroll -> R.string.settings141_chat_input
    SettingsSearchFocus.Streaming, SettingsSearchFocus.FastReply, SettingsSearchFocus.ForceReasoning,
    SettingsSearchFocus.ReasoningLevel -> R.string.settings141_chat_replies
    SettingsSearchFocus.ToolRounds, SettingsSearchFocus.CardOutput -> R.string.settings141_chat_tools
    SettingsSearchFocus.Preferences, SettingsSearchFocus.TokenEstimate -> R.string.settings141_chat_performance
    else -> R.string.settings_chat_message_display
}

/** 返回标题上方的真实层级。直达功能和执行动作单独说明，不虚构上级设置页。 */
internal fun settingsSearchPath(record: SettingsSearchRecord): List<Int> {
    if (record.entryId == SettingsEntryId.SHARE) return parent(SettingsEntryId.CHAT) + R.string.settings141_chat_resources
    record.entryId?.let { return parent(it).dropLast(1) }
    val route = (record.action as? SettingsEntryAction.Navigate)?.route
    return when (route) {
        AccountRoute -> listOf(R.string.settings_screen_title)
        AssistantsRoute -> parent(SettingsEntryId.ASSISTANTS)
        DailyBriefingRoute -> listOf(R.string.settings141_search_feature)
        ComponentGalleryRoute -> listOf(R.string.settings141_search_direct)
        SettingsAboutRoute, LicensesRoute -> parent(SettingsEntryId.ABOUT)
        SettingsExperimentsRoute -> parent(SettingsEntryId.EXPERIMENTS)
        SettingsChatRoute -> parent(SettingsEntryId.CHAT) + chatSection(record.focus)
        StickerSettingsRoute -> parent(SettingsEntryId.CHAT) + R.string.settings141_chat_resources
        is SettingsMultiAgentRoute, SettingsAgentRoute -> parent(SettingsEntryId.AGENT)
        SettingsProactiveRoute -> parent(SettingsEntryId.PROACTIVE)
        SettingsDataRoute, is SettingsCloudBackupRoute -> parent(SettingsEntryId.BACKUP)
        DataManagementRoute -> parent(SettingsEntryId.DATA_MANAGEMENT)
        SettingsMemorySpaceRoute, SettingsMemoryConfigRoute -> parent(SettingsEntryId.MEMORY_CONFIG)
        SettingsRagRoute -> if (record.focus == SettingsSearchFocus.RetrievalModel) {
            parent(SettingsEntryId.RAG)
        } else {
            parent(SettingsEntryId.RAG) + R.string.settings_common_advanced
        }
        SettingsTaskRoutingRoute -> if (record.focus == SettingsSearchFocus.ShareDefault) {
            parent(SettingsEntryId.TASK_ROUTING)
        } else {
            parent(SettingsEntryId.TASK_ROUTING) + R.string.ui106_models_behavior
        }
        SettingsModelRoute -> parent(SettingsEntryId.PROVIDER) + R.string.settings141_search_select + R.string.settings141_search_config
        SettingsMediaRoute -> parent(SettingsEntryId.TTS)
        SettingsLocalModelsRoute, TerminalRoute -> parent(SettingsEntryId.RUNTIME)
        SettingsOfflineSpeechModelsRoute -> parent(SettingsEntryId.RUNTIME) + R.string.resource_models_tab
        SettingsProxyRoute -> parent(SettingsEntryId.PROXY)
        SettingsBrowserRoute -> parent(SettingsEntryId.BROWSER)
        SettingsPermissionWizardRoute -> parent(SettingsEntryId.PERMISSION_WIZARD) + R.string.ui106_permissions_system_access
        SettingsWebSearchRoute -> if (record.focus == SettingsSearchFocus.WebMode) {
            parent(SettingsEntryId.WEB_SEARCH) + R.string.settings_web_search_mode
        } else {
            parent(SettingsEntryId.WEB_SEARCH)
        }
        is SettingsWebSearchProviderRoute -> parent(SettingsEntryId.WEB_SEARCH) + R.string.settings_web_search_provider_list_title
        KeepAliveSettingsRoute -> parent(SettingsEntryId.KEEP_ALIVE)
        PluginManageRoute -> parent(SettingsEntryId.PROVIDER_PLUGINS)
        is InstalledPluginRoute -> parent(SettingsEntryId.PROVIDER_PLUGINS) + R.string.muse_plugins_tab_installed +
            if (route.provider) R.string.provider_plugins_title else R.string.muse_plugins_external
        PromptTemplateManagerRoute, LorebooksRoute, WorldbookRoute, FavoritesRoute, QuickMessagesRoute, PromptInjectionsRoute ->
            parent(SettingsEntryId.ASSISTANTS) + SettingsDirectory.title(SettingsEntryId.ASSISTANT_RESOURCES)
        is SettingsDesktopPetRoute -> if (route == SettingsDesktopPetRoute()) {
            parent(SettingsEntryId.APPEARANCE)
        } else {
            parent(SettingsEntryId.APPEARANCE) + R.string.desktop_pet_title
        }
        SettingsLiquidGlassRoute -> parent(SettingsEntryId.APPEARANCE) + R.string.settings_directory_display
        SettingsAppearanceRoute -> parent(SettingsEntryId.APPEARANCE) + R.string.mu316_uisurface_page_display
        is SettingsAppearanceSectionRoute -> {
            val section = AppearanceSection.entries.firstOrNull { it.name == route.section }
            val base = parent(SettingsEntryId.APPEARANCE)
            when {
                section == AppearanceSection.LANGUAGE || section == AppearanceSection.STARTUP -> {
                    if (record.focus == null) base.take(1) else base.take(1) + R.string.settings_directory_startup
                }
                section == null || record.focus == null -> base
                else -> base + section.titleRes
            }
        }
        else -> if (record.action == SettingsEntryAction.Action(SettingsActionId.EXPORT_DIAGNOSTICS)) {
            parent(SettingsEntryId.DIAGNOSTICS)
        } else {
            listOf(R.string.settings141_search_direct)
        }
    }
}

internal fun settingsSearchHint(record: SettingsSearchRecord): Int? {
    if (record.focus == SettingsSearchFocus.Wallpaper) return R.string.settings141_search_wallpaper_scope
    if (record.focus == SettingsSearchFocus.ApiKey) return R.string.settings141_search_provider_hint
    val action = record.action as? SettingsEntryAction.Action ?: return null
    return when (action.id) {
        SettingsActionId.CHECK_UPDATE -> R.string.settings141_search_check
        SettingsActionId.EXPORT_DIAGNOSTICS -> R.string.settings141_search_preview
    }
}
