package io.zer0.muse.data.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigBundleCodecTest {
    @Test
    fun `合法配置包往返保持稳定 ID 与声明`() {
        val original = ConfigBundleTestData.bundle()

        val decoded = ConfigBundleCodec.decode(ConfigBundleCodec.encode(original))

        assertTrue(decoded.toString(), decoded is ConfigBundleParse.Ok)
        val bundle = (decoded as ConfigBundleParse.Ok).bundle
        assertEquals(ConfigBundleTestData.ASSISTANT_ID, bundle.assistant.stableId)
        assertEquals(ConfigBundleTestData.WORLD_BOOK_ID, bundle.worldBookEntries.single().stableId)
        assertEquals(listOf("灯塔", "北方"), bundle.worldBookEntries.single().keywords)
        assertEquals(ConfigBundleTestData.SKILL_ID, bundle.skillRefs.single().id)
    }

    @Test
    fun `未知顶层字段被拒绝而不是静默忽略`() {
        val json = ConfigBundleCodec.encode(ConfigBundleTestData.bundle())
            .replaceFirst("{", "{\"workspaceMounts\":[],")

        val outcome = ConfigBundleCodec.decode(json)

        assertTrue("未知字段必须失败: " + outcome, outcome is ConfigBundleParse.Invalid)
    }

    @Test
    fun `错误 kind 与版本被拒绝`() {
        val wrongKind = ConfigBundleTestData.bundle().copy(kind = "muse.other")
        assertTrue(
            ConfigBundleCodec.decode(wrongKind.toJsonIgnoringValidation()) is ConfigBundleParse.Invalid,
        )

        val wrongVersion = ConfigBundleTestData.bundle().copy(schemaVersion = 99)
        assertTrue(
            ConfigBundleCodec.decode(wrongVersion.toJsonIgnoringValidation()) is ConfigBundleParse.Invalid,
        )
    }

    @Test
    fun `助手引用与包内条目不匹配时拒绝`() {
        val original = ConfigBundleTestData.bundle()
        val broken = original.copy(
            assistant = original.assistant.copy(worldBookIds = emptyList()),
        )

        val failure = runCatching { ConfigBundleCodec.encode(broken) }.exceptionOrNull()

        assertTrue("引用缺失必须拒绝: " + failure, failure is IllegalArgumentException)
    }

    @Test
    fun `重复稳定 ID 与缺插件版本要求被拒绝`() {
        val original = ConfigBundleTestData.bundle()
        val duplicateWorldBook = original.copy(
            worldBookEntries = original.worldBookEntries + original.worldBookEntries.single(),
        )
        assertTrue(runCatching { ConfigBundleCodec.encode(duplicateWorldBook) }.isFailure)

        val pluginSkill = original.copy(
            skillRefs = listOf(
                BundleSkillRef(
                    id = "plugin-skill",
                    name = "插件技能",
                    source = BundleSkillSource.PLUGIN,
                    pluginId = "sample.plugin",
                ),
            ),
            assistant = original.assistant.copy(skillIds = listOf("plugin-skill")),
        )
        assertTrue(runCatching { ConfigBundleCodec.encode(pluginSkill) }.isFailure)
    }

    @Test
    fun `导出 JSON 不含设备凭据与本地状态字段`() {
        val json = ConfigBundleCodec.encode(ConfigBundleTestData.bundle())

        val forbidden = listOf(
            "providerId",
            "modelId",
            "customHeadersJson",
            "customBodiesJson",
            "workspace_session_mounts",
            "channel_configs",
            "plugin_configs",
            "plugin_registry",
            "sessionId",
            "messages",
            "approvals",
            "apiKey",
        )
        forbidden.forEach { key ->
            assertFalse("导出里出现了 " + key + ": " + json, json.contains(key))
        }
        val rootKeys = Json.parseToJsonElement(json).jsonObject.keys
        assertEquals(
            setOf(
                "schemaVersion",
                "kind",
                "exportedAt",
                "sourceAppVersion",
                "assistant",
                "worldBookEntries",
                "skillRefs",
                "pluginRequirements",
            ),
            rootKeys,
        )
    }
}

private fun MuseConfigBundle.toJsonIgnoringValidation(): String =
    Json.encodeToString(MuseConfigBundle.serializer(), this)
