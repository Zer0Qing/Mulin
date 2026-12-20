package io.zer0.muse.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * 设置检索的跨语言标题别名：切换界面语言后，旧语言的标题仍应搜到同一条设置；
 * 当前语言的精确标题排在别名命中之前；结果去重，插件仍只认原名。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsSearchCrossLanguageTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val records: List<SettingsSearchRecord> = SettingsSearchCatalog.records + ui106MemoryExperimentRecord

    @Test
    fun `english interface still finds settings by their chinese title`() {
        val labels = labels(localized(Locale.US))
        assertEquals(R.string.settings_screen_entry_memory_toggle, match(labels, "记忆开关").first().titleRes)
        assertEquals(R.string.ux89_settings_proactive_reminders, match(labels, "主动提醒").first().titleRes)
        assertEquals(R.string.settings_screen_entry_font_size, match(labels, "字号").first().titleRes)
    }

    @Test
    fun `chinese interface still finds settings by their english title`() {
        val labels = labels(localized(Locale.SIMPLIFIED_CHINESE))
        assertEquals(R.string.settings_screen_entry_memory_toggle, match(labels, "Memory toggle").first().titleRes)
        assertEquals(R.string.ux89_settings_proactive_reminders, match(labels, "Proactive reminders").first().titleRes)
        assertEquals(R.string.settings_screen_entry_font_size, match(labels, "Font size").first().titleRes)
    }

    @Test
    fun `current language exact title ranks before a cross language alias`() {
        val font = records.first { it.titleRes == R.string.settings_screen_entry_font_size }
        val display = records.first { it.titleRes == R.string.settings_paper_display_mode }
        val labels = SettingsSearchLabels(
            titleOf = { resId ->
                when (resId) {
                    display.titleRes, display.displayTitleRes -> "Display mode"
                    font.titleRes, font.displayTitleRes -> "字号"
                    else -> ""
                }
            },
            groupTitleOf = { "" },
            aliasOf = { resId -> if (resId == font.titleRes) listOf("Display mode") else emptyList() },
        )
        val hits = filterSettingsSearch(listOf(font, display), "Display mode", labels)
        assertEquals(listOf(display, font), hits)
    }

    @Test
    fun `alias cache drops duplicates and titles equal to the current language`() {
        val chinese = localized(Locale.SIMPLIFIED_CHINESE)
        val cache = SettingsSearchTitleCache(
            context = context,
            configuration = chinese.configuration,
            currentOf = { resId -> chinese.getString(resId) },
        )
        records.forEach { record ->
            val current = cache.current(record.titleRes)
            val aliases = cache.aliases(record.titleRes)
            assertTrue("别名不应重复当前语言标题: $current", current !in aliases)
            assertEquals("别名应去重: ${record.titleRes}", aliases.distinct(), aliases)
        }
        assertTrue("Memory toggle" in cache.aliases(R.string.settings_screen_entry_memory_toggle))
    }

    @Test
    fun `cross language matches are deduplicated and multi word search still needs every word`() {
        val zh = labels(localized(Locale.SIMPLIFIED_CHINESE))
        val en = labels(localized(Locale.US))

        val single = filterSettingsSearch(records + records, "记忆开关", zh)
        assertEquals(single.distinct(), single)
        assertEquals(1, single.count { it.titleRes == R.string.settings_screen_entry_memory_toggle })

        val englishPhrase = match(zh, "Memory toggle")
        assertEquals(englishPhrase.distinct(), englishPhrase)
        assertEquals(1, englishPhrase.count { it.titleRes == R.string.settings_screen_entry_memory_toggle })
        assertEquals(R.string.settings_screen_entry_memory_toggle, englishPhrase.first().titleRes)

        val chineseWords = match(en, "记忆 开关")
        assertEquals(1, chineseWords.count { it.titleRes == R.string.settings_screen_entry_memory_toggle })
    }

    @Test
    fun `plugin keeps its original name and does not borrow title aliases`() {
        val plugin = SettingsSearchCatalog.installedPlugin("fixture-reader", "Synthetic Reader")
        val zh = labels(localized(Locale.SIMPLIFIED_CHINESE))
        val en = labels(localized(Locale.US))
        val byName = filterSettingsSearch(records + plugin, "Synthetic Reader", en)
        assertEquals(listOf(plugin), byName)
        assertEquals("Synthetic Reader", byName.single().installedPluginName)
        assertTrue(plugin !in filterSettingsSearch(records + plugin, "插件管理", en))
        assertTrue(plugin !in filterSettingsSearch(records + plugin, "Plugins", zh))
    }

    @Test
    fun `blank query keeps the filter contract and yields no page matches`() {
        val zh = labels(localized(Locale.SIMPLIFIED_CHINESE))
        assertEquals(records, filterSettingsSearch(records, "", zh))
        assertEquals(records, filterSettingsSearch(records, "   ", zh))
        assertTrue(match(zh, "").isEmpty())
        assertTrue(match(zh, "   ").isEmpty())
    }

    @Test
    fun allPublishedLanguagesKeepModeServicePitchAndFontTargetsIndependent() {
        val destinations = listOf(
            R.string.settings_web_search_mode_auto to SettingsSearchFocus.WebMode,
            R.string.settings_search_auto_provider to SettingsSearchFocus.AutoService,
            R.string.settings_media_pitch to SettingsSearchFocus.Pitch,
            R.string.settings_media_speech_rate to SettingsSearchFocus.SpeechRate,
            R.string.settings_chat_message_font_size to SettingsSearchFocus.MessageFontSize,
            R.string.settings141_chat_interface_size to SettingsSearchFocus.InterfaceFontSize,
            R.string.assistant_default_title to SettingsSearchFocus.DefaultAssistant,
            R.string.ux89_settings_allow_proactive_reminders to SettingsSearchFocus.ProactiveEnabled,
            R.string.feedback_type_experience to SettingsSearchFocus.Experience,
            R.string.settings_about_feedback to SettingsSearchFocus.Feedback,
        )
        for (tag in listOf("zh-CN", "en", "ja", "ko", "ru", "es", "pt-BR")) {
            val resources = localized(Locale.forLanguageTag(tag))
            val cache = labels(resources)
            for ((title, target) in destinations) {
                val word = resources.getString(title)
                assertEquals("$tag $word", target, match(cache, word).firstOrNull()?.focus)
            }
            val children = match(cache, resources.getString(R.string.settings_paper_media)).mapNotNull { it.entryId }
            assertTrue(tag, children.containsAll(SettingsCatalog.group(SettingsGroupKind.MEDIA).entries.map { it.id }))
        }
    }

    private fun match(labels: SettingsSearchLabels, query: String): List<SettingsSearchRecord> =
        matchSettingsSearch(records, query, labels) {
            listOfNotNull(settingsSearchHomeSection(it), ui106SettingsSearchArea(it))
        }

    private fun labels(resources: Resources): SettingsSearchLabels {
        val cache = SettingsSearchTitleCache(
            context = context,
            configuration = resources.configuration,
            currentOf = { resId -> resources.getString(resId) },
        )
        return SettingsSearchLabels(
            titleOf = cache::current,
            groupTitleOf = { kind -> resources.getString(SettingsDirectory.title(kind)) },
            aliasOf = cache::aliases,
            groupAliasOf = { kind -> cache.aliases(SettingsDirectory.title(kind)) },
        )
    }

    private fun localized(locale: Locale): Resources {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(locale)
        }
        return context.createConfigurationContext(configuration).resources
    }
}
