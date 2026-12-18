package io.zer0.muse.computenode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * 协作任务板文案资源一致性。
 *
 * 新增的 values / values-en 两个文件必须键集合一致、占位符类型一致、没有空文案；
 * 否则某一种语言下会露出空白或直接把占位符显示给用户。
 */
class CollaborationRoomStringsTest {

    private val locales = listOf("values", "values-en")

    private fun strings(locale: String): Map<String, String> {
        val dir = listOf(
            Path.of("app/src/main/res/$locale"),
            Path.of("src/main/res/$locale"),
        ).firstOrNull(Files::isDirectory)
            ?: error("找不到 $locale 的资源目录")
        val file = dir.resolve("strings_agent.xml")
        assertTrue("$locale 缺少 strings_agent.xml", Files.isRegularFile(file))
        val text = file.toFile().readText()
        val matches = ENTRY.findAll(text).toList()
        val keys = matches.map { it.groupValues[1] }
        assertEquals("$locale 有重复的 collaboration_room_* 键", keys.distinct().size, keys.size)
        return matches.associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun placeholdersOf(value: String): List<String> = PLACEHOLDER.findAll(value).map { it.value }.sorted().toList()

    @Test
    fun `both locales carry the same collaboration room keys`() {
        val defaults = strings(locales.first())
        assertTrue("默认包没有 collaboration_room_* 文案", defaults.isNotEmpty())
        locales.forEach { locale ->
            assertEquals("$locale 的 collaboration_room_* 键集合与默认包不一致", defaults.keys, strings(locale).keys)
        }
    }

    @Test
    fun `placeholder types match the default locale`() {
        val defaults = strings(locales.first())
        locales.filter { it != locales.first() }.forEach { locale ->
            val localized = strings(locale)
            defaults.forEach { (key, value) ->
                assertEquals(
                    "$locale 的 $key 占位符与默认包不一致",
                    placeholdersOf(value),
                    placeholdersOf(localized.getValue(key)),
                )
            }
        }
    }

    @Test
    fun `no string is blank and required entry labels exist`() {
        locales.forEach { locale ->
            val entries = strings(locale)
            entries.forEach { (key, value) ->
                assertFalse("$locale 的 $key 是空文案", value.isBlank())
            }
            listOf(
                "collaboration_room_open",
                "collaboration_room_title",
                "collaboration_room_claim",
                "collaboration_room_progress",
                "collaboration_room_wait_user",
                "collaboration_room_return",
                "collaboration_room_complete",
                "collaboration_room_pause",
                "collaboration_room_resume",
            ).forEach { key ->
                assertTrue("$locale 缺少 $key", entries.containsKey(key))
            }
        }
    }

    private companion object {
        val ENTRY = Regex("""<string name="(collaboration_room_[a-z0-9_]+)"[^>]*>([^<]*)</string>""")
        val PLACEHOLDER = Regex("""%\d+\$[sd]""")
    }
}
