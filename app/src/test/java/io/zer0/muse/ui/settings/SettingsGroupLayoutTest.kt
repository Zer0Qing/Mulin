package io.zer0.muse.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置入口清单的结构回归锁定。
 *
 * 首页分类数、每类的条目与顺序、全局条目的完整性全部写在 [SettingsCatalog] 里，
 * 首页 / 分类页 / 搜索索引都从这份清单取数据。这里直接断言清单本身：
 * 换类、换顺序、把某一项贴到两类里、加一项漏一项，都会让下面的断言失败。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsGroupLayoutTest {

    @Test
    fun `the directory gives every catalog entry one owner`() {
        val rows = SettingsDirectory.home.flatMap { it.rows }
        val direct = rows.filterIsInstance<SettingsDirectoryRow.Entry>().map { it.id }
        val nested = rows.filterIsInstance<SettingsDirectoryRow.Group>().flatMap { row ->
            SettingsDirectory.sections(row).flatMap { section -> section.entries.map { row.kind to it.id } }
        }
        val shortcuts = setOf(
            SettingsGroupKind.PRIVACY_SECURITY to SettingsEntryId.TOOL_APPROVAL,
            SettingsGroupKind.AUTOMATION to SettingsEntryId.PROACTIVE,
            SettingsGroupKind.PRIVACY_SECURITY to SettingsEntryId.SHARE,
            SettingsGroupKind.DEVELOPER to SettingsEntryId.BOT_EXECUTION_DETAILS,
        )
        assertEquals(shortcuts, nested.filter { it in shortcuts }.toSet())
        assertEquals(nested.size, nested.distinct().size)
        // These entries open from Account, About, Agent settings, and the assistant entry in the drawer.
        val covered = direct + nested.filterNot { it in shortcuts }.map { it.second } + listOf(
            SettingsEntryId.SHARE,
            SettingsEntryId.BOT_EXECUTION_DETAILS,
            SettingsEntryId.USER_PROFILE,
            SettingsEntryId.CHECK_UPDATE,
            SettingsEntryId.AGENT_DIRECTIVES,
            SettingsEntryId.ASSISTANT_RESOURCES,
        )
        val reachable = SettingsCatalog.entries.map { it.id }.filter {
            it != SettingsEntryId.MINIPHONE || io.zer0.muse.feature.FeatureFlags.MINI_PHONE
        }
        assertEquals(reachable.toSet(), covered.toSet())
        assertEquals(covered.toSet().size, covered.size)
    }

    @Test
    fun `web search and channels open directly between separate network groups`() {
        val integration = SettingsDirectory.home.single { it.titleRes == io.zer0.muse.R.string.settings_directory_integrations }
        assertEquals(
            listOf(
                SettingsDirectoryRow.Entry(SettingsEntryId.WEB_SEARCH),
                SettingsDirectoryRow.Group(SettingsGroupKind.CONNECTION, SettingsNetworkGroup.BROWSER_PROXY),
                SettingsDirectoryRow.Entry(SettingsEntryId.CHANNEL),
                SettingsDirectoryRow.Group(SettingsGroupKind.CONNECTION, SettingsNetworkGroup.APP_CONNECTIONS),
            ),
            integration.rows,
        )
        assertNull(SettingsDirectory.groupContaining(SettingsEntryId.WEB_SEARCH))
    }

    @Test
    fun `directory home preserves the seven sections and their row order`() {
        fun entry(id: SettingsEntryId) = SettingsDirectoryRow.Entry(id)
        fun group(kind: SettingsGroupKind) = SettingsDirectoryRow.Group(kind)
        val actual = SettingsDirectory.home.map { section ->
            section.titleRes to section.rows.map { row ->
                when (row) {
                    is SettingsDirectoryRow.Entry -> row
                    is SettingsDirectoryRow.Group -> row
                    is SettingsDirectoryRow.Page -> row.titleRes to row.action
                }
            }
        }
        assertEquals(
            listOf(
                R.string.settings_directory_app to listOf(
                    AppearanceSection.STARTUP.titleRes to SettingsEntryAction.Navigate(
                        SettingsAppearanceSectionRoute(AppearanceSection.STARTUP.name),
                    ),
                    entry(SettingsEntryId.APPEARANCE),
                    AppearanceSection.LANGUAGE.titleRes to SettingsEntryAction.Navigate(
                        SettingsAppearanceSectionRoute(AppearanceSection.LANGUAGE.name),
                    ),
                ),
                R.string.settings_directory_agent to listOf(
                    entry(SettingsEntryId.CHAT),
                    entry(SettingsEntryId.ASSISTANTS),
                    entry(SettingsEntryId.AGENT),
                    entry(SettingsEntryId.PROACTIVE),
                    group(SettingsGroupKind.MEMORY),
                ),
                R.string.settings_directory_models to listOf(
                    entry(SettingsEntryId.PROVIDER),
                    entry(SettingsEntryId.TASK_ROUTING),
                    group(SettingsGroupKind.MEDIA),
                ),
                R.string.settings_directory_integrations to listOf(
                    entry(SettingsEntryId.WEB_SEARCH),
                    SettingsDirectoryRow.Group(SettingsGroupKind.CONNECTION, SettingsNetworkGroup.BROWSER_PROXY),
                    entry(SettingsEntryId.CHANNEL),
                    SettingsDirectoryRow.Group(SettingsGroupKind.CONNECTION, SettingsNetworkGroup.APP_CONNECTIONS),
                ),
                R.string.settings_nav_tools_automation to listOf(
                    group(SettingsGroupKind.TOOLS),
                    group(SettingsGroupKind.AUTOMATION),
                    entry(SettingsEntryId.RUNTIME),
                ),
                R.string.settings_directory_data to listOf(
                    entry(SettingsEntryId.BACKUP),
                    group(SettingsGroupKind.DATA_STORAGE),
                    group(SettingsGroupKind.PRIVACY_SECURITY),
                    entry(SettingsEntryId.STATS),
                ),
                R.string.settings_directory_support to listOf(
                    entry(SettingsEntryId.ABOUT),
                    entry(SettingsEntryId.TUTORIAL),
                    group(SettingsGroupKind.DEVELOPER),
                ),
            ),
            actual,
        )
    }

    /** 12 个均衡分类，按首页 4 区块从上到下的顺序；每类的条目按分类页从上到下的顺序。 */
    private val expectedLayout: List<Pair<SettingsGroupKind, List<SettingsEntryId>>> = listOf(
        SettingsGroupKind.GENERAL to listOf(
            SettingsEntryId.APPEARANCE,
            SettingsEntryId.CHAT,
            SettingsEntryId.SHARE,
            SettingsEntryId.USER_PROFILE,
            SettingsEntryId.STATS,
        ),
        SettingsGroupKind.ASSISTANTS to listOf(
            SettingsEntryId.ASSISTANTS,
            SettingsEntryId.AGENT,
            SettingsEntryId.AGENT_DIRECTIVES,
            SettingsEntryId.ASSISTANT_RESOURCES,
            SettingsEntryId.MINIPHONE,
        ),
        SettingsGroupKind.MODELS to listOf(
            SettingsEntryId.PROVIDER,
            SettingsEntryId.TASK_ROUTING,
            SettingsEntryId.RUNTIME,
        ),
        SettingsGroupKind.MEDIA to listOf(
            SettingsEntryId.TTS,
            SettingsEntryId.ASR,
            SettingsEntryId.VOICE_CLONING,
            SettingsEntryId.VISION,
            SettingsEntryId.IMAGE_VIDEO_GEN,
        ),
        SettingsGroupKind.MEMORY to listOf(
            SettingsEntryId.MEMORY,
            SettingsEntryId.MEMORY_CONFIG,
            SettingsEntryId.PREFERENCES,
            SettingsEntryId.SESSION_TERMS,
            SettingsEntryId.KNOWLEDGE_MANAGE,
            SettingsEntryId.RAG,
        ),
        SettingsGroupKind.TOOLS to listOf(
            SettingsEntryId.TOOLS,
            SettingsEntryId.SKILLS,
            SettingsEntryId.PROVIDER_PLUGINS,
            SettingsEntryId.MCP,
        ),
        SettingsGroupKind.CHANNELS to listOf(
            SettingsEntryId.CHANNEL,
        ),
        SettingsGroupKind.AUTOMATION to listOf(
            SettingsEntryId.PROACTIVE,
            SettingsEntryId.NOTIFICATION_LISTENER,
            SettingsEntryId.UI_AUTOMATION,
            SettingsEntryId.KEEP_ALIVE,
        ),
        SettingsGroupKind.DATA_STORAGE to listOf(
            SettingsEntryId.DATA_MANAGEMENT,
            SettingsEntryId.WORKSPACE,
            SettingsEntryId.BACKUP,
            SettingsEntryId.DATA_IMPORT,
            SettingsEntryId.ARCHIVED_CHATS,
            SettingsEntryId.ARCHIVED_GROUP_CHATS,
            SettingsEntryId.RECENTLY_DELETED,
        ),
        SettingsGroupKind.PRIVACY_SECURITY to listOf(
            SettingsEntryId.DEVICE_CONTEXT,
            SettingsEntryId.PII_GUARD,
            SettingsEntryId.PERMISSION_WIZARD,
            SettingsEntryId.TOOL_APPROVAL,
            SettingsEntryId.AUDIT_LOG,
        ),
        SettingsGroupKind.CONNECTION to listOf(
            SettingsEntryId.WEB_SEARCH,
            SettingsEntryId.CONNECTOR,
            SettingsEntryId.BROWSER,
            SettingsEntryId.CONNECTION_SERVICE,
            SettingsEntryId.PROXY,
        ),
        SettingsGroupKind.ABOUT to listOf(
            SettingsEntryId.TUTORIAL,
            SettingsEntryId.ABOUT,
            SettingsEntryId.CHECK_UPDATE,
        ),
        SettingsGroupKind.DEVELOPER to listOf(
            SettingsEntryId.BOT_EXECUTION_DETAILS,
            SettingsEntryId.DIAGNOSTICS,
            SettingsEntryId.EXPERIMENTS,
            SettingsEntryId.DEBUG_LOG,
            SettingsEntryId.CRASH_REPORT,
        ),
    )

    @Test
    fun `catalog preserves the category routes in the planned order`() {
        assertEquals(
            "首页分类与顺序与方案不一致:\n实际 = ${SettingsCatalog.groups.map { it.kind }}\n期望 = ${expectedLayout.map { it.first }}",
            expectedLayout.map { it.first },
            SettingsCatalog.groups.map { it.kind },
        )
    }

    @Test
    fun `each group holds the planned entries in order`() {
        expectedLayout.forEach { (kind, expected) ->
            assertEquals(
                "「$kind」条目与顺序与方案不一致",
                expected,
                SettingsCatalog.group(kind).entries.map { it.id },
            )
        }
    }

    @Test
    fun `each group holds the planned number of entries`() {
        assertEquals(
            "每类条目数与方案不一致:\n实际 = ${SettingsCatalog.groups.map { it.entries.size }}\n期望 = $EXPECTED_GROUP_SIZES",
            EXPECTED_GROUP_SIZES,
            SettingsCatalog.groups.map { it.entries.size },
        )
    }

    @Test
    fun `all entries appear exactly once`() {
        val ids = SettingsCatalog.entries.map { it.id }
        val duplicates = ids.groupBy { it }.filterValues { it.size > 1 }.keys

        assertEquals("全部条目应为 ${EXPECTED_ENTRY_COUNT} 项，实际 ${ids.size} 项: $ids", EXPECTED_ENTRY_COUNT, ids.size)
        assertTrue("同一入口出现在多个分类里: $duplicates", duplicates.isEmpty())
        assertEquals(
            "清单必须覆盖全部条目 id，不能加也不能漏",
            SettingsEntryId.entries.toSet(),
            ids.toSet(),
        )
    }

    @Test
    fun `category titles use their own keys and do not repeat entry titles`() {
        val groupTitleRes = SettingsCatalog.groups.map { it.titleRes }
        assertEquals("$SETTINGS_GROUP_COUNT 个分类必须各有独立标题键", SETTINGS_GROUP_COUNT, groupTitleRes.distinct().size)

        val entryTitleRes = SettingsCatalog.entries.map { it.titleRes }
        val shared = groupTitleRes.filter { it in entryTitleRes }
        assertTrue("分类标题与条目标题共用了资源键: $shared", shared.isEmpty())
    }

    @Test
    fun `about and developer are separate single card categories`() {
        listOf(
            SettingsGroupKind.ABOUT to listOf(
                SettingsEntryId.TUTORIAL,
                SettingsEntryId.ABOUT,
                SettingsEntryId.CHECK_UPDATE,
            ),
            SettingsGroupKind.DEVELOPER to listOf(
                SettingsEntryId.BOT_EXECUTION_DETAILS,
                SettingsEntryId.DIAGNOSTICS,
                SettingsEntryId.EXPERIMENTS,
                SettingsEntryId.DEBUG_LOG,
                SettingsEntryId.CRASH_REPORT,
            ),
        ).forEach { (kind, expected) ->
            val group = SettingsCatalog.group(kind)
            assertEquals("「$kind」应只有一张卡片", 1, group.sections.size)
            assertEquals("「$kind」的条目与顺序与方案不一致", expected, group.entries.map { it.id })
            assertNull("「$kind」不该再套分区标题", group.sections.single().labelRes)
        }
    }

    /**
     * 多条目分类保留中间页。
     *
     * 2026-11-22: 原来这条断言的是「单条目分类直接进它唯一的页面」，
     * 而 CHAT / APPEARANCE / KEEP_ALIVE 这几个单条目分类已并入相邻组，
     * 现在所有分类都是多条，`directEntryRoute()` 一律返回 null。
     * 断言改成守「多条目必须有中间页」——这正是合并带来的行为变化。
     */
    @Test
    fun `multi entry categories keep their intermediate page and channels navigates directly`() {
        assertNull("多条目分类仍需中间页", SettingsCatalog.group(SettingsGroupKind.MODELS).directEntryRoute())
        assertNull("多条目分类仍需中间页", SettingsCatalog.group(SettingsGroupKind.ASSISTANTS).directEntryRoute())
        assertNull("多条目分类仍需中间页", SettingsCatalog.group(SettingsGroupKind.CONNECTION).directEntryRoute())
        assertEquals(
            "消息渠道为一级直达入口，不应再套二级列表",
            io.zer0.muse.ui.navigation.ChannelSettingsRoute,
            SettingsCatalog.group(SettingsGroupKind.CHANNELS).directEntryRoute(),
        )
    }

    @Test
    fun `entries that are switches stay inside their category page`() {
        val toggles = SettingsCatalog.entries.filter { it.action is SettingsEntryAction.Toggle }
        assertFalse("清单里应当保留开关条目（PII 守护）", toggles.isEmpty())
        assertEquals(
            listOf(SettingsEntryId.PII_GUARD),
            toggles.map { it.id },
        )
        val owner = SettingsCatalog.groups.single { group ->
            group.entries.any { it.id == SettingsEntryId.PII_GUARD }
        }
        assertEquals("开关条目必须挂在它所属的一级分类下", SettingsGroupKind.PRIVACY_SECURITY, owner.kind)
        val botDetails = SettingsSearchCatalog.records.single { it.entryId == SettingsEntryId.BOT_EXECUTION_DETAILS }
        assertEquals(SettingsGroupKind.DEVELOPER, SettingsCatalog.groups.single { group ->
            group.entries.any { it.id == SettingsEntryId.BOT_EXECUTION_DETAILS }
        }.kind)
        assertEquals(SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsAgentRoute), botDetails.action)
        assertEquals(R.string.settings_nav_agent, SettingsDirectory.breadcrumb(SettingsEntryId.BOT_EXECUTION_DETAILS))
    }

    @Test
    fun homeRowsAndLegacyLinksResolveToTheirRealDestinations() {
        assertEquals(listOf(3, 5, 3, 4, 3, 4, 3), SettingsDirectory.home.map { it.rows.size })
        val rows = SettingsDirectory.home.flatMap { it.rows }
        rows.filterIsInstance<SettingsDirectoryRow.Entry>().forEach {
            assertTrue(SettingsCatalog.entry(it.id).action is SettingsEntryAction.Navigate)
        }
        rows.filterIsInstance<SettingsDirectoryRow.Group>().forEach { group ->
            val target = SettingsDirectory.route(group)
            assertEquals(group, SettingsDirectory.resolve(target.kind))
            assertTrue(SettingsDirectory.sections(group).all { section -> section.entries.any { it.isAvailable() } })
        }
        assertEquals(4, SettingsDirectory.sections(SettingsGroupKind.CONNECTION).single().entries.size)
        assertEquals(SettingsGroupKind.CONNECTION, SettingsDirectory.groupKind("CONNECTION"))
        assertNull(SettingsDirectory.resolve("missing"))
        assertEquals(R.string.settings_paper_search, SettingsDirectory.breadcrumb(SettingsEntryId.ASSISTANT_RESOURCES))
        assertEquals(13, SettingsGroupKind.entries.size)
        assertEquals(13, SettingsGroupKind.entries.count { SettingsCatalog.browseSections(it).isNotEmpty() })
        assertEquals(
            listOf(R.string.settings_directory_integrations, R.string.settings_nav_browser_proxy, R.string.proxy_title),
            SettingsDirectory.path(SettingsEntryId.PROXY),
        )
        assertEquals(
            listOf(R.string.settings_directory_agent, R.string.ux89_settings_proactive_reminders),
            SettingsDirectory.path(SettingsEntryId.PROACTIVE),
        )
        SettingsCatalog.entries.filter { it.isAvailable() }.forEach {
            assertEquals(it.id.name, SettingsDirectory.title(it.id), SettingsDirectory.path(it.id).last())
        }
    }

    @Test
    fun restoreAndImportHaveDistinctActionsAndAliases() {
        val backup = SettingsCatalog.entry(SettingsEntryId.BACKUP)
        val otherApps = SettingsCatalog.entry(SettingsEntryId.DATA_IMPORT)
        assertTrue("恢复数据" in backup.keywords)
        assertFalse("恢复数据" in otherApps.keywords)
        assertEquals(SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsDataRoute), backup.action)
        assertEquals(SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsDataImportRoute), otherApps.action)
        assertEquals(R.string.settings_screen_memory_notification, io.zer0.muse.ui.stats.backgroundUsageDestinationTitle("memory"))
        assertEquals(R.string.settings_paper_providers, io.zer0.muse.ui.stats.backgroundUsageDestinationTitle("settings-model"))
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun chineseTitlesMatchTheApprovedDirectoryAndSafetyObjects() {
        val context: Context = ApplicationProvider.getApplicationContext()
        fun label(id: Int) = context.getString(id)
        val titles = SettingsDirectory.home.map { section ->
            val labels = section.rows.map { row ->
                when (row) {
                    is SettingsDirectoryRow.Group -> label(row.titleRes)
                    is SettingsDirectoryRow.Entry -> label(SettingsDirectory.title(row.id))
                    is SettingsDirectoryRow.Page -> label(row.titleRes)
                }
            }
            listOf(label(section.titleRes)) + labels
        }
        assertEquals(
            listOf(
                listOf("界面", "首页与导航", "外观", "界面语言"),
                listOf("对话与助手", "聊天与输入", "助手管理", "助手专聊与协作", "主动提醒", "记忆与知识"),
                listOf("模型与媒体", "供应商与模型", "默认与辅助模型", "语音、图片与视频"),
                listOf("网络与连接", "联网搜索", "浏览器与代理", "渠道中心", "应用与设备连接"),
                listOf("工具与自动化", "工具与插件", "设备操作与后台", "运行环境与本地模型"),
                listOf("数据与隐私", "备份与恢复", "本机数据与文件", "隐私与权限", "使用统计"),
                listOf("关于与帮助", "关于 Mulin", "使用教程", "诊断与实验"),
            ),
            titles,
        )
        val group = context.getString(R.string.groupchat_delete_scope, "测试群")
        listOf("测试群", "群聊记忆", "无法从「最近删除」找回").forEach { assertTrue(it in group) }
        val deleted = label(R.string.recently_deleted_auto_clear)
        listOf("7 天", "群聊", "收藏回收站").forEach { assertTrue(it in deleted) }
        val reset = label(R.string.data_management_reset_memory_confirm)
        listOf("所有助手", "置顶", "对话摘要", "群聊记忆", "对话记录会保留").forEach { assertTrue(it in reset) }
        val scope = label(R.string.ux89_settings_pii_scope)
        listOf("普通聊天", "图片", "附件", "系统提示词", "工具输出").forEach { assertTrue(it in scope) }
    }

    private companion object {
        // 2026-11-22: 17 → 12。CHAT / APPEARANCE / KEEP_ALIVE / MINI_PHONE / OFFLINE
        // 五个单条目分类并入相邻组 —— 一个分组只有一条时，分组没有提供任何信息。
        const val SETTINGS_GROUP_COUNT = 13
        const val EXPECTED_ENTRY_COUNT = 58

        /** 13 个一级分类各自的条目数（消息渠道为 1 项直达，其余每类 3–7 项）。 */
        val EXPECTED_GROUP_SIZES: List<Int> = listOf(5, 5, 3, 5, 6, 4, 1, 4, 7, 5, 5, 3, 5)
    }
}
