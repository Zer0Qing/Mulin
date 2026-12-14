package io.zer0.muse.ui.memory

import io.zer0.ai.core.MessageRole
import io.zer0.common.Hashing
import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.memory.space.MemorySpaceRepository
import io.zer0.memory.summary.SessionSummaryManager
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantMemoryAccessPolicy
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository

internal data class MemoryImpressionPage(
    val pending: List<MemoryImpression>,
    val confirmed: List<FactStore.Fact>,
)

internal class MemoryImpressionReview(
    private val settings: SettingsRepository,
    private val assistants: AssistantRepository,
    private val spaces: MemorySpaceRepository,
    private val sessions: SessionRepository,
    private val summaries: SessionSummaryManager,
    private val stores: (String) -> FactStore,
) {
    suspend fun load(owner: MemoryScopeKey): MemoryImpressionPage {
        val store = stores(owner.scope)
        val facts = store.getByScopeAndSpace(owner.scope, owner.spaceId, includeSuppressed = false)
        val confirmed = facts.filter { it.entityKey?.startsWith(FactStore.IMPRESSION_KEY_PREFIX) == true }
            .sortedByDescending { it.lastConfirmedAt }
        if (!canUseMemory(owner)) return MemoryImpressionPage(emptyList(), confirmed)
        val inactive = store.reviewedImpressionMarkers(owner.scope, owner.spaceId).mapTo(hashSetOf()) { it.normalizedFact }
        val confirmedKeys = facts.mapNotNullTo(hashSetOf()) { it.entityKey }
        val pending = summaries.getAllSummaries().asSequence()
            .filter { it.matchesConversationMemoryFilter(owner.scope, owner.spaceId) }
            .sortedByDescending { it.updatedAt }
            .take(SESSION_LIMIT)
            .toList()
            .flatMap { candidates(owner, it) }
            .filterNot { it.key in confirmedKeys || it.key in inactive || FactStore.dismissedImpressionKey(it.key) in inactive }
            .take(SUGGESTION_LIMIT)
        return MemoryImpressionPage(pending, confirmed)
    }

    suspend fun review(item: MemoryImpression, review: ImpressionReview, isAuthorized: () -> Boolean): Boolean {
        val owner = item.owner
        if (!isAuthorized() || !canUseMemory(owner)) return false
        val current = currentImpression(item) ?: return false
        val store = stores(owner.scope)
        val stillAuthorized = { isAuthorized() && settings.isMemoryEnabled() && item.authorization?.isCurrent() == true }
        return when (review) {
            ImpressionReview.Dismiss -> store.dismissImpression(owner, current.key, stillAuthorized)
            is ImpressionReview.Confirm -> store.confirmImpression(
                owner, current.key,
                FactStore.Fact(
                    fact = review.content,
                    sessionId = current.sessionId,
                    evidenceQuote = current.evidence.text,
                    evidenceMessageId = current.evidence.messageId,
                ),
                stillAuthorized,
                isSourceCurrent = {
                    canUseMemory(owner) && canReadSession(owner, current.sessionId) &&
                        summaries.getSummary(current.sessionId)?.let { latest ->
                            latest.matchesConversationMemoryFilter(owner.scope, owner.spaceId) &&
                                latest.summaryRevision == current.summaryRevision &&
                                Hashing.sha256Hex(latest.summary) == current.summaryFingerprint
                        } == true &&
                        sessions.getVisibleMessageIds(current.sessionId, setOf(current.evidence.messageId)).isNotEmpty()
                },
            ) > 0L
        }
    }

    suspend fun currentImpression(item: MemoryImpression): MemoryImpression? {
        if (item.authorization?.isCurrent() != true) return null
        val owner = item.owner
        val summary = summaries.getSummary(item.sessionId)
            ?.takeIf { it.matchesConversationMemoryFilter(owner.scope, owner.spaceId) } ?: return null
        return candidates(owner, summary).firstOrNull {
            it.key == item.key && it.summaryRevision == item.summaryRevision &&
                it.summaryFingerprint == item.summaryFingerprint && it.evidence == item.evidence &&
                it.authorization == item.authorization
        }
    }

    suspend fun canReadSession(owner: MemoryScopeKey, id: String): Boolean =
        sessions.getSessionById(id)?.let { session ->
            session.deletedAt == null && !session.ignoreMemory &&
                session.assistantId.ifBlank { "default" } == owner.assistantId
        } == true

    private suspend fun canUseMemory(owner: MemoryScopeKey): Boolean {
        if (!settings.isMemoryEnabled() || spaces.getSpace(owner.spaceId) == null) return false
        val assistant = assistants.getById(owner.assistantId) ?: return false
        return assistant.enabled && assistant.memoryEnabled &&
            AssistantMemoryAccessPolicy.canReadAssistantFacts(assistant.id, assistant.useGlobalMemory)
    }

    private suspend fun candidates(owner: MemoryScopeKey, summary: SessionSummaryManager.SummaryData): List<MemoryImpression> {
        val ticket = ConversationMemoryAuthorization.capture(owner.assistantId, summary.sessionId) ?: return emptyList()
        val source = sessions.getSessionById(summary.sessionId)?.takeIf {
            it.deletedAt == null && !it.ignoreMemory && it.assistantId.ifBlank { "default" } == owner.assistantId
        } ?: return emptyList()
        val sourceTime = ui106MemoryInstant(summary.updatedAt)?.toEpochMilli() ?: return emptyList()
        if (sourceTime <= source.memoryPolicyChangedAt) return emptyList()
        val userMessages = sessions.getRecentMessages(source.id, MESSAGE_LIMIT)
            .filter { it.role == MessageRole.USER && it.toText().isNotBlank() }
            .map { ImpressionEvidence(it.id.toString(), it.toText()) }
        val visible = sessions.getVisibleMessageIds(source.id, userMessages.mapTo(mutableSetOf()) { it.messageId })
        if (!ticket.isCurrent()) return emptyList()
        return projectMemoryImpressions(
            owner, source.id, source.title, summary.summaryRevision,
            Hashing.sha256Hex(summary.summary), summary.summary, userMessages.filter { it.messageId in visible },
        ).map { it.copy(authorization = ticket) }
    }

    private companion object {
        const val MESSAGE_LIMIT = 80
        const val SESSION_LIMIT = 12
        const val SUGGESTION_LIMIT = 12
    }
}
