package io.zer0.muse.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.space.MemorySpaceRepository
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotGoalPlanDraft
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalScope
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

internal data class FavoriteSearchSource(
    val messages: List<UIMessage>,
    val loading: Boolean,
    val failed: Boolean,
    val open: (String) -> Unit,
    val retry: () -> Unit,
)

internal data class ScopedSearchContext(
    val assistantId: String,
    val sessionId: String?,
    val agentSession: Boolean,
    val ready: Boolean,
)

internal data class ScopedLibrarySources(
    val memory: List<FactStore.Fact> = emptyList(),
    val files: List<WorkspaceSearchHit> = emptyList(),
    val plans: List<BotGoalPlanRun> = emptyList(),
    val pending: Boolean = false,
    val unavailable: Boolean = false,
    val fileLimitReached: Boolean = false,
    val filePlaces: List<WorkspaceSearchPlace> = emptyList(),
    val spaceId: String? = null,
    val generation: Long = 0L,
) {
    /** 没搜到的来源：离线/撤权/正在移除/部分失败。 */
    val missedPlaces: List<WorkspaceSearchPlace>
        get() = filePlaces.filter { it.state != WorkspaceSearchPlaceState.SEARCHED }

    fun hits(query: String): List<LibraryHit> = buildList {
        memory.forEach { fact ->
            add(LibraryHit(
                LibraryHitKind.MEMORY, fact.id.toString(), searchHitSnippet(fact.fact, query),
                "", fact.tags.joinToString(" · "), query.trim().split(SearchWhitespace),
            ))
        }
        files.forEach { (entry) ->
            add(LibraryHit(
                LibraryHitKind.FILE, entry.relativePath, entry.name, "",
                ui106FindMetadata(entry.mountLabel, entry.mountRelativePath), listOf(query.trim()),
                source = entry.mountLabel,
            ))
        }
        plans.forEach { run ->
            val step = run.plan.steps.map(ToolDataPrivacy::redactText).firstOrNull { ui106FindMatches(query, it) }
            add(LibraryHit(
                LibraryHitKind.PLAN, run.searchVersionKey(), ToolDataPrivacy.redactText(run.plan.title),
                searchHitSnippet(step.orEmpty(), query), terms = listOf(query.trim()),
            ))
        }
    }
}

internal suspend fun MuseDb.isWorkspaceSearchSessionVisible(scope: ScopedSearchContext): Boolean {
    val id = scope.sessionId ?: return !scope.agentSession
    val session = sessionDao().getById(id) ?: return false
    return !session.archived && session.deletedAt == null && !session.externalA2aSession &&
        !session.isMiniPhone && session.isAgentSession == scope.agentSession &&
        (!scope.agentSession || session.assistantId == scope.assistantId)
}

internal fun BotGoalPlanRun.searchVersionKey(): String =
    "${task.taskId}:${task.revision}:${plan.revision}:${runId.orEmpty()}"

internal fun searchFavoriteEntries(
    query: String,
    favorites: List<UIMessage>,
    tagLabels: Map<String, String> = emptyMap(),
): List<LibraryHit> {
    val keyword = query.trim()
    if (keyword.isEmpty()) return emptyList()
    return favorites.mapNotNull { message ->
        if (!message.favorite) return@mapNotNull null
        val body = InternalMarkupSanitizer.displayContent(message.content)
        val plan = if (message.role == MessageRole.ASSISTANT) {
            BotGoalPlanDraft.readSnapshot(message.id.toString(), message.content)?.plan
        } else {
            null
        }
        val title = plan?.title?.let(ToolDataPrivacy::redactText)
        val step = plan?.steps?.map(ToolDataPrivacy::redactText)
            ?.firstOrNull { ui106FindMatches(keyword, it) }
        val label = tagLabels[message.favoriteTag]
        if (!ui106FindMatches(keyword, body, title, step, label)) return@mapNotNull null
        val matchedText = step ?: body.replace(SearchWhitespace, " ")
        LibraryHit(
            kind = LibraryHitKind.FAVORITE,
            id = message.id.toString(),
            title = title ?: searchHitSnippet(matchedText, keyword),
            preview = if (title != null) searchHitSnippet(matchedText, keyword) else "",
            path = label.orEmpty(),
            terms = listOf(keyword),
        )
    }
}

private val SearchWhitespace = Regex("""\s+""")

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberScopedSearchSources(
    scope: ScopedSearchContext,
    query: String,
    submitSignal: Deferred<Unit>,
    retry: Int,
    refresh: Int,
): ScopedLibrarySources {
    val settings = koinInject<SettingsRepository>()
    val spaceRepository = koinInject<MemorySpaceRepository>()
    val spaces = remember(settings, spaceRepository) {
        combine(settings.currentSpaceIdFlow, spaceRepository.observeSpaces()) { current, existing ->
            current.takeIf { it == "default" || existing.any { space -> space.id == it } }
        }.searchSource()
    }
    val spaceResult = spaces.collectAsStateWithLifecycle(initialValue = null).value
    val spaceId = spaceResult?.getOrNull()
    val restored = ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle().value
    val generation = remember(restored) { ProcessWriteGate.generation }
    if (!scope.ready || ProcessWriteGate.restoring) return ScopedLibrarySources(pending = true)
    val factStores = koinInject<FactDbProvider>()
    val agents = koinInject<AgentBotRepository>()
    val assistants = koinInject<AssistantRepository>()
    val database = koinInject<MuseDb>()
    val workspace = koinInject<WorkspaceManager>()
    val memory = if (spaceId != null) {
        val factScope = scope.assistantId.takeUnless { it == "default" } ?: "main"
        val source = remember(factStores, assistants, scope, spaceId, query, submitSignal, retry, refresh, generation) {
            assistants.observeById(scope.assistantId).map { it?.enabled == true }.distinctUntilChanged()
                .flatMapLatest { enabled ->
                    if (enabled) {
                        val db = factStores.getFactDb(scope.assistantId)
                        val store = factStores.getFactStore(scope.assistantId)
                        db.invalidationTracker.createFlow("facts", "fact_deletion_tombstones").map {
                            awaitSearchSubmission(submitSignal)
                            store.getByScopeAndSpace(factScope, spaceId, includeSuppressed = false).asSequence()
                                .filter { fact -> ui106ResourceMatches(query, fact.fact, *fact.tags.toTypedArray()) }
                                .take(60)
                                .toList()
                        }
                    } else {
                        flowOf(emptyList())
                    }
                }
                .searchSource()
                .flowOn(Dispatchers.IO)
        }
        key(source) { source.collectAsStateWithLifecycle(initialValue = null).value }
    } else {
        null
    }
    val sessionId = scope.sessionId
    val plans = if (scope.agentSession && sessionId != null && spaceId != null) {
        val source = remember(agents, settings, scope, spaceId, query, retry, refresh, generation) {
            val planScope = BotGoalScope(scope.assistantId, sessionId, spaceId, generation)
            settings.chatPreferencesFlow.map { it.botPlanVisible }.distinctUntilChanged().flatMapLatest { visible ->
                if (visible) agents.observeGoalPlans(planScope) else flowOf(emptyList())
            }.map { runs ->
                runs.filter { run ->
                    val fields = listOf(run.plan.title) + run.plan.steps
                    fields.any { ui106FindMatches(query, ToolDataPrivacy.redactText(it)) }
                }
            }.searchSource().flowOn(Dispatchers.Default)
        }
        key(source) { source.collectAsStateWithLifecycle(initialValue = null).value }
    } else {
        null
    }
    val files = remember(workspace, database, scope, query, submitSignal, retry, refresh, generation) {
        val allowed = if (sessionId == null) {
            flowOf(!scope.agentSession)
        } else {
            database.invalidationTracker.createFlow("sessions").map { database.isWorkspaceSearchSessionVisible(scope) }
        }
        allowed.distinctUntilChanged().map { visible ->
            awaitSearchSubmission(submitSignal)
            if (visible) {
                val found = searchWorkspaceFiles(workspace, sessionId, query)
                if (database.isWorkspaceSearchSessionVisible(scope)) found
                else WorkspaceSearchResults(emptyList(), partial = false)
            } else {
                WorkspaceSearchResults(emptyList(), partial = false)
            }
        }.searchSource().flowOn(Dispatchers.IO)
    }
    val fileResult = key(files) { files.collectAsStateWithLifecycle(initialValue = null).value }
    val workspaceResults = fileResult?.getOrNull()
    return ScopedLibrarySources(
        memory = memory?.getOrNull().orEmpty(),
        files = workspaceResults?.hits.orEmpty(),
        plans = plans?.getOrNull().orEmpty(),
        pending = spaceResult == null || (spaceId != null && memory == null) || fileResult == null ||
            (scope.agentSession && sessionId != null && spaceId != null && plans == null),
        unavailable = spaceResult?.isFailure == true || memory?.isFailure == true ||
            fileResult?.isFailure == true || plans?.isFailure == true,
        fileLimitReached = workspaceResults?.partial == true,
        filePlaces = workspaceResults?.places.orEmpty(),
        spaceId = spaceId,
        generation = generation,
    )
}
