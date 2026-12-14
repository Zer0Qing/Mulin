package io.zer0.memory.fact

import androidx.room.withTransaction

/** Rebuild local row identities and resolve links solely within this assistant's backup data. */
suspend fun FactDb.replaceFactsFromBackup(facts: List<FactEntity>) = withTransaction {
    val dao = factDao()
    factProjectionDao().deleteAll()
    factRevisionDao().deleteAll()
    memoryLinkDao().deleteAll()
    dao.deleteAll()
    dao.clearFts()
    val clean = facts.map { fact ->
        fact.copy(
            id = 0,
            supersedesId = null,
            mergedIntoId = null,
            resolvedById = null,
            conflictStatus = "none",
            conflictWithId = null,
            projectionId = null,
        )
    }
    val ids = dao.insertAll(clean)
    val entriesByOldId = facts.indices.filter { facts[it].id > 0 }.groupBy { facts[it].id }
    val linked = facts.mapIndexedNotNull { index, fact ->
        fun resolve(oldId: Long?): Long? = oldId?.let(entriesByOldId::get)?.singleOrNull()
            ?.takeIf { it != index && facts[it].scope == fact.scope && facts[it].spaceId == fact.spaceId }
            ?.let { ids[it] }

        val restored = clean[index].copy(id = ids[index])
        val conflict = resolve(fact.conflictWithId)
        val row = restored.copy(
            supersedesId = resolve(fact.supersedesId),
            mergedIntoId = resolve(fact.mergedIntoId),
            // Preserve the rejection when its selected row was deleted before export.
            resolvedById = fact.resolvedById?.let { resolve(it) ?: 0L },
            conflictWithId = conflict?.takeIf { fact.conflictStatus == "pending" },
            conflictStatus = if (conflict != null && fact.conflictStatus == "pending") "pending" else "none",
        )
        if (row == restored) null else row
    }
    dao.updateRestoredFacts(linked)
    for ((index, fact) in facts.withIndex()) {
        dao.insertFts(ids[index], FactFtsManager.toNgram(fact.fact))
    }
}
