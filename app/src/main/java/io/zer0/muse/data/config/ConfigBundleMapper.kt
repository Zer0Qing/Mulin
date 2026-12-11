package io.zer0.muse.data.config

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.PersonaCardCodec
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookRepository

/**
 * 把本机实体投影成配置包声明。
 *
 * 所有投影都只读取可迁移字段；头像路径、provider/model、custom headers、实施代码等
 * 设备本地状态不在此处出现，避免以后某个调用方把整份实体直接塞进包里。
 */
internal object ConfigBundleMapper {
    fun assistant(
        entity: AssistantEntity,
        worldBookIds: List<String>,
        skillIds: List<String>,
    ): BundleAssistant = BundleAssistant(
        stableId = entity.id,
        persona = PersonaCardCodec.fromEntity(entity),
        worldBookIds = worldBookIds,
        skillIds = skillIds,
    )

    fun worldBook(entity: WorldBookEntryEntity, assistantId: String): BundleWorldBookEntry = BundleWorldBookEntry(
        stableId = entity.id,
        name = entity.name,
        keywords = WorldBookRepository.parseKeywords(entity.keywordsJson),
        content = entity.content,
        priority = entity.priority,
        enabled = entity.enabled,
        caseSensitive = entity.caseSensitive,
        wholeWord = entity.wholeWord,
        isRegex = entity.isRegex,
        alwaysActive = entity.alwaysActive,
        scanDepth = entity.scanDepth,
        injectTarget = entity.injectTarget,
        injectPosition = entity.injectPosition,
        insertionDepth = entity.insertionDepth,
        binding = if (entity.assistantId == null) {
            BundleWorldBookBinding.GLOBAL
        } else if (entity.assistantId == assistantId) {
            BundleWorldBookBinding.ASSISTANT
        } else {
            // 选中其他助手的条目会在导出入口被拒绝；这里仍保留“绑定助手”语义，
            // 避免把明确限定作用域的条目误降级为全局条目。
            BundleWorldBookBinding.ASSISTANT
        },
    )

    fun skillRef(skill: SkillEntity): BundleSkillRef {
        val pluginId = skill.implementationKotlin
            .takeIf { it.startsWith("plugin:") }
            ?.removePrefix("plugin:")
            ?.substringBefore(':')
            ?.takeIf { it.isNotBlank() }
        return BundleSkillRef(
            id = skill.id,
            name = skill.name,
            source = if (pluginId == null) BundleSkillSource.BUILTIN else BundleSkillSource.PLUGIN,
            pluginId = pluginId,
            minVersion = null,
        )
    }
}
