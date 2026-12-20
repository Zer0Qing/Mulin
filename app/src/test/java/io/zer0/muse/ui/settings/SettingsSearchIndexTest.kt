package io.zer0.muse.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.navigation.AccountRoute
import io.zer0.muse.ui.navigation.ConnectorSettingsRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
import io.zer0.muse.ui.navigation.SettingsLiquidGlassRoute
import io.zer0.muse.ui.navigation.ToolsScreenRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置搜索索引的结构与命中锁定。
 *
 * 菜单与页内入口均使用真实资源、当前目录和可用条件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsSearchIndexTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val groupTitles: Map<SettingsGroupKind, String> =
        SettingsCatalog.groups.associate { group -> group.kind to text(group.titleRes) }
    private val records: List<SettingsSearchRecord> = SettingsSearchCatalog.records

    @Test
    fun naturalLanguageOptOutFindsTheRelevantSwitch() {
        assertEquals(R.string.settings_screen_entry_memory_toggle, search("不要读记忆").first().titleRes)
        assertEquals(R.string.ux89_settings_proactive_reminders, search("别主动找我").first().titleRes)
    }

    @Test
    fun `index covers the settings catalog and extra deep links`() {
        val catalogEntries = SettingsCatalog.entries.filter { entry ->
            entry.isAvailable()
        }
        assertTrue("索引至少要覆盖分类清单里可到达的 ${catalogEntries.size} 项", records.size >= catalogEntries.size)

        catalogEntries.forEach { entry ->
            assertTrue(
                "分类清单里的条目「${text(entry.titleRes)}」没有进搜索索引",
                records.any { it.titleRes == entry.titleRes },
            )
        }
    }

    /**
     * 开关类命中必须带上能定位到行的条目 id:只把用户丢进分类页,等于让他自己再翻一遍,
     * 而"直达"正是设置搜索的价值所在。id 丢了,分类页的高亮与滚动就无从计算。
     */
    @Test
    fun `toggle records carry the entry id used for locate`() {
        val toggles = records.filter { it.action is SettingsEntryAction.Toggle }
        assertTrue("索引里至少要有一个开关条目", toggles.isNotEmpty())
        toggles.forEach { record ->
            assertNotNull("开关条目「${text(record.titleRes)}」缺少定位用的条目 id", record.entryId)
            assertTrue(
                "开关条目的 id 必须能在分类清单里找到对应行",
                SettingsCatalog.entries.any { it.id == record.entryId },
            )
        }
    }

    @Test
    fun `every indexed entry is reachable by searching its own title`() {
        records.forEach { record ->
            val title = text(record.titleRes)
            val hits = search(title)
            assertTrue(
                "搜「$title」找不到这条记录（分组 ${record.group}）",
                hits.contains(record),
            )
        }
    }

    @Test
    fun resourcesAndToolsUsesTheNewTitleAndKeepsThePreviousSearchTerm() {
        val entry = records.single { it.entryId == SettingsEntryId.TOOLS }
        assertEquals(R.string.ui106_workspace_tools_title, entry.displayTitleRes)
        assertEquals(SettingsEntryAction.Navigate(ToolsScreenRoute), entry.action)
        assertTrue(entry in search(text(R.string.ui106_workspace_tools_title)))
        assertTrue(entry in search(text(R.string.settings_screen_tools)))
    }

    @Test
    fun `category breadcrumb retains its localized title and entry`() {
        val allowed = SettingsCatalog.groups.map { text(it.titleRes) }.toSet()

        records.forEach { record ->
            val breadcrumb = settingsBreadcrumb(
                groupTitle = groupTitles.getValue(record.group),
                entryTitle = text(record.titleRes),
            )
            val firstSegment = breadcrumb.substringBefore(SETTINGS_BREADCRUMB_SEPARATOR)
            assertTrue("面包屑必须以分类名开头: $breadcrumb", allowed.contains(firstSegment))
            assertTrue(
                "面包屑第二段必须是条目名: $breadcrumb",
                breadcrumb.substringAfter(SETTINGS_BREADCRUMB_SEPARATOR) == text(record.titleRes),
            )
        }
    }

    @Test
    fun `catalog entries are indexed under the group where they are browsable`() {
        SettingsCatalog.entries
            .filter { entry ->
                entry.isAvailable()
            }
            .forEach { entry ->
                val declared = SettingsCatalog.groups.single { group ->
                    group.entries.any { it.id == entry.id }
                }
                val expectedGroup = SettingsCatalog.browseGroup(entry.id, declared.kind)
                assertTrue(
                    "条目「${text(entry.titleRes)}」在索引里没有挂在 $expectedGroup 下",
                    records.any { it.titleRes == entry.titleRes && it.group == expectedGroup },
                )
            }
    }

    /** 搜索与设置分类共用入口的展示条件。 */
    @Test
    fun `mini phone record follows entry visibility`() {
        assertEquals(
            "小手机搜索结果与分类页同步",
            SettingsCatalog.entry(SettingsEntryId.MINIPHONE).isAvailable(),
            records.any { it.entryId == SettingsEntryId.MINIPHONE },
        )
    }

    @Test
    fun `moved entries are indexed in their new categories`() {
        assertEquals(
            "外观应挂在「通用与外观」下，不再混入助手组",
            SettingsGroupKind.GENERAL,
            records.single { it.titleRes == R.string.settings_screen_appearance_label }.group,
        )
        assertEquals(
            "代理应挂在「渠道与连接」下",
            SettingsGroupKind.CONNECTION,
            records.single { it.titleRes == R.string.proxy_title }.group,
        )
        assertEquals(
            "消息渠道应挂在「渠道与连接」下",
            SettingsGroupKind.CONNECTION,
            records.single { it.titleRes == R.string.channel_page_title }.group,
        )
        assertEquals(
            "分享模板应挂在「隐私与权限」下",
            SettingsGroupKind.PRIVACY_SECURITY,
            records.single { it.titleRes == R.string.common_share }.group,
        )
        assertEquals(
            "PII 守护应挂在「隐私与权限」下",
            SettingsGroupKind.PRIVACY_SECURITY,
            records.single { it.titleRes == R.string.settings_screen_pii_guard }.group,
        )
        assertEquals(
            "数据管理应挂在「数据与备份」下",
            SettingsGroupKind.DATA_STORAGE,
            records.single { it.titleRes == R.string.data_management_entry }.group,
        )
        assertEquals(
            "使用统计应挂在「数据与备份」下",
            SettingsGroupKind.DATA_STORAGE,
            records.single { it.titleRes == R.string.settings_screen_stats }.group,
        )
    }

    @Test
    fun `liquid glass settings can be found by the names of their controls`() {
        val result = records.single { it.titleRes == R.string.settings_theme_liquid_glass }
        assertEquals(SettingsGroupKind.GENERAL, result.group)
        assertEquals(SettingsEntryAction.Navigate(SettingsLiquidGlassRoute), result.action)
        assertEquals(R.string.settings_directory_display, result.breadcrumbRes)
        for (query in listOf("液态玻璃", "不透明度", "折射", "Liquid Glass")) {
            assertTrue("Missing Liquid Glass result for $query", search(query).contains(result))
        }
    }

    @Test
    fun everydayAliasesOpenEditableAppearanceAndOfflineRoutes() {
        val contrast = search("高对比").first()
        assertEquals(R.string.settings_theme_high_contrast, contrast.titleRes)
        assertEquals(SettingsSearchFocus.HighContrast.title, contrast.titleRes)
        assertEquals(R.string.settings_screen_entry_font_size, search("larger text").first().titleRes)
        val offline = search("离线听写").first()
        assertEquals(SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsOfflineSpeechModelsRoute), offline.action)
    }

    @Test
    fun installedPluginNameOpensFocusedManagement() {
        val installed = SettingsSearchCatalog.installedPlugin("fixture-reader", "Synthetic Reader")
        val result = filterSettingsSearch(records + installed, "Synthetic Reader", ::text, groupTitles::getValue).single()
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.InstalledPluginRoute("fixture-reader", provider = false)),
            result.action,
        )
        assertTrue(installed !in filterSettingsSearch(records + installed, "插件管理", ::text, groupTitles::getValue))
    }

    @Test
    fun `chat text color searches find both roles inside chat appearance`() {
        val own = records.single { it.titleRes == R.string.settings_chat_text_color_own }
        val assistant = records.single { it.titleRes == R.string.settings_chat_text_color_assistant }
        for (record in listOf(own, assistant)) {
            assertEquals(SettingsGroupKind.GENERAL, record.group)
            assertEquals(R.string.settings_directory_chat_style, record.breadcrumbRes)
            assertEquals(
                SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name)),
                record.action,
            )
        }
        for (query in listOf("聊天字体颜色", "智能反色", "chat text color", "font color")) {
            assertTrue(query, search(query).containsAll(listOf(own, assistant)))
        }
        assertTrue(search("my text color").contains(own))
        assertTrue(search("assistant text color").contains(assistant))
    }

    @Test
    fun `tool approval record opens the writable policy page`() {
        val record = records.single { it.titleRes == R.string.settings_screen_entry_tool_approval }
        assertEquals(
            "工具批准必须直达可写页，不能指向只读的工具清单",
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.ToolsSettingsRoute),
            record.action,
        )
        assertEquals(SettingsGroupKind.PRIVACY_SECURITY, record.group)
    }

    @Test
    fun `connection service entry is indexed in the connection group`() {
        val record = records.single { it.titleRes == R.string.connection_service_title }
        assertEquals("连接服务必须挂在「连接」分类下", SettingsGroupKind.CONNECTION, record.group)
        assertTrue("连接服务必须可点进页面", record.action is SettingsEntryAction.Navigate)

        listOf("连接服务", "A2A", "局域网").forEach { keyword ->
            assertTrue("关键词「$keyword」缺失，搜索命中不到", record.keywords.contains(keyword))
        }
        assertTrue("拼音关键词缺失", record.keywords.contains("lianjiefuwu"))
    }

    @Test
    fun `web search and provider keywords open the same settings page with updated breadcrumbs`() {
        val action = SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsWebSearchRoute)
        val entry = search("联网搜索").first { it.entryId == SettingsEntryId.WEB_SEARCH }
        val engine = search("SearXNG").single { it.action == action }
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsWebSearchProviderRoute("SearXNG")),
            search("SearXNG").first().action,
        )
        assertEquals(action, entry.action)
        assertEquals(SettingsGroupKind.CONNECTION, entry.group)
        assertEquals(R.string.settings_directory_integrations, entry.breadcrumbRes)
        assertEquals(SettingsGroupKind.CONNECTION, engine.group)
        assertEquals(R.string.settings_screen_web_search, engine.breadcrumbRes)
    }

    @Test
    fun `searching a category name lists that category's entries`() {
        // CHAT 分类已并入 ASSISTANTS（2026-11-22），用并入后的分组做断言。
        val chatGroup = SettingsGroupKind.ASSISTANTS
        val hits = search(groupTitles.getValue(chatGroup))
        val chatRecords = records.filter { it.group == chatGroup }

        assertTrue("按「${groupTitles.getValue(chatGroup)}」搜应当列出该分类的全部条目", hits.containsAll(chatRecords))
    }

    @Test
    fun `keep alive, collab, sticker, media models, and skills deep links resolve cleanly`() {
        val keepAwake = records.single { it.titleRes == R.string.settings_memory_keep_awake }
        assertEquals(SettingsGroupKind.AUTOMATION, keepAwake.group)
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.KeepAliveSettingsRoute),
            keepAwake.action,
        )

        val boot = records.single { it.titleRes == R.string.settings_agent_boot_section }
        assertEquals(SettingsGroupKind.AUTOMATION, boot.group)
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.KeepAliveSettingsRoute),
            boot.action,
        )

        val collab = records.single { it.titleRes == R.string.settings_screen_entry_collab }
        assertEquals(SettingsGroupKind.ASSISTANTS, collab.group)
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsMultiAgentRoute()),
            collab.action,
        )

        val sticker = records.single { it.titleRes == R.string.settings_chat_sticker_section }
        assertEquals(SettingsGroupKind.GENERAL, sticker.group)
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.StickerSettingsRoute),
            sticker.action,
        )

        val mediaGen = records.single { it.titleRes == R.string.settings_media_gen_models_title }
        assertEquals(SettingsGroupKind.MEDIA, mediaGen.group)
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsMediaGenRoute),
            mediaGen.action,
        )

        val skills = records.single { it.titleRes == R.string.settings_assistant_skills }
        assertEquals(SettingsGroupKind.TOOLS, skills.group)
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SkillsRoute),
            skills.action,
        )
    }

    @Test
    fun `primary user tasks are reachable by their own wording`() {
        val phrases = listOf("默认模型", "Agent 后台", "换机数据", "工具权限")

        phrases.forEach { phrase ->
            assertTrue("搜索「$phrase」应有直达结果", search(phrase).isNotEmpty())
        }
    }

    @Test
    fun `profile, connector and backup restore searches open the production destinations`() {
        listOf(
            "头像" to AccountRoute,
            "连接器" to ConnectorSettingsRoute,
            "从备份恢复" to SettingsDataRoute,
            "提示词模板" to io.zer0.muse.ui.navigation.PromptTemplateManagerRoute,
            "已归档群聊" to io.zer0.muse.ui.navigation.ArchivedGroupChatsRoute,
            "最近删除" to io.zer0.muse.ui.navigation.RecentlyDeletedRoute,
        ).forEach { (query, route) ->
            assertTrue(search(query).any { it.action == SettingsEntryAction.Navigate(route) })
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun renderedTitlesAndAvatarOpenTheRightFirstResult() {
        listOf("头像", "avatar", "touxiang").forEach {
            assertEquals(it, SettingsEntryAction.Navigate(AccountRoute), search(it).first().action)
        }
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.LicensesRoute),
            search("开源许可").first().action,
        )
        val titles = listOf(
            "提交问题", "支持作者", "自动检查更新", "自定义快捷按钮", "快速回复模式", "触感反馈",
            "预测性返回", "工具轮次上限", "回车键发送消息", "自动滚动到底部", "分段策略", "搜索引擎", "流式响应", "消息时间戳",
            "我的消息文字颜色", "助手消息文字颜色", "长记忆压缩", "记忆开关", "主动提醒",
            "字号", "显示模式", "高对比度", "动态取色", "经典对话顶栏",
        )
        val hits = titles.map { title ->
            val first = search(title).first()
            assertTrue(title, title == text(first.displayTitleRes) || title == text(first.titleRes))
            first.titleRes
        }
        val original = setOf(
            R.string.settings_about_feedback, R.string.author_support_title, R.string.settings_about_auto_update,
            R.string.settings_chat_quick_customize, R.string.settings_chat_fast_reply, R.string.settings_chat_haptic,
            R.string.settings_chat_predictive_back, R.string.settings_chat_tool_rounds, R.string.settings_screen_entry_enter_send,
            R.string.settings_screen_entry_auto_scroll, R.string.settings_screen_entry_chunking, R.string.settings_web_search_engine,
            R.string.settings_chat_streaming, R.string.settings_screen_entry_timestamps, R.string.settings_chat_text_color_own,
            R.string.settings_chat_text_color_assistant, R.string.settings_experiments_long_memory_compression,
            R.string.settings_screen_entry_memory_toggle, R.string.ux89_settings_proactive_reminders, R.string.settings_screen_entry_font_size,
            R.string.settings_paper_display_mode, R.string.settings_theme_high_contrast, R.string.settings_theme_dynamic_color,
            R.string.settings_chat_classic_conversation_header,
        )
        assertEquals(24, hits.size)
        assertEquals(original, hits.toSet())
        verifySearchControlTitles(::text, groupTitles::getValue)
        assertEquals(SettingsSearchFocus.ClassicConversationHeader, search("经典对话顶栏").first().focus)
        for (record in records.filter { it.focus != null }) {
            assertTrue(text(record.displayTitleRes), record in search(text(record.displayTitleRes)))
        }
        assertEquals(SettingsSearchFocus.Engine, search("搜索服务").first().focus)
        assertEquals(SettingsSearchFocus.Engine, search("搜索引擎").first().focus)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun chineseAppearanceTitlesAndAliasesReachEditableRows() {
        assertAppearanceRows(
            listOf("字号", "显示模式", "高对比度", "动态取色"),
            listOf("字太小", "黑夜模式", "增强对比", "系统配色"),
        )
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishAppearanceTitlesAndAliasesReachEditableRows() {
        assertAppearanceRows(
            listOf("Font size", "Display mode", "High contrast", "Dynamic Color"),
            listOf("larger text", "dark mode", "high contrast", "dynamic color"),
        )
        assertEquals(SettingsEntryAction.Navigate(AccountRoute), search("Avatar").first().action)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun installedPluginsDoNotDisplaceAvatarOrMatchUnrelatedCategories() {
        val avatarPlugin = SettingsSearchCatalog.installedPlugin("fixture-avatar", "头像")
        val stoppedPlugin = SettingsSearchCatalog.installedPlugin("fixture-stopped", "合成 阅读器")
        val available = records + avatarPlugin + stoppedPlugin
        fun match(query: String, entries: List<SettingsSearchRecord> = available) =
            matchSettingsSearch(entries, query, ::text, groupTitles::getValue) {
                listOfNotNull(settingsSearchHomeSection(it), ui106SettingsSearchArea(it))
            }
        val avatar = match("头像")
        assertEquals(SettingsEntryAction.Navigate(AccountRoute), avatar.first().action)
        assertTrue(avatarPlugin in avatar)
        assertEquals(stoppedPlugin, match("合成 阅读器").first())
        assertEquals(
            SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.InstalledPluginRoute("fixture-stopped", provider = false)),
            match("fixture-stopped").first().action,
        )
        val area = text(requireNotNull(ui106SettingsSearchArea(stoppedPlugin)))
        assertTrue(stoppedPlugin !in match(area))
        assertTrue(stoppedPlugin !in match("fixture-stopped $area"))
        assertTrue(match("fixture-stopped", entries = records).isEmpty())
        assertTrue(match("停用扩展").any {
            it.action == SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.PluginManageRoute)
        })
    }

    private fun assertAppearanceRows(titles: List<String>, aliases: List<String>) {
        val targets = listOf(
            SettingsSearchFocus.InterfaceFontSize to AppearanceSection.TEXT,
            SettingsSearchFocus.DisplayMode to AppearanceSection.DISPLAY,
            SettingsSearchFocus.HighContrast to AppearanceSection.DISPLAY,
            SettingsSearchFocus.SystemPalette to AppearanceSection.DISPLAY,
        )
        targets.forEachIndexed { index, (focus, section) ->
            assertEquals(titles[index], text(focus.title))
            for (query in listOf(titles[index], aliases[index])) {
                val first = search(query).first()
                assertEquals(query, focus.title, first.titleRes)
                assertEquals(
                    query,
                    SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute(section.name)),
                    first.action,
                )
            }
        }
    }

    private fun search(query: String): List<SettingsSearchRecord> = filterSettingsSearch(
        records = records + ui106MemoryExperimentRecord,
        query = query,
        titleOf = { text(it) },
        groupTitleOf = { groupTitles.getValue(it) },
    )

    private fun text(resId: Int): String = context.getString(resId)
}
