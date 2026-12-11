package io.zer0.muse.data.config

import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.PersonaCard
import io.zer0.muse.data.assistant.PersonaCardCodec
import io.zer0.muse.data.plugin.PluginVersion
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.worldbook.WorldBookEntryEntity

/** 单个配置对象的导入状态。 */
enum class ConfigItemState {
    NEW,
    SAME_ID_SAME_CONTENT,
    SAME_ID_DIFFERENT_CONTENT,
}

/** 引用型依赖的可用状态。 */
enum class ConfigDependencyState {
    INSTALLED,
    MISSING,
    VERSION_TOO_LOW,
}

enum class ConfigDependencyKind {
    SKILL,
    PLUGIN,
}

data class ConfigItemPreview(
    val stableId: String,
    val displayName: String,
    val state: ConfigItemState,
    /** 同 ID 不同内容时列出发生变化的字段名；同内容/新增为空。 */
    val changedFields: List<String> = emptyList(),
)

data class ConfigDependencyPreview(
    val kind: ConfigDependencyKind,
    val id: String,
    val displayName: String,
    val state: ConfigDependencyState,
    val requiredVersion: String? = null,
    val installedVersion: String? = null,
)

data class ConfigBundlePreview(
    val assistant: ConfigItemPreview,
    val worldBookEntries: List<ConfigItemPreview>,
    val skills: List<ConfigDependencyPreview>,
    val plugins: List<ConfigDependencyPreview>,
) {
    val newItems: List<ConfigItemPreview>
        get() = (listOf(assistant) + worldBookEntries).filter { it.state == ConfigItemState.NEW }

    val sameIdSameContentItems: List<ConfigItemPreview>
        get() = (listOf(assistant) + worldBookEntries)
            .filter { it.state == ConfigItemState.SAME_ID_SAME_CONTENT }

    val sameIdDifferentContentItems: List<ConfigItemPreview>
        get() = (listOf(assistant) + worldBookEntries)
            .filter { it.state == ConfigItemState.SAME_ID_DIFFERENT_CONTENT }

    /** 缺失或版本不足的引用；导入时不自动安装，交给接收方审批。 */
    val unresolvedDependencies: List<ConfigDependencyPreview>
        get() = (skills + plugins).filter { it.state != ConfigDependencyState.INSTALLED }
}

/** 本机已有的对照快照；只用于纯预检，不执行写入。 */
data class ConfigBundleExistingState(
    val assistant: AssistantEntity? = null,
    val worldBookEntries: List<WorldBookEntryEntity> = emptyList(),
    val skills: List<SkillEntity> = emptyList(),
    val plugins: List<ConfigInstalledPlugin> = emptyList(),
)

data class ConfigInstalledPlugin(
    val id: String,
    val version: String,
)

/**
 * 导入前的纯预检：把包内每一项与接收方差量对齐。
 *
 * 不读磁盘、不写数据库、不安装插件。UI 只需要这个结果就能说明：
 * 哪些是新增、哪些同 ID 同内容可跳过、哪些同 ID 不同内容需要用户明确选择、
 * 哪些技能/插件版本在接收方还缺失。
 */
object ConfigBundlePreflight {
    fun inspect(bundle: MuseConfigBundle, existing: ConfigBundleExistingState): ConfigBundlePreview {
        val assistant = assistantPreview(bundle, existing.assistant)
        val worldBooks = bundle.worldBookEntries.map { incoming ->
            val current = existing.worldBookEntries.firstOrNull { it.id == incoming.stableId }
            if (current == null) {
                ConfigItemPreview(incoming.stableId, incoming.name, ConfigItemState.NEW)
            } else {
                val currentBundle = ConfigBundleMapper.worldBook(current, bundle.assistant.stableId)
                val same = ConfigBundleCodec.worldBookFingerprint(currentBundle) ==
                    ConfigBundleCodec.worldBookFingerprint(incoming)
                ConfigItemPreview(
                    stableId = incoming.stableId,
                    displayName = incoming.name,
                    state = if (same) ConfigItemState.SAME_ID_SAME_CONTENT else ConfigItemState.SAME_ID_DIFFERENT_CONTENT,
                    changedFields = if (same) emptyList() else worldBookChangedFields(currentBundle, incoming),
                )
            }
        }
        return ConfigBundlePreview(
            assistant = assistant,
            worldBookEntries = worldBooks,
            skills = skillPreviews(bundle, existing.skills),
            plugins = pluginPreviews(bundle, existing.plugins),
        )
    }

    private fun assistantPreview(bundle: MuseConfigBundle, existing: AssistantEntity?): ConfigItemPreview {
        val displayName = bundle.assistant.persona.name
        val current = existing?.takeIf { it.id == bundle.assistant.stableId }
            ?: return ConfigItemPreview(bundle.assistant.stableId, displayName, ConfigItemState.NEW)
        val currentCard = PersonaCardCodec.fromEntity(current)
        val same = ConfigBundleCodec.personaFingerprint(currentCard) ==
            ConfigBundleCodec.personaFingerprint(bundle.assistant.persona)
        return ConfigItemPreview(
            stableId = bundle.assistant.stableId,
            displayName = displayName,
            state = if (same) ConfigItemState.SAME_ID_SAME_CONTENT else ConfigItemState.SAME_ID_DIFFERENT_CONTENT,
            changedFields = if (same) emptyList() else personaChangedFields(currentCard, bundle.assistant.persona),
        )
    }

    private fun skillPreviews(bundle: MuseConfigBundle, existingSkills: List<SkillEntity>): List<ConfigDependencyPreview> {
        val installed = existingSkills.map { it.id }.toSet()
        return bundle.skillRefs.map { ref ->
            ConfigDependencyPreview(
                kind = ConfigDependencyKind.SKILL,
                id = ref.id,
                displayName = ref.name,
                state = if (ref.id in installed) ConfigDependencyState.INSTALLED else ConfigDependencyState.MISSING,
            )
        }
    }

    private fun pluginPreviews(
        bundle: MuseConfigBundle,
        existingPlugins: List<ConfigInstalledPlugin>,
    ): List<ConfigDependencyPreview> {
        val installed = existingPlugins.associateBy { it.id }
        return bundle.pluginRequirements.map { requirement ->
            val actual = installed[requirement.id]
            when {
                actual == null -> ConfigDependencyPreview(
                    kind = ConfigDependencyKind.PLUGIN,
                    id = requirement.id,
                    displayName = requirement.id,
                    state = ConfigDependencyState.MISSING,
                    requiredVersion = requirement.version,
                )
                else -> {
                    val required = PluginVersion.parse(requirement.version)
                    val currentVersion = PluginVersion.parse(actual.version)
                    val satisfied = required != null && currentVersion != null && currentVersion >= required
                    ConfigDependencyPreview(
                        kind = ConfigDependencyKind.PLUGIN,
                        id = requirement.id,
                        displayName = requirement.id,
                        state = if (satisfied) {
                            ConfigDependencyState.INSTALLED
                        } else {
                            ConfigDependencyState.VERSION_TOO_LOW
                        },
                        requiredVersion = requirement.version,
                        installedVersion = actual.version,
                    )
                }
            }
        }
    }

    private data class FieldSpec<T>(val name: String, val value: (T) -> Any?)

    private val personaFields: List<FieldSpec<PersonaCard>> = listOf(
        FieldSpec<PersonaCard>("name") { it.name },
        FieldSpec("summary") { it.summary },
        FieldSpec("systemPrompt") { it.systemPrompt },
        FieldSpec("personaDefinition") { it.personaDefinition },
        FieldSpec("thinkingChain") { it.thinkingChain },
        FieldSpec("messageTemplate") { it.messageTemplate },
        FieldSpec("presetMessagesJson") { it.presetMessagesJson },
        FieldSpec("avatarEmoji") { it.avatarEmoji },
        FieldSpec("tagsJson") { it.tagsJson },
        FieldSpec("capabilitiesJson") { it.capabilitiesJson },
        FieldSpec("temperature") { it.temperature },
        FieldSpec("topP") { it.topP },
        FieldSpec("maxTokens") { it.maxTokens },
        FieldSpec("contextMessageSize") { it.contextMessageSize },
        FieldSpec("reasoningLevel") { it.reasoningLevel },
        FieldSpec("streamOutput") { it.streamOutput },
        FieldSpec("memoryEnabled") { it.memoryEnabled },
        FieldSpec("useGlobalMemory") { it.useGlobalMemory },
        FieldSpec("enableRecentChatsReference") { it.enableRecentChatsReference },
        FieldSpec("enableTimeReminder") { it.enableTimeReminder },
        FieldSpec("useAssistantName") { it.useAssistantName },
        FieldSpec("allowGroupChat") { it.allowGroupChat },
        FieldSpec("regexRulesJson") { it.regexRulesJson },
        FieldSpec("bindingHints") { it.bindingHints },
    )

    private fun personaChangedFields(current: PersonaCard, incoming: PersonaCard): List<String> =
        personaFields.filter { spec -> spec.value(current) != spec.value(incoming) }.map { it.name }

    private val worldBookFields: List<FieldSpec<BundleWorldBookEntry>> = listOf(
        FieldSpec<BundleWorldBookEntry>("name") { it.name },
        FieldSpec("keywords") { it.keywords },
        FieldSpec("content") { it.content },
        FieldSpec("priority") { it.priority },
        FieldSpec("enabled") { it.enabled },
        FieldSpec("caseSensitive") { it.caseSensitive },
        FieldSpec("wholeWord") { it.wholeWord },
        FieldSpec("isRegex") { it.isRegex },
        FieldSpec("alwaysActive") { it.alwaysActive },
        FieldSpec("scanDepth") { it.scanDepth },
        FieldSpec("injectTarget") { it.injectTarget },
        FieldSpec("injectPosition") { it.injectPosition },
        FieldSpec("insertionDepth") { it.insertionDepth },
        FieldSpec("binding") { it.binding },
    )

    private fun worldBookChangedFields(
        current: BundleWorldBookEntry,
        incoming: BundleWorldBookEntry,
    ): List<String> = worldBookFields.filter { spec -> spec.value(current) != spec.value(incoming) }.map { it.name }
}
