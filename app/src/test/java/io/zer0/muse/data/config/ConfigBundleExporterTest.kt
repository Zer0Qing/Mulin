package io.zer0.muse.data.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigBundleExporterTest {
    @Test
    fun `导出只包含选中条目和技能引用`() {
        val assistant = ConfigBundleTestData.assistant().copy(
            providerId = "provider-local",
            modelId = "model-local",
            customHeadersJson = "{\"Authorization\":\"Bearer sk-do-not-export\"}",
            toolIdsJson = "[\"web_search\"]",
        )
        val bundle = ConfigBundleExporter.build(
            assistant = assistant,
            worldBookEntries = listOf(ConfigBundleTestData.worldBook(assistantId = assistant.id)),
            skills = listOf(
                ConfigBundleTestData.skill(
                    id = "plugin-skill-1",
                    name = "插件检索",
                    implementationKotlin = "plugin:sample.plugin:search",
                ),
            ),
            pluginRequirements = listOf(
                BundlePluginRequirement(id = "sample.plugin", version = "1.2.0", minAppVersion = "2.7.0"),
            ),
            sourceAppVersion = "2.7.22",
            exportedAt = 1_700_000_000_000L,
        )

        val json = ConfigBundleCodec.encode(bundle)

        assertEquals(ConfigBundleTestData.ASSISTANT_ID, bundle.assistant.stableId)
        assertEquals(listOf("plugin-skill-1"), bundle.assistant.skillIds)
        assertEquals(listOf("plugin-skill-1"), bundle.skillRefs.map { it.id })
        assertEquals(BundleSkillSource.PLUGIN, bundle.skillRefs.single().source)
        assertEquals("sample.plugin", bundle.skillRefs.single().pluginId)
        assertFalse("技能实现不应随包导出", json.contains("implementationKotlin"))
        assertFalse(json.contains("sk-do-not-export"))
        assertFalse(json.contains("provider-local"))
        assertFalse(json.contains("model-local"))
    }

    @Test
    fun `世界书条目按稳定 ID 去重并保留全部匹配字段`() {
        val worldBook = ConfigBundleTestData.worldBook(
            assistantId = ConfigBundleTestData.ASSISTANT_ID,
        )
        val bundle = ConfigBundleExporter.build(
            assistant = ConfigBundleTestData.assistant(),
            worldBookEntries = listOf(worldBook, worldBook.copy(name = "同名副本")),
            skills = emptyList(),
            sourceAppVersion = "2.7.22",
            exportedAt = 1_700_000_000_000L,
        )

        assertEquals(1, bundle.worldBookEntries.size)
        assertEquals(ConfigBundleTestData.WORLD_BOOK_ID, bundle.worldBookEntries.single().stableId)
        assertEquals(BundleWorldBookBinding.ASSISTANT, bundle.worldBookEntries.single().binding)
        assertEquals(listOf("灯塔", "北方"), bundle.worldBookEntries.single().keywords)
        assertEquals(80, bundle.worldBookEntries.single().priority)
    }

    @Test
    fun `导出拒绝其他助手绑定的世界书条目`() {
        val result = runCatching {
            ConfigBundleExporter.build(
                assistant = ConfigBundleTestData.assistant(),
                worldBookEntries = listOf(
                    ConfigBundleTestData.worldBook(assistantId = "another-assistant"),
                ),
                skills = emptyList(),
                sourceAppVersion = "2.7.22",
                exportedAt = 1_700_000_000_000L,
            )
        }

        assertTrue(result.isFailure)
    }
}
