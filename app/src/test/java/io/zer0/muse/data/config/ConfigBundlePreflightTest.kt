package io.zer0.muse.data.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigBundlePreflightTest {
    @Test
    fun `空配置全部是新增`() {
        val preview = ConfigBundlePreflight.inspect(
            ConfigBundleTestData.bundle(),
            ConfigBundleExistingState(),
        )

        assertEquals(ConfigItemState.NEW, preview.assistant.state)
        assertEquals(ConfigItemState.NEW, preview.worldBookEntries.single().state)
        assertEquals(ConfigDependencyState.MISSING, preview.skills.single().state)
        assertEquals(2, preview.newItems.size)
        assertEquals(1, preview.unresolvedDependencies.size)
    }

    @Test
    fun `同 ID 同内容识别为可跳过`() {
        val bundle = ConfigBundleTestData.bundle()
        val existingAssistant = ConfigBundleTestData.assistant()
        val existingWorldBook = ConfigBundleTestData.worldBook()
        val existingSkill = ConfigBundleTestData.skill()

        val preview = ConfigBundlePreflight.inspect(
            bundle,
            ConfigBundleExistingState(
                assistant = existingAssistant,
                worldBookEntries = listOf(existingWorldBook),
                skills = listOf(existingSkill),
            ),
        )

        assertEquals(ConfigItemState.SAME_ID_SAME_CONTENT, preview.assistant.state)
        assertEquals(ConfigItemState.SAME_ID_SAME_CONTENT, preview.worldBookEntries.single().state)
        assertEquals(ConfigDependencyState.INSTALLED, preview.skills.single().state)
        assertTrue(preview.sameIdSameContentItems.size == 2)
        assertTrue(preview.sameIdDifferentContentItems.isEmpty())
    }

    @Test
    fun `仅来源不同可跳过且配置包保留来源`() {
        val persona = ConfigBundleTestData.persona().copy(source = "external")
        val bundle = ConfigBundleTestData.bundle(persona = persona)
        val existing = ConfigBundleExistingState(assistant = ConfigBundleTestData.assistant())
        val preview = ConfigBundlePreflight.inspect(bundle, existing)
        assertEquals(ConfigItemState.SAME_ID_SAME_CONTENT, preview.assistant.state)
        assertTrue(preview.assistant.changedFields.isEmpty())
        assertEquals("external", bundle.assistant.persona.source)
        val changed = ConfigBundleTestData.bundle(persona = persona.copy(memoryEnabled = false))
        val updated = ConfigBundlePreflight.inspect(changed, existing)
        assertEquals(ConfigItemState.SAME_ID_DIFFERENT_CONTENT, updated.assistant.state)
        assertEquals(listOf("memoryEnabled"), updated.assistant.changedFields)
    }

    @Test
    fun `同 ID 不同内容列出字段差异`() {
        val bundle = ConfigBundleTestData.bundle(
            persona = ConfigBundleTestData.persona(name = "新名字", systemPrompt = "新设定"),
            worldBookContent = "新正文",
        )
        val preview = ConfigBundlePreflight.inspect(
            bundle,
            ConfigBundleExistingState(
                assistant = ConfigBundleTestData.assistant(),
                worldBookEntries = listOf(ConfigBundleTestData.worldBook()),
            ),
        )

        assertEquals(ConfigItemState.SAME_ID_DIFFERENT_CONTENT, preview.assistant.state)
        assertTrue(preview.assistant.changedFields.contains("name"))
        assertTrue(preview.assistant.changedFields.contains("systemPrompt"))
        assertEquals(ConfigItemState.SAME_ID_DIFFERENT_CONTENT, preview.worldBookEntries.single().state)
        assertTrue(preview.worldBookEntries.single().changedFields.contains("content"))
    }

    @Test
    fun `缺失技能与插件分别列为未安装依赖`() {
        val pluginSkill = BundleSkillRef(
            id = "plugin-skill-1",
            name = "插件检索",
            source = BundleSkillSource.PLUGIN,
            pluginId = ConfigBundleTestData.PLUGIN_ID,
            minVersion = "1.2.0",
        )
        val bundle = ConfigBundleTestData.bundle(
            skillRefs = listOf(pluginSkill),
            pluginRequirements = listOf(
                BundlePluginRequirement(
                    id = ConfigBundleTestData.PLUGIN_ID,
                    version = "1.2.0",
                    minAppVersion = "2.7.0",
                ),
            ),
        )

        val preview = ConfigBundlePreflight.inspect(bundle, ConfigBundleExistingState())
        val skill = preview.skills.single()
        val plugin = preview.plugins.single()

        assertEquals(ConfigDependencyState.MISSING, skill.state)
        assertEquals(ConfigDependencyState.MISSING, plugin.state)
        assertEquals("1.2.0", plugin.requiredVersion)
        assertEquals(2, preview.unresolvedDependencies.size)
    }

    @Test
    fun `插件版本过低与满足要求分别识别`() {
        val bundle = ConfigBundleTestData.bundle(
            skillRefs = emptyList(),
            pluginRequirements = listOf(
                BundlePluginRequirement(id = ConfigBundleTestData.PLUGIN_ID, version = "1.2.0"),
            ),
        )

        val tooLow = ConfigBundlePreflight.inspect(
            bundle,
            ConfigBundleExistingState(
                plugins = listOf(ConfigInstalledPlugin(ConfigBundleTestData.PLUGIN_ID, "1.1.9")),
            ),
        )
        assertEquals(ConfigDependencyState.VERSION_TOO_LOW, tooLow.plugins.single().state)
        assertEquals("1.1.9", tooLow.plugins.single().installedVersion)

        val satisfied = ConfigBundlePreflight.inspect(
            bundle,
            ConfigBundleExistingState(
                plugins = listOf(ConfigInstalledPlugin(ConfigBundleTestData.PLUGIN_ID, "1.2.0")),
            ),
        )
        assertEquals(ConfigDependencyState.INSTALLED, satisfied.plugins.single().state)
    }
}
