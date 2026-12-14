package io.zer0.muse.ui.memory

import io.zer0.memory.summary.SessionSummaryManager
import io.zer0.muse.data.session.SessionEntity

internal data class ConversationMemoryItem(
    val sessionId: String,
    val title: String,
    val assistantId: String,
    val spaceId: String,
    val updatedAt: String,
    val messageCount: Int,
    val summary: String,
) {
    fun toMemoryItem(): MemoryItem = MemoryItem(
        id = sessionId,
        title = title,
        content = summary,
        time = updatedAt,
        source = "Summary",
        sessionId = sessionId,
        createdAt = updatedAt,
        scope = if (assistantId == "default") "main" else assistantId,
        spaceId = spaceId,
    )
}

internal fun projectConversationMemoryItems(
    summaries: List<SessionSummaryManager.SummaryData>,
    sessionsById: Map<String, SessionEntity>,
    fallbackTitle: (String) -> String,
): List<ConversationMemoryItem> = summaries.map { summary ->
    val sessionId = summary.sessionId
    val assistantId = summary.assistantId.ifBlank { "default" }
    ConversationMemoryItem(
        sessionId = sessionId,
        title = sessionsById[sessionId]?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle(sessionId),
        assistantId = assistantId,
        spaceId = summary.spaceId.ifBlank { "default" },
        updatedAt = summary.updatedAt,
        messageCount = summary.messageCount,
        summary = summary.summary,
    )
}

internal fun SessionSummaryManager.SummaryData.matchesConversationMemoryFilter(scope: String?, spaceId: String): Boolean {
    val ownerId = assistantId.ifBlank { "default" }
    val matchesScope = when (scope) {
        null -> true
        "main" -> ownerId == "default"
        else -> ownerId == scope
    }
    return matchesScope && this.spaceId.ifBlank { "default" } == spaceId
}

internal fun buildMemoryStreamItems(facts: List<MemoryItem>, conversationMemory: List<MemoryItem>): List<MemoryItem> =
    (facts + conversationMemory).sortedByDescending { it.createdAt ?: it.time.orEmpty() }

internal fun timelineMilestones(
    rows: List<io.zer0.muse.data.milestone.MilestoneEntity>,
    scope: String?,
    spaceId: String,
): List<MemoryItem> {
    if (spaceId != "default") return emptyList()
    return rows.filter { row ->
        val owner = row.assistantId ?: "default"
        row.dismissedAt == null && (scope == null || owner == (if (scope == "main") "default" else scope)) &&
            !(row.type == "auto" && io.zer0.muse.data.milestone.CompanionshipMilestones.isCondition(row.conditionType))
    }.map { row ->
        val instant = java.time.Instant.ofEpochMilli(row.createdAt).toString()
        MemoryItem(
            id = row.id.toString(), source = "Milestone", title = row.title,
            content = listOf(row.title, row.message).filter { it.isNotBlank() }.joinToString("\n"),
            time = instant, createdAt = instant, sessionId = row.sessionId,
            scope = row.assistantId?.takeUnless { it == "default" } ?: "main", spaceId = spaceId,
        )
    }
}
