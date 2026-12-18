package io.zer0.muse.data.assistant

import android.content.Context
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 用户对助手立下的具体规矩：「希望它做的事 / 不希望它做的事」。
 *
 * 这是主动消息与闲聊共用的长期偏好，用户可针对单条规则调整。
 * 人设卡粒度太粗（要重写整张卡才能说一句"别叫我宝贝"），
 * 会话级记忆又太不稳定（用户要的是长期规矩，不是"它可能记得"）。
 */
@Serializable
enum class DirectivePolarity {
    /** 要做的（如"早上提醒我吃早饭"）。 */
    SHOULD,

    /** 不要做的（如"别叫我宝贝"）。装配时永远排在 [SHOULD] 之前，冲突以它为准。 */
    MUST_NOT,
}

/**
 * 一条约定。
 *
 * @param agentId 属于哪个助手：**不按会话分**，因为这是"我对这个人的长期要求"；
 *                也不能全局共享，那样会让"给 A 立的规矩"作用到 B 身上。
 * @param position 用户手动排序的序号；相同则按创建时间。
 */
@Serializable
enum class ProactiveDeliveryChannel {
    BOTH,
    INBOX,
    CONVERSATION,
}

@Serializable
data class ProactiveDeliverySettings(
    val channel: ProactiveDeliveryChannel = ProactiveDeliveryChannel.BOTH,
    val notifications: Boolean = true,
    val notificationsByAssistant: Map<String, Boolean> = emptyMap(),
) {
    fun notificationsFor(assistantId: String): Boolean = notificationsByAssistant[assistantId] ?: notifications

    internal fun forAssistant(assistantId: String): ProactiveDeliverySettings = copy(
        notifications = notificationsFor(assistantId),
        notificationsByAssistant = emptyMap(),
    )
}

@Serializable
data class AgentDirective(
    val id: String = UUID.randomUUID().toString(),
    val agentId: String,
    val polarity: DirectivePolarity,
    val text: String,
    val position: Int = 0,
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val deliveryCondition: String = "",
    val deliveryChannel: ProactiveDeliveryChannel? = null,
)

/**
 * 文件型存储（`filesDir/agent_directives.json`）。
 *
 * 为什么不用 Room：新表要把 `MuseDb` 的 schema 版本 124 推到 125 并补一段迁移，
 * 而 `check_migration_coverage` 硬性要求迁移链覆盖 1..N-1 —— 为一份几百字的偏好表
 * 动 3893 行的 `MuseDb` 与迁移链，风险与收益不成比例。
 * 写法沿用本仓既有先例（`WorkspaceMountStore`、`BrowserSettingsStore`）：
 * 文件是唯一事实，内存 `StateFlow` 只是它的镜像。
 */
@Serializable
private data class AgentDirectiveFile(
    val directives: List<AgentDirective>,
    val delivery: ProactiveDeliverySettings = ProactiveDeliverySettings(),
)

class AgentDirectiveStore private constructor(context: Context) {

    private val file = File(context.applicationContext.filesDir, FILE_NAME)
    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _all = MutableStateFlow(emptyList<AgentDirective>())
    private val _delivery = MutableStateFlow(ProactiveDeliverySettings())
    val delivery: StateFlow<ProactiveDeliverySettings> = _delivery.asStateFlow()

    /** 全部约定（未按助手过滤）；界面用 [directivesFor] 取自己那一份。 */
    val all: StateFlow<List<AgentDirective>> = _all.asStateFlow()

    init {
        // 读文件是 IO，但构造点在 UI 线程；这里只把结果塞进内存镜像，失败留空表
        // （空表 = 与改动前逐字相同的提示词，不会因读盘失败而乱加内容）。
        _all.value = readForPrompt()
    }

    /** 某个助手的约定，已按「不希望在前 + position + 创建时间」排好装配顺序。 */
    suspend fun directivesFor(agentId: String): List<AgentDirective> = withContext(Dispatchers.IO) {
        mutex.withLock { _all.value.ifEmpty { readForPrompt().also { _all.value = it } } }.filter { it.agentId == agentId }.sortedWith(
            compareByDescending<AgentDirective> { it.polarity == DirectivePolarity.MUST_NOT }
                .thenBy { it.position }
                .thenBy { it.createdAt },
        )
    }

    /** 写入前复核编辑目标和长度，避免无效约定落盘。 */
    suspend fun add(
        agentId: String,
        polarity: DirectivePolarity,
        text: String,
        condition: String = "",
        channel: ProactiveDeliveryChannel? = null,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val trimmed = text.trim()
            when {
                agentId.isBlank() -> Result.Error("缺少助手")
                trimmed.isEmpty() -> Result.Error("内容不能为空")
                trimmed.length > MAX_TEXT_CHARS ->
                    Result.Error("单条最多 $MAX_TEXT_CHARS 字")

                else -> resultOf<Unit> {
                    check(!ProcessWriteGate.restoring)
                    val list = readFromDisk()
                    val rule = normalizedDelivery(polarity, condition, channel)
                    val next = list + AgentDirective(
                        agentId = agentId,
                        polarity = polarity,
                        text = trimmed,
                        position = nextPosition(list.filter { it.agentId == agentId }, polarity),
                        createdAt = System.currentTimeMillis(),
                        deliveryCondition = rule.first,
                        deliveryChannel = rule.second,
                    )
                    writeToDisk(next)
                    _all.value = next
                }
            }
        }
    }

    suspend fun rewrite(
        original: AgentDirective,
        text: String,
        condition: String,
        channel: ProactiveDeliveryChannel?,
    ): Result<Unit> = mutate { list ->
        val current = list.firstOrNull { it.id == original.id && it.agentId == original.agentId }
        val rule = normalizedDelivery(original.polarity, condition, channel)
        val cleaned = text.trim()
        check(cleaned.length in 1..MAX_TEXT_CHARS)
        checkNotNull(current)
        val updated = current.copy(text = cleaned, deliveryCondition = rule.first, deliveryChannel = rule.second)
        check(current == original || current == updated)
        list.map { if (it.id == original.id) updated else it }
    }

    private fun normalizedDelivery(
        polarity: DirectivePolarity,
        condition: String,
        channel: ProactiveDeliveryChannel?,
    ): Pair<String, ProactiveDeliveryChannel?> {
        val phrase = condition.trim()
        check(phrase.length <= MAX_CONDITION_CHARS)
        check(phrase.isEmpty() || polarity == DirectivePolarity.SHOULD)
        return phrase to channel.takeIf { phrase.isNotEmpty() }
    }

    suspend fun setEnabled(id: String, enabled: Boolean): Result<Unit> = mutate { list ->
        list.map { if (it.id == id) it.copy(enabled = enabled) else it }
    }

    suspend fun remove(id: String): Result<Unit> = mutate { list -> list.filterNot { it.id == id } }

    /**
     * 在同极性内上下移动。越界时**原样返回并成功**：
     * 界面上首行点"上移"不该弹错误，只是不动。
     */
    suspend fun move(id: String, delta: Int): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (ProcessWriteGate.restoring) return@withLock Result.Error("Restore in progress")
            val list = try {
                readFromDisk()
            } catch (error: Exception) {
                Logger.w("AgentDirectives", "约定读取失败，已取消移动", error)
                return@withLock Result.Error("无法读取约定")
            }
            val target = list.firstOrNull { it.id == id }
                ?: return@withLock Result.Error("约定不存在")
            val same = list.filter { it.agentId == target.agentId && it.polarity == target.polarity }
                .sortedBy { it.position }
            val index = same.indexOfFirst { it.id == id }
            val swapWith = index + delta
            if (index < 0 || swapWith !in same.indices) {
                return@withLock Result.Success(Unit)
            }
            val reordered = same.toMutableList().apply { add(swapWith, removeAt(index)) }
            val positions = reordered.mapIndexed { i, item -> item.id to i }.toMap()
            val next = list.map { item -> item.copy(position = positions[item.id] ?: item.position) }
            val outcome = resultOf { writeToDisk(next) }
            if (outcome.isSuccess) _all.value = next
            outcome
        }
    }

    private suspend fun mutate(block: (List<AgentDirective>) -> List<AgentDirective>): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            resultOf<Unit> {
                check(!ProcessWriteGate.restoring)
                val current = readFromDisk()
                val next = block(current)
                if (next != current) writeToDisk(next)
                _all.value = next
            }
        }
    }

    private fun readForPrompt(): List<AgentDirective> = try {
        readFromDisk()
    } catch (error: Exception) {
        Logger.w("AgentDirectives", "约定读取失败，本轮不注入", error)
        emptyList()
    }

    private fun readSettingsFile(): AgentDirectiveFile {
        val state = if (file.exists()) json.decodeFromString(AgentDirectiveFile.serializer(), file.readText())
        else AgentDirectiveFile(emptyList())
        _delivery.value = state.delivery
        return state
    }

    internal suspend fun <T> withDelivery(
        agentId: String,
        block: suspend (ProactiveDeliverySettings, List<AgentDirective>) -> T,
    ): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val state = readSettingsFile()
            block(state.delivery.forAssistant(agentId), state.directives.filter { it.agentId == agentId })
        }
    }

    suspend fun updateDelivery(transform: (ProactiveDeliverySettings) -> ProactiveDeliverySettings): Result<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                resultOf {
                    check(!ProcessWriteGate.restoring)
                    val current = readSettingsFile()
                    val next = transform(current.delivery)
                    if (next != current.delivery) writeToDisk(current.directives, next)
                    _delivery.value = next
                }
            }
        }

    private fun readFromDisk(): List<AgentDirective> = readSettingsFile().directives

    private fun writeToDisk(directives: List<AgentDirective>, delivery: ProactiveDeliverySettings = _delivery.value) {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        try {
            tmp.outputStream().use { output ->
                output.write(json.encodeToString(AgentDirectiveFile.serializer(), AgentDirectiveFile(directives, delivery)).encodeToByteArray())
                output.fd.sync()
            }
            // 同目录原子替换，失败时保留原文件。
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (tmp.exists() && !tmp.delete()) Logger.w("AgentDirectives", "无法清理临时文件")
        }
    }

    private fun nextPosition(list: List<AgentDirective>, polarity: DirectivePolarity): Int =
        list.filter { it.polarity == polarity }.maxOfOrNull { it.position }?.plus(1) ?: 0

    companion object {
        const val FILE_NAME = "agent_directives.json"

        /** 单条与总量的上限。超量的条目由装配层挑出来并让界面说清"哪几条没生效"。 */
        const val MAX_TEXT_CHARS = 200
        const val MAX_CONDITION_CHARS = 100
        const val MAX_TOTAL_CHARS = 600

        @Volatile
        private var shared: AgentDirectiveStore? = null

        fun of(context: Context): AgentDirectiveStore {
            shared?.let { return it }
            return synchronized(this) {
                shared ?: AgentDirectiveStore(context).also { shared = it }
            }
        }

        /** 仅测试用：隔离单例，避免用例互相污染。 */
        internal fun resetForTests() {
            synchronized(this) { shared = null }
        }
    }
}
