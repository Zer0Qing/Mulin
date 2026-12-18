package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * v1.0.53 Phase 2: 工作流断点恢复日志。
 *
 * 文件格式: `<journalDir>/<runId>.jsonl`,每行一个 JSON [Entry]。
 * 失败/中断后传入 resume 标识重跑,已完成的节点直接命中缓存秒回,
 * 首个未缓存节点起重新执行。
 *
 * ## 缓存粒度(v1.1 §5.4 分级缓存)
 *
 * [Entry.nodeKind] 决定 resume 时的缓存行为:
 *  - [NODE_KIND_TOOL_ONLY] / [NODE_KIND_LLM_DETERMINISTIC]:命中即返回缓存 result(确定性输出)
 *  - [NODE_KIND_LLM_GENERATIVE]:命中后 status 标记 done 但 result 置空,强制调用方重新执行生成新 result
 *    (温度>0 的 LLM 输出不可复现,resume 时应重新生成;但"节点已完成"的状态可缓存,避免误重跑前置节点)
 *  - [NODE_KIND_DELEGATION]:命中后返回缓存 result(工具结果确定性可缓存;LLM 总结部分由调用方决定是否重生成)
 *  - [NODE_KIND_SENSITIVE_TOOL]:结果写入前使用 Keystore 加密,读取时显式解密;解密失败标记为 failed 以阻止副作用重放
 *
 * ## 容错
 *  - 读取时遇到非法行(损坏)跳过并 log warn,不抛异常(整体降级为重跑)
 *  - 文件不存在时视为全新 run(resume 返回空缓存)
 *
 * @param journalDir 日志目录(通常 filesDir/workflow_journals),不存在时自动创建
 */
class WorkflowJournal(
    private val journalDir: File,
    private val resultCipher: io.zer0.muse.data.SecureKeyCipher? = null,
) {
    private val writeLocks = Array(32) { Any() }
    private val runLocks = Array(32) { Mutex() }
    private val decisionLock = Mutex()

    companion object {
        private const val TAG = "WorkflowJournal"

        // nodeKind 取值常量(对齐 §5.4 节点类型分级)
        /** 纯工具调用节点(无 LLM,确定性输出)。 */
        const val NODE_KIND_TOOL_ONLY = "tool_only"

        /** LLM 总结节点(温度=0,如条件判断 YES/NO,输出空间极小视为确定性)。 */
        const val NODE_KIND_LLM_DETERMINISTIC = "llm_deterministic"

        /** LLM 生成节点(温度>0,如 aggregateResults 的 LLM_REVIEW,输出不可复现)。 */
        const val NODE_KIND_LLM_GENERATIVE = "llm_generative"

        /** delegate_agent / subagent_run 节点(工具结果可缓存,LLM 总结按上级行规则)。 */
        const val NODE_KIND_DELEGATION = "delegation"

        /** 输出可能含密钥、用户数据或本机脚本结果；必须由 Keystore 加密后才能落盘。 */
        const val NODE_KIND_SENSITIVE_TOOL = "sensitive_tool"

        internal const val NODE_KIND_PROTECTED_DEVICE_RESULT = "protected_device_result"
        internal const val DEVICE_RESULT_UNAVAILABLE = "device_result_unavailable"
        internal const val DEVICE_RESULT_REJECTED = "result_rejected"
        internal const val DEVICE_RETRY_APPROVED = "retry_approved"
        private const val NODE_KIND_DEVICE_RETRY = "protected_device_retry"
        private val RETRYABLE_DEVICE_STATUSES = setOf("running", "failed", "failed_known")

        /** 默认日志保留时长:7 天。 */
        const val DEFAULT_MAX_AGE_MS = 7L * 24 * 3600 * 1000

        private val RUN_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,119}$")
    }

    init {
        if (!journalDir.exists()) journalDir.mkdirs()
    }

    /** Serialize resume-and-execute for the same runId within this process. */
    suspend fun <T> withRunLock(runId: String, block: suspend () -> T): T {
        pathOf(runId)
        val lock = runLocks[(runId.hashCode() and Int.MAX_VALUE) % runLocks.size]
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    // 工作流锁可以跨执行甚至等待审批持有，终态回执只需要串行化短暂的读写。
    internal suspend fun <T> withDecisionLock(block: suspend () -> T): T {
        decisionLock.lock()
        try {
            return block()
        } finally {
            decisionLock.unlock()
        }
    }

    /**
     * 单条日志记录。
     *
     * @property nodeSeq 节点序号(从 0 递增,对应 workflow 节点执行顺序)
     * @property key 节点输入+身份的确定性哈希(SHA-256 前 16 位 hex),用于 resume 时判断输入是否变化
     * @property result 节点输出结果(llm_generative 在 resume 时会被置空)
     * @property status done|failed
     * @property nodeKind 节点类型(决定缓存策略,见类注释)
     * @property ts 记录时间戳
     */
    @Serializable
    data class Entry(
        val nodeSeq: Int,
        val key: String,
        val result: String,
        val status: String,
        val nodeKind: String,
        val ts: Long,
        val checkpointId: String? = null,
        /** 失败委派的显式重放证据（如 REQUEST_REJECTED）；旧记录缺省为 null。 */
        val evidence: String? = null,
    )

    // Bind ciphertext to the exact completion record so another entry cannot supply its result.
    @Serializable
    private data class ProtectedDeviceResult(
        val runId: String,
        val nodeSeq: Int,
        val key: String,
        val checkpointId: String,
        val payload: String,
    )

    @Serializable
    private data class ProtectedDeviceRetry(
        val runId: String,
        val owner: String,
        val nodeSeq: Int,
        val key: String,
        val pendingCheckpointId: String,
        val permitId: String,
    )

    /**
     * resume 结果。
     *
     * @property resumeFromSeq 首个需要重新执行的节点序号(之前全部命中缓存)
     * @property cached 命中缓存的条目(nodeSeq → Entry;llm_generative 条目的 result 已置空)
     */
    data class ResumeResult(
        val resumeFromSeq: Int,
        val cached: Map<Int, Entry>,
    )

    /**
     * 记录一个节点的完成结果(增量追加到 JSONL 文件)。
     *
     * @param runId 工作流运行 id(对应文件名)
     * @param nodeSeq 节点序号
     * @param key 节点输入哈希(用 [computeKey] 生成)
     * @param result 节点输出结果
     * @param status done|failed
     * @param nodeKind 节点类型([NODE_KIND_*] 常量)
     */
    suspend fun record(
        runId: String,
        nodeSeq: Int,
        key: String,
        result: String,
        status: String,
        nodeKind: String,
        evidence: String? = null,
    ) {
        try {
            recordRequired(runId, nodeSeq, key, result, status, nodeKind, evidence)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "record 失败 runId=$runId seq=$nodeSeq: ${error.message}", error)
        }
    }

    /** Durably append a checkpoint; callers that promise resumability must not swallow write failures. */
    suspend fun recordRequired(
        runId: String,
        nodeSeq: Int,
        key: String,
        result: String,
        status: String,
        nodeKind: String,
        evidence: String? = null,
    ) = withContext(Dispatchers.IO) {
            val checkpointId = UUID.randomUUID().toString()
            val storedResult = when {
                nodeKind == NODE_KIND_PROTECTED_DEVICE_RESULT -> {
                    require(status == "done" && result.isNotEmpty())
                    val envelope = ProtectedDeviceResult(runId, nodeSeq, key, checkpointId, result)
                    protectDevicePlan(AppJson.encodeToString(ProtectedDeviceResult.serializer(), envelope))
                }
                nodeKind == NODE_KIND_SENSITIVE_TOOL && result.isNotEmpty() ->
                    requireNotNull(resultCipher) { "sensitive workflow result requires an encryption provider" }.encrypt(result)
                else -> result
            }
            val entry = Entry(
                nodeSeq = nodeSeq,
                key = key,
                result = storedResult,
                status = status,
                nodeKind = nodeKind,
                ts = System.currentTimeMillis(),
                checkpointId = checkpointId,
                evidence = evidence,
            )
            appendEntry(runId, entry)
        }

    /** The caller holds the run lock and has checked the current recovery decision against the plan. */
    internal suspend fun approveDeviceRetry(runId: String, owner: String, pending: Entry) = withContext(Dispatchers.IO) {
        require(owner.isNotBlank() && pending.status in RETRYABLE_DEVICE_STATUSES)
        val permitId = UUID.randomUUID().toString()
        val approval = ProtectedDeviceRetry(
            runId, owner, pending.nodeSeq, pending.key, requireNotNull(pending.checkpointId), permitId,
        )
        val ciphertext = protectDevicePlan(AppJson.encodeToString(ProtectedDeviceRetry.serializer(), approval))
        appendEntry(runId, Entry(
            pending.nodeSeq, pending.key, ciphertext, DEVICE_RETRY_APPROVED, NODE_KIND_DEVICE_RETRY,
            System.currentTimeMillis(), permitId,
        ))
    }

    private fun appendEntry(runId: String, entry: Entry) {
        val file = pathOf(runId)
        val parent = file.parentFile ?: error("workflow journal has no parent directory")
        check(parent.exists() || parent.mkdirs()) { "无法创建工作流日志目录" }
        val bytes = (AppJson.encodeToString(Entry.serializer(), entry) + "\n").toByteArray(Charsets.UTF_8)
        synchronized(writeLocks[(runId.hashCode() and Int.MAX_VALUE) % writeLocks.size]) {
            FileOutputStream(file, true).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
        }
    }

    /**
     * 加载全部条目,返回 Map<nodeSeq, Entry>。
     *
     * 文件不存在或全部损坏时返回空 Map。
     */
    suspend fun load(runId: String): Map<Int, Entry> = read(runId, strict = false)

    internal suspend fun loadForDeviceResume(runId: String, owner: String? = null): Map<Int, Entry> =
        read(runId, strict = true, owner = owner)

    /** 团队恢复使用的严格读取：损坏记录不得静默当作未执行。 */
    internal suspend fun loadStrict(runId: String): Map<Int, Entry> =
        read(runId, strict = true)

    private suspend fun read(runId: String, strict: Boolean, owner: String? = null): Map<Int, Entry> = withContext(Dispatchers.IO) {
        val file = pathOf(runId)
        if (!file.exists()) return@withContext emptyMap()

        val map = mutableMapOf<Int, Entry>()
        val protectedCheckpoints = mutableSetOf<String>()
        val retryCheckpoints = mutableSetOf<String>()
        val permitNodes = mutableSetOf<Int>()
        file.bufferedReader().use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val parsed = resultOf {
                    AppJson.decodeFromString(Entry.serializer(), line)
                }.getOrNull()
                if (parsed == null || parsed.nodeSeq < 0) {
                    check(!strict) { "工作流断点有损坏记录" }
                    Logger.w(TAG, "跳过损坏的工作流断点记录")
                    continue
                }
                if (strict && (parsed.status == DEVICE_RETRY_APPROVED || parsed.nodeKind == NODE_KIND_DEVICE_RETRY)) {
                    permitNodes += parsed.nodeSeq
                    val permit = parsed.checkpointId
                    if (permit != null && retryCheckpoints.add(permit) &&
                        matchesDeviceRetry(runId, owner, parsed, map[parsed.nodeSeq])
                    ) {
                        map[parsed.nodeSeq] = parsed.copy(result = "")
                    }
                    continue
                }
                val restored = when {
                    parsed.nodeKind == NODE_KIND_PROTECTED_DEVICE_RESULT -> {
                        val checkpoint = parsed.checkpointId
                        val payload = if (checkpoint != null && protectedCheckpoints.add(checkpoint)) {
                            readProtectedDeviceResult(runId, parsed, checkpoint)
                        } else {
                            null
                        }
                        if (payload == null) parsed.copy(result = "", status = DEVICE_RESULT_UNAVAILABLE)
                        else parsed.copy(result = payload)
                    }
                    strict && parsed.nodeKind == NODE_KIND_SENSITIVE_TOOL && parsed.status == "done" && parsed.result.isEmpty() ->
                        parsed.copy(status = DEVICE_RESULT_UNAVAILABLE)
                    parsed.nodeKind == NODE_KIND_SENSITIVE_TOOL && parsed.result.isNotEmpty() -> {
                        val plaintext = resultCipher?.decryptOrNull(parsed.result)
                        if (plaintext == null) {
                            Logger.w(TAG, "敏感工作流结果无法解密，阻止自动恢复 seq=${parsed.nodeSeq}")
                            val status = if (strict && parsed.status == "done") DEVICE_RESULT_UNAVAILABLE else "failed"
                            parsed.copy(result = "", status = status)
                        } else {
                            parsed.copy(result = plaintext)
                        }
                    }
                    else -> parsed
                }
                // 同一 nodeSeq 后写覆盖先写(支持失败后重试覆盖 failed 记录)
                val previous = map[restored.nodeSeq]
                val cannotReplay = previous?.status in setOf("done", DEVICE_RESULT_UNAVAILABLE)
                map[restored.nodeSeq] = when {
                    !strict -> restored
                    previous?.status == DEVICE_RESULT_REJECTED &&
                        (restored.status != "done" || restored.nodeKind != NODE_KIND_PROTECTED_DEVICE_RESULT) -> previous
                    cannotReplay && restored.status != "done" ->
                        restored.copy(result = "", status = DEVICE_RESULT_UNAVAILABLE)
                    else -> restored
                }
            }
        }
        // A detached decision cannot make a missing action look like a fresh node.
        check(!strict || permitNodes.all(map::containsKey)) { "工作流重试许可缺少原断点" }
        map
    }

    private suspend fun matchesDeviceRetry(runId: String, owner: String?, entry: Entry, pending: Entry?): Boolean {
        if (owner == null || entry.status != DEVICE_RETRY_APPROVED || entry.nodeKind != NODE_KIND_DEVICE_RETRY ||
            pending == null || pending.key != entry.key || pending.status !in RETRYABLE_DEVICE_STATUSES
        ) return false
        val expected = ProtectedDeviceRetry(
            runId, owner, entry.nodeSeq, entry.key, pending.checkpointId ?: return false,
            entry.checkpointId ?: return false,
        )
        return try {
            val plain = readDevicePlan(entry.result) ?: return false
            AppJson.decodeFromString(ProtectedDeviceRetry.serializer(), plain) == expected
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "Unable to verify device retry: ${error.javaClass.simpleName}")
            false
        }
    }

    private suspend fun readProtectedDeviceResult(runId: String, entry: Entry, checkpointId: String): String? {
        if (entry.status != "done") return null
        try {
            val plain = readDevicePlan(entry.result) ?: return null
            val envelope = AppJson.decodeFromString(ProtectedDeviceResult.serializer(), plain)
            return envelope.payload.takeIf {
                envelope.runId == runId && envelope.nodeSeq == entry.nodeSeq &&
                    envelope.key == entry.key && envelope.checkpointId == checkpointId
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Cipher and JSON failures may carry fragments of the original result.
            Logger.w(TAG, "Unable to verify protected device result: ${error.javaClass.simpleName}")
            return null
        }
    }

    /**
     * 从指定 runId 恢复:返回命中缓存条目 + 首个需重新执行的 nodeSeq。
     *
     * 判定逻辑:
     *  1. 按 nodeSeq 升序遍历已记录条目
     *  2. 遇到 status!=done 的条目 → 该 seq 起重新执行(之前的 done 条目命中缓存)
     *  3. 遇到 key 不匹配的条目(节点输入变化)→ 该 seq 起重新执行
     *  4. 全部命中 → resumeFromSeq = maxSeq+1(无新节点需执行,调用方自行判断是否结束)
     *
     * 缓存条目处理(按 nodeKind):
     *  - [NODE_KIND_LLM_GENERATIVE]:result 置空(强制调用方重新生成),status 保留 done
     *  - 其他:result 原样返回
     *
     * @param expectedKeys 调用方本次期望的 (nodeSeq → key) 映射,用于校验缓存是否仍匹配当前输入。
     *                     为空时不校验 key(仅按 status 判断),适合节点定义未变的简单 resume。
     */
    suspend fun resume(runId: String, expectedKeys: Map<Int, String> = emptyMap()): ResumeResult =
        resumeFromEntries(load(runId), expectedKeys)

    internal fun resumeFromEntries(loaded: Map<Int, Entry>, expectedKeys: Map<Int, String>): ResumeResult {
        val cached = mutableMapOf<Int, Entry>()
        var resumeFromSeq = 0

        for (seq in loaded.keys.sorted()) {
            // Never reuse downstream results after a missing/corrupt checkpoint; sequence must be contiguous.
            if (seq != resumeFromSeq) break
            val entry = loaded.getValue(seq)
            // 条件1:status 非 done → 该 seq 起重跑
            if (entry.status != "done") break
            // 条件2:key 与期望不匹配(节点输入变化)→ 该 seq 起重跑
            val expectedKey = expectedKeys[seq]
            if (expectedKeys.isNotEmpty() && expectedKey == null) break
            if (expectedKey != null && entry.key != expectedKey) break
            // 命中缓存:llm_generative 置空 result,其他原样返回
            val cachedEntry = if (entry.nodeKind == NODE_KIND_LLM_GENERATIVE) {
                entry.copy(result = "")
            } else {
                entry
            }
            cached[seq] = cachedEntry
            resumeFromSeq = seq + 1
        }
        return ResumeResult(resumeFromSeq = resumeFromSeq, cached = cached)
    }

    /**
     * 删除过期日志(保留最近 maxAgeMs 内的)。
     *
     * 按文件最后修改时间判断;删除失败仅 log warn 不抛异常。
     */
    suspend fun cleanup(maxAgeMs: Long = DEFAULT_MAX_AGE_MS) = withContext(Dispatchers.IO) {
        if (!journalDir.exists()) return@withContext
        val cutoff = System.currentTimeMillis() - maxAgeMs
        journalDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                if (!file.delete()) {
                    Logger.w(TAG, "cleanup 删除失败: ${file.name}")
                }
            }
        }
    }

    /** 诊断:获取 runId 对应的日志文件路径(可能不存在)。 */
    fun pathOf(runId: String): File {
        require(runId.matches(RUN_ID_REGEX) && runId != "." && runId != "..") {
            "workflow runId must be a safe filename token"
        }
        val root = journalDir.canonicalFile
        val target = File(root, "$runId.jsonl").canonicalFile
        require(target.parentFile == root) { "workflow journal path escapes its directory" }
        return target
    }

    internal fun deviceRunFile(runId: String): File {
        val root = requireNotNull(pathOf(runId).parentFile)
        val target = File(root, "$runId.device.json").canonicalFile
        check(target.parentFile == root) { "device workflow record escapes its directory" }
        return target
    }

    internal fun deviceRunIds(): List<String> = journalDir.list()?.mapNotNull { name ->
        name.takeIf { it.endsWith(".device.json") }?.removeSuffix(".device.json")
            ?.takeIf(RUN_ID_REGEX::matches)
    }.orEmpty()

    internal suspend fun protectDevicePlan(plan: String): String {
        val protectedPlan = requireNotNull(resultCipher) { "device workflow plan requires an encryption provider" }.encrypt(plan)
        check(protectedPlan.isNotBlank() && protectedPlan != plan) { "device workflow plan was not encrypted" }
        return protectedPlan
    }

    internal suspend fun readDevicePlan(protectedPlan: String): String? =
        resultCipher?.decryptOrNull(protectedPlan)?.takeUnless { it == protectedPlan }

    internal fun createDeviceRunLog(runId: String) {
        FileOutputStream(pathOf(runId), true).use { it.fd.sync() }
    }

    /**
     * 计算节点输入+身份的确定性哈希(SHA-256 前 16 位 hex)。
     *
     * 用于 resume 时判断节点输入是否变化:输入变化则缓存失效,该节点重新执行。
     *
     * @param prompt 节点输入(任务描述 + 依赖结果摘要)
     * @param nodeIdentity 节点身份(节点 id + assistantId + taskTemplate)
     */
    fun computeKey(prompt: String, nodeIdentity: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val input = "$prompt|$nodeIdentity"
        val hash = md.digest(input.toByteArray(Charsets.UTF_8))
        return hash.joinToString("") { "%02x".format(it) }.take(16)
    }
}
