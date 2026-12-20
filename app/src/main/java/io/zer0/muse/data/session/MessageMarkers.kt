package io.zer0.muse.data.session

import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 助手正文里的带内记号：它记的是"这一条停在哪儿"，不是给人读的一句话。
 *
 * 原来直接把「[已中断]」写进 assistant.content 落库，界面切成英文后那一行仍是中文
 * （走查 §十五 三-N4）。记号本身从不显示：渲染时由界面换成当前语言的说法；
 * 旧的中文写法在读取侧折回同一记号，存量会话不必迁移也能跟着界面走。
 */
object MessageMarkers {
    /** 生成被中断的记号。 */
    const val INTERRUPTED: String = "[msg:interrupted]"

    private const val RESTART_KEY = "restartInterruption"

    internal data class RestartInterruption(
        val uncertainTool: Boolean,
        val pendingCallId: String?,
        val spaceId: String?,
        val assistantId: String?,
        val questionId: String?,
        val generationId: String?,
    )

    internal fun restartInterruption(receipt: String?): RestartInterruption? {
        if (receipt?.contains("\"$RESTART_KEY\"") != true) return null
        val value = receiptObject(receipt)?.get(RESTART_KEY) as? JsonObject ?: return null
        return RestartInterruption(
            uncertainTool = (value["uncertainTool"] as? JsonPrimitive)?.booleanOrNull ?: return null,
            pendingCallId = (value["pendingCallId"] as? JsonPrimitive)?.contentOrNull,
            spaceId = (value["spaceId"] as? JsonPrimitive)?.contentOrNull,
            assistantId = (value["assistantId"] as? JsonPrimitive)?.contentOrNull,
            questionId = (value["questionId"] as? JsonPrimitive)?.contentOrNull,
            generationId = (value["generationId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull,
        )
    }

    internal fun markRestartInterrupted(
        receipt: String?,
        uncertainTool: Boolean,
        pendingCallId: String? = null,
        spaceId: String? = null,
        assistantId: String? = null,
        questionId: String? = null,
        generationId: String? = null,
    ): String {
        val interruption = JsonObject(mapOf(
            "uncertainTool" to JsonPrimitive(uncertainTool),
            "pendingCallId" to JsonPrimitive(pendingCallId),
            "spaceId" to JsonPrimitive(spaceId),
            "assistantId" to JsonPrimitive(assistantId),
            "questionId" to JsonPrimitive(questionId),
            "generationId" to JsonPrimitive(generationId),
        ))
        val fields = receiptObject(receipt) ?: receipt?.let { mapOf("legacyReceipt" to JsonPrimitive(it)) }.orEmpty()
        return JsonObject(fields + (RESTART_KEY to interruption)).toString()
    }

    internal fun clearRestartInterruption(receipt: String?): String? {
        if (receipt?.contains("\"$RESTART_KEY\"") != true) return receipt
        val fields = receiptObject(receipt)?.minus(RESTART_KEY) ?: return receipt
        return fields.takeIf { it.isNotEmpty() }?.let { JsonObject(it).toString() }
    }

    private fun receiptObject(receipt: String?): JsonObject? {
        if (receipt.isNullOrBlank()) return null
        return try {
            AppJson.parseToJsonElement(receipt) as? JsonObject
        } catch (_: SerializationException) {
            Logger.w("MessageMarkers", "Could not read saved reply metadata")
            null
        }
    }


    /** 修复前落库的中文写法，只用于读取侧兼容。 */
    private const val LEGACY_INTERRUPTED: String = "[已中断]"

    /** 追加时用的分隔,与 [stripInterrupted] 认得的写法保持一致。 */
    val interruptedSuffix: String = "\n\n$INTERRUPTED"

    internal fun markInterrupted(content: String): String {
        val tail = content.trimEnd()
        return if (tail.endsWith(INTERRUPTED) || tail.endsWith(LEGACY_INTERRUPTED)) content else content + interruptedSuffix
    }

    /** 这条正文是否被标成中断过（含旧的中文写法）。 */
    fun isInterrupted(content: String): Boolean = content.contains(INTERRUPTED) || content.contains(LEGACY_INTERRUPTED)

    /** 去掉结尾的中断记号,返回断点前的正文;没有记号时原样返回。 */
    fun stripInterrupted(content: String): String {
        var out = content
        for (suffix in STRIPPED_SUFFIXES) {
            if (out.endsWith(suffix)) {
                out = out.removeSuffix(suffix)
                break
            }
        }
        return out.trimEnd()
    }

    /**
     * 回复被长度限制截断的记号。
     *
     * 以前落库的是 `err_reply_truncated` 那句**当时语言**的文案,于是"继续生成"按钮
     * 的判据（拿当前语言的文案去比对正文）一切语言就失效——功能坏掉而不只是显示不对。
     */
    const val TRUNCATED: String = "[msg:truncated]"

    val truncatedSuffix: String = "\n\n$TRUNCATED"

    const val NO_VISIBLE_REPLY: String = "[msg:no_visible_reply]"

    fun isMissingVisibleReply(content: String): Boolean = content.trim() == NO_VISIBLE_REPLY

    // 旧库把截断发生时的界面文案写进正文。语言切换后仍需识别旧值。
    private val continuationMarkers = listOf(
        INTERRUPTED,
        LEGACY_INTERRUPTED,
        TRUNCATED,
        NO_VISIBLE_REPLY,
        "（回复因长度限制被截断）",
        "(Reply truncated due to length limit)",
        "（長さ制限により返信が切り詰められました）",
        "(Resposta truncada pelo limite de tamanho)",
        "(Respuesta truncada por el límite de longitud)",
        "(Ответ обрезан из-за ограничения длины)",
        "(길이 제한으로 응답이 잘렸습니다)",
    )

    /** 只有尾部记号表示生成未结束。保留记号前的正文及原有空白供续写。 */
    internal fun continuationPrefix(content: String): String? {
        var prefix = content
        while (true) {
            val tail = prefix.trimEnd()
            val marker = continuationMarkers.firstOrNull { tail.endsWith(it) } ?: break
            val beforeMarker = tail.removeSuffix(marker)
            prefix = if (beforeMarker.endsWith("\r\n\r\n")) {
                beforeMarker.removeSuffix("\r\n\r\n")
            } else {
                beforeMarker.removeSuffix("\n\n")
            }
        }
        return prefix.takeIf { it != content }
    }

    /**
     * 这条正文是否被标成截断过。
     *
     * [legacyMarker] 是调用方按当前语言读到的旧文案：修复前落库的正文里写的是那句话，
     * 没有别的办法认出它，只能继续比一次。
     */
    fun isTruncated(content: String, legacyMarker: String): Boolean =
        content.contains(TRUNCATED) || (legacyMarker.isNotBlank() && content.contains(legacyMarker))

    /** 去掉结尾的截断记号。 */
    fun stripTruncated(content: String): String {
        var out = content
        for (suffix in listOf(truncatedSuffix, TRUNCATED)) {
            if (out.endsWith(suffix)) {
                out = out.removeSuffix(suffix)
                break
            }
        }
        return out.trimEnd()
    }

    private val STRIPPED_SUFFIXES: List<String> = listOf(
        interruptedSuffix,
        INTERRUPTED,
        "\n\n$LEGACY_INTERRUPTED",
        LEGACY_INTERRUPTED,
    )

    /**
     * 把正文里的记号换成当前界面语言的那句话。
     *
     * 展示层**不能**提前删掉记号：删完正文可能变成空串，而下游一串「正文为空就不渲染」
     * 的判据会把整条气泡吞掉（走查 §十六 实测：助手气泡只剩操作图标，正文一片空白）。
     * 所以记号留在正文里，到这里才换成一句话。
     */
    fun localize(content: String, interruptedText: String, truncatedText: String): String = content
        .replace(INTERRUPTED, interruptedText)
        .replace(LEGACY_INTERRUPTED, interruptedText)
        .replace(TRUNCATED, truncatedText)

    fun localize(content: String, interruptedText: String, truncatedText: String, missingReplyText: String): String =
        localize(content, interruptedText, truncatedText).replace(NO_VISIBLE_REPLY, missingReplyText)

    /**
     * 把正文里的记号统一成与语言无关的写法，供**落库**用。
     *
     * 会话列表的预览列是一份写进库的快照，一旦把某一种语言的句子写进去，
     * 切语言后那一行就永远停在旧语言（走查 §十六 实测：英文界面的会话副标题仍是「[已中断]」）。
     * 所以快照里只放记号，话留给渲染层说。
     *
     * 截断的旧写法只有"当前语言的那句话"可比（[legacyTruncatedText]），
     * 别的语言历史值认不出来，只能原样留着——不猜。
     */
    fun neutralize(content: String, legacyTruncatedText: String): String {
        var out = content.replace(LEGACY_INTERRUPTED, INTERRUPTED)
        if (legacyTruncatedText.isNotBlank()) out = out.replace(legacyTruncatedText, TRUNCATED)
        return out
    }
}
