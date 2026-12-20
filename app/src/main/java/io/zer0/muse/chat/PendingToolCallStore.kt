package io.zer0.muse.chat

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.plugin.market.PluginCatalogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** 加密保存执行状态与工具结果，让中断的回复可依据本轮回执继续。 */
@Suppress("TooManyFunctions")
object PendingToolCallStore {

    private const val TAG = "PendingToolCallStore"
    private const val FILE_NAME = "pending_tool_calls.json"

    /** 串行化文件读写,防止并发写覆盖。 */
    private val mutex = Mutex()

    /** 持久化的待完成工具调用记录。 */
    @Serializable
    data class PendingToolCall(
        /** 所属会话 id(sessionId),用于按会话维度查询/清理。 */
        val chatId: String,
        /** 工具调用唯一 id(对应 OpenAI tool_call_id),回填 TOOL 消息时必须保留。 */
        val toolCallId: String,
        /** 工具名称用于解释回执与区分待审批的安装。 */
        val toolName: String,
        /** 工具参数 JSON 字符串(LLM 传入的原始 arguments)。 */
        val arguments: String,
        /** 调用创建时间用于校验数据库回执属于这次执行。 */
        val createdAt: Long,
        /** 执行阶段缺省视为 EXECUTING，以兼容结果未知的旧记录。 */
        val executionState: String = EXECUTING,
        /** 生成代际身份；旧记录为空时仍可按 chatId 兼容恢复。 */
        val generationId: String? = null,
        val turnId: String? = null,
        /** 取消来源或中断原因，不保存异常堆栈和用户敏感内容。 */
        val abortReason: String? = null,
        val pluginEntry: PluginCatalogEntry? = null,
        val result: String? = null,
        val assistantMessageId: String? = null,
        val questionMessageId: String? = null,
        val outcomeUnknown: Boolean = false,
        val approvalRequestId: String? = null,
        val approvalAssistantId: String? = null,
        val approvalDecision: String? = null,
    )

    /** 持久化文件路径(惰性初始化,首次访问时确定 Context)。 */
    @Volatile
    private var fileRef: File? = null

    /**
     * Pending arguments may contain passwords, clipboard text, or browser input. Keep the
     * recovery file encrypted at rest; tests may inject a deterministic cipher.
     */
    @Volatile
    internal var persistenceCipher: SecureKeyCipher = SecureKeyStore

    /** 绑定当前应用的数据目录，避免旧进程环境的路径被测试或重建继续使用。 */
    fun init(context: Context) {
        swapStorageDirectory(context.applicationContext.filesDir)
    }

    internal fun swapStorageDirectory(filesDir: File?): File? = synchronized(this) {
        val previous = fileRef?.parentFile
        fileRef = filesDir?.let { File(it, FILE_NAME) }
        previous
    }

    internal fun actionFile(owner: String): File {
        require(owner.matches(Regex("[0-9a-f]{64}")))
        return File(checkNotNull(fileRef).parentFile, "task_actions/v1/$owner")
    }

    /** 内部:取当前文件(若未初始化则报错并返回 null,调用方需处理)。 */
    private fun file(): File? = fileRef ?: run {
        Logger.w(TAG, "fileRef 未初始化,请先调用 init(context);本次操作将被忽略")
        null
    }

    /** 内部:从文件读取全部 pending 列表(空文件 / 解析失败均返回空表)。 */
    private suspend fun loadAll(strict: Boolean = false): List<PendingToolCall> = withContext(Dispatchers.IO) {
        val f = file() ?: run {
            check(!strict) { "Pending tool store is not initialized" }
            return@withContext emptyList()
        }
        if (!f.exists()) return@withContext emptyList()
        resultOf {
            val stored = f.readText()
            val text = persistenceCipher.decryptOrNull(stored)
                ?: error("pending tool-call file could not be decrypted")
            if (text.isBlank()) {
                emptyList()
            } else {
                AppJson.decodeFromString(ListSerializer(PendingToolCall.serializer()), text).map { call ->
                    if (!call.outcomeUnknown &&
                        io.zer0.muse.tools.TaskActionPolicy.isUnknownOutcome(call.result, call.toolName)
                    ) {
                        call.copy(outcomeUnknown = true)
                    } else {
                        call
                    }
                }
            }
        }.onError { msg, t ->
            if (strict) throw IllegalStateException("Cannot read tool recovery records", t)
            AtomicFileStore.quarantine(f, "pending_tool_calls_parse")
            Logger.w(TAG, "loadAll 解析失败: $msg(文件已隔离，待处理调用不会被静默丢弃)", t)
        }.getOrNull() ?: emptyList()
    }

    /** 内部:把 pending 列表整体写回文件(原子写:写临时文件后 rename,避免半写损坏)。 */
    private suspend fun saveAllInternal(list: List<PendingToolCall>) = withContext(Dispatchers.IO) {
        val f = checkNotNull(file()) { "Pending tool store is not initialized" }
        resultOf {
            val text = AppJson.encodeToString(
                ListSerializer(PendingToolCall.serializer()),
                list,
            )
            val stored = persistenceCipher.encrypt(text)
            // 审批/断点状态同样需要 fsync + 原子替换，避免停止或进程被杀时写半个 JSON。
            AtomicFileStore.writeText(f, stored)
        }.onError { msg, t ->
            Logger.e(TAG, "saveAllInternal 写入失败: $msg", t)
        }.getOrThrow()
    }

    /**
     * 保存单个 pending 工具调用(追加到现有列表)。
     * 在 LLM 决策调用 tool_calls 后立即调用,确保即使后续执行崩溃也有记录。
     */
    suspend fun save(pending: PendingToolCall) = saveAll(listOf(pending))

    /**
     * 批量保存多个 pending 工具调用(一次性追加,减少文件 IO 次数)。
     * 收到 tool_calls 后用此方法一次性写入整批。
     */
    suspend fun saveAll(pendings: List<PendingToolCall>) = mutex.withLock {
        if (pendings.isEmpty()) return@withLock
        val current = loadAll(strict = true)
        val newIds = pendings.map { it.chatId to it.toolCallId }.toSet()
        require(newIds.size == pendings.size) { "Duplicate pending call IDs in one chat" }
        check(current.none { (it.chatId to it.toolCallId) in newIds }) { "A saved tool call already owns this ID" }
        saveAllInternal(current + pendings)
    }

    /**
     * 获取指定会话的全部 pending 工具调用(按 createdAt 升序,保持 LLM 调用顺序)。
     * 用于切换到该会话时检查是否需要恢复。
     */
    suspend fun getForChat(chatId: String): List<PendingToolCall> = mutex.withLock {
        loadAll(strict = true).filter { it.chatId == chatId }.sortedBy { it.createdAt }
    }

    internal suspend fun bindChatApproval(chatId: String, toolCallId: String, requestId: String, assistantId: String): Boolean =
        mutex.withLock {
            val records = loadAll(strict = true)
            val target = records.singleOrNull { it.chatId == chatId && it.toolCallId == toolCallId }
                ?: return@withLock false
            if (target.executionState != APPROVAL_PENDING || target.approvalDecision != null) return@withLock false
            if (target.approvalRequestId == requestId) return@withLock target.approvalAssistantId == assistantId
            val bound = target.copy(approvalRequestId = requestId, approvalAssistantId = assistantId, approvalDecision = null)
            saveAllInternal(records.map { if (it == target) bound else it })
            true
        }

    internal suspend fun resolveChatApproval(
        chatId: String,
        toolCallId: String,
        requestId: String,
        assistantId: String?,
        decision: String,
        recordTerminal: suspend (String) -> String = { it },
    ): Boolean = mutex.withLock {
        val records = loadAll(strict = true)
        val target = records.singleOrNull {
            it.chatId == chatId && it.toolCallId == toolCallId && it.approvalRequestId == requestId &&
                it.approvalAssistantId == assistantId && it.approvalDecision == null
        } ?: return@withLock false
        val cancelledAlready = target.executionState == ABORTED && target.abortReason == "generation_stopped" &&
            decision == "approval_cancelled"
        if (target.executionState != APPROVAL_PENDING && !cancelledAlready &&
            !(decision == APPROVAL_GRANTED && target.executionState == EXECUTING)
        ) return@withLock false
        // 更新恢复文件前先写独立回执，回合清理后仍可回读决定。
        withContext(NonCancellable) {
            suspend fun saveDecision(settled: String) {
                val resolved = if (settled == APPROVAL_GRANTED) {
                    target.copy(approvalDecision = settled)
                } else {
                    target.copy(executionState = ABORTED, abortReason = settled, approvalDecision = settled)
                }
                saveAllInternal(records.map { if (it == target) resolved else it })
            }
            val settled = try {
                recordTerminal(decision)
            } catch (journalError: Exception) {
                try {
                    saveDecision(decision)
                } catch (recoveryError: Exception) {
                    if (recoveryError !== journalError) journalError.addSuppressed(recoveryError)
                }
                throw journalError
            }
            saveDecision(settled)
        }
        currentCoroutineContext().ensureActive()
        true
    }

    suspend fun bindPluginApproval(chatId: String, toolCallId: String, entry: PluginCatalogEntry): Boolean = mutex.withLock {
        val records = loadAll(strict = true)
        val target = records.firstOrNull { it.chatId == chatId && it.toolCallId == toolCallId } ?: return@withLock false
        if (target.executionState != APPROVAL_PENDING || (target.pluginEntry != null && target.pluginEntry != entry)) {
            return@withLock false
        }
        saveAllInternal(records.map { if (it == target) it.copy(pluginEntry = entry) else it })
        true
    }

    suspend fun claimPluginApproval(chatId: String, toolCallId: String): Boolean = mutex.withLock {
        val records = loadAll(strict = true)
        val target = records.firstOrNull {
            it.chatId == chatId && it.toolCallId == toolCallId && it.executionState == APPROVAL_PENDING && it.pluginEntry != null
        } ?: return@withLock false
        saveAllInternal(records.map { if (it == target) it.copy(executionState = EXECUTING) else it })
        true
    }

    suspend fun recordResult(
        chatId: String,
        toolCallId: String,
        result: String,
        generationId: String? = null,
        outcomeUnknown: Boolean = false,
    ) = mutex.withLock {
        val current = loadAll(strict = true)
        val target = current.firstOrNull {
            it.chatId == chatId && it.toolCallId == toolCallId && it.executionState != COMPLETED &&
                (generationId == null || it.generationId == generationId)
        } ?: return@withLock
        saveAllInternal(
            current.map {
                if (it == target) {
                    val unknown = outcomeUnknown ||
                        io.zer0.muse.tools.TaskActionPolicy.isUnknownOutcome(result, target.toolName)
                    it.copy(
                        executionState = COMPLETED,
                        result = result.take(MAX_RESULT_LENGTH),
                        outcomeUnknown = unknown,
                    )
                } else {
                    it
                }
            },
        )
    }

    suspend fun clearTurn(chatId: String, turnId: String) = mutex.withLock {
        if (turnId.isBlank()) return@withLock
        val current = loadAll(strict = true)
        val filtered = current.filterNot { it.chatId == chatId && it.turnId == turnId }
        if (filtered.size != current.size) saveAllInternal(filtered)
    }

    suspend fun clearResolved(chatId: String, toolCallIds: Set<String>) = mutex.withLock {
        if (toolCallIds.isEmpty()) return@withLock
        val current = loadAll(strict = true)
        val filtered = current.filterNot { it.chatId == chatId && it.toolCallId in toolCallIds }
        if (filtered.size != current.size) saveAllInternal(filtered)
    }

    internal suspend fun clearRecovery(chatId: String, key: ToolRecoveryKey) = mutex.withLock {
        val current = loadAll(strict = true)
        val filtered = current.filterNot { it.chatId == chatId && it.recoveryKey == key }
        if (filtered.size != current.size) saveAllInternal(filtered)
    }

    /** 更新指定工具调用的持久化阶段；未知调用返回 false。 */
    suspend fun updateState(
        toolCallId: String,
        executionState: String,
        abortReason: String? = null,
        chatId: String? = null,
        expectedState: String? = null,
    ): Boolean = mutex.withLock {
        val current = loadAll(strict = true)
        val target = current.singleOrNull { it.toolCallId == toolCallId && (chatId == null || it.chatId == chatId) }
            ?: return@withLock false
        if (target.executionState == COMPLETED ||
            (expectedState != null && target.executionState != expectedState)
        ) return@withLock false
        val updated = target.copy(executionState = executionState, abortReason = abortReason?.take(MAX_REASON_LENGTH))
        saveAllInternal(current.map { if (it == target) updated else it })
        true
    }

    /**
     * 清空指定会话的全部 pending 记录。
     * 用户选择"丢弃"时调用,或会话被删除时清理。
     */
    suspend fun clearForChat(chatId: String) = mutex.withLock {
        val current = loadAll(strict = true)
        val filtered = current.filterNot { it.chatId == chatId }
        if (filtered.size != current.size) {
            saveAllInternal(filtered)
        }
    }

    /**
     * 获取全部未完成的 pending(按 chatId 分组)。
     * 用于 App 启动时全局检查哪些会话有待恢复的工具调用。
     */
    suspend fun getAllPending(): Map<String, List<PendingToolCall>> = mutex.withLock {
        loadAll().groupBy { it.chatId }
    }

    const val EXECUTING = "EXECUTING"
    const val APPROVAL_PENDING = "APPROVAL_PENDING"
    internal const val APPROVAL_GRANTED = "approved"
    const val ABORTED = "ABORTED"
    const val COMPLETED = "COMPLETED"
    private const val MAX_RESULT_LENGTH = 4_096
    private const val MAX_REASON_LENGTH = 256
}
