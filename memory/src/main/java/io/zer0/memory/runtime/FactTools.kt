package io.zer0.memory.runtime

import io.zer0.memory.fact.FactRevisionEntity
import io.zer0.memory.fact.FactStore

data class FactDetail(val fact: FactStore.Fact, val version: String)
data class FactCandidate(val kind: String, val ids: List<Long>)
data class FactStats(val current: Int, val suppressed: Int, val pinned: Int, val conflicts: Int)
data class FactPlan(val version: String, val groups: List<List<FactDetail>>)
class FactToolException(val code: String) : IllegalStateException(code)

internal fun requireFact(value: Boolean, code: String = "invalid") {
    if (!value) throw FactToolException(code)
}

/** The caller supplies a trusted turn scope and the complete live authorization predicate. */
fun MemoryUseCases.factTools(scope: MemoryScopeKey, isAuthorized: () -> Boolean): FactTools {
    val cases = this as? DefaultMemoryUseCases ?: throw FactToolException("unavailable")
    requireFact((scope.normalized() as? MemoryScopeResult.Valid)?.value == scope)
    val expected = if (scope.assistantId == "default") "main" else scope.assistantId
    requireFact(scope.scope == expected && scope.assistantId != "main", "denied")
    requireFact(isAuthorized(), "denied")
    return FactTools(cases, scope, isAuthorized)
}

class FactTools internal constructor(
    cases: DefaultMemoryUseCases,
    owner: MemoryScopeKey,
    authorized: () -> Boolean,
) {
    private val session = FactToolSession(cases, owner, authorized)

    suspend fun list(offset: Int = 0, limit: Int = 20): List<FactDetail> = session.read {
        rows().page(offset, limit).map { versions.detail(it) }
    }

    suspend fun detail(id: Long): FactDetail = session.read { versions.detail(owned(id)) }

    suspend fun history(id: Long, offset: Int = 0, limit: Int = 20): List<FactRevisionEntity> = session.read {
        owned(id)
        requireFact(limit in 1..50 && offset in 0..(Int.MAX_VALUE - limit))
        store.db.factRevisionDao().getByFactId(id, offset + limit).drop(offset)
    }

    suspend fun revision(id: Long, revisionId: Long): FactRevisionEntity = session.read {
        owned(id)
        requireFact(revisionId > 0)
        store.db.factRevisionDao().getRevision(id, revisionId) ?: throw FactToolException("missing")
    }

    suspend fun stats(): FactStats = session.read {
        val all = rows()
        FactStats(all.size, all.count { it.suppressedAt != null }, all.count { it.pinnedAt != null }, conflicts(all).size)
    }

    suspend fun candidates(offset: Int = 0, limit: Int = 20): List<FactCandidate> = session.read {
        val all = rows()
        val duplicates = duplicates(all).map { group -> FactCandidate("duplicate", group.map { it.id }) }
        (conflicts(all) + duplicates).page(offset, limit)
    }

    suspend fun revise(id: Long, version: String, content: String): FactDetail = change(id, version, content, null)

    suspend fun restore(id: Long, version: String, revisionId: Long): FactDetail = change(id, version, null, revisionId)

    private suspend fun change(id: Long, expected: String, content: String?, revision: Long?): FactDetail = session.write({
        val row = selected(id, expected)
        val replacement = content ?: revision?.let {
            store.db.factRevisionDao().getRevision(id, it)?.takeIf(FactRevisionEntity::changesContent)?.oldContent
        } ?: throw FactToolException("missing")
        val text = clean(replacement)
        requireFact(text != row.fact)
        val changed = if (revision == null) {
            store.correctFact(id, owner, row.fact, text)
        } else {
            store.restoreFact(id, owner, row.fact, revision)
        }
        requireFact(changed && owned(id).fact == text, "failed")
        val latest = store.db.factRevisionDao().getByFactId(id, 1).singleOrNull()
        requireFact(latest?.oldContent == row.fact && latest.newContent == text, "failed")
        versions.detail(owned(id))
    }) { verifyDetail(it) }

    suspend fun delete(id: Long, version: String): Boolean {
        session.write({
            val row = selected(id, version)
            requireFact(store.getMergedChildren(id).isEmpty(), "protected")
            requireFact(store.delete(id, owner.assistantId, scope, space) && store.db.factDao().getById(id) == null, "failed")
            row
        }) { row ->
            requireFact(store.db.factDao().getById(id) == null, "failed")
            if (row.pinnedAt != null) cases.clearLegacyPinnedResidue(row.fact, owner.assistantId)
        }
        return true
    }

    suspend fun previewMerge(ids: List<Long>, content: String): FactPlan = session.read { mergePlan(ids, content) }

    suspend fun merge(ids: List<Long>, content: String, version: String): FactDetail = session.write({
        val plan = mergePlan(ids, content)
        requireFact(plan.version == version, "stale")
        mergeGroup(plan.groups.single(), clean(content))
    }) { verifyDetail(it) }

    suspend fun previewOrganize(): FactPlan = session.read { organizePlan() }

    suspend fun organize(version: String): List<FactDetail> = session.write({
        val plan = organizePlan()
        requireFact(plan.version == version, "stale")
        plan.groups.map { group ->
            checkAccess()
            mergeGroup(group, group.first().fact.fact.trim())
        }
    }) { results -> results.forEach { verifyDetail(it) } }

    suspend fun previewCompile(): String = session.read { projection().preview() }

    suspend fun compile(version: String): Int = session.compile(version)
}

private fun <T> List<T>.page(offset: Int, limit: Int): List<T> {
    requireFact(offset >= 0 && limit in 1..50)
    return drop(offset).take(limit)
}
