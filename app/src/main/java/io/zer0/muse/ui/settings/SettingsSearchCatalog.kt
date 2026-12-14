package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.R
import io.zer0.muse.data.settings.ChatTextColorSearchTerms
import io.zer0.muse.ui.navigation.AccountRoute
import io.zer0.muse.ui.navigation.ComponentGalleryRoute
import io.zer0.muse.ui.navigation.DailyBriefingRoute
import io.zer0.muse.ui.navigation.KeepAliveSettingsRoute
import io.zer0.muse.ui.navigation.LicensesRoute
import io.zer0.muse.ui.navigation.PluginManageRoute
import io.zer0.muse.ui.navigation.PromptTemplateManagerRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAgentRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
import io.zer0.muse.ui.navigation.SettingsDesktopPetRoute
import io.zer0.muse.ui.navigation.SettingsLiquidGlassRoute
import io.zer0.muse.ui.navigation.SettingsMcpRoute
import io.zer0.muse.ui.navigation.SettingsMediaRoute
import io.zer0.muse.ui.navigation.SettingsMemoryConfigRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsMultiAgentRoute
import io.zer0.muse.ui.navigation.SettingsProxyRoute
import io.zer0.muse.ui.navigation.SettingsRagRoute
import io.zer0.muse.ui.navigation.SettingsTaskRoutingRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import io.zer0.muse.ui.navigation.StickerSettingsRoute
import io.zer0.muse.ui.navigation.TerminalRoute

/**
 * 搜索索引里的一条记录。
 *
 * 索引覆盖两类入口：分类页里能看到的条目（来自 [SettingsCatalog]），以及只做搜索直达、
 * 不出现在分类页更深一层的页内设置在 [SettingsSearchExtras] 里的条目。
 * [group] 永远是 14 个一级分类之一，界面上用它拼面包屑。
 */
data class SettingsSearchRecord(
    @StringRes val titleRes: Int,
    val keywords: List<String>,
    val group: SettingsGroupKind,
    val action: SettingsEntryAction,
    /** 结果行的图标：条目自带图标，只做搜索直达的页内设置用所属分类的图标。 */
    val icon: ImageVector,
    /** 分类页里对应行的 id:搜索命中开关时用它做定位与高亮;页内附加项没有对应行,留空。 */
    val entryId: SettingsEntryId? = null,
    @StringRes val displayTitleRes: Int = titleRes,
    @StringRes val breadcrumbRes: Int? = null,
)

/** 面包屑分隔符：分类 › 条目。 */
const val SETTINGS_BREADCRUMB_SEPARATOR: String = " › "

/** 拼搜索结果里的面包屑（分类在前，条目在后）。 */
fun settingsBreadcrumb(groupTitle: String, entryTitle: String): String = groupTitle + SETTINGS_BREADCRUMB_SEPARATOR + entryTitle

/**
 * 按关键词过滤搜索索引。
 *
 * 标题、分类名、关键词三处任一命中即可；[titleOf] / [groupTitleOf] 把资源解析交给调用方，
 * 这样同一份过滤逻辑在界面（stringResource）与测试（真资源）里都能跑。
 */
fun filterSettingsSearch(
    records: List<SettingsSearchRecord>,
    query: String,
    titleOf: (Int) -> String,
    groupTitleOf: (SettingsGroupKind) -> String,
): List<SettingsSearchRecord> {
    if (query.isBlank()) return records
    val needle = query.trim().lowercase()
    return records.filter { record ->
        titleOf(record.titleRes).lowercase().contains(needle) ||
            titleOf(record.displayTitleRes).lowercase().contains(needle) ||
            record.breadcrumbRes?.let { titleOf(it).lowercase().contains(needle) } == true ||
            groupTitleOf(record.group).lowercase().contains(needle) ||
            record.keywords.any { keyword -> keyword.lowercase().contains(needle) }
    }.sortedBy { record ->
        when {
            titleOf(record.displayTitleRes).equals(needle, ignoreCase = true) ||
                titleOf(record.titleRes).equals(needle, ignoreCase = true) -> 0
            record.keywords.any { it.equals(needle, ignoreCase = true) } -> 1
            titleOf(record.displayTitleRes).contains(needle, ignoreCase = true) -> 2
            else -> 3
        }
    }
}

/** 搜索索引：分类清单里的条目 + 只做搜索直达的页内设置。 */
object SettingsSearchCatalog {

    val records: List<SettingsSearchRecord> =
        SettingsCatalog.groups.flatMap { group ->
            group.entries
                // 小手机总闸关掉时路由不存在；留在索引里等于给用户一个点了没有落地页的按钮。
                .filter { entry ->
                    entry.id != SettingsEntryId.MINIPHONE || io.zer0.muse.feature.FeatureFlags.MINI_PHONE
                }
                .map { entry ->
                    SettingsSearchRecord(
                        titleRes = entry.titleRes,
                        keywords = entry.keywords,
                        group = SettingsCatalog.browseGroup(entry.id, group.kind),
                        action = entry.action,
                        icon = entry.icon,
                        entryId = entry.id,
                        displayTitleRes = SettingsDirectory.title(entry.id),
                        breadcrumbRes = SettingsDirectory.breadcrumb(entry.id),
                    )
                }
        } + SettingsSearchExtras.records
}

/**
 * 只出现在搜索索引里的设置。
 *
 * 这些是某个页面里的具体设置项（字号、流式响应、检索模型等），用户会直接搜它们，
 * 但它们不该在分类页里跟「能点进去的页面」平级，所以不进入 [SettingsCatalog]。
 */
internal object SettingsSearchExtras {

    val records: List<SettingsSearchRecord> = listOf(
        record(
            R.string.daily_briefing_title,
            SettingsGroupKind.AUTOMATION,
            SettingsEntryAction.Navigate(DailyBriefingRoute),
            listOf(
                "每日简报", "每日总结", "今日总结", "daily briefing", "daily summary", "daily recap",
                "毎日のブリーフィング", "ежедневная сводка", "일일 브리핑", "resumen diario", "resumo diário",
            ),
        ),
        record(
            R.string.about_oss_licenses,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(LicensesRoute),
            listOf("license", "开源协议"),
        ),
        record(
            R.string.settings_about_feedback,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(SettingsAboutRoute),
            listOf("feedback", "反馈"),
        ),
        record(
            R.string.author_support_title,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(SettingsAboutRoute),
            listOf("support", "赞赏"),
        ),
        record(
            R.string.settings_about_auto_update,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(SettingsAboutRoute),
            listOf("auto update"),
        ),
        record(
            R.string.settings_chat_quick_customize,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("快捷操作"),
        ),
        record(
            R.string.settings_chat_fast_reply,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("fast reply"),
        ),
        record(
            R.string.settings_chat_haptic,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("振动", "haptics"),
        ),
        record(
            R.string.settings_chat_predictive_back,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("predictive back"),
        ),
        record(
            R.string.settings_chat_tool_rounds,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("tool rounds"),
        ),
        record(
            R.string.settings_chat_show_model,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("显示模型名", "模型名", "普通聊天", "群聊", "model name", "show model name"),
        ),
        record(
            R.string.agent_show_model_name,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsAgentRoute),
            listOf("显示模型名", "显示回复模型名", "模型名", "助手专聊", "Agent", "BOT", "model name", "show model name"),
        ),
        appearance(
            R.string.settings_directory_startup,
            AppearanceSection.STARTUP,
            listOf("启动页面", "启动默认页", "首页", "默认页", "start page", "default tab", "qidong", "morenye"),
        ),
        appearance(
            R.string.settings_directory_chat_style,
            AppearanceSection.CHAT_STYLE,
            listOf("聊天外观", "聊天背景", "气泡样式", "气泡皮肤", "聊天排版", "chat appearance", "chat background", "bubble style", "无气泡", "no bubble"),
        ),
        appearance(
            R.string.settings_chat_text_color_own,
            AppearanceSection.CHAT_STYLE,
            ChatTextColorSearchTerms.own,
        ).copy(breadcrumbRes = R.string.settings_directory_chat_style),
        appearance(
            R.string.settings_chat_text_color_assistant,
            AppearanceSection.CHAT_STYLE,
            ChatTextColorSearchTerms.assistant,
        ).copy(breadcrumbRes = R.string.settings_directory_chat_style),
        appearance(
            R.string.settings_chat_mood_background,
            AppearanceSection.CHAT_STYLE,
            listOf("心情背景", "心情卡", "思考过程背景", "半透明", "mood background", "mood card", "reasoning background"),
        ),
        record(
            R.string.settings_paper_profile,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(AccountRoute),
            listOf("个人资料", "头像", "昵称", "账户", "profile", "avatar", "nickname", "account", "touxiang", "nicheng"),
        ),
        record(
            R.string.settings_paper_restore,
            SettingsGroupKind.DATA_STORAGE,
            SettingsEntryAction.Navigate(SettingsDataRoute),
            listOf("从备份恢复", "恢复备份", "还原", "restore", "backup", "huifu", "huanyuan"),
        ),
        record(
            R.string.desktop_pet_title,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute()),
            listOf("桌宠", "悬浮桌宠", "小聆", "desktop pet", "floating pet", "zhuochong", "xiaoling"),
        ),
        record(
            R.string.desktop_pet_appearance,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.APPEARANCE.ordinal)),
            listOf("桌宠形象", "桌宠外观", "小沐", "pet appearance", "pet character", "xiaomu", "샤오무", "シャオムー", "Сяому"),
        ),
        record(
            R.string.desktop_pet_size,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.SIZE.ordinal)),
            listOf("桌宠大小", "桌宠尺寸", "桌宠滑杆", "pet size", "pet scale", "zhuochongdaxiao"),
        ),
        record(
            R.string.desktop_pet_shortcuts,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.SHORTCUTS.ordinal)),
            listOf("桌宠快捷项", "桌宠快捷方式", "桌宠点击动作", "桌宠打开应用", "点击小聆", "pet shortcuts", "pet tap action", "pet open app", "zhuochongkuaijie", "zhuochongdianji"),
        ),
        appearance(
            R.string.settings_launcher_icon_title,
            AppearanceSection.LAUNCHER,
            listOf("桌面图标", "启动图标", "launcher icon", "app icon", "tubiao", "zhuomiantubiao"),
        ),
        appearance(
            R.string.settings_paper_palette,
            AppearanceSection.DISPLAY,
            listOf("主题", "配色", "深色", "浅色", "暗黑", "AMOLED", "颜色", "zhuti", "peise", "shense", "qianse", "anhe", "yase", "zt", "ps", "ss", "qs"),
        ),
        appearance(
            R.string.settings_screen_entry_font_size,
            AppearanceSection.TEXT,
            listOf("字号", "字体大小", "字体", "自定义字体", "大小", "custom font", "font size", "ziti", "zihao", "ztdx", "zt"),
        ),
        appearance(
            R.string.settings_paper_display_mode,
            AppearanceSection.DISPLAY,
            listOf("主题模式", "浅色", "深色", "跟随系统", "zhutimoshi", "qianse", "shense", "genshixitong", "ztms", "qs", "ss", "gsxt"),
        ),
        appearance(
            R.string.settings_theme_dynamic_color,
            AppearanceSection.DISPLAY,
            listOf("动态取色", "取色", "壁纸", "高对比度", "high contrast", "dongtaiquse", "quse", "dtqs", "qs", "bz"),
        ),
        appearance(
            R.string.settings_theme_liquid_glass,
            AppearanceSection.MATERIALS,
            listOf("液态玻璃", "通透", "柔雾", "不透明度", "背景模糊", "折射", "边缘高光", "liquid glass", "opacity", "blur", "refraction", "highlights", "yetaiboli"),
        ),
        appearance(
            R.string.settings_screen_entry_scheduled_theme,
            AppearanceSection.DISPLAY,
            listOf("定时切换", "自动切换", "深色模式", "dingshiqiehuan", "zidongqiehuan", "shensemoshi", "dsqh", "zdqh", "ssms"),
        ),
        appearance(
            R.string.settings_home_layout_title,
            AppearanceSection.STARTUP,
            listOf("首页布局", "首页样式", "极简抽屉", "经典三页", "抽屉", "shouyebuju", "chouti", "sybj", "ct"),
        ),
        appearance(
            R.string.settings_theme_language,
            AppearanceSection.LANGUAGE,
            listOf("界面语言", "应用语言", "语言设置", "language", "locale", "yuyan"),
        ),
        record(
            R.string.settings_screen_entry_tts_playback,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsMediaRoute),
            listOf("TTS", "tts", "语音播报", "朗读", "文字转语音", "TextToSpeech", "yuyinbobao", "langdu", "wenzi", "yybb", "ld"),
        ),
        record(
            R.string.settings_screen_entry_tts_speed,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsMediaRoute),
            listOf("TTS", "语速", "音高", "yusu", "yingao", "ys", "yg"),
        ),
        record(
            R.string.settings_media_tts_voice_selector,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsMediaRoute),
            listOf("声音", "语音", "voice", "shengyin", "yuyin", "sy", "yy"),
        ),
        record(
            R.string.settings_screen_entry_api_key,
            SettingsGroupKind.MODELS,
            SettingsEntryAction.Navigate(SettingsModelRoute),
            listOf("API Key", "密钥", "key", "token", "凭证", "apiKey", "miyao", "pingzheng"),
        ),
        record(
            R.string.muse_plugins_manage,
            SettingsGroupKind.TOOLS,
            SettingsEntryAction.Navigate(PluginManageRoute),
            listOf("插件管理", "外部插件", "muse-plugin", "插件包", "导入插件", "chajian", "plugin", "daoruchajian", "cjb", "cjgl"),
        ),
        record(
            R.string.settings_memory_page_title,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsMemoryConfigRoute),
            listOf(
                "记忆", "记忆配置", "记忆设置", "记忆系统", "memory", "jiyi", "jiyipeizhi",
                "jiyishezhi", "jiyixitong", "jy", "jypz", "jysz",
            ),
        ),
        record(
            R.string.settings_memory_custom_compress_prompt,
            SettingsGroupKind.MODELS,
            SettingsEntryAction.Navigate(SettingsTaskRoutingRoute),
            listOf("压缩", "压缩提示词", "上下文压缩", "自定义提示词", "yasuo", "yasuotishici", "shangwen", "ystc", "ys"),
        ),
        record(
            R.string.settings_screen_entry_memory_toggle,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsMemoryConfigRoute),
            listOf("记忆", "开关", "启用记忆系统", "jiyi", "kaiguan", "qiyong", "jy", "kg", "qyjy"),
        ),
        record(
            R.string.settings_screen_entry_rag_model,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsRagRoute),
            listOf("检索模型", "本地知识库", "local knowledge base", "RAG模型", "相似度", "jiansuomoxing", "ragmoxing", "xiangsidu", "jsmx", "ragmx", "xsd"),
        ),
        record(
            R.string.settings_screen_entry_chunking,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsRagRoute),
            listOf("分段", "分块", "策略", "fenduan", "fenkuai", "celve", "fd", "fk", "cl"),
        ),
        record(
            R.string.settings_mcp_title,
            SettingsGroupKind.TOOLS,
            SettingsEntryAction.Navigate(SettingsMcpRoute),
            listOf("MCP", "服务器", "ModelContextProtocol", "fuwuqi", "fwq"),
        ),
        record(
            R.string.terminal_title,
            SettingsGroupKind.TOOLS,
            SettingsEntryAction.Navigate(TerminalRoute),
            listOf("终端", "命令行", "shell", "terminal", "zhongduan", "minglinghang"),
        ),
        record(
            R.string.settings_web_search_engine,
            SettingsGroupKind.CONNECTION,
            SettingsEntryAction.Navigate(SettingsWebSearchRoute),
            listOf("搜索引擎", "Bing", "Jina", "SearXNG", "sousuoyinqing", "ssyq"),
        ),
        record(
            R.string.settings_memory_keep_awake,
            SettingsGroupKind.AUTOMATION,
            SettingsEntryAction.Navigate(KeepAliveSettingsRoute),
            listOf(
                "保持唤醒", "唤醒", "wakelock", "不休眠", "常亮", "keep awake", "baochihuanxing",
                "huanxing", "buxiumian", "changliang", "bchx", "hx", "bxm", "cl",
            ),
        ),
        record(
            R.string.settings_agent_boot_section,
            SettingsGroupKind.AUTOMATION,
            SettingsEntryAction.Navigate(KeepAliveSettingsRoute),
            listOf(
                "开机自启", "自启", "自启动", "开机", "boot", "auto launch", "BootReceiver",
                "kaijiziqi", "ziqi", "zidong", "kaiji", "kjzq", "zq", "zdd", "kj",
            ),
        ),
        record(
            R.string.prompt_template_manager_title,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(PromptTemplateManagerRoute),
            listOf("提示词模板", "提示词", "模板", "prompt", "template", "tishici", "moban", "tsc", "mb"),
        ),
        record(
            R.string.settings_screen_entry_collab,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsMultiAgentRoute()),
            listOf("协作", "多助手", "团队", "xiezhuo", "duozhushou", "tuandui", "xz", "dzs", "td"),
        ),
        record(
            R.string.settings_chat_streaming,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("流式", "流式响应", "实时输出", "liushi", "liushixiangying", "shishishuchu", "ls", "lsxy", "sssc"),
        ),
        record(
            R.string.settings_screen_entry_enter_send,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("回车键发送消息", "回车发送", "回车", "发送", "huichefasong", "huiche", "fasong", "hcfs", "hc", "fs"),
        ),
        record(
            R.string.settings_screen_entry_auto_scroll,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("自动滚动到底部", "自动滚动", "滚动", "zidonggundong", "gundong", "zdgd", "gd"),
        ),
        record(
            R.string.chat_deep_thinking_cd,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("深度思考", "默认深度思考", "shendusikao", "morethorough", "sds", "sdsz"),
        ),
        record(
            R.string.settings_screen_entry_timestamps,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("时间戳", "24小时", "timestamp", "shijianchuo", "24xiaoshi", "sjc"),
        ),
        record(
            R.string.settings_screen_entry_proxy_switch,
            SettingsGroupKind.CONNECTION,
            SettingsEntryAction.Navigate(SettingsProxyRoute),
            listOf("代理", "开关", "Proxy", "daili", "kaiguan", "dl", "kg"),
        ),
        record(
            R.string.settings_backup_cloud_title,
            SettingsGroupKind.DATA_STORAGE,
            SettingsEntryAction.Navigate(SettingsCloudBackupRoute()),
            listOf("云备份", "备份", "S3", "WebDAV", "yunbeifen", "beifen", "ybf", "bf"),
        ),
        record(
            R.string.diagnostic_export_title,
            SettingsGroupKind.DEVELOPER,
            SettingsEntryAction.Action(SettingsActionId.EXPORT_DIAGNOSTICS),
            listOf("诊断", "导出", "日志", "diagnostic", "export", "zhenduan", "daochu", "rizhi", "zd", "dc", "rz"),
        ),
        record(
            R.string.settings_component_gallery,
            SettingsGroupKind.DEVELOPER,
            SettingsEntryAction.Navigate(ComponentGalleryRoute),
            listOf(
                "组件", "画廊", "component gallery", "组件演示", "预览", "设计系统",
                "zujian", "hualang", "zujiandemo", "yulan", "shejixitong",
            ),
        ),
        record(
            R.string.settings_chat_sticker_section,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(StickerSettingsRoute),
            listOf(
                "表情包", "表情", "贴纸", "表情包库", "sticker", "emoji", "biaoqingbao",
                "biaoqing", "tiezhi", "biaoqingbaoku", "bq", "tq", "bqbk",
            ),
        ),
    )

    private fun record(
        @StringRes titleRes: Int,
        group: SettingsGroupKind,
        action: SettingsEntryAction,
        keywords: List<String>,
    ): SettingsSearchRecord = SettingsSearchRecord(
        titleRes = titleRes,
        displayTitleRes = when (titleRes) {
            R.string.settings_screen_entry_enter_send -> R.string.settings_chat_enter_send
            R.string.settings_screen_entry_auto_scroll -> R.string.settings_chat_auto_scroll
            R.string.settings_screen_entry_timestamps -> R.string.settings_chat_show_timestamp
            R.string.settings_screen_entry_chunking -> R.string.settings_rag_chunk_params_section
            else -> titleRes
        },
        keywords = keywords,
        group = group,
        action = action,
        icon = SettingsCatalog.group(group).icon,
        breadcrumbRes = when ((action as? SettingsEntryAction.Navigate)?.route) {
            AccountRoute, SettingsDesktopPetRoute() -> R.string.settings_directory_app
            is SettingsDesktopPetRoute -> R.string.desktop_pet_title
            SettingsChatRoute, StickerSettingsRoute -> R.string.settings_paper_chat
            SettingsAgentRoute -> R.string.ux89_settings_assistant_chat
            SettingsMediaRoute -> R.string.settings_paper_media
            SettingsWebSearchRoute -> R.string.settings_screen_web_search
            SettingsModelRoute, SettingsTaskRoutingRoute -> R.string.settings_directory_models
            SettingsDataRoute, SettingsCloudBackupRoute() -> R.string.settings_screen_data_backup
            PromptTemplateManagerRoute -> R.string.settings_assistant_resources_title
            else -> SettingsDirectory.title(group)
        },
    )

    private fun appearance(@StringRes titleRes: Int, section: AppearanceSection, keywords: List<String>) = SettingsSearchRecord(
        titleRes = titleRes,
        keywords = keywords,
        group = SettingsGroupKind.GENERAL,
        action = SettingsEntryAction.Navigate(
            if (section == AppearanceSection.MATERIALS) SettingsLiquidGlassRoute else SettingsAppearanceSectionRoute(section.name),
        ),
        icon = section.icon,
        breadcrumbRes = when (section) {
            AppearanceSection.STARTUP, AppearanceSection.LANGUAGE -> R.string.settings_directory_app
            AppearanceSection.MATERIALS -> AppearanceSection.DISPLAY.titleRes
            else -> R.string.settings_screen_appearance_label
        },
    )
}
