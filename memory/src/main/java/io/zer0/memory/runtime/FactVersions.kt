package io.zer0.memory.runtime

import io.zer0.memory.fact.FactStore
import java.security.MessageDigest

/** Length-prefixed fields avoid delimiter ambiguity. Reopening a store invalidates all offers. */
internal class FactVersions(
    private val owner: MemoryScopeKey,
    private val store: FactStore,
    private val fence: MemoryWriteFence,
) {
    private val prefix = listOf(owner.assistantId, owner.scope, owner.spaceId, store.toolGeneration, fence.generation.toString())

    fun token(fields: List<String?>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in prefix + fields) {
            val bytes = field?.toByteArray()
            digest.update("${bytes?.size ?: -1}:".toByteArray())
            if (bytes != null) digest.update(bytes)
        }
        return digest.digest().toHexString()
    }

    suspend fun detail(row: FactStore.Fact): FactDetail {
        val latest = store.db.factRevisionDao().getByFactId(row.id, 1).firstOrNull()?.id
        val fields = with(row) {
            listOf(
                "fact", id.toString(), latest?.toString(), fact, createdAt, sessionId, time,
                importance.toString(), category, confidence.toString(), source, expiresAt, lastConfirmedAt,
                lastHitAt, hitCount.toString(), pinnedAt, entityKey, score.toString(), suppressedAt,
                supersedesId?.toString(), mergedIntoId?.toString(), evidenceQuote, evidenceMessageId,
                conflictStatus, conflictWithId?.toString(), resolvedById?.toString(),
            ) + tags
        }
        return FactDetail(row, token(fields))
    }

    fun plan(operation: String, content: String, groups: List<List<FactDetail>>): FactPlan {
        val values = buildList {
            add(operation)
            add(content)
            add(store.scopedMutationVersion(owner.scope, owner.spaceId).toString())
            for (group in groups) {
                add(group.size.toString())
                for (detail in group) add(detail.version)
            }
        }
        return FactPlan(token(values), groups)
    }
}
