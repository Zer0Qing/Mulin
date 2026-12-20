package io.zer0.muse.data.milestone

import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ProactiveOutcomeEntity
import io.zer0.muse.data.proactive.ThoughtKind
import io.zer0.muse.data.proactive.ThoughtSource
import io.zer0.muse.data.session.MuseDb

internal object CompanionshipMilestones {
    private val announcement = Regex(
        "(?:相伴|陪伴)\\s*(?:的)?\\s*第\\s*[0-9０-９一二三四五六七八九十百千]+\\s*天|相伴[一1１]周年|" +
            "\\b(?:day\\s+[0-9]+\\s+(?:together|of companionship)|(?:our|we.{0,12})\\s+[0-9]+(?:st|nd|rd|th)?\\s+days? together)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isAnnouncement(text: String): Boolean = announcement.containsMatchIn(text)

    fun isRetired(thought: PendingThoughtEntity): Boolean =
        thought.source != ThoughtSource.USER_DEFINED.name &&
            (thought.kind == ThoughtKind.MILESTONE.name || thought.source == ThoughtSource.MILESTONE.name)

    suspend fun isRetired(
        outcome: ProactiveOutcomeEntity,
        findThought: suspend (String) -> PendingThoughtEntity?,
    ): Boolean {
        if (outcome.kind != ThoughtKind.MILESTONE.name) return false
        val thought = outcome.thoughtId?.let { findThought(it) } ?: return true
        return isRetired(thought)
    }

    suspend fun retiredMessageIds(database: MuseDb, messageIds: List<String>): Set<String> {
        val retired = mutableSetOf<String>()
        for (ids in messageIds.chunked(500)) {
            val outcomes = database.proactiveOutcomeDao().getMilestonesForMessages(ids)
            for (outcome in outcomes) {
                if (isRetired(outcome, database.pendingThoughtDao()::getById)) outcome.messageId?.let(retired::add)
            }
        }
        return retired
    }
}