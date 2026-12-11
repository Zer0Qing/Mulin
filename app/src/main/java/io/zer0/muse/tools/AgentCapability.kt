package io.zer0.muse.tools

import androidx.annotation.StringRes
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * v1.200: Agent 能力标签常量与辅助函数。
 *
 * 每个 Assistant 可在 AssistantDetailPages 中被标注一组能力标签,
 * 供 AgentRouter 在用户未显式指定 assistantId 时自动匹配最合适的子助手。
 */
object AgentCapability {

    // ── 通用能力 ──
    const val CHAT = "chat"
    const val REASONING = "reasoning"
    const val WRITING = "writing"
    const val CREATIVE = "creative"
    const val TRANSLATION = "translation"
    const val REVIEW = "review"

    // ── 专业领域 ──
    const val CODE = "code"
    const val MATH = "math"
    const val RESEARCH = "research"
    const val DATA = "data"
    const val LEGAL = "legal"
    const val MEDICAL = "medical"
    const val FINANCE = "finance"
    const val EDUCATION = "education"

    // ── 工具/模态 ──
    const val IMAGE = "image"
    const val VIDEO = "video"
    const val WEB_SEARCH = "web_search"
    const val MEMORY = "memory"
    const val SCHEDULE = "schedule"
    const val KNOWLEDGE = "knowledge"

    /** 所有可选能力标签,按分类排序,用于 UI 展示。 */
    val ALL_CAPABILITIES = listOf(
        CHAT, REASONING, WRITING, CREATIVE, TRANSLATION, REVIEW,
        CODE, MATH, RESEARCH, DATA, LEGAL, MEDICAL, FINANCE, EDUCATION,
        IMAGE, VIDEO, WEB_SEARCH, MEMORY, SCHEDULE, KNOWLEDGE,
    )

    private val labels = mapOf(
        CHAT to R.string.assistant_cap_chat, REASONING to R.string.assistant_cap_reasoning,
        WRITING to R.string.assistant_cap_writing, CREATIVE to R.string.assistant_cap_creative,
        TRANSLATION to R.string.assistant_cap_translation, REVIEW to R.string.assistant_cap_review,
        CODE to R.string.assistant_cap_code, MATH to R.string.assistant_cap_math,
        RESEARCH to R.string.assistant_cap_research, DATA to R.string.assistant_cap_data,
        LEGAL to R.string.assistant_cap_legal, MEDICAL to R.string.assistant_cap_medical,
        FINANCE to R.string.assistant_cap_finance, EDUCATION to R.string.assistant_cap_education,
        IMAGE to R.string.assistant_cap_image, VIDEO to R.string.assistant_cap_video,
        WEB_SEARCH to R.string.assistant_cap_web_search, MEMORY to R.string.assistant_cap_memory,
        SCHEDULE to R.string.assistant_cap_schedule, KNOWLEDGE to R.string.assistant_cap_knowledge,
    )
    private val separators = Regex("[\\s\\p{Z}_-]+")
    private val presetByKey = ALL_CAPABILITIES.associateBy(::key)

    @StringRes
    internal fun labelRes(capability: String): Int? = presetByKey[key(capability)]?.let(labels::get)

    internal fun key(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(separators, " ").trim()

    internal fun selectionKey(label: String): String = key(label).ifEmpty { label }

    internal fun hasReadableLabel(label: String): Boolean = label.isNotBlank() && label.none(Char::isISOControl) &&
        label.codePoints().anyMatch(Character::isLetterOrDigit)

    internal fun mergeEdits(current: List<String>, before: List<String>, after: List<String>): List<String> {
        val beforeKeys = before.mapTo(mutableSetOf(), ::selectionKey)
        val afterKeys = after.mapTo(mutableSetOf(), ::selectionKey)
        val removed = beforeKeys - afterKeys
        val currentRemaining = current.filterNot { selectionKey(it) in removed }
        val existing = currentRemaining.mapTo(mutableSetOf(), ::selectionKey)
        val added = after.filter { label -> selectionKey(label).let { it !in beforeKeys && existing.add(it) } }
        return currentRemaining + added
    }

    internal fun promptLabels(capabilities: List<String>): String = capabilities.asSequence()
        .filter(::hasReadableLabel)
        .distinctBy(::selectionKey)
        .take(12)
        .joinToString(" · ") { it.trim().take(48) }

    /** 从 AssistantEntity 解析能力标签列表。 */
    fun fromEntity(entity: AssistantEntity): List<String> {
        return parseCapabilitiesJson(entity.capabilitiesJson)
    }

    /** 把能力标签列表序列化为 JSON 字符串。 */
    fun toJson(capabilities: List<String>): String {
        return AppJson.encodeToString(
            ListSerializer(String.serializer()),
            capabilities.distinct().filter { it.isNotBlank() },
        )
    }

    /** 解析能力标签 JSON 字符串。 */
    fun parseCapabilitiesJson(json: String): List<String> {
        return editableLabels(json).orEmpty()
    }

    internal fun editableLabels(json: String): List<String>? {
        if (json.isBlank() || json == "[]") return emptyList()
        return try {
            val array = AppJson.parseToJsonElement(json) as? JsonArray ?: return null
            array.map { item ->
                val label = (item as? JsonPrimitive)?.takeIf { it.isString } ?: return null
                label.content
            }
        } catch (error: IllegalArgumentException) {
            Logger.w("AgentCapability", "Could not read saved capability labels", error)
            null
        }
    }
}
