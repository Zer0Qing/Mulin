package io.zer0.muse.proactive

import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingSource
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.briefingDigest
import io.zer0.muse.data.isBriefingEditorialNoise
import io.zer0.muse.data.proactive.FollowUpEvidence
import io.zer0.muse.data.proactive.FollowUpPlan
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ThoughtDeriver
import io.zer0.muse.data.proactive.ThoughtKind
import io.zer0.muse.data.proactive.ThoughtSource
import io.zer0.muse.data.proactive.ThoughtStatus
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.first
import java.time.ZoneId

internal class ConversationFollowUpRecorder(
    private val db: MuseDb,
    private val sessions: SessionRepository,
    private val settings: SettingsRepository,
    private val conversations: BriefingConversations,
) {
    data class Due(val id: String, val material: BriefingConversations.Material, val afterEvent: Boolean)

    suspend fun due(
        atSlot: Long,
        now: Long,
        alreadyBriefed: Set<String>,
        includeAssistant: suspend (assistantId: String, spaceId: String) -> Boolean = { _, _ -> true },
    ): Due? = dueItems(atSlot, now, alreadyBriefed, limit = 1, includeAssistant = includeAssistant).firstOrNull()

    suspend fun dueItems(
        atSlot: Long,
        now: Long,
        alreadyBriefed: Set<String>,
        limit: Int,
        includeAssistant: suspend (assistantId: String, spaceId: String) -> Boolean,
    ): List<Due> {
        if (limit <= 0) return emptyList()
        val space = settings.currentSpaceIdFlow.first()
        val items = mutableListOf<Due>()
        for (thought in db.pendingThoughtDao().getAllOpen()) {
            if (thought.id in alreadyBriefed || thought.lastSurfacedAt != null || thought.createdAt >= atSlot ||
                thought.triggerAt?.let { it > atSlot } == true || thought.expiresAt?.let { it <= now } == true
            ) {
                continue
            }
            val evidence = FollowUpEvidence.fromSourceRef(thought.sourceRef) ?: continue
            if (evidence.topic.isBlank() || !includeAssistant(thought.assistantId, space)) continue
            val excerpt = conversations.sourceExcerpt(evidence.source, thought.assistantId, space) ?: continue
            if (excerpt.isBriefingEditorialNoise()) continue
            val assistant = db.assistantDao().getById(thought.assistantId) ?: continue
            val material = BriefingConversations.Material(evidence.source, assistant.id, assistant.name, excerpt)
            items += Due(thought.id, material, evidence.stage == "after")
            if (items.size == limit) break
        }
        return items
    }

    suspend fun record(sessionId: String, messageId: String, spaceId: String): Long? {
        val message = sessions.getMessageById(messageId) ?: return null
        if (message.sessionId != sessionId || message.role != MessageRole.USER.name || message.deletedAt != null) return null
        if (message.content.isBriefingEditorialNoise()) return null
        val plans = ThoughtDeriver.fromUserMessage(message.content, message.createdAt, ZoneId.systemDefault())
        if (plans.isEmpty()) return null
        val session = sessions.getSessionById(sessionId) ?: return null
        val assistantId = session.assistantId
        val source = BriefingSource(sessionId, messageId, spaceId, briefingDigest(message.content))
        if (conversations.sourceExcerpt(source, assistantId, spaceId) == null) return null
        val authorization = io.zer0.memory.runtime.ConversationMemoryAuthorization.capture(assistantId, sessionId) ?: return null
        val revisions = plans.map { plan ->
            val evidence = FollowUpEvidence(
                source,
                plan.eventStart?.toString(),
                plan.eventEnd?.toString(),
                message.parentMessageId ?: message.variantGroupId,
                plan.topic,
                plan.stage,
            )
            plan.toEntity(evidence, assistantId, message.createdAt)
        }
        return db.withTransaction {
            if (ProcessWriteGate.restoring || !authorization.isCurrent() || settings.currentSpaceIdFlow.first() != spaceId) {
                return@withTransaction null
            }
            revisions.mapNotNull { storeRevision(it) }.minOrNull()
        }
    }

    private suspend fun storeRevision(revised: PendingThoughtEntity): Long? {
        val reads = db.pendingThoughtDao()
        if (reads.getById(revised.id) != null) return null
        val source = FollowUpEvidence.fromSourceRef(revised.sourceRef) ?: return null
        val current = reads.getFollowUpHistory(revised.assistantId).filter {
            val original = FollowUpEvidence.fromSourceRef(it.sourceRef)
            original?.topic == source.topic && original.stage == source.stage &&
                original.source.sessionId == source.source.sessionId && original.source.spaceId == source.source.spaceId
        }
        if (current.any { it.createdAt >= revised.createdAt }) return null
        val now = System.currentTimeMillis()
        val row = if (revised.statusEnum() == ThoughtStatus.OPEN && revised.expiresAt?.let { it <= now } == true) {
            revised.copy(status = ThoughtStatus.EXPIRED.name)
        } else if (revised.seed.isBlank()) {
            revised.copy(seed = current.firstOrNull()?.seed.orEmpty())
        } else {
            revised
        }
        if (row.statusEnum() != ThoughtStatus.OPEN && current.isEmpty()) return null
        if (reads.insertIfAbsent(row) == -1L) return null
        current.filter { it.statusEnum() == ThoughtStatus.OPEN }.forEach {
            val terminal = if (row.statusEnum() == ThoughtStatus.OPEN) ThoughtStatus.DROPPED else row.statusEnum()
            db.pendingThoughtWriteDao().updateStatus(it.id, terminal.name)
        }
        return row.triggerAt?.takeIf { row.statusEnum() == ThoughtStatus.OPEN && it > now }
    }

    private fun FollowUpPlan.toEntity(evidence: FollowUpEvidence, assistantId: String, saidAt: Long): PendingThoughtEntity =
        PendingThoughtEntity(
            id = DailyBriefingRecord.stableUuid("follow-up:$assistantId:${evidence.source.messageId}:$topic:$stage"),
            assistantId = assistantId,
            kind = ThoughtKind.FOLLOW_UP.name,
            seed = seed,
            source = ThoughtSource.CONVERSATION.name,
            sourceRef = evidence.asSourceRef(),
            createdAt = saidAt,
            expiresAt = expiresAt,
            triggerAt = triggerAt,
            status = status.name,
        )
}
