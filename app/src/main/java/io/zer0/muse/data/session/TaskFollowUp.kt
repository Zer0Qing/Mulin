package io.zer0.muse.data.session

import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Only references and host observations. The local timeout never establishes a service deadline. */
internal data class TaskOrigin(
    val session: String,
    val assistant: String,
    val space: String,
    val question: String,
    val revision: Long = 0,
) {
    fun valid() = session.isNotBlank() && assistant.isNotBlank() && space.isNotBlank() && question.isNotBlank() && revision >= 0
}

internal enum class ActionResult { WAITING, CONFIRMED, ENDED, TIMED_OUT, INTERRUPTED }

internal data class TaskFollowUp(
    val owner: TaskOrigin,
    val action: String = "",
    val website: Boolean = false,
    val result: ActionResult? = null,
    val timeoutMillis: Long = 0,
    val notificationMissed: Boolean = false,
    val published: Boolean = false,
) {
    fun awaiting(id: String, site: Boolean, timeout: Long): TaskFollowUp? {
        if (owner.revision <= 0 || id.isBlank() || timeout <= 0 || action == id && result != ActionResult.WAITING) return null
        return copy(action = id, website = site, result = ActionResult.WAITING, timeoutMillis = timeout, published = false)
    }

    fun settle(id: String, end: ActionResult): TaskFollowUp? =
        if (action == id && result == ActionResult.WAITING && end != ActionResult.WAITING) copy(result = end) else null

    fun encode(previous: String?): String {
        val fields = parse(previous) ?: previous?.let { mapOf("legacyReceipt" to JsonPrimitive(it)) }.orEmpty()
        val fact = buildJsonObject {
            put("session", owner.session)
            put("assistant", owner.assistant)
            put("space", owner.space)
            put("question", owner.question)
            put("revision", owner.revision)
            put("notificationMissed", notificationMissed)
            result?.let {
                put("action", action)
                put("website", website)
                put("result", it.name)
                put("localGateTimeoutMs", timeoutMillis)
                put("published", published)
            }
        }
        return JsonObject(fields + (KEY to fact)).toString()
    }

    companion object {
        const val KEY = "taskFollowUp"

        private fun parse(receipt: String?): JsonObject? {
            if (receipt.isNullOrBlank()) return null
            return try {
                AppJson.parseToJsonElement(receipt) as? JsonObject
            } catch (_: SerializationException) {
                Logger.w("TaskFollowUp", "Could not read reply metadata")
                null
            }
        }

        fun read(receipt: String?, expected: TaskOrigin): TaskFollowUp? {
            if (!expected.valid() || receipt?.contains(KEY) != true) return null
            val fact = parse(receipt)?.get(KEY) as? JsonObject ?: return null
            fun field(key: String) = fact[key] as? JsonPrimitive
            if (field("session")?.contentOrNull != expected.session || field("assistant")?.contentOrNull != expected.assistant ||
                field("space")?.contentOrNull != expected.space || field("question")?.contentOrNull != expected.question ||
                field("revision")?.longOrNull != expected.revision
            ) return null
            val end = ActionResult.entries.firstOrNull { it.name == field("result")?.contentOrNull }
            val missed = field("notificationMissed")?.booleanOrNull == true
            if (end == null) return TaskFollowUp(expected, notificationMissed = true).takeIf { missed }
            val action = field("action")?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val timeout = field("localGateTimeoutMs")?.longOrNull?.takeIf { it > 0 } ?: return null
            if (expected.revision <= 0) return null
            return TaskFollowUp(
                expected, action, field("website")?.booleanOrNull ?: return null, end, timeout, missed,
                field("published")?.booleanOrNull == true && end != ActionResult.WAITING,
            )
        }
    }
}
