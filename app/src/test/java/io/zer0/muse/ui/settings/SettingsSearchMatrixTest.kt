package io.zer0.muse.ui.settings

import io.zer0.muse.ui.navigation.TerminalRoute
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.navigation.AccountRoute
import io.zer0.muse.ui.navigation.ComponentGalleryRoute
import io.zer0.muse.ui.navigation.DailyBriefingRoute
import io.zer0.muse.ui.navigation.DataManagementRoute
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.navigation.KeepAliveSettingsRoute
import io.zer0.muse.ui.navigation.NotificationListenerRoute
import io.zer0.muse.ui.navigation.PluginManageRoute
import io.zer0.muse.ui.navigation.RecentlyDeletedRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAgentRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsBrowserRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDataImportRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
import io.zer0.muse.ui.navigation.SettingsDesktopPetRoute
import io.zer0.muse.ui.navigation.SettingsDiagnosticsRoute
import io.zer0.muse.ui.navigation.SettingsExperimentsRoute
import io.zer0.muse.ui.navigation.SettingsLocalModelsRoute
import io.zer0.muse.ui.navigation.SettingsMcpRoute
import io.zer0.muse.ui.navigation.SettingsMediaRoute
import io.zer0.muse.ui.navigation.SettingsMemoryConfigRoute
import io.zer0.muse.ui.navigation.SettingsMemoryRoute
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
import io.zer0.muse.ui.navigation.ToolsSettingsRoute
import io.zer0.muse.ui.navigation.WorldbookRoute
import io.zer0.muse.web.WebSearchProviderCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal data class ExpectedSetting(
    val query: String,
    val action: SettingsEntryAction? = null,
    val focus: SettingsSearchFocus? = null,
) {
    fun checkHit(actual: SettingsSearchRecord?) {
        assertEquals(query, action, actual?.action)
        assertEquals(query, focus, actual?.focus)
    }
}

internal val reviewedQueries = listOf(
    ExpectedSetting("自动优先模型搜索", SettingsEntryAction.Navigate(SettingsWebSearchRoute), SettingsSearchFocus.WebMode),
    ExpectedSetting("Automatic: prefer model search", SettingsEntryAction.Navigate(SettingsWebSearchRoute), SettingsSearchFocus.WebMode),
    ExpectedSetting("自动选择搜索服务", SettingsEntryAction.Navigate(SettingsWebSearchProviderRoute("Auto")), SettingsSearchFocus.AutoService),
    ExpectedSetting("Auto", SettingsEntryAction.Navigate(SettingsWebSearchProviderRoute("Auto")), SettingsSearchFocus.AutoService),
    ExpectedSetting("音高", SettingsEntryAction.Navigate(SettingsMediaRoute), SettingsSearchFocus.Pitch),
    ExpectedSetting("yingao", SettingsEntryAction.Navigate(SettingsMediaRoute), SettingsSearchFocus.Pitch),
    ExpectedSetting("yg", SettingsEntryAction.Navigate(SettingsMediaRoute), SettingsSearchFocus.Pitch),
    ExpectedSetting("Pitch", SettingsEntryAction.Navigate(SettingsMediaRoute), SettingsSearchFocus.Pitch),
    ExpectedSetting("语速", SettingsEntryAction.Navigate(SettingsMediaRoute), SettingsSearchFocus.SpeechRate),
    ExpectedSetting("消息字号", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name)), SettingsSearchFocus.MessageFontSize),
    ExpectedSetting("Message text size", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name)), SettingsSearchFocus.MessageFontSize),
    ExpectedSetting("界面字号", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.TEXT.name)), SettingsSearchFocus.InterfaceFontSize),
    ExpectedSetting("字号", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.TEXT.name)), SettingsSearchFocus.InterfaceFontSize),
    ExpectedSetting("桌宠形象", SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.APPEARANCE.ordinal)), SettingsSearchFocus.PetAppearance),
    ExpectedSetting("桌宠快捷项", SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.SHORTCUTS.ordinal)), SettingsSearchFocus.PetShortcuts),
    ExpectedSetting("默认助手", SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.AssistantsRoute), SettingsSearchFocus.DefaultAssistant),
    ExpectedSetting("默认助手术语", SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsSessionTermsRoute)),
    ExpectedSetting("允许助手主动发提醒", SettingsEntryAction.Navigate(SettingsProactiveRoute), SettingsSearchFocus.ProactiveEnabled),
    ExpectedSetting("体验反馈", SettingsEntryAction.Navigate(SettingsAboutRoute), SettingsSearchFocus.Experience),
    ExpectedSetting("提交问题", SettingsEntryAction.Navigate(SettingsAboutRoute), SettingsSearchFocus.Feedback),
    ExpectedSetting("Experience feedback", SettingsEntryAction.Navigate(SettingsAboutRoute), SettingsSearchFocus.Experience),
)

internal val boundaryQueries = listOf(
    ExpectedSetting("默认深度思考", SettingsEntryAction.Navigate(SettingsTaskRoutingRoute), SettingsSearchFocus.DefaultThinking),
    ExpectedSetting("强制返回思考", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.ForceReasoning),
    ExpectedSetting("24小时", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.TimeFormat),
    ExpectedSetting("24 小时制", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.TimeFormat),
    ExpectedSetting("恢复数据", SettingsEntryAction.Navigate(SettingsDataRoute), SettingsSearchFocus.ImportBackup),
    ExpectedSetting("恢复备份", SettingsEntryAction.Navigate(SettingsDataRoute), SettingsSearchFocus.ImportBackup),
    ExpectedSetting("导入备份", SettingsEntryAction.Navigate(SettingsDataRoute), SettingsSearchFocus.ImportBackup),
    ExpectedSetting("导出备份", SettingsEntryAction.Navigate(SettingsDataRoute), SettingsSearchFocus.ExportBackup),
    ExpectedSetting("备份", SettingsEntryAction.Navigate(SettingsDataRoute)),
    ExpectedSetting("数据与备份", SettingsEntryAction.Navigate(SettingsDataRoute)),
    ExpectedSetting("云备份", SettingsEntryAction.Navigate(SettingsCloudBackupRoute())),
    ExpectedSetting("长记忆压缩", SettingsEntryAction.Navigate(SettingsExperimentsRoute), SettingsSearchFocus.MemoryCompression),
    ExpectedSetting("实验功能", SettingsEntryAction.Navigate(SettingsExperimentsRoute)),
    ExpectedSetting("诊断与实验", SettingsEntryAction.Navigate(SettingsDiagnosticsRoute)),
    ExpectedSetting("高级设置", SettingsEntryAction.Navigate(SettingsDiagnosticsRoute)),
    ExpectedSetting("开发者", SettingsEntryAction.Navigate(SettingsDiagnosticsRoute)),
    ExpectedSetting("关闭记忆", SettingsEntryAction.Navigate(SettingsMemoryConfigRoute), SettingsSearchFocus.MemoryEnabled),
    ExpectedSetting("记忆", SettingsEntryAction.Navigate(SettingsMemoryConfigRoute)),
    ExpectedSetting("记忆空间", SettingsEntryAction.Navigate(SettingsMemoryRoute)),
    ExpectedSetting("相似度", SettingsEntryAction.Navigate(SettingsRagRoute), SettingsSearchFocus.Similarity),
    ExpectedSetting("分块参数", SettingsEntryAction.Navigate(SettingsRagRoute), SettingsSearchFocus.Chunking),
    ExpectedSetting("聊天 时间戳", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.Timestamp),
    ExpectedSetting("显示思考过程", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.Thinking),
    ExpectedSetting("思考过程", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.Thinking),
    ExpectedSetting("思考结果", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.ProcessResults),
    ExpectedSetting("发送前", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.SendNotice),
    ExpectedSetting("显示模型名", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.ChatModel),
    ExpectedSetting("回车发送", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.EnterSend),
    ExpectedSetting("工具轮次上限", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.ToolRounds),
    ExpectedSetting("振动", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.Haptic),
    ExpectedSetting("别主动找我", SettingsEntryAction.Navigate(SettingsProactiveRoute), SettingsSearchFocus.ProactiveEnabled),
    ExpectedSetting("模型", SettingsEntryAction.Navigate(SettingsModelRoute)),
    ExpectedSetting("默认模型", SettingsEntryAction.Navigate(SettingsTaskRoutingRoute), SettingsSearchFocus.ShareDefault),
    ExpectedSetting("共享默认模型", SettingsEntryAction.Navigate(SettingsTaskRoutingRoute), SettingsSearchFocus.ShareDefault),
    ExpectedSetting("任务用模", SettingsEntryAction.Navigate(SettingsTaskRoutingRoute)),
    ExpectedSetting("API Key", SettingsEntryAction.Navigate(SettingsModelRoute), SettingsSearchFocus.ApiKey),
    ExpectedSetting("代理", SettingsEntryAction.Navigate(SettingsProxyRoute)),
    ExpectedSetting("网络代理", SettingsEntryAction.Navigate(SettingsProxyRoute)),
    ExpectedSetting("搜索引擎", SettingsEntryAction.Navigate(SettingsWebSearchRoute), SettingsSearchFocus.Engine),
    ExpectedSetting("地址栏搜索", SettingsEntryAction.Navigate(SettingsBrowserRoute), SettingsSearchFocus.AddressBar),
    ExpectedSetting("Bing", SettingsEntryAction.Navigate(SettingsWebSearchProviderRoute("Bing"))),
    ExpectedSetting("Tavily", SettingsEntryAction.Navigate(SettingsWebSearchProviderRoute("Tavily"))),
    ExpectedSetting("插件管理", SettingsEntryAction.Navigate(PluginManageRoute)),
    ExpectedSetting("插件市场", SettingsEntryAction.Navigate(PluginManageRoute), SettingsSearchFocus.Market),
    ExpectedSetting("MCP", SettingsEntryAction.Navigate(SettingsMcpRoute)),
    ExpectedSetting("工具审批", SettingsEntryAction.Navigate(ToolsSettingsRoute)),
    ExpectedSetting("工具权限", SettingsEntryAction.Navigate(ToolsSettingsRoute)),
    ExpectedSetting("个人资料", SettingsEntryAction.Navigate(AccountRoute)),
    ExpectedSetting("编辑个人资料", SettingsEntryAction.Navigate(AccountRoute)),
    ExpectedSetting("首页与导航", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.STARTUP.name))),
    ExpectedSetting("字号与字体", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.TEXT.name)), SettingsSearchFocus.InterfaceFontSize),
    ExpectedSetting("字体大小", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.TEXT.name)), SettingsSearchFocus.InterfaceFontSize),
    ExpectedSetting("显示与配色", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.DISPLAY.name))),
    ExpectedSetting("深色模式", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.DISPLAY.name)), SettingsSearchFocus.DisplayMode),
    ExpectedSetting("夜间模式", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.DISPLAY.name)), SettingsSearchFocus.DisplayMode),
    ExpectedSetting("聊天壁纸", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name)), SettingsSearchFocus.Wallpaper),
    ExpectedSetting("壁纸", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name)), SettingsSearchFocus.Wallpaper),
    ExpectedSetting("界面语言", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.LANGUAGE.name))),
    ExpectedSetting("桌宠大小", SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.SIZE.ordinal)), SettingsSearchFocus.PetSize),
    ExpectedSetting("语音播报", SettingsEntryAction.Navigate(SettingsMediaRoute)),
    ExpectedSetting("离线语音", SettingsEntryAction.Navigate(SettingsOfflineSpeechModelsRoute)),
    ExpectedSetting("本地模型", SettingsEntryAction.Navigate(SettingsLocalModelsRoute)),
    ExpectedSetting("开机自启动", SettingsEntryAction.Navigate(KeepAliveSettingsRoute), SettingsSearchFocus.AutoLaunch),
    ExpectedSetting("后台运行", SettingsEntryAction.Navigate(KeepAliveSettingsRoute)),
    ExpectedSetting("协作团队", SettingsEntryAction.Navigate(SettingsMultiAgentRoute())),
    ExpectedSetting("动态世界书", SettingsEntryAction.Navigate(WorldbookRoute)),
    ExpectedSetting("清理缓存", SettingsEntryAction.Navigate(DataManagementRoute), SettingsSearchFocus.Cache),
    ExpectedSetting("回收站", SettingsEntryAction.Navigate(RecentlyDeletedRoute)),
    ExpectedSetting("检查更新", SettingsEntryAction.Action(SettingsActionId.CHECK_UPDATE)),
    ExpectedSetting("分享诊断包", SettingsEntryAction.Action(SettingsActionId.EXPORT_DIAGNOSTICS)),
    ExpectedSetting("自动更新", SettingsEntryAction.Navigate(SettingsAboutRoute), SettingsSearchFocus.AutoUpdate),
    ExpectedSetting("小手机"),
    ExpectedSetting("今日拾光", SettingsEntryAction.Navigate(DailyBriefingRoute)),
    ExpectedSetting("haiku"),
    ExpectedSetting("font size", SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.TEXT.name)), SettingsSearchFocus.InterfaceFontSize),
    ExpectedSetting("huichefasong", SettingsEntryAction.Navigate(SettingsChatRoute), SettingsSearchFocus.EnterSend),
    ExpectedSetting("联网搜索 搜索引擎", SettingsEntryAction.Navigate(SettingsWebSearchRoute), SettingsSearchFocus.Engine),
)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsSearchMatrixTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val records = SettingsSearchCatalog.records
    private val cache = SettingsSearchTitleCache(context, context.resources.configuration, context::getString)
    private val labels = SettingsSearchLabels(
        titleOf = cache::current,
        groupTitleOf = { cache.current(SettingsDirectory.title(it)) },
        aliasOf = cache::aliases,
        groupAliasOf = { cache.aliases(SettingsDirectory.title(it)) },
    )

    private fun results(query: String) = filterSettingsSearch(records, query, labels)

    @Test
    fun currentLabelsAndFormerNamesFindTheSameDestinations() {
        for (name in listOf("供应商与模型", "模型供应商", "Provider Management", "Models & Services")) {
            assertEquals(name, SettingsEntryId.PROVIDER, results(name).first().entryId)
        }
        for (name in listOf("助手专聊设置", "BOT 对话", "BOT chats")) {
            assertEquals(name, SettingsEntryId.AGENT, results(name).first().entryId)
        }
        for (name in listOf("记忆中心", "记忆", "Memory Center")) {
            assertTrue(name, results(name).any { it.entryId == SettingsEntryId.MEMORY })
        }
        assertEquals(SettingsSearchFocus.Layout, results("首页布局").first().focus)
        assertEquals(SettingsSearchFocus.Layout, results("极简抽屉").first().focus)
    }

    @Test
    fun visibleHomeTabsMemoryTitleAndProviderDirectionsShareTheDirectoryNames() {
        val tabs = io.zer0.muse.ui.screen.HomeTabs
        assertEquals(listOf(R.string.home_drawer_navigation_title, R.string.home_classic_tab_bot, R.string.home_tab_group_chat), tabs)
        assertEquals(R.string.settings_screen_memory_notification, SettingsDirectory.title(SettingsEntryId.MEMORY))
        for (tag in listOf("zh-CN", "en", "ja", "ko", "ru", "es", "pt-BR")) {
            val locale = java.util.Locale.forLanguageTag(tag)
            val configuration = android.content.res.Configuration(context.resources.configuration).apply { setLocale(locale) }
            val translated = context.createConfigurationContext(configuration)
            val names = tabs.map { translated.getString(it) }
            val description = translated.getString(R.string.settings_home_layout_classic_desc, *names.toTypedArray())
            assertTrue(tag, names.all(description::contains))
            assertFalse(tag, description.contains("Agent"))
            val direction = translated.getString(SettingsDirectory.title(SettingsEntryId.PROVIDER))
            for (hint in listOf(
                R.string.model_switch_no_provider, R.string.settings_agent_no_models_hint, R.string.settings_vision_no_models,
                R.string.settings_backup_summary_providers_missing, R.string.video_gen_no_provider, R.string.cover_generate_no_provider,
                R.string.skill_image_not_configured, R.string.video_no_video_model_hint, R.string.memory_llm_no_model_configured,
            )) {
                assertTrue("$tag ${translated.resources.getResourceEntryName(hint)}", direction in translated.getString(hint))
            }
            val policy = translated.getString(R.string.ui107_toolpolicy_scope, "fixture")
            assertTrue(tag, "fixture" in policy && "BOT" !in policy)
            if (tag == "zh-CN") {
                assertEquals(listOf("对话", "助手", "群聊"), names)
                assertTrue("助手专聊" in policy)
                assertEquals("记忆中心", translated.getString(SettingsDirectory.title(SettingsEntryId.MEMORY)))
                assertEquals("记忆", translated.getString(R.string.memory_screen_title))
                assertEquals("供应商与模型", direction)
            }
        }
    }

    private fun assertMatrix() {
        assertEquals(77, boundaryQueries.map { it.query }.distinct().size)
        assertEquals(21, reviewedQueries.map { it.query }.distinct().size)
        for (expected in boundaryQueries + reviewedQueries) {
            val hits = results(expected.query)
            expected.checkHit(hits.firstOrNull())
            assertEquals(expected.query, hits.size, hits.distinctBy { it.action to it.focus }.size)
            assertEquals(expected.query, hits, matchSettingsSearch(records, expected.query, labels) {
                listOfNotNull(settingsSearchHomeSection(it), ui106SettingsSearchArea(it))
            })
        }
    }

    @Test
    fun formerMediaNamesExposeAllFivePagesAndBothModeNamesIncludeTheSchedule() {
        val media = SettingsDirectory.sections(SettingsGroupKind.MEDIA).flatMap { it.entries }.map { it.id }.toSet()
        assertEquals(5, media.size)
        for (oldName in listOf(
            "语音与媒体", "Voice and media", "音声とメディア", "음성 및 미디어", "Голос и медиа", "Voz y multimedia", "Voz e mídia",
        )) {
            assertTrue(oldName, results(oldName).mapNotNull { it.entryId }.containsAll(media))
        }
        for (query in listOf("夜间模式", "深色模式", "night mode", "dark mode")) {
            val matches = results(query)
            assertEquals(query, SettingsSearchFocus.DisplayMode, matches.first().focus)
            assertTrue(query, matches.any { it.focus == SettingsSearchFocus.ScheduledTheme })
        }
        assertTrue(results("字号").any { it.focus == SettingsSearchFocus.MessageFontSize })
        assertTrue(results("音高").none { it.focus == SettingsSearchFocus.SpeechRate })
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun chineseBoundaryQueries() = assertMatrix()

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishBoundaryQueries() = assertMatrix()

    @Test
    fun distinctIntentAndDependencyTargetsAreRetained() {
        assertEquals(
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.APPEARANCE.ordinal)),
            results("pet appearance").single().action,
        )
        val thinking = results("思考过程").mapNotNull { it.focus }
        assertEquals(SettingsSearchFocus.Thinking, thinking.first())
        assertTrue(thinkings().all { it in thinking })
        assertFalse(SettingsSearchFocus.DefaultThinking in thinking)
        assertFalse(SettingsSearchFocus.ForceReasoning in thinking)
        assertEquals(SettingsSearchFocus.TimeFormat, results("24xiaoshi").first().focus)
        assertEquals(SettingsSearchFocus.Timestamp, results("时间戳").first().focus)
        assertEquals(SettingsSearchFocus.Wallpaper, results("聊天背景").first().focus)
        assertEquals(SettingsSearchFocus.ReasoningLevel, results("思考档位").first().focus)
        assertEquals(SettingsSearchFocus.CardOutput, results("偏好卡片输出").first().focus)
        assertEquals(SettingsEntryId.EXPERIMENTS, results("实验性").first().entryId)
        assertEquals(SettingsSearchFocus.ChatModel, results("普通聊天 模型名").first().focus)
        assertEquals(SettingsSearchFocus.AgentModel, results("助手专聊 模型名").first().focus)
        assertEquals(SettingsEntryAction.Navigate(SettingsAgentRoute), results("助手专聊 模型名").first().action)
        val restore = results("恢复数据")
        assertEquals(SettingsSearchFocus.ImportBackup, restore.first().focus)
        assertTrue(restore.any { it.focus == SettingsSearchFocus.Snapshots })
        assertTrue(restore.any { it.action == SettingsEntryAction.Navigate(SettingsCloudBackupRoute()) })
        assertTrue(restore.any { it.action == SettingsEntryAction.Navigate(SettingsDataImportRoute) })
        assertEquals(SettingsEntryId.DATA_IMPORT, results("数据导入").first().entryId)
        assertEquals(SettingsEntryAction.Navigate(ComponentGalleryRoute), results("组件画廊").first().action)
        assertEquals(SettingsEntryAction.Navigate(TerminalRoute), results("打开终端").first().action)
        assertEquals(
            SettingsDirectory.path(SettingsEntryId.ASSISTANTS) + SettingsDirectory.title(SettingsEntryId.ASSISTANT_RESOURCES),
            settingsSearchPath(results("提示词模板").first()),
        )
    }

    private fun thinkings() = listOf(
        SettingsSearchFocus.GroupThinking, SettingsSearchFocus.AgentThinking,
        SettingsSearchFocus.MoodBackground, SettingsSearchFocus.ProcessResults,
    )

    @Test
    fun dailyBriefingAndNotificationTargetsAreDifferent() {
        val daily = results("今日拾光")
        assertEquals(SettingsEntryAction.Navigate(DailyBriefingRoute), daily.first().action)
        assertTrue(daily.any { it.focus == SettingsSearchFocus.BriefingNotifications && it.action == SettingsEntryAction.Navigate(SettingsProactiveRoute) })
        assertTrue(daily.any { it.focus == SettingsSearchFocus.BriefingUnread && it.action == SettingsEntryAction.Navigate(SettingsAppearanceRoute) })
        val notifications = results("通知")
        assertEquals(SettingsSearchFocus.ReplyNotification, notifications.first().focus)
        assertTrue(notifications.any { it.focus == SettingsSearchFocus.ProactiveEnabled })
        assertTrue(notifications.any { it.action == SettingsEntryAction.Navigate(NotificationListenerRoute) })
        assertTrue(notifications.any { it.focus == SettingsSearchFocus.SystemNotifications && it.action == SettingsEntryAction.Navigate(SettingsPermissionWizardRoute) })
    }

    @Test
    fun pluginKindsAndProviderParametersSurviveDeduplication() {
        val dynamic = listOf(false, true).map { SettingsSearchCatalog.installedPlugin("fixture", "Test Reader", it) }
        val hits = filterSettingsSearch(records + dynamic + dynamic, "test reader", labels)
        assertEquals(2, hits.size)
        assertEquals(listOf(false, true).map { SettingsEntryAction.Navigate(InstalledPluginRoute("fixture", it)) }, hits.map { it.action })
        assertTrue(results("test reader").isEmpty())
        assertTrue(filterSettingsSearch(dynamic, "插件管理", labels).isEmpty())
        for (service in WebSearchProviderCatalog.selectableTypes) {
            assertTrue(service, results(service).any { it.action == SettingsEntryAction.Navigate(SettingsWebSearchProviderRoute(service)) })
        }
        for (term in listOf("MCP", "已连接的服务器", "MCP 服务器")) {
            assertEquals(SettingsEntryId.MCP, results(term).first().entryId)
            assertEquals(1, results(term).count { it.action == SettingsEntryAction.Navigate(SettingsMcpRoute) })
        }
        assertEquals(1, results("插件管理").count { it.action == SettingsEntryAction.Navigate(PluginManageRoute) && it.focus == null })
        assertEquals(1, results("TTS").count { it.action == SettingsEntryAction.Navigate(SettingsMediaRoute) && it.focus == null })
        assertEquals(SettingsSearchFocus.SpeechRate, results("语速").first().focus)
    }

    @Test
    fun pathsComeFromTheCurrentDirectoryAndActionsStayExplicit() {
        val model = results("默认深度思考").first()
        assertEquals(SettingsDirectory.path(SettingsEntryId.TASK_ROUTING) + R.string.ui106_models_behavior, settingsSearchPath(model))
        assertEquals(SettingsDirectory.path(SettingsEntryId.RAG) + R.string.settings_common_advanced, settingsSearchPath(results("相似度").first()))
        assertEquals(SettingsDirectory.path(SettingsEntryId.AGENT), settingsSearchPath(results("协作团队").first()))
        assertEquals(SettingsDirectory.path(SettingsEntryId.BACKUP), settingsSearchPath(results("导入备份").first()))
        assertEquals(R.string.settings141_search_provider_hint, settingsSearchHint(results("API Key").first()))
        assertEquals(R.string.settings141_search_check, settingsSearchHint(results("检查更新").first()))
        assertEquals(R.string.settings141_search_preview, settingsSearchHint(results("分享诊断包").first()))
        assertEquals(R.string.settings141_search_wallpaper_scope, settingsSearchHint(results("聊天背景").first()))
        assertTrue(records.all { settingsSearchPath(it).isNotEmpty() })
    }
}
