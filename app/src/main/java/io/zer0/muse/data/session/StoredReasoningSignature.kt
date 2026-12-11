package io.zer0.muse.data.session

import io.zer0.ai.core.ReasoningReplayIdentity
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

private const val ORIGIN_PREFIX = "muse-reasoning-v1:"

@Serializable
internal data class StoredReasoningSignature(val origin: ReasoningReplayIdentity, val signature: String?)

internal fun UIMessage.encodeReasoningSignature(): String? {
    val origin = reasoningOrigin ?: return thinkingSignature
    return ORIGIN_PREFIX + AppJson.encodeToString(StoredReasoningSignature(origin, thinkingSignature))
}

internal fun decodeReasoningSignature(value: String?): StoredReasoningSignature? =
    value?.takeIf { it.startsWith(ORIGIN_PREFIX) }?.let {
        runCatching { AppJson.decodeFromString<StoredReasoningSignature>(it.removePrefix(ORIGIN_PREFIX)) }
            .onFailure { error -> Logger.w("SessionRepository", "Could not decode the reasoning origin", error) }
            .getOrNull()
    }
