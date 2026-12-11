package io.zer0.memory.fact

import java.time.Instant

data class FactInspection(
    val fact: FactStore.Fact,
    val revisions: List<FactRevisionEntity>,
    val relationships: List<FactRelationship>,
) {
    /** A historical result is available only where the recorded text forms a continuous interval. */
    fun recordedVersionAt(at: Instant): FactRecordedVersion? {
        val changes = revisions.filter(FactRevisionEntity::changesContent).map { revision ->
            val changedAt = runCatching { Instant.parse(revision.changedAt) }.getOrNull() ?: return null
            changedAt to revision
        }
        if (changes.zipWithNext().any { (newer, older) -> newer.first < older.first }) return null
        val index = changes.indexOfFirst { (time, _) -> time <= at }
        if (index < 0) return null
        val (start, revision) = changes[index]
        val next = changes.getOrNull(index - 1)
        val subsequentText = next?.second?.oldContent ?: fact.fact
        if (subsequentText != revision.newContent) return null
        return FactRecordedVersion(revision.newContent, start, next?.first)
    }
}

data class FactRecordedVersion(val content: String, val from: Instant, val until: Instant?)

data class FactRelationship(val kind: Kind, val factId: Long, val content: String) {
    enum class Kind { REPLACES, REPLACED_BY, MERGED_INTO, INCLUDES }
}
