package io.zer0.memory.runtime

import androidx.room.withTransaction
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pii.PiiGuard

internal class FactToolSession(
    val cases: DefaultMemoryUseCases,
    val owner: MemoryScopeKey,
    val authorized: () -> Boolean,
) {
    val gate = DefaultMemoryWriteGate.shared
    val fence = gate.fence()
    val store = cases.factStoreProvider(owner.assistantId)
    val versions = FactVersions(owner, store, fence)
    val scope = owner.scope
    val space = owner.spaceId

    fun allowed(): Boolean = store.assistantId == owner.assistantId && !gate.blocksWrite(owner, fence) &&
        store.sourceVersion(scope, space).authorizes(authorized) && cases.factStoreProvider(owner.assistantId) === store

    suspend fun checkAccess() {
        checkMemoryExecution()
        requireFact(allowed(), "denied")
    }

    suspend fun <T> read(block: suspend FactToolSession.() -> T): T {
        checkAccess()
        val result = store.db.withTransaction { block() }
        checkAccess()
        return result
    }

    suspend fun <T : Any> write(block: suspend FactToolSession.() -> T, verify: suspend FactToolSession.(T) -> Unit): T =
        cases.withScopeLock(owner) {
            checkAccess()
            val result = store.runAuthorizedMutation(::allowed) { block() } ?: throw FactToolException("denied")
            checkAccess()
            verify(result)
            checkAccess()
            result
        }

    suspend fun rows(): List<FactStore.Fact> =
        store.currentSearchMatches(store.getByScopeAndSpace(scope, space), scope, space).sortedBy { it.id }

    suspend fun owned(id: Long): FactStore.Fact {
        requireFact(id > 0)
        return store.getById(id)?.takeIf { it.scope == scope && it.spaceId == space }
            ?: throw FactToolException("missing")
    }

    suspend fun selected(id: Long, expected: String): FactStore.Fact {
        val row = owned(id)
        requireFact(versions.detail(row).version == expected, "stale")
        requireFact(store.currentSearchMatches(listOf(row), scope, space).isNotEmpty(), "protected")
        return row
    }

    suspend fun verifyDetail(result: FactDetail) {
        requireFact(versions.detail(owned(result.fact.id)) == result, "stale")
    }

    suspend fun mergeGroup(group: List<FactDetail>, content: String): FactDetail {
        val ids = group.map { it.fact.id }
        val id = store.mergeFacts(ids, content, scope, space) ?: throw FactToolException("failed")
        val result = owned(id)
        requireFact(result.fact == content && store.getMergedChildren(id).map { it.id } == ids.sorted(), "failed")
        return versions.detail(result)
    }

    suspend fun mergePlan(ids: List<Long>, content: String): FactPlan {
        requireFact(ids.size in 2..20 && ids.distinct().size == ids.size)
        val text = clean(content)
        val eligible = eligible().associateBy { it.id }
        val group = ids.map { id -> versions.detail(eligible[id] ?: throw FactToolException("protected")) }
        requireFact(store.getTombstones(scope, space).none { FactStore.matchesTombstone(text, it) }, "protected")
        return versions.plan("merge", content, listOf(group))
    }

    suspend fun organizePlan(): FactPlan {
        val groups = duplicates(eligible()).filter { group ->
            group.size <= 20 && group.map { it.category to it.entityKey }.distinct().size == 1 &&
                group.map { it.expiresAt }.distinct().size == 1
        }.take(10).map { group -> group.map { versions.detail(it) } }
        return versions.plan("organize", "", groups)
    }

    suspend fun eligible(): List<FactStore.Fact> {
        val reviewed = store.db.factDao().getReviewedIds(scope, space).toSet()
        val merged = store.db.factDao().getByScopeAndSpace(scope, space).mapNotNullTo(hashSetOf()) { it.mergedIntoId }
        return rows().filter {
            it.id !in reviewed && it.id !in merged && it.pinnedAt == null && it.suppressedAt == null &&
                it.conflictStatus == "none" && it.supersedesId == null
        }
    }

    fun duplicates(rows: List<FactStore.Fact>): List<List<FactStore.Fact>> =
        rows.groupBy { it.fact.trim() }.values.filter { it.size > 1 && it.first().fact.isNotBlank() }

    fun conflicts(rows: List<FactStore.Fact>): List<FactCandidate> {
        val byId = rows.associateBy { it.id }
        return rows.mapNotNull { row ->
            val peer = byId[row.conflictWithId] ?: return@mapNotNull null
            if (row.id < peer.id && row.conflictStatus == "pending" && peer.conflictStatus == "pending" &&
                peer.conflictWithId == row.id
            ) {
                FactCandidate("conflict", listOf(row.id, peer.id))
            } else {
                null
            }
        }
    }

    fun clean(text: String): String {
        requireFact(text.isNotBlank())
        return PiiGuard.scrub(text.trim()).cleaned.also { requireFact(it.isNotBlank()) }
    }

    fun projection() = FactProjection(
        cases.projectionDb ?: throw FactToolException("unavailable"),
        owner,
        store,
        versions,
        ::checkAccess,
    )

    suspend fun compile(version: String): Int = cases.withScopeLock(owner) {
        checkAccess()
        val result = projection().publish(version)
        checkAccess()
        result
    }
}
