package io.zer0.muse.ui.memory

import io.zer0.common.Hashing
import io.zer0.memory.fact.FactStore
import io.zer0.memory.format.RollingSummaryFormat
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.MemoryScopeKey

internal data class ImpressionEvidence(val messageId: String, val text: String)

internal data class MemoryImpression(
    val owner: MemoryScopeKey,
    val key: String,
    val sessionId: String,
    val sessionTitle: String,
    val summaryRevision: Long,
    val summaryFingerprint: String,
    val evidence: ImpressionEvidence,
    val content: String,
    val authorization: ConversationMemoryAuthorization.Ticket? = null,
)

internal sealed interface ImpressionReview {
    data class Confirm(val content: String) : ImpressionReview
    data object Dismiss : ImpressionReview
}

internal fun projectMemoryImpressions(
    owner: MemoryScopeKey,
    sessionId: String,
    sessionTitle: String,
    summaryRevision: Long,
    summaryFingerprint: String,
    summary: String,
    userMessages: List<ImpressionEvidence>,
): List<MemoryImpression> {
    val section = RollingSummaryFormat.extractFactSection(summary)
    if (RollingSummaryFormat.isEmptyFactSection(section)) return emptyList()
    return section.lineSequence().mapNotNull { line ->
        val claim = line.takeIf { it.startsWith("- ") }?.drop(2)?.trim()?.trim('“', '”', '"')
            ?.takeIf { it.length in 4..200 } ?: return@mapNotNull null
        val evidence = userMessages.asReversed().firstOrNull { claim in it.text } ?: return@mapNotNull null
        MemoryImpression(
            owner = owner,
            key = FactStore.IMPRESSION_KEY_PREFIX + Hashing.sha256Hex("$sessionId|$claim"),
            sessionId = sessionId,
            sessionTitle = sessionTitle,
            summaryRevision = summaryRevision,
            summaryFingerprint = summaryFingerprint,
            evidence = evidence.copy(text = claim),
            content = claim,
        )
    }.distinctBy(MemoryImpression::key).toList()
}
