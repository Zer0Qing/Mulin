package io.zer0.muse.schedule

import android.content.Context
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.Ui107DailyInterestState
import io.zer0.muse.data.Ui107DailyInterestTopic
import io.zer0.muse.data.Ui107DailyInterests
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.web.SearchProviderFailure
import io.zer0.muse.web.SearchRateLimitException
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koin.core.context.GlobalContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

internal class Ui107WebApproval(
    val scope: Ui107WebScope,
    val grant: String,
    val query: String,
    val provider: Ui107WebProvider,
    internal val config: WebSearchConfig,
    internal val restoreGeneration: Long = ProcessWriteGate.generation,
) {
    val binding: String = Hashing.sha256Hex(listOf(query, provider.name, provider.host).joinToString("\u0000"))
}

internal data class Ui107WebTopicState(
    val authorized: Boolean = false,
    val approval: Ui107WebApproval? = null,
    val validQuery: Boolean = false,
    val automaticEnabled: Boolean = false,
    val hasAutomaticGrant: Boolean = false,
    val automaticAvailable: Boolean = false,
)

internal enum class Ui107WebOutcome {
    UPDATED, NO_EVIDENCE, ALREADY_CHECKED, DAILY_LIMIT, UNAVAILABLE, RATE_LIMITED, FAILED,
}

internal sealed class Ui107WebLoadMoreResult {
    data class Loaded(val addedCount: Int) : Ui107WebLoadMoreResult()
    data object NoMore : Ui107WebLoadMoreResult()
    data object Unavailable : Ui107WebLoadMoreResult()
    data object RateLimited : Ui107WebLoadMoreResult()
    data object Failed : Ui107WebLoadMoreResult()
}

internal sealed class Ui107WebArticleState {
    data object Loading : Ui107WebArticleState()
    data class Ready(
        val update: Ui107WebUpdate,
        val title: String,
        val paragraphs: List<String>,
        val fromCache: Boolean,
    ) : Ui107WebArticleState()
    data object Unavailable : Ui107WebArticleState()
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class Ui107WebFeed private constructor(context: Context) {
    private val koin = GlobalContext.get()
    private val settings = koin.get<SettingsRepository>()
    private val assistants = koin.get<AssistantRepository>()
    private val interests = Ui107DailyInterests.get(context)
    private val transport = Ui107WebTransport()
    private val ledger = Ui107WebLedger(File(context.noBackupFilesDir, "ui107_daily_public_updates.json"))
    private val articleCache = Ui107WebArticleCache(File(context.noBackupFilesDir, "ui107_web_articles"))
    private val loadMoreCursor = ConcurrentHashMap<Ui107WebScope, Int>()
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)

    private val schedule = combine(settings.scheduleWorkEnabledFlow, settings.dailySummarySlotsFlow, ::Schedule)
    private val runtime: StateFlow<Runtime?> = ProcessWriteGate.restoreChanges.flatMapLatest {
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return@flatMapLatest flowOf(null)
        combine(
            settings.currentSpaceIdFlow, settings.webSearchConfigFlow, koin.get<ToolConfigStore>().policiesFlow,
            schedule, assistants.observeAll.map { all -> all.filter { it.enabled }.map { it.id }.toSet() }.distinctUntilChanged(),
        ) { space, config, policies, schedule, ids ->
            Runtime(space, config, policies, schedule, ids, generation)
        }.map<Runtime, Runtime?> { it }.onStart { emit(null) }.catch {
            Logger.w(TAG, "Public update settings are unavailable")
            emit(null)
        }
    }.stateIn(appScope, SharingStarted.Eagerly, null)

    private val snapshots = ledger.state.onStart { ledger.load() }.filterNotNull()

    init {
        appScope.launch {
            combine(
                interests.state.filter { it.ready && !it.failed },
                runtime.filterNotNull().map { it.assistantIds }.distinctUntilChanged(),
            ) { state, ids -> state to ids }.collect { (state, ids) ->
                try {
                    val generation = ProcessWriteGate.generation
                    if (!restoreValid(generation)) return@collect
                    val valid: (Ui107WebScope, String) -> Boolean = { scope, grant ->
                        scope.assistantId in ids && state.topic(scope)?.webGrant == grant
                    }
                    val currentTime = now()
                    ledger.prune(valid, currentTime)
                    articleCache.prune(valid, currentTime)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w(TAG, "Public update cache cleanup was deferred")
                }
            }
        }
    }

    fun observeTopic(scope: Ui107WebScope) = combine(interests.state, runtime, snapshots) { state, runtime, snapshot ->
        val topic = state.topic(scope)
        val approval = approval(scope, state, runtime)
        val automatic = snapshot.automatic.firstOrNull { it.scope == scope && it.grant == topic?.webGrant }
        Ui107WebTopicState(
            authorized = topic?.webGrant != null && runtime?.includes(scope) == true,
            approval = approval,
            validQuery = topic?.keywords?.let(Ui107WebEvidence::publicQuery) != null,
            automaticEnabled = automatic != null && automatic.binding == approval?.binding,
            hasAutomaticGrant = automatic != null,
            automaticAvailable = approval != null && runtime?.letsEnableAutomatic() == true,
        )
    }.catch {
        Logger.w(TAG, "Public update controls are unavailable")
        emit(Ui107WebTopicState())
    }

    fun observeCached(spaceId: String, assistantIds: List<String>) =
        combine(interests.state, runtime, snapshots, cacheClock()) { state, runtime, snapshot, _ ->
            val time = now()
            snapshot.updates.filter { update ->
                update.scope.spaceId == spaceId && update.scope.assistantId in assistantIds &&
                    visible(update, state, runtime, time)
            }.sortedWith(
                compareByDescending<Ui107WebUpdate> { it.publishedOn }
                    .thenByDescending { it.checkedAt }
                    .thenBy { it.url },
            ).distinctBy { it.url }
        }.catch {
            Logger.w(TAG, "Public updates could not be read")
            emit(emptyList())
        }

    /**
     * 独立于每日定时刷新配额的连续加载入口。
     * 保留全部授权、主题、空间、HTTPS 白名单、公网 DNS、无 Cookie、不重定向与请求次数限制。
     */
    suspend fun loadMore(spaceId: String, assistantIds: List<String>): Ui107WebLoadMoreResult = try {
        val currentRuntime = runtime.value
        val state = interests.snapshot()
        if (currentRuntime == null || currentRuntime.spaceId != spaceId || !currentRuntime.allowsForegroundTools) {
            Ui107WebLoadMoreResult.Unavailable
        } else {
            val approvals = buildList {
                for (assistantId in assistantIds) {
                    if (assistantId !in currentRuntime.assistantIds) continue
                    val profile = state.profile(spaceId, assistantId)
                    if (!profile.enabled) continue
                    for (topic in profile.topics) {
                        if (topic.blocked || topic.webGrant == null) continue
                        val scope = Ui107WebScope(spaceId, assistantId, topic.id)
                        approval(scope, state, currentRuntime)?.let(::add)
                    }
                }
            }
            if (approvals.isEmpty()) {
                Ui107WebLoadMoreResult.Unavailable
            } else {
                val knownUrls = ledger.load().updates.mapTo(mutableSetOf()) { it.url }
                val collected = mutableListOf<Ui107WebUpdate>()
                var anyFailed = false
                var anyRateLimited = false
                val ordered = approvals.sortedBy { loadMoreCursor[it.scope] ?: 0 }
                for (request in ordered) {
                    val pageIndex = loadMoreCursor[request.scope] ?: 0
                    if (pageIndex >= MAX_LOAD_MORE_PAGES_PER_TOPIC) continue
                    val job = currentCoroutineContext()
                    fun allowed(): Boolean = job.isActive && isAllowed(request, slotKey = null)
                    if (!allowed() || !freshAllowed(request, slotKey = null)) continue
                    if (!Ui107WebTransport.available(request.provider)) {
                        anyRateLimited = true
                        continue
                    }
                    val urls = try {
                        transport.search(
                            query = request.query,
                            config = request.config,
                            provider = request.provider,
                            stillAllowed = ::allowed,
                            excludeUrls = knownUrls,
                            maxUrls = 4,
                        )
                    } catch (_: SearchRateLimitException) {
                        anyRateLimited = true
                        continue
                    } catch (error: SearchProviderFailure) {
                        if (error.httpCode in setOf(402, 429)) anyRateLimited = true else anyFailed = true
                        continue
                    } catch (_: IOException) {
                        anyFailed = true
                        continue
                    }
                    loadMoreCursor[request.scope] = pageIndex + 1
                    for (url in urls) {
                        if (!allowed()) return Ui107WebLoadMoreResult.Unavailable
                        val page = try {
                            transport.read(url, ::allowed)
                        } catch (_: Ui107WebSourceRemoved) {
                            ledger.removeSource(request.scope, request.grant, url.toString(), ::allowed)
                            articleCache.remove(url.toString())
                            continue
                        } catch (_: IOException) {
                            anyFailed = true
                            continue
                        } ?: continue
                        val checkedAt = now()
                        val update = Ui107WebEvidence.extract(request.scope, request.grant, url, page, request.query, checkedAt)
                            ?: continue
                        if (knownUrls.add(update.url)) {
                            collected.add(update)
                            Ui107WebEvidence.extractArticle(url, page)?.let { extracted ->
                                articleCache.write(
                                    Ui107WebCachedArticle(
                                        url = update.url,
                                        scope = update.scope,
                                        grant = update.grant,
                                        title = extracted.title,
                                        paragraphs = extracted.paragraphs,
                                        publishedOn = extracted.publishedOn ?: update.publishedOn,
                                        fetchedAt = checkedAt,
                                    ),
                                    stillAllowed = ::allowed,
                                )
                            }
                        }
                    }
                    if (collected.isNotEmpty()) break
                }
                when {
                    collected.isNotEmpty() -> {
                        val added = ledger.appendUpdates(collected) {
                            runtime.value?.spaceId == spaceId && runtime.value?.allowsForegroundTools == true
                        }
                        if (added > 0) Ui107WebLoadMoreResult.Loaded(added) else Ui107WebLoadMoreResult.NoMore
                    }
                    anyRateLimited -> Ui107WebLoadMoreResult.RateLimited
                    anyFailed -> Ui107WebLoadMoreResult.Failed
                    else -> Ui107WebLoadMoreResult.NoMore
                }
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        Logger.w(TAG, "Public updates loadMore failed")
        Ui107WebLoadMoreResult.Failed
    }

    /**
     * 应用内阅读正文加载：先验权和缓存，未命中则本机按原安全网络策略抓取并提取正文，写入独立正文缓存。
     */
    suspend fun loadArticle(update: Ui107WebUpdate): Ui107WebArticleState = try {
        if (!canOpen(update)) {
            articleCache.remove(update.url)
            return Ui107WebArticleState.Unavailable
        }
        val currentTime = now()
        articleCache.read(update.url, update.scope, update.grant, currentTime)?.let { cached ->
            return Ui107WebArticleState.Ready(
                update = update,
                title = cached.title.ifBlank { update.title },
                paragraphs = cached.paragraphs,
                fromCache = true,
            )
        }
        val httpUrl = update.url.toHttpUrlOrNull()?.takeIf { Ui107WebEvidence.originalUrl(update.url) == it }
            ?: return Ui107WebArticleState.Unavailable
        val job = currentCoroutineContext()
        val generation = ProcessWriteGate.generation
        fun allowed(): Boolean {
            if (!job.isActive || !restoreValid(generation)) return false
            val currentRuntime = runtime.value ?: return false
            return visible(update, interests.state.value, currentRuntime, now())
        }
        val html = try {
            transport.read(httpUrl, ::allowed)
        } catch (_: Ui107WebSourceRemoved) {
            ledger.removeSource(update.scope, update.grant, update.url, ::allowed)
            articleCache.remove(update.url)
            return Ui107WebArticleState.Unavailable
        } catch (_: IOException) {
            Logger.w(TAG, "Article source could not be read on device")
            return Ui107WebArticleState.Unavailable
        } ?: return Ui107WebArticleState.Unavailable
        if (!canOpen(update)) {
            articleCache.remove(update.url)
            return Ui107WebArticleState.Unavailable
        }
        val body = Ui107WebEvidence.extractArticle(httpUrl, html) ?: return Ui107WebArticleState.Unavailable
        articleCache.write(
            Ui107WebCachedArticle(
                url = update.url,
                scope = update.scope,
                grant = update.grant,
                title = body.title,
                paragraphs = body.paragraphs,
                publishedOn = body.publishedOn ?: update.publishedOn,
                fetchedAt = now(),
            ),
            stillAllowed = ::allowed,
        )
        Ui107WebArticleState.Ready(
            update = update,
            title = body.title.ifBlank { update.title },
            paragraphs = body.paragraphs,
            fromCache = false,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        Logger.w(TAG, "In-app article load failed")
        Ui107WebArticleState.Unavailable
    }

    suspend fun cached(spaceId: String, assistantId: String): List<Ui107WebUpdate> =
        observeCached(spaceId, listOf(assistantId)).first()

    suspend fun canOpen(update: Ui107WebUpdate): Boolean = try {
        val generation = ProcessWriteGate.generation
        val state = interests.snapshot()
        val current = runtime.value
        update in ledger.load().updates && visible(update, state, current, now()) &&
            settings.currentSpaceIdFlow.first() == update.scope.spaceId &&
            ui107WebSearchEnabled(settings.webSearchConfigFlow.first()) &&
            allowsTools(koin.get<ToolConfigStore>().policiesFlow.first(), automatic = false) &&
            assistants.getById(update.scope.assistantId)?.enabled == true && restoreValid(generation) &&
            interests.state.value.topic(update.scope)?.webGrant == update.grant
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Logger.w(TAG, "Public update source access could not be verified")
        false
    }

    suspend fun setAutomatic(scope: Ui107WebScope, approval: Ui107WebApproval?): Ui107WebOutcome = safely {
        val generation = ProcessWriteGate.generation
        val grant = approval?.let { Ui107WebAutoGrant(scope, it.grant, it.binding) }
        if (approval != null && !freshAllowed(approval, slotKey = null)) return@safely Ui107WebOutcome.UNAVAILABLE
        val saved = ledger.setAutomatic(scope, grant) {
            restoreValid(generation) && (approval == null ||
                (approval.scope == scope && isAllowed(approval, slotKey = null) && runtime.value?.letsEnableAutomatic() == true))
        }
        if (saved) Ui107WebOutcome.UPDATED else Ui107WebOutcome.UNAVAILABLE
    }

    suspend fun refresh(approval: Ui107WebApproval): Ui107WebOutcome = safely { refresh(approval, slotKey = null) }

    suspend fun refreshScheduled(spaceId: String, slotKey: String) {
        safely {
            val generation = ProcessWriteGate.generation
            val runtime = withTimeoutOrNull(3_000) { runtime.filterNotNull().first() }
                ?: return@safely Ui107WebOutcome.UNAVAILABLE
            val localTime = LocalDateTime.now()
            if (!restoreValid(generation) || runtime.restoreGeneration != generation || runtime.spaceId != spaceId ||
                !runtime.schedule.includes(slotKey, localTime) || !runtime.allowsScheduledTools
            ) {
                return@safely Ui107WebOutcome.UNAVAILABLE
            }
            val state = interests.snapshot()
            val requested = ledger.load().automatic.filter { it.scope.spaceId == spaceId }.mapNotNull { grant ->
                approval(grant.scope, state, runtime)?.takeIf { it.grant == grant.grant && it.binding == grant.binding }
            }
            if (requested.isEmpty() || !ledger.claimSlot(localTime.toLocalDate(), slotKey) { restoreValid(generation) }) {
                return@safely Ui107WebOutcome.ALREADY_CHECKED
            }
            for (request in requested) {
                val outcome = safely { refresh(request, slotKey) }
                if (outcome == Ui107WebOutcome.DAILY_LIMIT) break
            }
            Ui107WebOutcome.UPDATED
        }
    }

    private suspend fun refresh(request: Ui107WebApproval, slotKey: String?): Ui107WebOutcome {
        val job = currentCoroutineContext()
        fun allowed(): Boolean = job.isActive && isAllowed(request, slotKey)
        if (!allowed() || !freshAllowed(request, slotKey)) return Ui107WebOutcome.UNAVAILABLE
        if (!Ui107WebTransport.available(request.provider)) return Ui107WebOutcome.RATE_LIMITED
        when (ledger.reserve(LocalDateTime.now().toLocalDate(), request.scope, ::allowed)) {
            null -> return Ui107WebOutcome.UNAVAILABLE
            Ui107WebReservation.ALREADY_CHECKED -> return Ui107WebOutcome.ALREADY_CHECKED
            Ui107WebReservation.DAILY_LIMIT -> return Ui107WebOutcome.DAILY_LIMIT
            Ui107WebReservation.RESERVED -> Unit
        }
        val urls = transport.search(request.query, request.config, request.provider, ::allowed)
        var unreachable = false
        for (url in urls) {
            if (!allowed()) return Ui107WebOutcome.UNAVAILABLE
            val page = try {
                transport.read(url, ::allowed)
            } catch (_: Ui107WebSourceRemoved) {
                ledger.removeSource(request.scope, request.grant, url.toString(), ::allowed)
                continue
            } catch (_: IOException) {
                Logger.w(TAG, "An original publication could not be read")
                unreachable = true
                continue
            } ?: continue
            val update = Ui107WebEvidence.extract(request.scope, request.grant, url, page, request.query, now())
                ?: continue
            if (!freshAllowed(request, slotKey) || !ledger.save(update, ::allowed)) return Ui107WebOutcome.UNAVAILABLE
            Ui107WebEvidence.extractArticle(url, page)?.let { extracted ->
                articleCache.write(
                    Ui107WebCachedArticle(
                        url = update.url,
                        scope = update.scope,
                        grant = update.grant,
                        title = extracted.title,
                        paragraphs = extracted.paragraphs,
                        publishedOn = extracted.publishedOn ?: update.publishedOn,
                        fetchedAt = update.checkedAt,
                    ),
                    stillAllowed = ::allowed,
                )
            }
            return Ui107WebOutcome.UPDATED
        }
        return when {
            !allowed() -> Ui107WebOutcome.UNAVAILABLE
            unreachable -> Ui107WebOutcome.FAILED
            else -> Ui107WebOutcome.NO_EVIDENCE
        }
    }

    private fun approval(scope: Ui107WebScope, state: Ui107DailyInterestState, runtime: Runtime?): Ui107WebApproval? {
        if (runtime == null || !runtime.includes(scope) || !runtime.allowsForegroundTools) return null
        val topic = state.topic(scope) ?: return null
        val grant = topic.webGrant ?: return null
        val query = Ui107WebEvidence.publicQuery(topic.keywords) ?: return null
        val provider = transport.provider(runtime.config) ?: return null
        return Ui107WebApproval(scope, grant, query, provider, runtime.config, runtime.restoreGeneration)
    }

    private suspend fun freshAllowed(request: Ui107WebApproval, slotKey: String?): Boolean {
        val topic = interests.snapshot().topic(request.scope)
        return topic != null && topic.webGrant == request.grant && Ui107WebEvidence.publicQuery(topic.keywords) == request.query &&
            settings.currentSpaceIdFlow.first() == request.scope.spaceId &&
            settings.webSearchConfigFlow.first() == request.config &&
            allowsTools(koin.get<ToolConfigStore>().policiesFlow.first(), automatic = slotKey != null) &&
            assistants.getById(request.scope.assistantId)?.enabled == true &&
            (slotKey == null || settings.scheduleWorkEnabledFlow.first()) && isAllowed(request, slotKey)
    }

    private fun isAllowed(request: Ui107WebApproval, slotKey: String?): Boolean {
        val runtime = runtime.value ?: return false
        if (!restoreValid(request.restoreGeneration) || runtime.restoreGeneration != request.restoreGeneration ||
            !runtime.includes(request.scope) || runtime.config != request.config || !runtime.allowsForegroundTools
        ) return false
        val topic = interests.state.value.topic(request.scope) ?: return false
        if (topic.webGrant != request.grant || Ui107WebEvidence.publicQuery(topic.keywords) != request.query) return false
        if (slotKey == null) return true
        return topic.reducedUntil <= now() && runtime.schedule.includes(slotKey, LocalDateTime.now()) &&
            runtime.allowsScheduledTools &&
            ledger.state.value?.automatic.orEmpty().any {
                it.scope == request.scope && it.grant == request.grant && it.binding == request.binding
            }
    }

    private fun visible(update: Ui107WebUpdate, state: Ui107DailyInterestState, runtime: Runtime?, at: Long): Boolean =
        runtime?.includes(update.scope) == true && runtime.allowsForegroundTools && ui107WebSearchEnabled(runtime.config) &&
            state.topic(update.scope)?.webGrant == update.grant && Ui107WebEvidence.isVisible(update, at)

    private fun Ui107DailyInterestState.topic(scope: Ui107WebScope): Ui107DailyInterestTopic? {
        if (!ready || failed) return null
        val profile = profile(scope.spaceId, scope.assistantId)
        return profile.topic(scope.topicId)?.takeIf { profile.enabled && !it.blocked && it.webGrant != null }
    }

    private fun cacheClock() = flow {
        while (currentCoroutineContext().isActive) {
            emit(Unit)
            delay(30_000)
        }
    }

    private suspend fun safely(action: suspend () -> Ui107WebOutcome): Ui107WebOutcome = try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (_: SearchRateLimitException) {
        Ui107WebOutcome.RATE_LIMITED
    } catch (error: SearchProviderFailure) {
        if (error.httpCode in setOf(402, 429)) Ui107WebOutcome.RATE_LIMITED else Ui107WebOutcome.FAILED
    } catch (_: Exception) {
        Logger.w(TAG, "Public update could not be completed")
        Ui107WebOutcome.FAILED
    }

    private data class Schedule(val enabled: Boolean, val slots: List<Int>) {
        fun includes(key: String, now: LocalDateTime): Boolean {
            if (!enabled || key.substringBefore('#') != now.toLocalDate().toString()) return false
            val hour = key.substringAfter('#', "").takeIf { it.matches(Regex("[0-9]{2}00")) }
                ?.take(2)?.toIntOrNull() ?: return false
            return hour in 0..23 && hour in slots && now.hour - hour in 0..1
        }
    }

    private data class Runtime(
        val spaceId: String,
        val config: WebSearchConfig,
        val policies: Map<String, ToolApprovalPolicy>,
        val schedule: Schedule,
        val assistantIds: Set<String>,
        val restoreGeneration: Long,
    ) {
        val allowsForegroundTools: Boolean get() = allowsTools(policies, automatic = false)
        val allowsScheduledTools: Boolean get() = allowsTools(policies, automatic = true)
        fun letsEnableAutomatic(): Boolean = schedule.enabled && allowsScheduledTools
        fun includes(scope: Ui107WebScope): Boolean =
            restoreValid(restoreGeneration) && scope.spaceId == spaceId && scope.assistantId in assistantIds
    }

    companion object {
        private const val TAG = "Ui107WebFeed"
        private const val MAX_LOAD_MORE_PAGES_PER_TOPIC = 5
        @Volatile private var instance: Ui107WebFeed? = null

        fun get(context: Context): Ui107WebFeed = instance ?: synchronized(this) {
            instance ?: Ui107WebFeed(context.applicationContext).also { instance = it }
        }

        private fun restoreValid(expected: Long): Boolean =
            !ProcessWriteGate.restoring && ProcessWriteGate.generation == expected

        private fun now(): Long = System.currentTimeMillis()

        private fun allowsTools(policies: Map<String, ToolApprovalPolicy>, automatic: Boolean): Boolean {
            if (ToolConfigStore.UNREADABLE in policies) return false
            return listOf("web_search", "web_fetch").all { name ->
                when (policies[name]) {
                    ToolApprovalPolicy.ALWAYS_DENY -> false
                    ToolApprovalPolicy.ASK_EVERY_TIME, ToolApprovalPolicy.AUTO_REVIEW -> !automatic
                    ToolApprovalPolicy.ALWAYS_ALLOW, null -> true
                }
            }
        }
    }
}
