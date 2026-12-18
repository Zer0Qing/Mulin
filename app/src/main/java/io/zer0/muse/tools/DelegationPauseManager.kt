package io.zer0.muse.tools

import io.zer0.ai.core.DelegationCallState
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.LinkedHashMap

/**
 * v1.201: 委派暂停/取消管理器。
 *
 * 管理正在进行的委派任务的暂停、恢复、取消状态。
 * 与 DelegationPausePoint 配合,在关键节点等待用户决策。
 */
class DelegationPauseManager(
    private val onTerminalRecord: (TerminalRecord) -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() },
    private val terminalJournal: WorkflowJournal? = null,
    private val terminalScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler),
) {

    /** 暂停决策类型。 */
    enum class PauseDecision {
        APPROVE, // 批准继续
        MODIFY, // 修改后继续(携带新输入)
        REJECT, // 拒绝并终止
        CANCEL, // 取消整个委派
    }

    /** awaitPauseDecision 的结构化结束原因。 */
    enum class PauseOutcome {
        /** 用户提交了正常决策。 */
        DECIDED,

        /** 等待超过策略配置的超时时间。 */
        TIMED_OUT,

        /** 等待因委派取消或管理器清理而结束。 */
        CANCELLED,
        ;

        companion object {
            /** 兼容常见命名的超时别名。 */
            val TIMEOUT: PauseOutcome get() = TIMED_OUT

            /** 兼容美式拼写的取消别名。 */
            val CANCELED: PauseOutcome get() = CANCELLED
        }
    }

    /** 暂停请求只结算一次的终态，不表示后续委派执行已经完成。 */
    @Serializable
    enum class TerminalStatus {
        APPROVED,
        MODIFIED,
        REJECTED,
        TIMED_OUT,
        CANCELLED,
        REVOKED,
    }

    /**
     * 暂停决定的无正文回执。
     *
     * 这里只保留身份、终态和时间；任务正文、修改内容、理由与中间结果都不进入回执。
     * 审批状态只由审批表保存，本回执不携带审批 id，也不代表任务已经执行成功。
     */
    @Serializable
    data class TerminalRecord(
        val requestId: String,
        val taskId: String,
        val parentRequestId: String?,
        val origin: DelegationOrigin?,
        val status: TerminalStatus,
        val recordedAt: Long,
    )

    /** 暂停请求(展示给用户)。 */
    data class PauseRequest(
        val requestId: String,
        val taskId: String,
        val taskTitle: String,
        val taskDescription: String,
        val targetType: String, // "assistant" | "team"
        val targetName: String,
        val reason: String, // 为什么需要确认
        val intermediateResult: String? = null, // 中间结果(可选)
        val options: List<PauseOption> = listOf(PauseOption.APPROVE, PauseOption.REJECT),
        /** 所属父委派 requestId;根委派为 null。 */
        val parentRequestId: String? = null,
        val origin: DelegationOrigin? = null,
        val workflowRunId: String? = null,
        val memberId: String? = null,
    )

    /** 暂停选项(用户可选择)。 */
    data class PauseOption(
        val id: String,
        val label: String,
        val decision: PauseDecision,
        val isDestructive: Boolean = false,
    ) {
        companion object {
            val APPROVE = PauseOption("approve", "批准继续", PauseDecision.APPROVE)
            val REJECT = PauseOption("reject", "拒绝", PauseDecision.REJECT, isDestructive = true)
            val CANCEL = PauseOption("cancel", "取消委派", PauseDecision.CANCEL, isDestructive = true)
            val MODIFY = PauseOption("modify", "修改后继续", PauseDecision.MODIFY)
        }
    }

    /** 用户的响应。 */
    data class PauseResponse(
        val decision: PauseDecision,
        val modifiedInput: String? = null, // MODIFY 时的修改后输入
        /** 结构化结束原因;旧构造调用默认表示用户提交了决策。 */
        val outcome: PauseOutcome = PauseOutcome.DECIDED,
        /** 超时或取消等非正常结束时的可测试诊断信息。 */
        val reason: String? = null,
        /** 管理器结算后写入的准确终态；普通提交调用方无需填写。 */
        val terminalStatus: TerminalStatus? = null,
    )

    /**
     * 暂停点没走到"批准"时，给用户的那句话。
     *
     * 超时**不能写成「用户拒绝」**：`PausePolicy` 默认等 300 秒就自动拒绝，
     * 人只是离开了一会儿，回来看见"你拒绝了委派"，既不知道真实原因（超时），
     * 也不知道其实可以直接重试 —— 把系统行为算到用户头上，是最伤信任的一种文案错。
     *
     * 三处委派入口共用这一个函数：各写一遍迟早漂成三种说法。
     *
     * @param subject 被拒的是什么，如「委派」「中间结果」「团队工作流」「该节点」
     * @param userRejected 用户**真的**点了拒绝时各处原本的说法（本函数不改写它）
     * @param userCancelled 用户**真的**点了取消时各处原本的说法
     */
    fun rejectionText(response: PauseResponse, policy: PausePolicy, subject: String, userRejected: String, userCancelled: String): String {
        val minutes = (policy.autoTimeoutSec.coerceAtLeast(0) + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE
        // 不足一分钟就别写"0 分钟"：那句读起来像 bug，不如只说超时
        val waited = if (minutes >= 1) "确认等待超过 $minutes 分钟" else "确认等待超时"
        return when {
            response.outcome == PauseOutcome.TIMED_OUT ->
                "$waited，已自动拒绝$subject（可直接重试）"
            response.decision == PauseDecision.CANCEL -> userCancelled
            else -> userRejected
        }
    }

    /** 暂停点配置策略。 */
    @Serializable
    data class PausePolicy(
        val pauseBeforeTeam: Boolean = false, // 团队工作流执行前
        val pauseBeforeEachMember: Boolean = false, // 团队每个成员执行前
        val pauseOnIntermediateResult: Boolean = false, // 中间结果产出后
        val pauseOnHighRisk: Boolean = true, // 高风险任务前(默认开启)
        val autoTimeoutSec: Int = 300, // 暂停等待超时(秒),超时自动拒绝
    )

    internal class TeamMemberCancelled : CancellationException("Member cancelled")

    private data class ActiveTeamMember(val origin: DelegationOrigin, val job: Job)
    private val activeTeamMembers = mutableMapOf<String, ActiveTeamMember>()

    internal suspend fun <T> runTeamMember(requestId: String, origin: DelegationOrigin, block: suspend () -> T): T = coroutineScope {
        val execution = async(start = CoroutineStart.LAZY) { block() }
        val active = ActiveTeamMember(origin, execution)
        synchronized(stateLock) {
            check(activeTeamMembers.putIfAbsent(requestId, active) == null) { "Team member already running" }
        }
        try {
            execution.start()
            execution.await()
        } finally {
            synchronized(stateLock) { activeTeamMembers.remove(requestId, active) }
        }
    }

    fun cancelActiveTeamMember(requestId: String, origin: DelegationOrigin): Boolean {
        val execution = synchronized(stateLock) {
            val member = activeTeamMembers[requestId]?.takeIf { it.origin == origin && it.job.isActive }
                ?: return false
            activeTeamMembers.remove(requestId)
            member.job
        }
        execution.cancel(TeamMemberCancelled())
        return true
    }

    /** 当前活跃的暂停请求(requestId -> PauseRequest)。 */
    private val _activePauses = MutableStateFlow<Map<String, PauseRequest>>(emptyMap())
    val activePauses: StateFlow<Map<String, PauseRequest>> = _activePauses.asStateFlow()

    private class PendingPause(
        val request: PauseRequest,
        val parentRequestId: String?,
        val deferred: CompletableDeferred<PauseResponse>,
        var settledResponse: PauseResponse? = null,
    )

    private data class Settlement(
        val record: TerminalRecord?,
        val response: PauseResponse,
        val pending: PendingPause?,
    )

    /** 等待中的暂停请求与首个结算结果。 */
    private val pendingPauses = ConcurrentHashMap<String, PendingPause>()

    /** 已处理请求的有界热缓存；持久历史由工作流日志按 requestId 只读查询。 */
    private val terminalRecords = object : LinkedHashMap<String, TerminalRecord>(
        TERMINAL_CACHE_LIMIT,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TerminalRecord>?): Boolean =
            size > TERMINAL_CACHE_LIMIT
    }

    /** 日志排队时，即使热缓存淘汰，同一请求也不能重新登记。 */
    private val terminalWrites = mutableMapOf<String, TerminalRecord>()

    /** requestId -> parentRequestId,用于 await finally 时精确移除映射。 */
    private val parentRequestIdByRequest = ConcurrentHashMap<String, String>()

    /** 已取消的 requestId 集合(用于 cancelDelegation 标记)。 */
    private val cancelledRequests = ConcurrentHashMap.newKeySet<String>()

    /** 已撤权根身份到原绑定委派身份的映射。 */
    private val revokedRequests = ConcurrentHashMap<String, DelegationOrigin>()

    /** 串行化注册/清理,避免 clearAll 与新暂停请求竞争导致 Deferred 丢失。 */
    private val stateLock = Any()

    /**
     * 在协程中等待用户对暂停点的决策。
     * 调用方(suspend 函数)会在此挂起,直到用户响应或超时。
     *
     * 超时返回 [PauseOutcome.TIMED_OUT] + [PauseDecision.REJECT]；外部取消则原样
     * 重抛 [CancellationException],不把协程取消伪装成用户拒绝。
     */
    suspend fun awaitPauseDecision(request: PauseRequest, policy: PausePolicy): PauseResponse {
        val deferred = CompletableDeferred<PauseResponse>()
        val parentRequestId = resolveParentRequestId(request)
        check(queryTerminalRecord(request.requestId) == null) {
            "暂停请求已处理: ${request.requestId}"
        }
        var earlyRecord: TerminalRecord? = null
        var earlyResponse: PauseResponse? = null
        synchronized(stateLock) {
            check(knownTerminalLocked(request.requestId) == null) {
                "暂停请求已处理: ${request.requestId}"
            }
            when (blockingStatus(request, parentRequestId)) {
                TerminalStatus.REVOKED -> {
                    val record = terminalRecord(request, parentRequestId, TerminalStatus.REVOKED)
                    reserveTerminalRecordLocked(record)
                    earlyRecord = record
                    earlyResponse = revokedResponse("委派授权已撤销")
                }
                TerminalStatus.CANCELLED -> {
                    val record = terminalRecord(request, parentRequestId, TerminalStatus.CANCELLED)
                    reserveTerminalRecordLocked(record)
                    earlyRecord = record
                    earlyResponse = cancelledResponse("委派已取消")
                }
                else -> {
                    val pending = PendingPause(request, parentRequestId, deferred)
                    require(pendingPauses.putIfAbsent(request.requestId, pending) == null) {
                        "暂停请求已在等待中: ${request.requestId}"
                    }
                    if (parentRequestId != null) {
                        parentRequestIdByRequest[request.requestId] = parentRequestId
                    }
                    _activePauses.value = _activePauses.value + (request.requestId to request)
                }
            }
        }
        earlyResponse?.let { response ->
            persistAndComplete(Settlement(earlyRecord, response, null))
            return response
        }

        return try {
            val timeoutMs = policy.autoTimeoutSec.coerceAtLeast(0).toLong() * MILLIS_PER_SECOND
            val resolved = withTimeoutOrNull(timeoutMs) {
                deferred.await()
            }
            if (resolved != null) {
                resolved
            } else {
                val settled = settlePendingAndRecord(
                    request.requestId,
                    TerminalStatus.TIMED_OUT,
                    PauseResponse(
                        decision = PauseDecision.REJECT,
                        outcome = PauseOutcome.TIMED_OUT,
                        reason = "暂停等待超时,自动拒绝",
                    ),
                )
                if (settled.record == null && settled.pending == null) {
                    deferred.await()
                } else {
                    settled.response
                }
            }
        } catch (e: CancellationException) {
            try {
                settlePendingAndRecord(
                    request.requestId,
                    TerminalStatus.CANCELLED,
                    cancelledResponse("调用方已取消"),
                )
            } catch (cleanupError: Exception) {
                if (cleanupError !== e) e.addSuppressed(cleanupError)
            }
            throw e
        } finally {
            removePendingRequest(request.requestId, deferred)
        }
    }

    /** 用户提交决策。 */
    fun submitDecision(requestId: String, response: PauseResponse, origin: DelegationOrigin? = null): Boolean {
        val accepted = reserveDecision(requestId, response, origin) ?: return false
        enqueueAndComplete(listOf(accepted))
        return true
    }

    /**
     * 产品入口使用的提交路径：先占用首个终态并写入现有工作流日志，再恢复等待协程。
     * 历史写入失败只影响审计记录，不重新打开用户已经作出的决定。
     */
    suspend fun submitDecisionAndRecord(
        requestId: String,
        response: PauseResponse,
        origin: DelegationOrigin? = null,
    ): Boolean {
        val accepted = reserveDecision(requestId, response, origin) ?: return false
        persistAndComplete(accepted)
        return true
    }

    /**
     * 取消指定委派(用户主动取消)。
     *
     * [requestId] 可以是暂停 requestId,也可以是父委派 requestId。父委派取消时,
     * 该父委派下所有当前等待的暂停 Deferred 都会收到 CANCEL。
     */
    fun cancelDelegation(requestId: String) {
        var settlements: List<Settlement> = emptyList()
        synchronized(stateLock) {
            cancelledRequests.add(requestId)
            val requestIds = linkedSetOf(requestId) + collectActiveRequestIds(requestId)
            settlements = requestIds.mapNotNull { activeRequestId ->
                settlePendingLocked(
                    activeRequestId,
                    TerminalStatus.CANCELLED,
                    cancelledResponse("委派已取消"),
                ).takeIf { it.record != null }
            }
        }
        enqueueAndComplete(settlements)
    }

    /**
     * 撤权只结算原绑定的委派身份，不把撤权伪装成用户取消。
     *
     * 已处理请求的终态保持不变；新的同一委派请求只会得到撤权结果，不会重新授权。
     */
    fun revokeDelegation(requestId: String, origin: DelegationOrigin): Boolean {
        var settlements: List<Settlement> = emptyList()
        val accepted = synchronized(stateLock) {
            val requestIds = linkedSetOf(requestId) + collectActiveRequestIds(requestId)
            val matchesBoundRequest = requestIds.any { candidateId ->
                pendingPauses[candidateId]?.request?.origin == origin ||
                    knownTerminalLocked(candidateId)?.origin == origin
            }
            if (!matchesBoundRequest) return@synchronized false
            revokedRequests[requestId] = origin
            settlements = requestIds.mapNotNull { activeRequestId ->
                val pending = pendingPauses[activeRequestId] ?: return@mapNotNull null
                if (pending.request.origin != origin) return@mapNotNull null
                settlePendingLocked(
                    activeRequestId,
                    TerminalStatus.REVOKED,
                    revokedResponse("委派授权已撤销"),
                ).takeIf { it.record != null }
            }
            true
        }
        enqueueAndComplete(settlements)
        return accepted && settlements.isNotEmpty()
    }

    /** 检查委派是否已被取消。 */
    fun isCancelled(requestId: String): Boolean = synchronized(stateLock) {
        val parentRequestId = parentRequestIdByRequest[requestId]
        isRevocationRequested(requestId, parentRequestId, origin = null) ||
            isCancellationRequested(requestId, parentRequestId)
    }

    /** 清理普通取消标记；撤权只能按原绑定身份单独清理。 */
    fun clearCancellation(requestId: String) {
        synchronized(stateLock) {
            cancelledRequests.remove(requestId)
        }
    }

    /** 只有原绑定身份可以清除对应撤权标记。 */
    fun clearRevocation(requestId: String, origin: DelegationOrigin): Boolean {
        return synchronized(stateLock) {
            revokedRequests.remove(requestId, origin)
        }
    }

    /** 只读查询已处理终态；查询不会注册暂停、执行任务或恢复任何授权。 */
    fun terminalRecord(requestId: String): TerminalRecord? = synchronized(stateLock) {
        terminalRecords[requestId]
    }

    /** 清空所有状态(切换会话时调用)。 */
    fun clearAll() {
        var settlements: List<Settlement> = emptyList()
        synchronized(stateLock) {
            // 先在索引完整时取出等待者，清索引后再写回执并唤醒，避免丢失 Deferred。
            settlements = pendingPauses.keys.mapNotNull { requestId ->
                settlePendingLocked(
                    requestId,
                    TerminalStatus.CANCELLED,
                    cancelledResponse("暂停管理器已清理"),
                ).takeIf { it.record != null }
            }
            _activePauses.value = emptyMap()
            pendingPauses.clear()
            parentRequestIdByRequest.clear()
            cancelledRequests.clear()
            revokedRequests.clear()
        }
        enqueueAndComplete(settlements)
    }

    private fun removePendingRequest(requestId: String, deferred: CompletableDeferred<PauseResponse>) {
        synchronized(stateLock) {
            val pending = pendingPauses[requestId]
            if (pending?.deferred !== deferred || !pendingPauses.remove(requestId, pending)) return
            _activePauses.value = _activePauses.value - requestId
            parentRequestIdByRequest.remove(requestId)
        }
    }

    private fun reserveDecision(
        requestId: String,
        response: PauseResponse,
        origin: DelegationOrigin?,
    ): Settlement? = synchronized(stateLock) {
        val pending = pendingPauses[requestId] ?: return@synchronized null
        if (pending.settledResponse != null || knownTerminalLocked(requestId) != null) {
            return@synchronized null
        }
        val request = pending.request
        if (response.outcome != PauseOutcome.DECIDED ||
            request.origin != origin ||
            request.options.none { it.decision == response.decision }
        ) {
            return@synchronized null
        }
        val status = when (response.decision) {
            PauseDecision.APPROVE -> TerminalStatus.APPROVED
            PauseDecision.MODIFY -> TerminalStatus.MODIFIED
            PauseDecision.REJECT -> TerminalStatus.REJECTED
            PauseDecision.CANCEL -> TerminalStatus.CANCELLED
        }
        settlePendingLocked(requestId, status, response)
    }

    private suspend fun settlePendingAndRecord(
        requestId: String,
        status: TerminalStatus,
        response: PauseResponse,
    ): Settlement {
        val settled = synchronized(stateLock) {
            settlePendingLocked(requestId, status, response)
        }
        if (settled.record != null) persistAndComplete(settled)
        return settled
    }

    private fun settlePendingLocked(
        requestId: String,
        status: TerminalStatus,
        response: PauseResponse,
    ): Settlement {
        val pending = pendingPauses[requestId] ?: return Settlement(null, response, null)
        pending.settledResponse?.let { return Settlement(null, it, null) }
        val record = terminalRecord(pending.request, pending.parentRequestId, status)
        reserveTerminalRecordLocked(record)
        val settledResponse = response.copy(terminalStatus = status)
        pending.settledResponse = settledResponse
        return Settlement(record, settledResponse, pending)
    }

    private fun enqueueAndComplete(settlements: List<Settlement>) {
        try {
            if (terminalJournal != null) {
                settlements.forEach { settlement ->
                    val record = settlement.record ?: return@forEach
                    terminalScope.launch(Dispatchers.IO) {
                        persistTerminalRecord(record)
                    }.invokeOnCompletion { forgetTerminalWrite(record) }
                }
            }
            settlements.forEach { it.record?.let(::publishTerminalRecord) }
        } finally {
            settlements.forEach(::resumeWaiter)
        }
    }

    private suspend fun persistAndComplete(settlement: Settlement) {
        try {
            withContext(NonCancellable) {
                settlement.record?.let { record ->
                    try {
                        persistTerminalRecord(record)
                    } finally {
                        forgetTerminalWrite(record)
                    }
                    publishTerminalRecord(record)
                }
            }
        } finally {
            resumeWaiter(settlement)
        }
        currentCoroutineContext().ensureActive()
    }

    private fun resumeWaiter(settlement: Settlement) {
        settlement.pending?.deferred?.complete(settlement.response)
    }

    private fun reserveTerminalRecordLocked(record: TerminalRecord) {
        terminalRecords[record.requestId] = record
        if (terminalJournal != null) terminalWrites[record.requestId] = record
    }

    private fun knownTerminalLocked(requestId: String): TerminalRecord? =
        terminalRecords[requestId] ?: terminalWrites[requestId]

    private fun forgetTerminalWrite(record: TerminalRecord) {
        synchronized(stateLock) { terminalWrites.remove(record.requestId, record) }
    }

    suspend fun queryTerminalRecord(requestId: String, origin: DelegationOrigin? = null): TerminalRecord? {
        val cached = synchronized(stateLock) { knownTerminalLocked(requestId) }
        if (cached != null) return cached.takeIf { origin == null || it.origin == origin }
        val stored = loadTerminalRecord(requestId) ?: return null
        return synchronized(stateLock) {
            val current = knownTerminalLocked(requestId) ?: stored.also { terminalRecords[requestId] = it }
            current.takeIf { origin == null || it.origin == origin }
        }
    }

    private suspend fun persistTerminalRecord(record: TerminalRecord) {
        val journal = terminalJournal ?: return
        try {
            val runId = terminalJournalRunId(record.requestId)
            val key = terminalJournalKey(record.requestId)
            journal.withDecisionLock {
                if (journal.load(runId)[0] == null) {
                    journal.recordRequired(
                        runId = runId,
                        nodeSeq = 0,
                        key = key,
                        result = AppJson.encodeToString(TerminalRecord.serializer(), record),
                        status = TERMINAL_JOURNAL_STATUS,
                        nodeKind = WorkflowJournal.NODE_KIND_TOOL_ONLY,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("DelegationPauseManager", "暂停终态写入工作流日志失败", e)
        }
    }

    private suspend fun loadTerminalRecord(requestId: String): TerminalRecord? {
        val journal = terminalJournal ?: return null
        val runId = terminalJournalRunId(requestId)
        val entry = journal.withDecisionLock { journal.load(runId)[0] } ?: return null
        if (entry.status != TERMINAL_JOURNAL_STATUS || entry.key != terminalJournalKey(requestId)) return null
        val record = try {
            AppJson.decodeFromString(TerminalRecord.serializer(), entry.result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("DelegationPauseManager", "暂停终态记录无法解析", e)
            return null
        }
        return record.takeIf { it.requestId == requestId }
    }

    private fun terminalJournalRunId(requestId: String): String =
        "$TERMINAL_JOURNAL_PREFIX${terminalJournalKey(requestId)}"

    private fun terminalJournalKey(requestId: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(requestId.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun terminalRecord(
        request: PauseRequest,
        parentRequestId: String?,
        status: TerminalStatus,
    ): TerminalRecord {
        return TerminalRecord(
            requestId = request.requestId,
            taskId = request.taskId,
            parentRequestId = parentRequestId,
            origin = request.origin,
            status = status,
            recordedAt = now(),
        )
    }

    private fun publishTerminalRecord(record: TerminalRecord) {
        try {
            onTerminalRecord(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 状态已经只结算一次，记录端失败不能重新打开决定。
            Logger.w("DelegationPauseManager", "终态回执写入失败: ${record.requestId}", e)
        }
    }

    /** 解析显式父 id;旧调用方未传时 taskId 即父委派 id。 */
    private fun resolveParentRequestId(request: PauseRequest): String? {
        request.parentRequestId?.takeIf { it.isNotBlank() }?.let { return it }
        val separator = request.taskId.lastIndexOf('/')
        return if (separator > 0 && separator < request.taskId.lastIndex) {
            request.taskId.substring(0, separator)
        } else {
            request.taskId.takeIf { it.isNotBlank() }
        }
    }

    /** 判断自身或其父委派链是否已被取消。 */
    private fun isCancellationRequested(requestId: String, parentRequestId: String?): Boolean {
        return cancelledRequests.any { cancelledId ->
            belongsToRequest(requestId, cancelledId) || hasParentInRequest(parentRequestId, cancelledId)
        }
    }

    private fun blockingStatus(request: PauseRequest, parentRequestId: String?): TerminalStatus? {
        if (isRevocationRequested(request.requestId, parentRequestId, request.origin) ||
            isRevocationRequested(request.taskId, null, request.origin)
        ) {
            return TerminalStatus.REVOKED
        }
        if (isCancellationRequested(request.requestId, parentRequestId) ||
            isCancellationRequested(request.taskId, null)
        ) {
            return TerminalStatus.CANCELLED
        }
        return null
    }

    /** 撤权只匹配原绑定身份，未知来源不能沿用同一 requestId 清除撤权。 */
    private fun isRevocationRequested(
        requestId: String,
        parentRequestId: String?,
        origin: DelegationOrigin?,
    ): Boolean {
        fun matches(boundOrigin: DelegationOrigin): Boolean = origin == null || boundOrigin == origin

        return revokedRequests.any { (revokedId, boundOrigin) ->
            matches(boundOrigin) && (belongsToRequest(requestId, revokedId) || hasParentInRequest(parentRequestId, revokedId))
        }
    }

    private fun belongsToRequest(requestId: String, root: String): Boolean =
        requestId == root || requestId.startsWith("$root/")

    private fun hasParentInRequest(parentRequestId: String?, root: String): Boolean {
        val visited = hashSetOf<String>()
        var parent = parentRequestId
        while (parent != null && visited.add(parent)) {
            if (belongsToRequest(parent, root)) return true
            parent = parentRequestIdByRequest[parent] ?: knownTerminalLocked(parent)?.parentRequestId
        }
        return false
    }

    /** 父任务和成员任务不一定各自有暂停卡，任务路径也参与所属判断。 */
    private fun collectActiveRequestIds(root: String): Set<String> =
        pendingPauses.values.filter { pending ->
            belongsToRequest(pending.request.taskId, root) || hasParentInRequest(pending.parentRequestId, root)
        }.mapTo(linkedSetOf()) { it.request.requestId }

    private fun cancelledResponse(reason: String): PauseResponse = PauseResponse(
        decision = PauseDecision.CANCEL,
        outcome = PauseOutcome.CANCELLED,
        reason = reason,
    )

    private fun revokedResponse(reason: String): PauseResponse = PauseResponse(
        decision = PauseDecision.CANCEL,
        outcome = PauseOutcome.CANCELLED,
        reason = reason,
        terminalStatus = TerminalStatus.REVOKED,
    )

    private companion object {
        private const val MILLIS_PER_SECOND = 1_000L
        private const val SECONDS_PER_MINUTE: Int = 60
        private const val TERMINAL_CACHE_LIMIT = 256
        private const val TERMINAL_JOURNAL_PREFIX = "pause-terminal-"
        private const val TERMINAL_JOURNAL_STATUS = "done"
    }
}

internal val DelegationPauseManager.PausePolicy.requiresTeamHost: Boolean
    get() = pauseBeforeTeam || pauseBeforeEachMember || pauseOnIntermediateResult

internal fun DelegationPauseManager.PausePolicy.teamTimeoutSeconds(executionSeconds: Int, memberCount: Int): Long {
    val pauses = (if (pauseBeforeTeam) 1L else 0L) +
        (if (pauseBeforeEachMember) memberCount.toLong() else 0L) +
        (if (pauseOnIntermediateResult) memberCount.toLong() * DelegateDepth.MAX else 0L)
    return executionSeconds.coerceAtLeast(1) + autoTimeoutSec.coerceAtLeast(0) * pauses
}

internal fun DelegationPauseManager.PauseResponse.delegationCallState(): DelegationCallState {
    if (terminalStatus == DelegationPauseManager.TerminalStatus.REVOKED) {
        return DelegationCallState.POLICY_BLOCKED
    }
    return when (outcome) {
        DelegationPauseManager.PauseOutcome.TIMED_OUT -> DelegationCallState.TIMED_OUT
        DelegationPauseManager.PauseOutcome.CANCELLED -> DelegationCallState.CANCELLED
        DelegationPauseManager.PauseOutcome.DECIDED -> when (decision) {
            DelegationPauseManager.PauseDecision.APPROVE,
            DelegationPauseManager.PauseDecision.MODIFY,
            -> DelegationCallState.RUNNING
            DelegationPauseManager.PauseDecision.REJECT -> DelegationCallState.REJECTED
            DelegationPauseManager.PauseDecision.CANCEL -> DelegationCallState.CANCELLED
        }
    }
}

/**
 * 「修改后继续」编辑框该预填什么。
 *
 * 原先从空串开始：委派任务往往是一整段多行文本，用户想改一个词却要从零重打，
 * 这个选项实际上不好用。两处暂停点语义不同，预填来源也不同：
 *
 *  - 改**任务**（委派开始前）：`taskDescription` 正是将被替换掉的那段任务文本；
 *  - 改**中间结果**（子 agent 跑完之后）：编辑的是 `intermediateResult`，
 *    消费方拿它当最终结果文本，替换的是产出而不是任务。
 *
 * 有中间结果就编辑结果，否则编辑任务；两者都空时返回空串，由界面把按钮按住。
 */
internal fun delegationModifySeed(request: DelegationPauseManager.PauseRequest): String =
    request.intermediateResult?.takeIf { value -> value.isNotBlank() } ?: request.taskDescription
