package io.zer0.muse.tools

import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.network.NetworkMonitor
import io.zer0.muse.web.WebSearchCoordinator
import io.zer0.muse.web.WebSearchPolicy
import io.zer0.muse.web.WebSearchRequest
import io.zer0.muse.web.WebSearchTurn
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class BotGoalEvidenceAccess(
    private val assistants: AssistantRepository,
    private val skills: SkillRepository,
    private val settings: SettingsRepository,
    private val policies: ToolConfigStore,
    private val permissions: SessionPermissionStore,
    private val network: NetworkMonitor,
    private val search: WebSearchCoordinator,
) {
    internal suspend fun collect(
        goal: BotGoalTeamExecution,
        queries: List<String>,
        authority: suspend () -> Boolean,
        mayDispatch: suspend () -> Boolean,
        sessionId: String,
        participants: Set<String>,
    ): BotGoalEvidenceResult {
        if (!BotGoalEvidenceQueries.valid(queries) || queries.isEmpty()) {
            return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.APPROVAL)
        }
        val config = settings.webSearchConfigFlow.first()
        suspend fun current(query: String): Boolean =
            goal.permit() && config.allowsGoalPublicSearch() &&
                maySearch(sessionId, participants, query) && settings.webSearchConfigFlow.first() == config &&
                network.isOnline.value && authority() && mayDispatch()

        if (queries.any { !current(it) }) return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
        val policy = WebSearchPolicy(
            maxSearchesPerTurn = config.maxSearchesPerTurn.coerceAtMost(BotGoalEvidenceQueries.MAX_QUERIES),
            maxResults = config.maxResults.coerceAtMost(BotGoalEvidenceCollector.MAX_RESULTS),
        )
        val collector = BotGoalEvidenceCollector(goal.read, goal.write, Instant::now, policy.maxSearchesPerTurn) { query, _ ->
            if (!current(query)) {
                null
            } else {
                // The provider reads this after rate limiting and just before dispatch.
                val dispatch = BotGoalSearchDispatch { activeConfig ->
                    activeConfig == config && current(query)
                }
                val response = withContext(dispatch) {
                    search.search(WebSearchRequest(query, policy.maxResults), "", policy)
                }
                response.takeIf { !dispatch.stoppedByPermission && current(query) }
            }
        }
        val result = withContext(WebSearchTurn()) { collector.collect(queries) }
        return if (queries.all { current(it) }) result else BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
    }

    private suspend fun maySearch(sessionId: String, participants: Set<String>, query: String): Boolean {
        val skill = skills.getById(PUBLIC_SEARCH)
        if (skill?.enabled != true || skill.implementationKotlin != PUBLIC_SEARCH ||
            skill.ownerAssistantId.isNotBlank() || skill.ownerSpaceId.isNotBlank()
        ) return false
        val mode = permissions.getMode(sessionId, settings.defaultSessionPermissionModeFlow.first())
        val policy = policies.getConfiguredPolicy(PUBLIC_SEARCH)
        if (ToolPermissionResolver.resolve(PUBLIC_SEARCH, null, mode, policy, mapOf("query" to query)) != ToolApprovalState.Auto) {
            return false
        }
        return participants.all { id ->
            val assistant = assistants.getById(id)?.takeIf { it.enabled } ?: return@all false
            val tools = ToolSchemaRules.criteriaFor(assistant)
            ToolSchemaRules.skillSelected(PUBLIC_SEARCH, emptySet(), tools)
        }
    }

    private companion object {
        const val PUBLIC_SEARCH = "web_search"
    }
}
