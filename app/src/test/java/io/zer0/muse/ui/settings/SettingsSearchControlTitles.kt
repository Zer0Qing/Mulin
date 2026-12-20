package io.zer0.muse.ui.settings

import io.zer0.muse.ui.navigation.DataManagementRoute
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.navigation.KeepAliveSettingsRoute
import io.zer0.muse.ui.navigation.PluginManageRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAgentRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsBrowserRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
import io.zer0.muse.ui.navigation.SettingsExperimentsRoute
import io.zer0.muse.ui.navigation.SettingsMediaRoute
import io.zer0.muse.ui.navigation.SettingsMemoryConfigRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsPermissionWizardRoute
import io.zer0.muse.ui.navigation.SettingsProactiveRoute
import io.zer0.muse.ui.navigation.SettingsProxyRoute
import io.zer0.muse.ui.navigation.SettingsRagRoute
import io.zer0.muse.ui.navigation.SettingsTaskRoutingRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import org.junit.Assert.assertEquals

/** 按实际控件与承载页面逐项列举，独立于生产索引和枚举的声明顺序。 */
private data class ControlExpectation(
    val focus: SettingsSearchFocus,
    val title: String,
    val aliases: List<String>,
    val action: SettingsEntryAction.Navigate,
)

private fun SettingsEntryAction.Navigate.expects(
    focus: SettingsSearchFocus,
    title: String,
    vararg aliases: String,
) = ControlExpectation(focus, title, aliases.toList(), this)

private fun controlExpectations(): List<ControlExpectation> {
    val chat = SettingsEntryAction.Navigate(SettingsChatRoute)
    val agent = SettingsEntryAction.Navigate(SettingsAgentRoute)
    val proactive = SettingsEntryAction.Navigate(SettingsProactiveRoute)
    val models = SettingsEntryAction.Navigate(SettingsTaskRoutingRoute)
    val providers = SettingsEntryAction.Navigate(SettingsModelRoute)
    val rag = SettingsEntryAction.Navigate(SettingsRagRoute)
    val memory = SettingsEntryAction.Navigate(SettingsMemoryConfigRoute)
    val backup = SettingsEntryAction.Navigate(SettingsDataRoute)
    val data = SettingsEntryAction.Navigate(DataManagementRoute)
    val appearance = SettingsEntryAction.Navigate(SettingsAppearanceRoute)
    val web = SettingsEntryAction.Navigate(SettingsWebSearchRoute)
    val browser = SettingsEntryAction.Navigate(SettingsBrowserRoute)
    val proxy = SettingsEntryAction.Navigate(SettingsProxyRoute)
    val keep = SettingsEntryAction.Navigate(KeepAliveSettingsRoute)
    val media = SettingsEntryAction.Navigate(SettingsMediaRoute)
    val permissions = SettingsEntryAction.Navigate(SettingsPermissionWizardRoute)
    val plugins = SettingsEntryAction.Navigate(PluginManageRoute)
    val experiments = SettingsEntryAction.Navigate(SettingsExperimentsRoute)
    val about = SettingsEntryAction.Navigate(SettingsAboutRoute)
    val plugin = SettingsEntryAction.Navigate(InstalledPluginRoute("fixture-reader", provider = false))
    val display = SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.DISPLAY.name))
    val startup = SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.STARTUP.name))
    val text = SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.TEXT.name))
    val chatStyle = SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name))
    return listOf(
        chat.expects(SettingsSearchFocus.ClassicConversationHeader, "经典对话顶栏", "经典顶栏", "三岛", "陪伴天数", "classic header"),
        chat.expects(SettingsSearchFocus.Timestamp, "显示时间戳", "消息时间戳", "时间戳", "shijianchuo"),
        chat.expects(SettingsSearchFocus.TimeFormat, "24 小时制", "24小时", "24xiaoshi"),
        chat.expects(SettingsSearchFocus.Process, "显示过程", "过程卡"),
        chat.expects(SettingsSearchFocus.Thinking, "显示思考过程", "思考过程"),
        chat.expects(SettingsSearchFocus.GroupThinking, "群聊显示思考过程", "群聊思考过程"),
        chat.expects(SettingsSearchFocus.Expansion, "思考过程默认展开", "默认展开思考"),
        chat.expects(SettingsSearchFocus.Combine, "合并显示思考与操作", "合并思考过程"),
        chat.expects(SettingsSearchFocus.ProcessResults, "显示工具结果预览", "思考过程中展示结果", "思考结果", "工具结果"),
        chat.expects(SettingsSearchFocus.ToolSteps, "显示工具调用过程", "工具步骤"),
        chat.expects(SettingsSearchFocus.ChatModel, "显示模型名（普通聊天与群聊）", "普通聊天 模型名"),
        chat.expects(SettingsSearchFocus.EnterSend, "回车键发送消息", "回车发送", "huichefasong"),
        chat.expects(SettingsSearchFocus.SendNotice, "显示发送前的模型提示", "发送前"),
        chat.expects(SettingsSearchFocus.AutoScroll, "自动滚动到底部", "自动滚动"),
        chat.expects(SettingsSearchFocus.Haptic, "触感反馈", "振动"),
        chat.expects(SettingsSearchFocus.PredictiveBack, "预测性返回", "predictive back"),
        chat.expects(SettingsSearchFocus.QuickActions, "自定义快捷按钮", "快捷操作"),
        chat.expects(SettingsSearchFocus.ReplyNotification, "回复完成通知", "回复通知"),
        chat.expects(SettingsSearchFocus.Streaming, "流式响应", "流式"),
        chat.expects(SettingsSearchFocus.FastReply, "快速回复模式", "fast reply"),
        chat.expects(SettingsSearchFocus.ForceReasoning, "强制返回思考", "强制请求"),
        chat.expects(SettingsSearchFocus.ReasoningLevel, "全局思考档位", "思考档位"),
        chat.expects(SettingsSearchFocus.ToolRounds, "工具轮次上限", "tool rounds"),
        chat.expects(SettingsSearchFocus.CardOutput, "偏好卡片输出", "prefer card output"),
        chat.expects(SettingsSearchFocus.Preferences, "性能模式", "performance mode"),
        chat.expects(SettingsSearchFocus.TokenEstimate, "Token 估算（实验性）", "Token估算"),
        agent.expects(SettingsSearchFocus.AgentThinking, "显示思考摘要", "助手思考摘要"),
        agent.expects(SettingsSearchFocus.AgentModel, "显示模型名（助手专聊）", "助手专聊 模型名"),
        agent.expects(SettingsSearchFocus.Details, "显示执行详情", "显示 BOT 执行详情"),
        proactive.expects(SettingsSearchFocus.ProactiveEnabled, "主动提醒", "别主动找我"),
        proactive.expects(SettingsSearchFocus.BriefingNotifications, "今日拾光通知", "每日简报通知"),
        models.expects(SettingsSearchFocus.ShareDefault, "共享默认模型", "默认模型"),
        models.expects(SettingsSearchFocus.DefaultThinking, "默认深度思考", "深度思考", "shendusikao"),
        models.expects(SettingsSearchFocus.CompressPrompt, "自定义压缩提示词", "压缩提示词"),
        providers.expects(SettingsSearchFocus.ApiKey, "API Key", "apiKey"),
        rag.expects(SettingsSearchFocus.Chunking, "分块参数", "分段策略"),
        rag.expects(SettingsSearchFocus.Similarity, "相似度阈值", "相似度", "xiangsidu"),
        rag.expects(SettingsSearchFocus.RetrievalModel, "检索模型", "RAG模型"),
        memory.expects(SettingsSearchFocus.MemoryEnabled, "启用记忆系统", "记忆开关", "关闭记忆", "不要读记忆"),
        backup.expects(SettingsSearchFocus.ExportBackup, "导出备份", "导出数据"),
        backup.expects(SettingsSearchFocus.ImportBackup, "导入 Mulin 备份", "从备份恢复", "恢复数据", "恢复备份"),
        backup.expects(SettingsSearchFocus.Snapshots, "本机数据库快照", "本机快照"),
        data.expects(SettingsSearchFocus.Cache, "清理缓存", "管理缓存"),
        display.expects(SettingsSearchFocus.DisplayMode, "显示模式", "深色模式", "夜间模式"),
        display.expects(SettingsSearchFocus.HighContrast, "高对比度", "增强对比"),
        display.expects(SettingsSearchFocus.SystemPalette, "动态取色", "系统配色"),
        display.expects(SettingsSearchFocus.ScheduledTheme, "定时切换", "定时切换主题"),
        startup.expects(SettingsSearchFocus.Layout, "首页布局", "极简抽屉"),
        text.expects(SettingsSearchFocus.InterfaceFontSize, "界面字号", "字号", "字体大小", "文字大小", "font size"),
        chatStyle.expects(SettingsSearchFocus.UserTextColor, "我的消息文字颜色", "my text color"),
        chatStyle.expects(SettingsSearchFocus.AssistantTextColor, "助手消息文字颜色", "assistant text color"),
        chatStyle.expects(SettingsSearchFocus.MoodBackground, "心情和思考过程背景半透明", "思考过程背景"),
        chatStyle.expects(SettingsSearchFocus.Wallpaper, "默认聊天背景", "聊天壁纸", "聊天背景"),
        appearance.expects(SettingsSearchFocus.BriefingUnread, "今日拾光未读标记", "每日简报未读"),
        web.expects(SettingsSearchFocus.Engine, "搜索服务", "搜索引擎", "联网搜索 搜索引擎"),
        browser.expects(SettingsSearchFocus.AddressBar, "地址栏搜索", "浏览器搜索"),
        proxy.expects(SettingsSearchFocus.Proxy, "启用代理", "代理开关"),
        keep.expects(SettingsSearchFocus.KeepAwake, "保持唤醒", "不休眠"),
        keep.expects(SettingsSearchFocus.AutoLaunch, "开机自启动", "开机自启"),
        media.expects(SettingsSearchFocus.SpeechRate, "语速", "TTS 语速"),
        media.expects(SettingsSearchFocus.Voice, "TTS 声音", "voice"),
        permissions.expects(SettingsSearchFocus.SystemNotifications, "发送通知", "系统权限"),
        plugins.expects(SettingsSearchFocus.Market, "插件市场", "plugin market"),
        experiments.expects(SettingsSearchFocus.MemoryCompression, "长记忆压缩", "memory compression"),
        experiments.expects(SettingsSearchFocus.Parallel, "并行运行只读工具（可能不按请求顺序完成）", "只读工具并行"),
        experiments.expects(SettingsSearchFocus.Reflection, "自查复杂回复（可能延长等待）", "自我反思"),
        experiments.expects(SettingsSearchFocus.MoodRequest, "关闭心情显示时仍请求心情信息（可能增加模型用量）", "强制MOOD输出"),
        experiments.expects(SettingsSearchFocus.Logging, "记录更多回复和工具调用的诊断信息", "调试模式"),
        about.expects(SettingsSearchFocus.Feedback, "提交问题", "反馈"),
        about.expects(SettingsSearchFocus.Support, "支持作者", "赞赏"),
        about.expects(SettingsSearchFocus.AutoUpdate, "自动检查更新", "自动更新"),
        plugin.expects(SettingsSearchFocus.InstalledPlugin, "合成阅读器", "fixture-reader"),
    )
}

internal fun verifySearchControlTitles(
    text: (Int) -> String,
    groupTitle: (SettingsGroupKind) -> String,
) {
    val original = controlExpectations()
    assertEquals(72, original.size)
    val additional = listOf(
        SettingsEntryAction.Navigate(SettingsWebSearchRoute).expects(
            SettingsSearchFocus.WebMode, "自动优先模型搜索", "搜索模式", "search mode",
        ),
        SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsWebSearchProviderRoute("Auto")).expects(
            SettingsSearchFocus.AutoService, "自动选择搜索服务", "Auto",
        ),
        SettingsEntryAction.Navigate(SettingsMediaRoute).expects(SettingsSearchFocus.Pitch, "音高", "yingao", "yg", "Pitch"),
        SettingsEntryAction.Navigate(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name)).expects(
            SettingsSearchFocus.MessageFontSize, "消息字号", "Message text size",
        ),
        SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsDesktopPetRoute(DesktopPetSection.SIZE.ordinal))
            .expects(SettingsSearchFocus.PetSize, "桌宠大小"),
        SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsDesktopPetRoute(DesktopPetSection.APPEARANCE.ordinal))
            .expects(SettingsSearchFocus.PetAppearance, "桌宠形象"),
        SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.SettingsDesktopPetRoute(DesktopPetSection.SHORTCUTS.ordinal))
            .expects(SettingsSearchFocus.PetShortcuts, "桌宠快捷项"),
        SettingsEntryAction.Navigate(io.zer0.muse.ui.navigation.AssistantsRoute)
            .expects(SettingsSearchFocus.DefaultAssistant, "默认助手", "Default assistant"),
        SettingsEntryAction.Navigate(SettingsAboutRoute).expects(SettingsSearchFocus.Experience, "体验反馈", "Experience feedback"),
    )
    assertEquals(9, additional.size)
    val expected = original + additional
    assertEquals(expected.size, expected.map { it.focus }.distinct().size)
    assertEquals(expected.map { it.focus }.toSet(), SettingsSearchFocus.entries.toSet())
    val index = SettingsSearchCatalog.records + SettingsSearchCatalog.installedPlugin("fixture-reader", "合成阅读器")
    val actual = expected.map { target ->
        val first = filterSettingsSearch(index, target.title, text, groupTitle).first()
        assertEquals(target.title, target.action, first.action)
        assertEquals(target.title, target.focus, first.focus)
        assertEquals(target.title, first.installedPluginName ?: text(first.displayTitleRes))
        for (term in target.aliases) {
            val legacy = filterSettingsSearch(index, term, text, groupTitle).first()
            assertEquals(term, target.action, legacy.action)
            assertEquals(term, target.focus, legacy.focus)
        }
        first.focus
    }
    assertEquals(expected.map { it.focus }, actual)
}
