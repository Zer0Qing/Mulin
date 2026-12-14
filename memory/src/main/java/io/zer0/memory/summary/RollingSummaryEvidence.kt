package io.zer0.memory.summary

import io.zer0.ai.core.Model
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** A live reader of the entire eligible conversation branch before the facts deletion cutoff. */
class RollingSummarySource(
    internal val authorization: ConversationMemoryAuthorization.Ticket,
    private val spaceId: String,
    private val readCompleteHistory: suspend () -> List<UIMessage>?,
) {
    internal suspend fun matches(sessionId: String, assistantId: String, spaceId: String, fingerprint: String): Boolean {
        if (authorization.sessionId != sessionId || authorization.assistantId != assistantId ||
            this.spaceId != spaceId || !authorization.isCurrent()
        ) {
            return false
        }
        val current = resultOf { readCompleteHistory() }
            .onError { _, error -> Logger.w("RollingSummarySource", "无法核验完整来源，本次不复用摘要", error) }
            .getOrNull() ?: return false
        return authorization.isCurrent() && rollingSourceFingerprint(current) == fingerprint
    }
}

/** A client may opt in only when it can also attest to the settings used by a successful request. */
interface RollingSummaryModelRoute {
    suspend fun rollingSummaryModelIdentity(model: Model?): String?
}

class RollingSummaryRouteCapture internal constructor(
    private val expected: String,
) : AbstractCoroutineContextElement(Key) {
    private var recorded = false
    private var matched = true

    internal val confirmed: Boolean get() = recorded && matched

    companion object Key : CoroutineContext.Key<RollingSummaryRouteCapture> {
        suspend fun isActive(): Boolean = coroutineContext[Key] != null

        suspend fun record(identity: String?) {
            val capture = coroutineContext[Key] ?: return
            capture.recorded = true
            capture.matched = capture.matched && identity == capture.expected
        }
    }
}

internal fun rollingSourceFingerprint(messages: List<UIMessage>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String?) {
        val bytes = value?.encodeToByteArray()
        digest.update("${bytes?.size ?: -1}:".encodeToByteArray())
        if (bytes != null) digest.update(bytes)
    }
    for (message in messages) {
        add(message.id.toString())
        add(message.role.name)
        add(message.content)
        add(message.mood)
        add(message.createdAt.toString())
        add(message.seq.toString())
        add(message.commitSeq.toString())
        add(message.parentMessageId)
        add(message.variantGroupId)
        add(message.parentGroupId)
    }
    return digest.digest().toHexString()
}

internal data class RollingSummarySourceCheck(
    val source: RollingSummarySource,
    val fullFingerprint: String,
    val mutationVersion: Long?,
    val isAuthorized: () -> Boolean,
    val waitedForSummary: Boolean = false,
) {
    suspend fun matches(sessionId: String, ownership: SessionSummaryManager.SummaryOwnership): Boolean =
        isAuthorized() && source.matches(sessionId, ownership.assistantId, ownership.spaceId, fullFingerprint) && isAuthorized()
}
