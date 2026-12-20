package io.zer0.muse.data.agentbot

import io.zer0.common.VerificationPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URISyntaxException
import java.text.Normalizer
import java.time.YearMonth
import java.util.Collections
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

enum class BotActionKind { FORM, WEBSITE, DEMO }

enum class BotActionField { NICKNAME, EMAIL, CITY, DATE, QUANTITY, NOTE }

data class BotActionSpec(val field: BotActionField, val required: Boolean)

data class BotActionRequest(
    val id: String,
    val botId: String,
    val sessionId: String,
    val questionId: String,
    val kind: BotActionKind,
    val fields: List<BotActionSpec> = emptyList(),
    val website: String? = null,
    val host: String? = null,
)

data class BotActionAnswer(val completed: Boolean, val values: Map<BotActionField, String> = emptyMap())

enum class BotFieldError { REQUIRED, INVALID, PRIVATE }

private val demoFields = Collections.unmodifiableList(
    listOf(
        BotActionSpec(BotActionField.NICKNAME, required = true),
        BotActionSpec(BotActionField.EMAIL, required = false),
    ),
)
private val cancelledAction = BotActionAnswer(completed = false)
internal val actionTimeout = 5.minutes
private val jsonStringOrColon = Regex("\"(?:[^\"\\\\]|\\\\.)*\"|:")

fun parseBotAction(arguments: String, identity: AgentTurnIdentity, requestId: String): BotActionRequest? {
    if (arguments.length > 1024 || requestId.isBlank() || identity.validate() != null) return null
    val argumentsObject = try {
        Json.parseToJsonElement(arguments) as? JsonObject
    } catch (e: SerializationException) {
        return null // Invalid model arguments cannot open a card.
    } ?: return null
    if (argumentsObject.keys.any { it != "kind" && it != "fields" }) return null

    val fields = when (argumentsObject["kind"]) {
        JsonPrimitive("form") -> decodeBotFields(argumentsObject["fields"] as? JsonArray ?: return null) ?: return null
        JsonPrimitive("demo") -> {
            val provided = argumentsObject["fields"]
            if (provided != null && provided != JsonArray(emptyList())) return null
            demoFields
        }
        else -> return null
    }
    // Tree decoding replaces duplicate keys. Every colon outside a string must belong to a retained key.
    val fieldKeyCount = (argumentsObject["fields"] as? JsonArray).orEmpty().sumOf { (it as? JsonObject)?.size ?: 0 }
    if (jsonStringOrColon.findAll(arguments).count { it.value == ":" } != argumentsObject.size + fieldKeyCount) return null

    return BotActionRequest(
        id = requestId,
        botId = identity.assistantId,
        sessionId = identity.sessionId,
        questionId = identity.requestId,
        kind = if (argumentsObject["kind"] == JsonPrimitive("form")) BotActionKind.FORM else BotActionKind.DEMO,
        fields = fields,
    )
}

private fun decodeBotFields(fields: JsonArray): List<BotActionSpec>? {
    if (fields.size !in 1..BotActionField.entries.size) return null
    val decoded = fields.map { item ->
        val spec = item as? JsonObject ?: return null
        if (spec.keys != setOf("field", "required")) return null
        val field = BotActionField.entries.firstOrNull { JsonPrimitive(it.name.lowercase()) == spec["field"] }
            ?: return null
        val required = when (spec["required"]) {
            JsonPrimitive(true) -> true
            JsonPrimitive(false) -> false
            else -> return null
        }
        BotActionSpec(field, required)
    }
    return decoded.takeIf { it.hasUniqueFields() }
}

private fun List<BotActionSpec>.hasUniqueFields(): Boolean = size == map { it.field }.toSet().size

private val emailAddress = Regex("""[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")
private val isoDate = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}""")
private val digits = Regex("""[0-9]+""")
private val bareCode = Regex("""(?:\p{Nd}[ -]?){3,7}\p{Nd}""")
private val secretAssignment = Regex(
    """(?i)(?:\b(?:password|passwd|pwd|passcode|otp|pin|(?:one[ _-]*time|verification|security|auth)\s*code|(?:api|access|secret)[ _-]*key|(?:access|refresh)[ _-]*token|token)\b|密码|口令|验证码|校验码|动态码|令牌|密钥)["']?\s*(?:[:=]|\bis\b|是)\s*\S""",
)
private val labeledCode = Regex(
    """(?i)(?:\b(?:otp|pin|passcode|(?:one[ _-]*time|verification|security|auth)\s*code)\b|验证码|校验码|动态码)\s*#?\s*\p{Nd}{3,}""",
)
private val credentials = Regex(
    """(?i)\bbearer\s+[a-z0-9._~+/-]{8,}|-----BEGIN [A-Z ]*PRIVATE KEY-----|https?://[^\s/@:]+:[^\s/@]+@""",
)
private val passwordToken = Regex("""[\p{L}\p{Nd}!@#$%^&*+=?_-]{8,}""")
private val whitespace = Regex("""\s+""")

fun validateBotField(spec: BotActionSpec, text: String): BotFieldError? {
    val limit = when (spec.field) {
        BotActionField.NICKNAME -> 64
        BotActionField.EMAIL -> 254
        BotActionField.CITY -> 100
        BotActionField.DATE -> 10
        BotActionField.QUANTITY -> 9
        BotActionField.NOTE -> 500
    }
    if (text.length > limit) return BotFieldError.INVALID
    if (text.any { char ->
            (char.isISOControl() && !(spec.field == BotActionField.NOTE && char in "\n\r\t")) ||
                char.category == CharCategory.FORMAT
        }
    ) {
        return BotFieldError.INVALID
    }
    val value = text.trim()
    if (value.isEmpty()) return if (spec.required) BotFieldError.REQUIRED else null

    val searchable = Normalizer.normalize(value, Normalizer.Form.NFKC)
    if (VerificationPrivacy.sensitive(searchable) || secretAssignment.containsMatchIn(searchable) || labeledCode.containsMatchIn(searchable) ||
        credentials.containsMatchIn(searchable)
    ) {
        return BotFieldError.PRIVATE
    }
    // A valid ISO date also looks like an eight-digit code with hyphens.
    if (spec.field != BotActionField.DATE && spec.field != BotActionField.QUANTITY && bareCode.matches(searchable)) {
        return BotFieldError.PRIVATE
    }
    if (spec.field != BotActionField.EMAIL && searchable.split(whitespace).any { token ->
            passwordToken.matches(token) && token.any(Char::isLetter) &&
                token.any(Char::isDigit) && token.any { it in "!@#$%^&*+=?" }
        }
    ) {
        return BotFieldError.PRIVATE
    }

    val valid = when (spec.field) {
        BotActionField.NICKNAME, BotActionField.CITY, BotActionField.NOTE -> true
        BotActionField.EMAIL -> value.isBotActionEmail()
        BotActionField.DATE -> value.isBotActionDate()
        BotActionField.QUANTITY -> digits.matches(value)
    }
    return if (valid) null else BotFieldError.INVALID
}

private fun String.isBotActionEmail(): Boolean {
    if (!emailAddress.matches(this)) return false
    val localPart = substringBefore('@')
    val labels = substringAfter('@').split('.')
    return localPart.length <= 64 && !localPart.startsWith('.') && !localPart.endsWith('.') && ".." !in localPart &&
        labels.all { it.length <= 63 && !it.startsWith('-') && !it.endsWith('-') }
}

private fun String.isBotActionDate(): Boolean {
    if (!isoDate.matches(this)) return false
    val year = substring(0, 4).toInt()
    val month = substring(5, 7).toInt()
    val day = substring(8, 10).toInt()
    return year > 0 && month in 1..12 && day in 1..YearMonth.of(year, month).lengthOfMonth()
}

private fun BotActionRequest.hasValidShape(): Boolean {
    if (id.isBlank() || botId.isBlank() || sessionId.isBlank() || questionId.isBlank()) return false
    return when (kind) {
        BotActionKind.FORM -> website == null && host == null && fields.isNotEmpty() && fields.hasUniqueFields()
        BotActionKind.DEMO -> website == null && host == null && fields == demoFields
        BotActionKind.WEBSITE -> fields.isEmpty() && hasMatchingHttpsHost()
    }
}

private fun BotActionRequest.hasMatchingHttpsHost(): Boolean {
    val address = website ?: return false
    val expectedHost = host ?: return false
    val uri = try {
        URI(address)
    } catch (e: URISyntaxException) {
        return false // A malformed address cannot identify a website.
    }
    return uri.scheme == "https" && uri.host == expectedHost && uri.rawUserInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null
}

private fun BotActionRequest.checkedAnswer(answer: BotActionAnswer): BotActionAnswer? {
    if (!answer.completed || kind != BotActionKind.FORM) {
        return if (answer.values.isEmpty()) BotActionAnswer(completed = answer.completed) else null
    }
    val submitted = answer.values.toMap()
    if (submitted.keys.any { field -> fields.none { it.field == field } }) return null
    val values = buildMap {
        for (spec in fields) {
            val text = submitted[spec.field].orEmpty()
            if (validateBotField(spec, text) != null) return null
            if (text.isNotBlank()) put(spec.field, text.trim())
        }
    }
    return BotActionAnswer(completed = true, values = values)
}

fun botActionReceipt(request: BotActionRequest, answer: BotActionAnswer): String {
    val accepted = if (request.hasValidShape()) request.checkedAnswer(answer) else null
    return buildJsonObject {
        put("status", if (accepted?.completed == true) "completed" else "cancelled")
        if (request.kind == BotActionKind.FORM && accepted?.completed == true && accepted.values.isNotEmpty()) {
            put(
                "values",
                buildJsonObject {
                    accepted.values.forEach { (field, text) -> put(field.name.lowercase(), text) }
                },
            )
        }
    }.toString()
}

class BotActionGate {
    private class GateCancelled : CancellationException()

    private class Waiter(val request: BotActionRequest, private val job: Job) {
        val answer = CompletableDeferred<BotActionAnswer>()
        private val started = TimeSource.Monotonic.markNow()

        fun isLive(): Boolean = job.isActive && started.elapsedNow() < actionTimeout

        fun cancel() {
            job.cancel(GateCancelled())
            answer.complete(cancelledAction)
        }
    }

    private val lock = ReentrantLock()
    private val mutablePending = MutableStateFlow<BotActionRequest?>(null)
    val pending: StateFlow<BotActionRequest?> = mutablePending.asStateFlow()
    private val seenIds = mutableSetOf<String>()
    private var waiter: Waiter? = null

    suspend fun await(request: BotActionRequest): BotActionAnswer = await(request) {}

    internal suspend fun await(request: BotActionRequest, timeout: () -> Unit): BotActionAnswer = try {
        awaitRequest(request, timeout)
    } catch (e: GateCancelled) {
        cancelledAction
    }

    private suspend fun awaitRequest(request: BotActionRequest, timeout: () -> Unit): BotActionAnswer {
        // Website provenance is tied to the issued request instance. Form callers can hand in mutable lists.
        val snapshot = if (request.kind == BotActionKind.WEBSITE) {
            request
        } else {
            request.copy(fields = Collections.unmodifiableList(request.fields.toList()))
        }
        if (!snapshot.hasValidShape()) return cancelledAction
        return withTimeoutOrNull(actionTimeout.inWholeMilliseconds) {
            val entry = Waiter(snapshot, currentCoroutineContext().job)
            lock.withLock {
                if (!entry.isLive() || !seenIds.add(snapshot.id) || waiter != null) return@withTimeoutOrNull cancelledAction
                waiter = entry
            }
            val privacy = if (snapshot.kind == BotActionKind.WEBSITE) VerificationPrivacy.enter() else null
            try {
                if (snapshot.kind == BotActionKind.WEBSITE && !BotActionWebsite.stillCurrent(snapshot)) {
                    return@withTimeoutOrNull cancelledAction
                }
                lock.withLock {
                    if (waiter !== entry || !entry.isLive()) return@withTimeoutOrNull cancelledAction
                    mutablePending.value = snapshot
                }
                val answer = entry.answer.await()
                if (answer.completed && snapshot.kind == BotActionKind.WEBSITE && !BotActionWebsite.stillCurrent(snapshot)) {
                    return@withTimeoutOrNull cancelledAction
                }
                lock.withLock {
                    if (waiter !== entry || !entry.isLive()) return@withTimeoutOrNull cancelledAction
                    waiter = null
                    answer
                }
            } finally {
                privacy?.close()
                lock.withLock {
                    if (waiter === entry) {
                        waiter = null
                        mutablePending.value = null
                    }
                }
            }
        } ?: cancelledAction.also { timeout() }
    }

    fun resolve(id: String, answer: BotActionAnswer): Boolean {
        val (entry, accepted) = lock.withLock {
            val current = waiter ?: return false
            if (current.request.id != id || mutablePending.value !== current.request || !current.isLive()) return false
            val checked = current.request.checkedAnswer(answer) ?: return false
            if (!current.isLive()) return false
            mutablePending.value = null
            current to checked
        }
        return entry.answer.complete(accepted)
    }

    fun cancel() {
        val entry = lock.withLock {
            val current = waiter ?: return
            waiter = null
            mutablePending.value = null
            current
        }
        entry.cancel()
    }
}
