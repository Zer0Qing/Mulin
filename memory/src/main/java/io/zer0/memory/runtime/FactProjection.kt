package io.zer0.memory.runtime

import androidx.room.withTransaction
import io.zer0.memory.compile.FactsSectionProjector
import io.zer0.memory.compile.MemoryCompiler
import io.zer0.memory.fact.FactStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.ScopedCompiledSectionEntity
import java.time.Instant

/** Tool compilation projects the table only. Never import orphan lines from an older projection. */
internal class FactProjection(
    private val db: MemoryDb,
    private val owner: MemoryScopeKey,
    private val store: FactStore,
    private val versions: FactVersions,
    private val checkAccess: suspend () -> Unit,
) {
    private val dao = db.scopedCompiledSectionDao()
    private val key = MemoryCompiler.Section.FACTS.key
    private val scope = owner.scope
    private val space = owner.spaceId

    private suspend fun current() = dao.get(key, scope, space)

    private suspend fun snapshot(): Pair<String, String> {
        val rows = store.getByScopeAndSpace(scope, space, includeSuppressed = false)
        val markers = store.getTombstones(scope, space)
        val projected = FactsSectionProjector.project(
            rows.map { it.copy(fact = FactStore.filterTombstonedLines(it.fact, markers)) },
        )
        val fields = buildList {
            add("compile")
            add(store.scopedMutationVersion(scope, space).toString())
            add(store.latestScopedDeletion(scope, space))
            add(projected)
            addAll(markers.sorted())
            add(null)
            for (row in rows.sortedBy { it.id }) add(versions.detail(row).version)
        }
        return versions.token(fields) to projected
    }

    private fun offer(source: String, old: ScopedCompiledSectionEntity?): String = versions.token(
        listOf(source, old?.updatedAt, old?.content, old?.fingerprint, old?.status, old?.sourceFingerprint),
    )

    suspend fun preview(): String = offer(snapshot().first, current())

    suspend fun publish(expected: String): Int {
        // The source DB is read-only here. Hold its writer slot through the projection commit.
        val result = store.db.withTransaction {
            val (source, text) = snapshot()
            db.withTransaction {
                requireFact(offer(source, current()) == expected, "stale")
                checkAccess()
                val now = Instant.now()
                val cutoff = store.latestScopedDeletion(scope, space)?.let(Instant::parse)
                requireFact(cutoff == null || now.isAfter(cutoff), "stale")
                val row = ScopedCompiledSectionEntity(
                    sectionKey = key,
                    scope = scope,
                    spaceId = space,
                    content = text,
                    updatedAt = now.toString(),
                    sourceFingerprint = source,
                )
                dao.upsert(row)
                requireFact(current() == row, "failed")
                checkAccess()
                row
            }
        }
        checkAccess()
        requireFact(current() == result, "stale")
        return result.content.lineSequence().count { it.isNotBlank() }
    }
}
