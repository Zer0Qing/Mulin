package io.zer0.muse.data.config

import io.zer0.muse.data.assistant.PersonaCard
import io.zer0.muse.data.assistant.PersonaCardCodec
import io.zer0.muse.data.assistant.PersonaParse
import io.zer0.muse.data.plugin.PluginVersion
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * 一份只携带「可复用配置声明」的最小配置包。
 *
 * 这个模型刻意不引用 AssistantEntity 或备份实体：那些类型带有 providerId、modelId、
 * customHeadersJson、目录挂载、渠道凭据、会话/任务历史和插件审批等设备本地状态。
 * 配置包要能被转发，所以可导出字段必须由 schema 本身限定，不能依赖导出时逐项删除。
 */
@Serializable
data class MuseConfigBundle(
    @SerialName("schemaVersion") val schemaVersion: Int = VERSION,
    @SerialName("kind") val kind: String = KIND,
    @SerialName("exportedAt") val exportedAt: Long,
    @SerialName("sourceAppVersion") val sourceAppVersion: String,
    @SerialName("assistant") val assistant: BundleAssistant,
    @SerialName("worldBookEntries") val worldBookEntries: List<BundleWorldBookEntry> = emptyList(),
    @SerialName("skillRefs") val skillRefs: List<BundleSkillRef> = emptyList(),
    @SerialName("pluginRequirements") val pluginRequirements: List<BundlePluginRequirement> = emptyList(),
) {
    companion object {
        const val VERSION = 1
        const val KIND = "muse.config_bundle"
    }
}

/**
 * 助手配置：稳定 ID 用于二次导入去重；人设沿用 [PersonaCard] 的严格白名单。
 *
 * worldBookIds / skillIds 只保存包内条目的稳定 ID，不保存本机数据库引用或实现代码。
 */
@Serializable
data class BundleAssistant(
    @SerialName("stableId") val stableId: String,
    @SerialName("persona") val persona: PersonaCard,
    @SerialName("worldBookIds") val worldBookIds: List<String> = emptyList(),
    @SerialName("skillIds") val skillIds: List<String> = emptyList(),
)

/** 世界书条目在包内的稳定身份与全部可迁移字段。 */
@Serializable
data class BundleWorldBookEntry(
    @SerialName("stableId") val stableId: String,
    @SerialName("name") val name: String,
    @SerialName("keywords") val keywords: List<String> = emptyList(),
    @SerialName("content") val content: String = "",
    @SerialName("priority") val priority: Int = 50,
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("caseSensitive") val caseSensitive: Boolean = false,
    @SerialName("wholeWord") val wholeWord: Boolean = false,
    @SerialName("isRegex") val isRegex: Boolean = false,
    @SerialName("alwaysActive") val alwaysActive: Boolean = false,
    @SerialName("scanDepth") val scanDepth: Int = 3,
    @SerialName("injectTarget") val injectTarget: String = "system",
    @SerialName("injectPosition") val injectPosition: String = "append",
    @SerialName("insertionDepth") val insertionDepth: Int = 0,
    @SerialName("binding") val binding: BundleWorldBookBinding = BundleWorldBookBinding.GLOBAL,
)

/** 条目原本是全局生效，还是只绑定导出时的这个助手。 */
@Serializable
enum class BundleWorldBookBinding {
    @SerialName("global")
    GLOBAL,

    @SerialName("assistant")
    ASSISTANT,
}

/** 技能只导出引用，不导出 implementationKotlin / 参数实现或任何可执行内容。 */
@Serializable
data class BundleSkillRef(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("source") val source: BundleSkillSource = BundleSkillSource.BUILTIN,
    @SerialName("pluginId") val pluginId: String? = null,
    @SerialName("minVersion") val minVersion: String? = null,
)

@Serializable
enum class BundleSkillSource {
    @SerialName("builtin")
    BUILTIN,

    @SerialName("plugin")
    PLUGIN,
}

/** 插件只需要 id、要求版本与最低 App 版本；安装审批与签名状态留在接收方完成。 */
@Serializable
data class BundlePluginRequirement(
    @SerialName("id") val id: String,
    @SerialName("version") val version: String,
    @SerialName("minAppVersion") val minAppVersion: String = "1.0.0",
)

sealed interface ConfigBundleParse {
    @JvmInline
    value class Ok(val bundle: MuseConfigBundle) : ConfigBundleParse

    /** reason 面向用户；field 只用于定位，不回显正文或凭据。 */
    data class Invalid(val reason: String, val field: String? = null) : ConfigBundleParse
}

object ConfigBundleCodec {
    /**
     * 外部配置包使用严格解析：未知字段、类型不符、缺失必填项都拒绝。
     * 该文件可能来自聊天转发，不能把拼错字段静默解释成默认值。
     */
    private val strict = Json {
        ignoreUnknownKeys = false
        coerceInputValues = false
        explicitNulls = false
        isLenient = false
        encodeDefaults = true
    }

    internal const val MAX_BUNDLE_BYTES = 8 * 1024 * 1024
    private const val MAX_TEXT_CHARS = 2_000_000
    private const val MAX_WORLD_BOOK_ENTRIES = 200
    private const val MAX_SKILL_REFS = 500
    private const val MAX_PLUGIN_REQUIREMENTS = 200

    private val injectTargets = setOf("system", "user", "assistant")
    private val injectPositions = setOf("prepend", "append", "at_depth")

    fun encode(bundle: MuseConfigBundle): String {
        validate(bundle)?.let { invalid ->
            throw IllegalArgumentException(invalid.reason)
        }
        return strict.encodeToString(MuseConfigBundle.serializer(), bundle)
    }

    fun decode(text: String): ConfigBundleParse {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BUNDLE_BYTES) {
            return ConfigBundleParse.Invalid("配置包超过大小上限")
        }
        val bundle = try {
            strict.decodeFromString(MuseConfigBundle.serializer(), text)
        } catch (error: kotlinx.serialization.SerializationException) {
            // 序列化异常可能带正文片段，只提取字段名用于定位。
            val field = Regex(""""([^"]+)"""").find(error.message.orEmpty())?.groupValues?.getOrNull(1)
            return ConfigBundleParse.Invalid("配置包不符合结构要求：未知字段、缺必填项或类型不符", field)
        }
        return validate(bundle)?.let { ConfigBundleParse.Invalid(it.reason, it.field) }
            ?: ConfigBundleParse.Ok(bundle)
    }

    /** 只比较人设白名单字段，避免把设备本地绑定误判成内容差异。 */
    fun personaFingerprint(card: PersonaCard): String = sha256(encodeCanonical(PersonaCard.serializer(), card))

    /** 世界书条目内容摘要；调用方用同 ID 的两份摘要区分同内容与不同内容。 */
    fun worldBookFingerprint(entry: BundleWorldBookEntry): String =
        sha256(encodeCanonical(BundleWorldBookEntry.serializer(), entry))

    /**
     * 结构校验：任何一条不满足就返回带字段路径的原因，调用方据此告诉用户改哪一项。
     *
     * 拆成若干段而不是一个大函数：每段只负责一类字段，字段路径的前缀稳定，
     * 新增字段时只需改对应那段，不会把整条校验链的复杂度堆到一个方法里。
     */
    private fun validate(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? =
        validateEnvelope(bundle)
            ?: validatePersona(bundle)
            ?: validateCollections(bundle)
            ?: validateWorldBook(bundle)
            ?: validatePluginRequirements(bundle)
            ?: validateSkillRefs(bundle)

    // 校验函数用「逐条早返回」表达：每条规则一条 return，读起来就是规则清单本身。
    // 改写成嵌套 if/else 会把字段路径与判定条件搅在一起，反而更容易漏检。
    @Suppress("ReturnCount")
    private fun validateEnvelope(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? {
        if (bundle.schemaVersion != MuseConfigBundle.VERSION) {
            return ConfigBundleParse.Invalid(
                "配置包结构版本是 ${bundle.schemaVersion}，本机只认 ${MuseConfigBundle.VERSION}",
                "schemaVersion",
            )
        }
        if (bundle.kind != MuseConfigBundle.KIND) {
            return ConfigBundleParse.Invalid("这份文件不是沐聆配置包（kind 不符）", "kind")
        }
        if (bundle.exportedAt <= 0L) {
            return ConfigBundleParse.Invalid("配置包缺少有效的导出时间", "exportedAt")
        }
        if (bundle.sourceAppVersion.isBlank()) {
            return ConfigBundleParse.Invalid("配置包缺少来源 App 版本", "sourceAppVersion")
        }
        if (bundle.assistant.stableId.isBlank()) {
            return ConfigBundleParse.Invalid("助手缺少稳定 ID", "assistant.stableId")
        }
        return null
    }

    private fun validatePersona(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? =
        when (
            val personaResult =
                PersonaCardCodec.decode(encodeCanonical(PersonaCard.serializer(), bundle.assistant.persona))
        ) {
            is PersonaParse.Ok -> null
            is PersonaParse.Invalid ->
                ConfigBundleParse.Invalid(
                    "助手人设不符合结构要求：${personaResult.reason}",
                    "assistant.persona.${personaResult.field.orEmpty()}",
                )
        }

    @Suppress("ReturnCount")
    private fun validateCollections(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? {
        if (bundle.worldBookEntries.size > MAX_WORLD_BOOK_ENTRIES) {
            return ConfigBundleParse.Invalid("世界书条目超过 $MAX_WORLD_BOOK_ENTRIES 条上限", "worldBookEntries")
        }
        if (bundle.skillRefs.size > MAX_SKILL_REFS) {
            return ConfigBundleParse.Invalid("技能引用超过 $MAX_SKILL_REFS 条上限", "skillRefs")
        }
        if (bundle.pluginRequirements.size > MAX_PLUGIN_REQUIREMENTS) {
            return ConfigBundleParse.Invalid("插件要求超过 $MAX_PLUGIN_REQUIREMENTS 条上限", "pluginRequirements")
        }
        val worldBookIds = bundle.worldBookEntries.map { it.stableId }
        if (worldBookIds.any { it.isBlank() } || worldBookIds.distinct().size != worldBookIds.size) {
            return ConfigBundleParse.Invalid("世界书条目的稳定 ID 为空或重复", "worldBookEntries")
        }
        val skillIds = bundle.skillRefs.map { it.id }
        if (skillIds.any { it.isBlank() } || skillIds.distinct().size != skillIds.size) {
            return ConfigBundleParse.Invalid("技能引用的 ID 为空或重复", "skillRefs")
        }
        val pluginIds = bundle.pluginRequirements.map { it.id }
        if (pluginIds.any { it.isBlank() } || pluginIds.distinct().size != pluginIds.size) {
            return ConfigBundleParse.Invalid("插件要求的 ID 为空或重复", "pluginRequirements")
        }
        if (bundle.assistant.worldBookIds.toSet() != worldBookIds.toSet() ||
            bundle.assistant.worldBookIds.size != bundle.assistant.worldBookIds.distinct().size
        ) {
            return ConfigBundleParse.Invalid("助手引用的世界书条目与包内条目不匹配", "assistant.worldBookIds")
        }
        if (bundle.assistant.skillIds.toSet() != skillIds.toSet() ||
            bundle.assistant.skillIds.size != bundle.assistant.skillIds.distinct().size
        ) {
            return ConfigBundleParse.Invalid("助手引用的技能与包内技能不匹配", "assistant.skillIds")
        }
        return null
    }

    private fun validateWorldBook(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? {
        bundle.worldBookEntries.forEachIndexed { index, entry ->
            worldBookEntryIssue(entry, index)?.let { return it }
        }
        return null
    }

    private fun worldBookEntryIssue(entry: BundleWorldBookEntry, index: Int): ConfigBundleParse.Invalid? {
        val path = "worldBookEntries[$index]"
        return when {
            entry.stableId.isBlank() || entry.name.isBlank() ->
                ConfigBundleParse.Invalid("世界书条目缺少稳定 ID 或名称", path)
            entry.name.length > 200 ->
                ConfigBundleParse.Invalid("世界书条目名称过长", "$path.name")
            entry.content.length > MAX_TEXT_CHARS ->
                ConfigBundleParse.Invalid("世界书条目正文过长", "$path.content")
            entry.keywords.any { it.length > 2_000 } ->
                ConfigBundleParse.Invalid("世界书关键词过长", "$path.keywords")
            entry.priority !in -10_000..10_000 ->
                ConfigBundleParse.Invalid("世界书条目优先级超出范围", "$path.priority")
            entry.scanDepth !in 1..100 ->
                ConfigBundleParse.Invalid("世界书扫描深度超出范围", "$path.scanDepth")
            entry.insertionDepth !in 0..10_000 ->
                ConfigBundleParse.Invalid("世界书插入深度超出范围", "$path.insertionDepth")
            entry.injectTarget !in injectTargets ->
                ConfigBundleParse.Invalid("世界书注入目标无效", "$path.injectTarget")
            entry.injectPosition !in injectPositions ->
                ConfigBundleParse.Invalid("世界书注入位置无效", "$path.injectPosition")
            else -> null
        }
    }

    private fun validatePluginRequirements(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? {
        bundle.pluginRequirements.forEachIndexed { index, requirement ->
            if (PluginVersion.parse(requirement.version) == null) {
                return ConfigBundleParse.Invalid(
                    "插件 ${requirement.id} 的版本号无效",
                    "pluginRequirements[$index].version",
                )
            }
            if (PluginVersion.parse(requirement.minAppVersion) == null) {
                return ConfigBundleParse.Invalid(
                    "插件 ${requirement.id} 的最低 App 版本无效",
                    "pluginRequirements[$index].minAppVersion",
                )
            }
        }
        return null
    }

    private fun validateSkillRefs(bundle: MuseConfigBundle): ConfigBundleParse.Invalid? {
        val requirementsById = bundle.pluginRequirements.associateBy { it.id }
        bundle.skillRefs.forEachIndexed { index, ref ->
            skillRefIssue(ref, index, requirementsById)?.let { return it }
        }
        return null
    }

    @Suppress("ReturnCount")
    private fun skillRefIssue(
        ref: BundleSkillRef,
        index: Int,
        requirementsById: Map<String, BundlePluginRequirement>,
    ): ConfigBundleParse.Invalid? {
        val path = "skillRefs[$index]"
        if (ref.id.isBlank() || ref.name.isBlank()) {
            return ConfigBundleParse.Invalid("技能引用缺少 ID 或名称", path)
        }
        if (ref.source != BundleSkillSource.PLUGIN) return null
        val pluginId = ref.pluginId
        if (pluginId.isNullOrBlank()) {
            return ConfigBundleParse.Invalid("插件技能缺少 pluginId", "$path.pluginId")
        }
        if (pluginId !in requirementsById) {
            return ConfigBundleParse.Invalid("插件技能 $pluginId 缺少版本要求", "$path.pluginId")
        }
        val minVersion = ref.minVersion
        if (minVersion != null && PluginVersion.parse(minVersion) == null) {
            return ConfigBundleParse.Invalid("技能 ${ref.id} 的最低版本无效", "$path.minVersion")
        }
        return null
    }


    private fun <T> encodeCanonical(serializer: kotlinx.serialization.KSerializer<T>, value: T): String =
        strict.encodeToString(serializer, value)

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
