package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import io.zer0.muse.R
import io.zer0.muse.data.settings.SettingsSearchTerms
import io.zer0.muse.data.settings.ChatTextColorSearchTerms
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
import io.zer0.muse.ui.navigation.SettingsMcpRoute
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
import io.zer0.muse.web.WebSearchProviderCatalog

/** 菜单和页内控件共享的检索条目。原名与别名不参与目标身份的判定。 */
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
    val installedPluginName: String? = null,
    val focus: SettingsSearchFocus? = null,
    val preferred: List<String> = emptyList(),
    val legacyTitles: List<Int> = emptyList(),
    val serviceName: String? = null,
)

/** 面包屑分隔符：分类 › 条目。 */
const val SETTINGS_BREADCRUMB_SEPARATOR: String = " › "

/** 拼搜索结果里的面包屑（分类在前，条目在后）。 */
fun settingsBreadcrumb(groupTitle: String, entryTitle: String): String = groupTitle + SETTINGS_BREADCRUMB_SEPARATOR + entryTitle

/**
 * 按控件名、当前与历史标题、常用说法和路径匹配；两处入口共用排序和去重。
 *
 * 标题、分类名、关键词三处任一命中即可；[titleOf] / [groupTitleOf] 把资源解析交给调用方，
 * 这样同一份过滤逻辑在界面（stringResource）与测试（真资源）里都能跑。
 */
fun filterSettingsSearch(
    records: List<SettingsSearchRecord>,
    query: String,
    titleOf: (Int) -> String,
    groupTitleOf: (SettingsGroupKind) -> String,
): List<SettingsSearchRecord> = filterSettingsSearch(
    records = records,
    query = query,
    labels = SettingsSearchLabels(titleOf = titleOf, groupTitleOf = groupTitleOf),
)

internal fun filterSettingsSearch(
    records: List<SettingsSearchRecord>,
    query: String,
    labels: SettingsSearchLabels,
): List<SettingsSearchRecord> {
    if (query.isBlank()) return records
    return matchSettingsSearch(records, query, labels) {
        listOfNotNull(settingsSearchHomeSection(it), ui106SettingsSearchArea(it))
    }
}

private val whitespace = Regex("[\\s\\p{Z}]+")
private fun normalized(text: String): String = whitespace.replace(text.lowercase(), "")

private data class MatchDestination(
    val action: SettingsEntryAction,
    val control: SettingsSearchFocus?,
    val toggle: SettingsEntryId?,
)

private fun SettingsSearchRecord.destination() =
    MatchDestination(action, focus, entryId.takeIf { action is SettingsEntryAction.Toggle })

private const val SPLIT_MATCH = 10

private data class RankedHit(val record: SettingsSearchRecord, val rank: Int)

internal fun matchSettingsSearch(
    records: List<SettingsSearchRecord>,
    query: String,
    titleOf: (Int) -> String,
    groupTitleOf: (SettingsGroupKind) -> String,
    additionalLabels: (SettingsSearchRecord) -> List<Int>,
): List<SettingsSearchRecord> = matchSettingsSearch(
    records, query, SettingsSearchLabels(titleOf, groupTitleOf), additionalLabels,
)

internal fun matchSettingsSearch(
    records: List<SettingsSearchRecord>,
    query: String,
    labels: SettingsSearchLabels,
    additionalLabels: (SettingsSearchRecord) -> List<Int>,
): List<SettingsSearchRecord> {
    val phrase = normalized(query)
    if (phrase.isEmpty()) return emptyList()
    val words = query.lowercase().split(whitespace).filter(String::isNotEmpty).distinct()
    val ranked = records.mapNotNull { record ->
        val plugin = record.installedPluginName
        val rank = if (plugin != null) {
            // 不把分组、其他插件说明或配置值作为这个实例的检索依据。
            val names = (record.keywords + plugin).map(::normalized)
            when {
                phrase in names -> 5
                words.all { word -> names.any { word in it } } -> 9
                else -> return@mapNotNull null
            }
        } else {
            record.matchRank(phrase, words, labels, additionalLabels)
        }
        rank?.let { RankedHit(record, it) }
    }
    // 完整名称已有精确结果时，不再把分散在多个上级分类里的单词拼成另一个目标。
    val exact = words.size > 1 && ranked.any { it.rank <= 4 }
    return ranked.asSequence()
        .filterNot { exact && it.rank == SPLIT_MATCH }
        .sortedBy { it.rank }
        .distinctBy { it.record.destination() }
        .map { it.record }
        .toList()
}

private fun SettingsSearchRecord.matchRank(
    phrase: String,
    words: List<String>,
    labels: SettingsSearchLabels,
    additionalLabels: (SettingsSearchRecord) -> List<Int>,
): Int? {
    val titles = listOfNotNull(serviceName, labels.titleOf(displayTitleRes), labels.titleOf(titleRes)).map(::normalized)
    val primary = preferred.map(::normalized)
    val aliases = (listOf(titleRes, displayTitleRes) + legacyTitles).distinct()
        .flatMap { labels.aliasOf(it) } + legacyTitles.map(labels.titleOf)
    val names = aliases.map(::normalized)
    val related = when {
        entryId == SettingsEntryId.DATA_IMPORT -> SettingsSearchTerms.relatedImport
        action == SettingsEntryAction.Navigate(SettingsExperimentsRoute) -> SettingsSearchTerms.relatedExperiments
        else -> emptyList()
    }
    val terms = (keywords + related).map(::normalized)
    val path = settingsSearchPath(this)
    val parents = (path + additionalLabels(this) + listOfNotNull(breadcrumbRes))
        .distinct().flatMap { listOf(labels.titleOf(it)) + labels.aliasOf(it) }
    val oldArea = path.flatMap { SettingsSearchTerms.groupAliases[it].orEmpty() }
    val category = (parents + oldArea + labels.groupTitleOf(group) + labels.groupAliasOf(group)).map(::normalized)
    if (phrase in titles) return if (focus != null) 0 else 1
    if (phrase in primary) return 2
    if (phrase in names) return 3
    if (entryId == SettingsEntryId.DATA_IMPORT && phrase in related) return 7
    if (phrase in terms) return 4
    if (titles.any { phrase in it }) return 6
    if ((terms + primary + names).any { phrase in it }) return 7
    if (category.any { phrase in it }) return 8
    return SPLIT_MATCH.takeIf {
        words.all { word ->
            titles.any { word in it } || terms.any { word in it } || primary.any { word in it } ||
                names.any { word in it } || category.any { word in it }
        }
    }
}

/** 搜索索引：分类清单里的条目 + 只做搜索直达的页内设置。 */
object SettingsSearchCatalog {

    val records: List<SettingsSearchRecord> =
        SettingsCatalog.groups.flatMap { group ->
            group.entries
                .filter(SettingsEntrySpec::isAvailable)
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
        }.map(::withSearchNames) + SettingsSearchExtras.records + ui106MemoryExperimentRecord

    fun installedPlugin(id: String, name: String, provider: Boolean = false): SettingsSearchRecord =
        SettingsSearchRecord(
            titleRes = R.string.muse_plugins_manage,
            keywords = listOf(id),
            group = SettingsGroupKind.TOOLS,
            action = SettingsEntryAction.Navigate(InstalledPluginRoute(id, provider)),
            icon = SettingsCatalog.group(SettingsGroupKind.TOOLS).icon,
            breadcrumbRes = R.string.muse_plugins_manage,
            installedPluginName = name.ifBlank { id },
            focus = SettingsSearchFocus.InstalledPlugin,
        )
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
            focus = SettingsSearchFocus.Feedback,
        ),
        record(
            R.string.feedback_type_experience,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(SettingsAboutRoute),
            listOf("体验反馈", "experience feedback", "product feedback", "tiyanfankui"),
            focus = SettingsSearchFocus.Experience,
        ),
        record(
            R.string.assistant_default_title,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(AssistantsRoute),
            listOf("默认助手", "default assistant", "morenzhushou"),
            focus = SettingsSearchFocus.DefaultAssistant,
        ),
        record(
            R.string.author_support_title,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(SettingsAboutRoute),
            listOf("support", "赞赏"),
            focus = SettingsSearchFocus.Support,
        ),
        record(
            R.string.settings_about_auto_update,
            SettingsGroupKind.ABOUT,
            SettingsEntryAction.Navigate(SettingsAboutRoute),
            listOf("auto update", "自动更新", "自动检查更新"),
            focus = SettingsSearchFocus.AutoUpdate,
        ),
        record(
            R.string.settings_chat_quick_customize,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("快捷操作"),
            focus = SettingsSearchFocus.QuickActions,
        ),
        record(
            R.string.settings_chat_classic_conversation_header,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("经典顶栏", "三岛", "陪伴天数", "classic header", "conversation header"),
            focus = SettingsSearchFocus.ClassicConversationHeader,
        ),
        record(
            R.string.settings_chat_fast_reply,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("fast reply"),
            focus = SettingsSearchFocus.FastReply,
        ),
        record(
            R.string.settings_chat_haptic,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("振动", "震动", "触觉反馈", "打字震动", "haptics", "vibration"),
            focus = SettingsSearchFocus.Haptic,
        ),
        record(
            R.string.settings_chat_predictive_back,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("predictive back"),
            focus = SettingsSearchFocus.PredictiveBack,
        ),
        record(
            R.string.settings_chat_tool_rounds,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("tool rounds"),
            focus = SettingsSearchFocus.ToolRounds,
        ),
        record(
            R.string.settings_chat_show_process_results,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("思考结果", "工具结果", "结果预览", "思考过程中展示结果", "显示工具结果预览", "思考过程", "process results", "tool results", "reasoning results"),
            focus = SettingsSearchFocus.ProcessResults,
            preferred = listOf("思考结果"),
        ),
        record(
            R.string.settings_chat_show_model,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("显示模型名", "模型名", "聊天模型名", "普通聊天", "群聊", "model name", "show model name"),
            focus = SettingsSearchFocus.ChatModel,
            preferred = listOf("显示模型名"),
        ),
        record(
            R.string.agent_show_model_name,
            SettingsGroupKind.ASSISTANTS,
            SettingsEntryAction.Navigate(SettingsAgentRoute),
            listOf("显示模型名", "显示回复模型名", "模型名", "助手专聊", "Agent", "BOT", "model name", "show model name"),
            focus = SettingsSearchFocus.AgentModel,
        ),
        appearance(
            R.string.settings_directory_startup,
            AppearanceSection.STARTUP,
            listOf("首页与导航", "启动页面", "启动默认页", "首页", "默认页", "start page", "default tab", "qidong", "morenye"),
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
            focus = SettingsSearchFocus.UserTextColor,
        ).copy(breadcrumbRes = R.string.settings_directory_chat_style),
        appearance(
            R.string.settings_chat_text_color_assistant,
            AppearanceSection.CHAT_STYLE,
            ChatTextColorSearchTerms.assistant,
            focus = SettingsSearchFocus.AssistantTextColor,
        ).copy(breadcrumbRes = R.string.settings_directory_chat_style),
        appearance(
            R.string.settings_chat_mood_background,
            AppearanceSection.CHAT_STYLE,
            listOf("心情背景", "心情卡", "思考过程背景", "半透明", "mood background", "mood card", "reasoning background"),
            focus = SettingsSearchFocus.MoodBackground,
        ),
        record(
            R.string.settings_paper_profile,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(AccountRoute),
            listOf("编辑个人资料", "个人资料", "头像", "昵称", "账户", "profile", "avatar", "nickname", "account", "touxiang", "nicheng"),
            preferred = listOf("头像", "个人资料", "编辑个人资料"),
        ),
        record(
            R.string.settings_paper_restore,
            SettingsGroupKind.DATA_STORAGE,
            SettingsEntryAction.Navigate(SettingsDataRoute),
            listOf("导入备份", "从备份恢复", "恢复备份", "恢复数据", "导入 Mulin 备份", "huifushuju", "hfsj", "还原", "restore", "backup", "huifu", "huanyuan"),
            focus = SettingsSearchFocus.ImportBackup,
            preferred = listOf("恢复数据", "恢复备份", "导入备份", "huifushuju", "hfsj"),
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
            focus = SettingsSearchFocus.PetAppearance,
        ),
        record(
            R.string.desktop_pet_size,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.SIZE.ordinal)),
            listOf("桌宠大小", "桌宠尺寸", "桌宠滑杆", "pet size", "pet scale", "zhuochongdaxiao"),
            focus = SettingsSearchFocus.PetSize,
        ),
        record(
            R.string.desktop_pet_shortcuts,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsDesktopPetRoute(DesktopPetSection.SHORTCUTS.ordinal)),
            listOf("桌宠快捷项", "桌宠快捷方式", "桌宠点击动作", "桌宠打开应用", "点击小聆", "pet shortcuts", "pet tap action", "pet open app", "zhuochongkuaijie", "zhuochongdianji"),
            focus = SettingsSearchFocus.PetShortcuts,
        ),
        appearance(
            R.string.settings_launcher_icon_title,
            AppearanceSection.LAUNCHER,
            listOf("桌面图标", "启动图标", "launcher icon", "app icon", "tubiao", "zhuomiantubiao"),
        ),
        appearance(
            R.string.settings_paper_palette,
            AppearanceSection.DISPLAY,
            listOf("显示与配色", "主题", "主题配色", "配色", "深色", "浅色", "暗黑", "AMOLED", "颜色", "zhuti", "peise", "shense", "qianse", "anhe", "yase", "zt", "ps", "ss", "qs"),
        ),
        appearance(
            R.string.settings_chat_message_font_size,
            AppearanceSection.CHAT_STYLE,
            listOf("消息字号", "消息字体大小", "聊天字号", "字号", "message text size", "message font size", "xiaoxizihao"),
            focus = SettingsSearchFocus.MessageFontSize,
        ),
        appearance(
            R.string.settings_screen_entry_font_size,
            AppearanceSection.TEXT,
            listOf("字号", "字号与字体", "字体大小", "文字大小", "字体", "字太小", "字太大", "大字体", "放大文字", "custom font", "font size", "text size", "larger text", "文字サイズ", "글자 크기", "tamaño de letra", "tamanho do texto", "размер текста", "ziti", "zihao", "ztdx", "zt"),
            focus = SettingsSearchFocus.InterfaceFontSize,
            preferred = SettingsSearchTerms.textSize,
        ),
        appearance(
            R.string.settings_paper_display_mode,
            AppearanceSection.DISPLAY,
            listOf("主题模式", "深色模式", "shensemoshi", "浅色", "深色", "跟随系统", "夜间模式", "黑夜模式", "dark mode", "night mode", "light mode", "modo oscuro", "ダークモード", "zhutimoshi", "qianse", "shense", "genshixitong", "ztms", "qs", "ss", "gsxt"),
            focus = SettingsSearchFocus.DisplayMode,
            preferred = SettingsSearchTerms.colorMode,
        ),
        appearance(
            R.string.settings_theme_dynamic_color,
            AppearanceSection.DISPLAY,
            listOf("动态取色", "取色", "壁纸", "系统配色", "dynamic color", "dongtaiquse", "quse", "dtqs", "qs", "bz"),
            focus = SettingsSearchFocus.SystemPalette,
        ),
        appearance(
            R.string.settings_theme_high_contrast,
            AppearanceSection.DISPLAY,
            listOf("高对比度", "高对比", "看不清", "增强对比", "high contrast", "alto contraste", "ハイコントラスト", "고대비", "высокая контрастность"),
            focus = SettingsSearchFocus.HighContrast,
        ),
        appearance(
            R.string.settings_theme_liquid_glass,
            AppearanceSection.MATERIALS,
            listOf("液态玻璃", "通透", "柔雾", "不透明度", "背景模糊", "折射", "边缘高光", "关透明", "关闭玻璃", "毛玻璃", "liquid glass", "opacity", "blur", "refraction", "highlights", "yetaiboli"),
        ),
        appearance(
            R.string.settings_screen_entry_scheduled_theme,
            AppearanceSection.DISPLAY,
            listOf("定时切换", "自动切换", "深色模式", "夜间模式", "dark mode", "night mode", "dingshiqiehuan", "zidongqiehuan", "shensemoshi", "dsqh", "zdqh", "ssms"),
            focus = SettingsSearchFocus.ScheduledTheme,
        ),
        appearance(
            R.string.settings_home_layout_title,
            AppearanceSection.STARTUP,
            listOf("首页布局", "首页样式", "极简抽屉", "经典三页", "抽屉", "shouyebuju", "chouti", "sybj", "ct"),
            focus = SettingsSearchFocus.Layout,
        ),
        appearance(
            R.string.settings_theme_language,
            AppearanceSection.LANGUAGE,
            listOf("界面语言", "应用语言", "语言设置", "language", "locale", "yuyan"),
        ),
        record(
            R.string.settings_asr_local_model_entry_title,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsOfflineSpeechModelsRoute),
            listOf("离线语音", "离线识别", "本地语音识别", "离线听写", "断网语音转文字", "offline speech", "offline dictation", "local speech recognition", "オフライン音声認識", "reconocimiento de voz sin conexión"),
            preferred = listOf("离线语音"),
        ),
        record(
            R.string.settings_screen_entry_tts_speed,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsMediaRoute),
            listOf("TTS", "语速", "speech rate", "yusu", "ys"),
            focus = SettingsSearchFocus.SpeechRate,
        ),
        record(
            R.string.settings_media_pitch,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsMediaRoute),
            listOf("音高", "yingao", "yg", "pitch", "TTS pitch"),
            focus = SettingsSearchFocus.Pitch,
        ),
        record(
            R.string.settings_media_tts_voice_selector,
            SettingsGroupKind.MEDIA,
            SettingsEntryAction.Navigate(SettingsMediaRoute),
            listOf("声音", "语音", "voice", "shengyin", "yuyin", "sy", "yy"),
            focus = SettingsSearchFocus.Voice,
        ),
        record(
            R.string.settings_screen_entry_api_key,
            SettingsGroupKind.MODELS,
            SettingsEntryAction.Navigate(SettingsModelRoute),
            listOf("API Key", "密钥", "key", "token", "凭证", "apiKey", "miyao", "pingzheng"),
            focus = SettingsSearchFocus.ApiKey,
        ),
        record(
            R.string.settings_memory_custom_compress_prompt,
            SettingsGroupKind.MODELS,
            SettingsEntryAction.Navigate(SettingsTaskRoutingRoute),
            listOf("压缩", "压缩提示词", "上下文压缩", "自定义提示词", "yasuo", "yasuotishici", "shangwen", "ystc", "ys"),
            focus = SettingsSearchFocus.CompressPrompt,
        ),
        record(
            R.string.settings_screen_entry_memory_toggle,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsMemoryConfigRoute),
            listOf("记忆开关", "记忆", "开关", "启用记忆系统", "不要读记忆", "关闭记忆", "jiyi", "kaiguan", "qiyong", "jy", "kg", "qyjy"),
            focus = SettingsSearchFocus.MemoryEnabled,
        ),
        record(
            R.string.settings_screen_entry_rag_model,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsRagRoute),
            listOf("检索模型", "本地知识库", "local knowledge base", "RAG模型", "jiansuomoxing", "ragmoxing", "jsmx", "ragmx"),
            focus = SettingsSearchFocus.RetrievalModel,
        ),
        record(
            R.string.settings_screen_entry_chunking,
            SettingsGroupKind.MEMORY,
            SettingsEntryAction.Navigate(SettingsRagRoute),
            listOf("分块参数", "分段", "分块", "策略", "fenduan", "fenkuai", "celve", "fd", "fk", "cl"),
            focus = SettingsSearchFocus.Chunking,
        ),
        record(
            R.string.terminal_title,
            SettingsGroupKind.TOOLS,
            SettingsEntryAction.Navigate(TerminalRoute),
            listOf("打开终端", "终端", "命令行", "shell", "terminal", "zhongduan", "minglinghang"),
        ),
        record(
            R.string.settings_web_search_mode_auto,
            SettingsGroupKind.CONNECTION,
            SettingsEntryAction.Navigate(SettingsWebSearchRoute),
            listOf("搜索模式", "自动优先模型搜索", "search mode", "prefer model search", "sousuomoshi"),
            focus = SettingsSearchFocus.WebMode,
        ).copy(legacyTitles = listOf(R.string.settings_web_search_mode)),
        record(
            R.string.settings_web_search_engine,
            SettingsGroupKind.CONNECTION,
            SettingsEntryAction.Navigate(SettingsWebSearchRoute),
            listOf("搜索服务", "搜索引擎", "Bing", "Jina", "SearXNG", "sousuoyinqing", "ssyq"),
            focus = SettingsSearchFocus.Engine,
            preferred = listOf("搜索引擎"),
        ),
        record(
            R.string.settings_memory_keep_awake,
            SettingsGroupKind.AUTOMATION,
            SettingsEntryAction.Navigate(KeepAliveSettingsRoute),
            listOf(
                "保持唤醒", "唤醒", "wakelock", "不休眠", "常亮", "keep awake", "baochihuanxing",
                "huanxing", "buxiumian", "changliang", "bchx", "hx", "bxm", "cl",
            ),
            focus = SettingsSearchFocus.KeepAwake,
        ),
        record(
            R.string.settings_agent_boot_section,
            SettingsGroupKind.AUTOMATION,
            SettingsEntryAction.Navigate(KeepAliveSettingsRoute),
            listOf(
                "开机自启", "开机自启动", "自启", "自启动", "开机", "boot", "auto launch", "BootReceiver",
                "kaijiziqi", "ziqi", "zidong", "kaiji", "kjzq", "zq", "zdd", "kj",
            ),
            focus = SettingsSearchFocus.AutoLaunch,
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
            listOf("协作团队", "协作助手", "多 Agent 协作", "协作", "多助手", "团队", "xiezhuo", "duozhushou", "tuandui", "xz", "dzs", "td"),
        ),
        record(
            R.string.settings_chat_streaming,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("流式", "流式响应", "实时输出", "liushi", "liushixiangying", "shishishuchu", "ls", "lsxy", "sssc"),
            focus = SettingsSearchFocus.Streaming,
        ),
        record(
            R.string.settings_screen_entry_enter_send,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("回车键发送消息", "回车发送", "回车", "发送", "huichefasong", "huiche", "fasong", "hcfs", "hc", "fs"),
            focus = SettingsSearchFocus.EnterSend,
        ),
        record(
            R.string.settings_screen_entry_auto_scroll,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("自动滚动到底部", "自动滚动", "滚动", "zidonggundong", "gundong", "zdgd", "gd"),
            focus = SettingsSearchFocus.AutoScroll,
        ),
        record(
            R.string.chat_deep_thinking_cd,
            SettingsGroupKind.MODELS,
            SettingsEntryAction.Navigate(SettingsTaskRoutingRoute),
            listOf("深度思考", "默认深度思考", "shendusikao", "morethorough", "sds", "sdsz"),
            focus = SettingsSearchFocus.DefaultThinking,
        ),
        record(
            R.string.settings_screen_entry_timestamps,
            SettingsGroupKind.GENERAL,
            SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("时间戳", "timestamp", "shijianchuo", "sjc", "聊天时间戳"),
            focus = SettingsSearchFocus.Timestamp,
        ),
        record(
            R.string.settings_screen_entry_proxy_switch,
            SettingsGroupKind.CONNECTION,
            SettingsEntryAction.Navigate(SettingsProxyRoute),
            listOf("代理开关", "启用代理", "代理", "开关", "Proxy", "daili", "kaiguan", "dl", "kg"),
            focus = SettingsSearchFocus.Proxy,
        ),
        record(
            R.string.settings_backup_cloud_title,
            SettingsGroupKind.DATA_STORAGE,
            SettingsEntryAction.Navigate(SettingsCloudBackupRoute()),
            listOf("云备份", "恢复数据", "恢复备份", "备份", "S3", "WebDAV", "yunbeifen", "beifen", "ybf", "bf"),
            preferred = listOf("云备份"),
        ),
        record(
            R.string.diagnostic_export_title,
            SettingsGroupKind.DEVELOPER,
            SettingsEntryAction.Action(SettingsActionId.EXPORT_DIAGNOSTICS),
            listOf("分享诊断包", "导出 ZIP 预览", "诊断", "导出", "日志", "diagnostic", "export", "zhenduan", "daochu", "rizhi", "zd", "dc", "rz"),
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
        record(
            R.string.settings_chat_force_reasoning, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("强制思考", "强制请求", "强制返回思考", "force reasoning", "qiangzhifanhuisikao"),
            focus = SettingsSearchFocus.ForceReasoning,
        ),
        record(
            R.string.thinking_global_level, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("强制档位", "思考档位", "强制思考档位", "reasoning level"),
            focus = SettingsSearchFocus.ReasoningLevel,
        ),
        record(
            R.string.settings_chat_show_reasoning, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("思考过程", "显示思考过程", "普通聊天", "show reasoning", "sikaoguocheng"),
            focus = SettingsSearchFocus.Thinking,
            preferred = listOf("思考过程", "显示思考过程", "普通聊天", "show reasoning", "sikaoguocheng"),
        ),
        record(
            R.string.settings_chat_group_show_reasoning, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("群聊思考过程", "群聊显示思考过程", "group reasoning"),
            focus = SettingsSearchFocus.GroupThinking,
        ),
        record(
            R.string.bot98_think_show_summary, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsAgentRoute),
            listOf("助手专聊思考过程", "助手思考摘要", "assistant reasoning"),
            focus = SettingsSearchFocus.AgentThinking,
        ),
        record(
            R.string.chat_show_process, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("显示过程", "过程卡", "show process"),
            focus = SettingsSearchFocus.Process,
        ),
        record(
            R.string.ux91_fallback_combine_thinking_and_operations, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("合并显示思考与操作", "合并思考过程", "combine thinking and operations"),
            focus = SettingsSearchFocus.Combine,
        ),
        record(
            R.string.settings_chat_24h, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("24小时", "24小时制", "24xiaoshi", "24 hour clock", "24-hour", "时间格式", "24h"),
            focus = SettingsSearchFocus.TimeFormat,
            preferred = listOf("24小时", "24小时制", "24xiaoshi", "24 hour clock", "24-hour", "时间格式", "24h"),
        ),
        record(
            R.string.settings_chat_show_composer_send_disclosure, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("发送前", "发送前的模型提示", "before sending", "fasongqian"),
            focus = SettingsSearchFocus.SendNotice,
            preferred = listOf("发送前", "发送前的模型提示", "before sending", "fasongqian"),
        ),
        record(
            R.string.settings_memory_reply_notification, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("通知", "回复通知", "reply notification", "tongzhi"),
            focus = SettingsSearchFocus.ReplyNotification,
            preferred = listOf("通知", "回复通知", "reply notification", "tongzhi"),
        ),
        record(
            R.string.settings_shared_default_model, SettingsGroupKind.MODELS, SettingsEntryAction.Navigate(SettingsTaskRoutingRoute),
            listOf("默认模型", "共享默认模型", "default model", "morenmoxing"),
            focus = SettingsSearchFocus.ShareDefault,
            preferred = listOf("默认模型", "共享默认模型", "default model", "morenmoxing"),
        ),
        record(
            R.string.settings_rag_similarity_threshold, SettingsGroupKind.MEMORY, SettingsEntryAction.Navigate(SettingsRagRoute),
            listOf("相似度", "相似度阈值", "xiangsidu", "similarity", "xsd"),
            focus = SettingsSearchFocus.Similarity,
            preferred = listOf("相似度", "相似度阈值", "xiangsidu", "similarity", "xsd"),
        ),
        record(
            R.string.settings_backup_export, SettingsGroupKind.DATA_STORAGE, SettingsEntryAction.Navigate(SettingsDataRoute),
            listOf("导出备份", "导出数据", "export backup", "daochubeifen"),
            focus = SettingsSearchFocus.ExportBackup,
        ),
        record(
            R.string.settings_backup_log_title, SettingsGroupKind.DATA_STORAGE, SettingsEntryAction.Navigate(SettingsDataRoute),
            listOf("本机快照", "本机数据库快照", "恢复数据", "恢复备份", "local snapshots"),
            focus = SettingsSearchFocus.Snapshots,
        ),
        appearance(
            R.string.settings_chat_background_title, AppearanceSection.CHAT_STYLE,
            SettingsSearchTerms.wallpaper,
            focus = SettingsSearchFocus.Wallpaper,
            preferred = SettingsSearchTerms.wallpaper,
        ),
        record(
            R.string.daily_briefing_notifications, SettingsGroupKind.AUTOMATION, SettingsEntryAction.Navigate(SettingsProactiveRoute),
            listOf("今日拾光通知", "每日简报通知", "daily briefing notifications"),
            focus = SettingsSearchFocus.BriefingNotifications,
        ),
        record(
            R.string.mu316_uisurface_briefing_unread_markers, SettingsGroupKind.GENERAL, SettingsEntryAction.Navigate(SettingsAppearanceRoute),
            listOf("今日拾光未读标记", "每日简报未读", "briefing unread"),
            focus = SettingsSearchFocus.BriefingUnread,
        ),
        record(
            R.string.settings_experiments_parallel_tools_choice, SettingsGroupKind.DEVELOPER, SettingsEntryAction.Navigate(SettingsExperimentsRoute),
            listOf("只读工具并行", "并行工具", "parallel tools"),
            focus = SettingsSearchFocus.Parallel,
        ),
        record(
            R.string.settings_experiments_self_reflection_choice, SettingsGroupKind.DEVELOPER, SettingsEntryAction.Navigate(SettingsExperimentsRoute),
            listOf("自我反思", "self reflection"),
            focus = SettingsSearchFocus.Reflection,
        ),
        record(
            R.string.settings_experiments_force_mood_choice, SettingsGroupKind.DEVELOPER, SettingsEntryAction.Navigate(SettingsExperimentsRoute),
            listOf("强制MOOD输出", "force mood"),
            focus = SettingsSearchFocus.MoodRequest,
        ),
        record(
            R.string.settings_experiments_debug_mode_choice, SettingsGroupKind.DEVELOPER, SettingsEntryAction.Navigate(SettingsExperimentsRoute),
            listOf("调试模式", "debug mode"),
            focus = SettingsSearchFocus.Logging,
        ),
        record(
            R.string.settings_browser_search_title, SettingsGroupKind.CONNECTION, SettingsEntryAction.Navigate(SettingsBrowserRoute),
            listOf("地址栏搜索", "浏览器搜索", "address bar search"),
            focus = SettingsSearchFocus.AddressBar,
            preferred = listOf("地址栏搜索", "浏览器搜索", "address bar search"),
        ),
        record(
            R.string.data_management_clear_cache, SettingsGroupKind.DATA_STORAGE, SettingsEntryAction.Navigate(DataManagementRoute),
            listOf("清理缓存", "管理缓存", "清除缓存", "clear cache", "qinglihuancun"),
            focus = SettingsSearchFocus.Cache,
            preferred = listOf("清理缓存", "管理缓存", "清除缓存", "clear cache", "qinglihuancun"),
        ),
        record(
            R.string.muse_plugins_market_title, SettingsGroupKind.TOOLS, SettingsEntryAction.Navigate(PluginManageRoute),
            listOf("插件市场", "plugin market", "chajianshichang"),
            focus = SettingsSearchFocus.Market,
            preferred = listOf("插件市场", "plugin market", "chajianshichang"),
        ),
        record(
            R.string.settings_chat_performance_mode, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("性能模式", "performance mode"),
            focus = SettingsSearchFocus.Preferences,
        ),
        record(
            R.string.settings_chat_token_estimate, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("Token估算", "token estimate"),
            focus = SettingsSearchFocus.TokenEstimate,
        ),
        record(
            R.string.settings_chat_show_tool_calls, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("工具步骤", "显示工具调用", "tool calls"),
            focus = SettingsSearchFocus.ToolSteps,
            preferred = listOf("工具步骤"),
        ),
        record(
            R.string.settings_chat_reasoning_expand, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("默认展开思考过程", "默认展开思考", "expand thinking"),
            focus = SettingsSearchFocus.Expansion,
        ),
        record(
            R.string.settings_chat_prefer_card_output, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(SettingsChatRoute),
            listOf("偏好卡片输出", "prefer card output"),
            focus = SettingsSearchFocus.CardOutput,
        ),
        record(
            R.string.ui106_permissions_send, SettingsGroupKind.PRIVACY_SECURITY,
            SettingsEntryAction.Navigate(SettingsPermissionWizardRoute),
            listOf("系统权限", "通知权限", "发出通知", "发送通知", "系统通知", "system notifications"),
            focus = SettingsSearchFocus.SystemNotifications,
            preferred = listOf("通知权限", "系统权限"),
        ),
        record(
            R.string.settings_assistant_lorebook, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(LorebooksRoute),
            listOf("世界书", "lorebook"),
        ),
        record(
            R.string.settings_assistant_worldbook, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(WorldbookRoute),
            listOf("动态世界书", "worldbook"),
        ),
        record(
            R.string.settings_assistant_prompt_injection, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(PromptInjectionsRoute),
            listOf("模式提示词", "模式注入", "prompt injection"),
        ),
        record(
            R.string.settings_assistant_favorites, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(FavoritesRoute),
            listOf("收藏夹", "favorites"),
        ),
        record(
            R.string.settings_assistant_quick_messages, SettingsGroupKind.ASSISTANTS, SettingsEntryAction.Navigate(QuickMessagesRoute),
            listOf("快捷消息", "quick messages"),
        ),
        record(
            R.string.memory_space_manage_title, SettingsGroupKind.MEMORY, SettingsEntryAction.Navigate(SettingsMemorySpaceRoute),
            listOf("记忆空间管理", "manage memory space"),
        ),
        record(
            R.string.resource_models_tab, SettingsGroupKind.MODELS, SettingsEntryAction.Navigate(SettingsLocalModelsRoute),
            listOf("本地模型", "local models", "bendimoxing"),
        ),
    ) + WebSearchProviderCatalog.selectableTypes.map { service ->
        record(
            if (service == "Auto") R.string.settings_search_auto_provider else R.string.settings_web_search_provider_list_title,
            SettingsGroupKind.CONNECTION,
            SettingsEntryAction.Navigate(SettingsWebSearchProviderRoute(service)),
            listOf(service),
            focus = SettingsSearchFocus.AutoService.takeIf { service == "Auto" },
            preferred = listOf(service),
        ).copy(serviceName = service.takeUnless { it == "Auto" }, breadcrumbRes = R.string.settings_screen_web_search)
    }

    private fun record(
        @StringRes titleRes: Int,
        group: SettingsGroupKind,
        action: SettingsEntryAction,
        keywords: List<String>,
        focus: SettingsSearchFocus? = null,
        preferred: List<String> = emptyList(),
    ): SettingsSearchRecord = SettingsSearchRecord(
        titleRes = titleRes,
        displayTitleRes = when (titleRes) {
            R.string.settings_paper_restore -> R.string.settings_backup_import
            R.string.settings_screen_entry_memory_toggle -> R.string.settings_assistant_memory_enable
            R.string.settings_screen_entry_proxy_switch -> R.string.proxy_enable
            R.string.settings_agent_boot_section -> R.string.settings_memory_auto_launch
            R.string.terminal_title -> R.string.runtime_open_terminal
            R.string.settings_screen_entry_tts_speed -> R.string.settings_media_speech_rate
            R.string.settings_screen_entry_collab -> R.string.settings_agent_collab_team
            R.string.chat_deep_thinking_cd -> R.string.settings_chat_default_deep_thinking
            R.string.settings_paper_profile -> R.string.settings_directory_edit_profile
            R.string.settings_web_search_engine -> R.string.settings_web_search_provider_list_title
            R.string.settings_chat_show_process_results -> R.string.settings141_chat_process_results
            R.string.settings_screen_entry_enter_send -> R.string.settings_chat_enter_send
            R.string.settings_screen_entry_auto_scroll -> R.string.settings_chat_auto_scroll
            R.string.settings_screen_entry_timestamps -> R.string.settings_chat_show_timestamp
            R.string.settings_screen_entry_chunking -> R.string.settings_rag_chunk_params_section
            else -> titleRes
        },
        keywords = keywords,
        group = group,
        action = action,
        focus = focus,
        preferred = preferred,
        icon = SettingsCatalog.group(group).icon,
        breadcrumbRes = when ((action as? SettingsEntryAction.Navigate)?.route) {
            AccountRoute, SettingsDesktopPetRoute() -> R.string.settings_directory_app
            is SettingsDesktopPetRoute -> R.string.desktop_pet_title
            SettingsChatRoute, StickerSettingsRoute -> R.string.settings_paper_chat
            SettingsAgentRoute -> SettingsDirectory.title(SettingsEntryId.AGENT)
            SettingsMediaRoute -> R.string.settings_paper_media
            SettingsWebSearchRoute -> R.string.settings_screen_web_search
            SettingsModelRoute, SettingsTaskRoutingRoute -> R.string.settings_directory_models
            SettingsDataRoute, SettingsCloudBackupRoute() -> R.string.settings_screen_data_backup
            PromptTemplateManagerRoute -> R.string.settings_assistant_resources_title
            else -> SettingsDirectory.title(group)
        },
    )

    private fun appearance(
        @StringRes titleRes: Int,
        section: AppearanceSection,
        keywords: List<String>,
        focus: SettingsSearchFocus? = null,
        preferred: List<String> = emptyList(),
    ) = SettingsSearchRecord(
        focus = focus,
        preferred = preferred,
        displayTitleRes = when (titleRes) {
            R.string.settings_screen_entry_font_size -> R.string.settings141_chat_interface_size
            R.string.settings_screen_entry_scheduled_theme -> R.string.settings_theme_schedule
            R.string.settings_paper_palette -> R.string.settings_directory_display
            else -> titleRes
        },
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
