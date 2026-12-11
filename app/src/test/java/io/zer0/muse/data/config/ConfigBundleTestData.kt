package io.zer0.muse.data.config

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.PersonaCard
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.worldbook.WorldBookEntryEntity

internal object ConfigBundleTestData {
    const val ASSISTANT_ID = "assistant-stable-1"
    const val WORLD_BOOK_ID = "worldbook-stable-1"
    const val SKILL_ID = "skill-stable-1"
    const val PLUGIN_ID = "sample.plugin"

    fun persona(
        name: String = "小满",
        systemPrompt: String = "温和、就事论事",
    ): PersonaCard = PersonaCard(
        name = name,
        summary = "一个用于测试的人设",
        systemPrompt = systemPrompt,
        personaDefinition = "冷静",
        tagsJson = "[\"陪伴\"]",
    )

    fun worldBook(
        id: String = WORLD_BOOK_ID,
        name: String = "灯塔设定",
        content: String = "灯塔在北方，夜里会亮。",
        keywords: List<String> = listOf("灯塔", "北方"),
        assistantId: String? = null,
    ): WorldBookEntryEntity = WorldBookEntryEntity(
        id = id,
        name = name,
        keywordsJson = encodeKeywords(keywords),
        content = content,
        priority = 80,
        enabled = true,
        caseSensitive = false,
        wholeWord = false,
        isRegex = false,
        alwaysActive = false,
        scanDepth = 3,
        injectTarget = "system",
        injectPosition = "append",
        insertionDepth = 0,
        assistantId = assistantId,
    )

    fun assistant(
        id: String = ASSISTANT_ID,
        name: String = "小满",
        systemPrompt: String = "温和、就事论事",
    ): AssistantEntity = AssistantEntity(
        id = id,
        name = name,
        systemPrompt = systemPrompt,
        personaDefinition = "冷静",
        summary = "一个用于测试的人设",
        tagsJson = "[\"陪伴\"]",
    )

    fun skill(
        id: String = SKILL_ID,
        name: String = "灯塔检索",
        implementationKotlin: String = "read_file",
    ): SkillEntity = SkillEntity(
        id = id,
        name = name,
        description = "测试技能",
        implementationKotlin = implementationKotlin,
    )

    fun bundle(
        persona: PersonaCard = persona(),
        worldBookContent: String = "灯塔在北方，夜里会亮。",
        skillRefs: List<BundleSkillRef> = listOf(
            BundleSkillRef(
                id = SKILL_ID,
                name = "灯塔检索",
                source = BundleSkillSource.BUILTIN,
            ),
        ),
        pluginRequirements: List<BundlePluginRequirement> = emptyList(),
    ): MuseConfigBundle = MuseConfigBundle(
        exportedAt = 1_700_000_000_000L,
        sourceAppVersion = "2.7.22",
        assistant = BundleAssistant(
            stableId = ASSISTANT_ID,
            persona = persona,
            worldBookIds = listOf(WORLD_BOOK_ID),
            skillIds = skillRefs.map { it.id },
        ),
        worldBookEntries = listOf(
            BundleWorldBookEntry(
                stableId = WORLD_BOOK_ID,
                name = "灯塔设定",
                keywords = listOf("灯塔", "北方"),
                content = worldBookContent,
                priority = 80,
                binding = BundleWorldBookBinding.GLOBAL,
            ),
        ),
        skillRefs = skillRefs,
        pluginRequirements = pluginRequirements,
    )

    private fun encodeKeywords(keywords: List<String>): String =
        keywords.joinToString(prefix = "[", postfix = "]", separator = ",") { keyword ->
            "\"" + keyword.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
}
