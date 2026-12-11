package io.zer0.muse.tools

import kotlinx.serialization.Serializable

/** Identifies the input and reply that own an approval or a deferred receipt. */
@Serializable
data class DelegationOrigin(
    val surface: Surface,
    val sessionId: String,
    val assistantId: String? = null,
    val turnId: String,
    val anchorMessageId: String,
    val runId: String,
    val branchId: String = anchorMessageId,
) {
    @Serializable
    enum class Surface { CHAT, AGENT, GROUP }
}
