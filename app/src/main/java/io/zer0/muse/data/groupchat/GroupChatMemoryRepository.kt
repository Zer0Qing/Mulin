package io.zer0.muse.data.groupchat

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.memory.dream.MemoryMaintenanceLock
import io.zer0.memory.space.MemorySpaceDao
import io.zer0.memory.space.MemorySpaceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * v2.x: 群聊记忆仓库 — 封装 [GroupChatMemoryDao],暴露 suspend 方法。
 *
 * 职责:
 *  - 写入群聊记忆([saveSummary])——由 GroupChatScheduler 在 agent 完成回复后调用,
 *    把本轮群聊对话摘要写入独立 fact store,**不**写入助手主记忆系统。
 *  - 读取群聊记忆([getByAssistantAndChat])——由 SystemPromptAssembler 按"当前群聊"注入到
 *    system prompt,用 `<group_chat_memory>` 标签与主记忆 `<long_term_memory>` 区分。
 *  - 清理([cleanupOlderThan])——定期清理过期/陈旧记忆。
 *
 * 与主记忆系统([io.zer0.memory] 模块)的关系:
 *  - 完全独立:不共享表、不共享 LLM 调用、不共享编译管道
 *  - 仅通过 SystemPromptAssembler 在 prompt 层面"叠加",不互相写入
 *
 * 所有 DB 操作包裹在 [Dispatchers.IO] 中,通过 [resultOf] 容错。
 */
class GroupChatMemoryRepository(
    private val dao: GroupChatMemoryDao,
    private val spaces: MemorySpaceDao? = null,
) {

    private val TAG = "GroupChatMemRepo"

    private companion object {
        const val DEDUP_WINDOW_MS = 30L * 60 * 1000
    }

    /**
     * 写入一条群聊记忆摘要。
     *
     * 同一群聊、助手和空间内，窗口内的相同摘要与到期时间复用现有记录。
     *
     * @param groupChatId 群聊 id
     * @param assistantId 助手 id
     * @param summary 摘要文本(LLM 生成或简单截取)
     * @param expiresAt 可选过期时间戳,null 表示永不过期
     * @param dedupWindowMs 去重窗口(毫秒),默认 30 分钟
     * @return 新写入的记忆实体(去重命中时返回既有实体)
     */
    suspend fun saveSummary(
        groupChatId: String,
        assistantId: String,
        summary: String,
        expiresAt: Long? = null,
        dedupWindowMs: Long = DEDUP_WINDOW_MS,
        spaceId: String = "default",
        isAuthorized: () -> Boolean = { true },
    ): GroupChatMemoryEntity {
        val generation = ProcessWriteGate.generation
        return withContext(Dispatchers.IO) {
            MemoryMaintenanceLock.mutex.withLock {
                // 空间合并与写回串行，避免重建孤立摘要或自动改投其他空间。
                check(spaceId == MemorySpaceEntity.DEFAULT_SPACE_ID || spaces == null || spaces.getById(spaceId) != null) {
                    "Group memory space no longer exists"
                }
                val memory = GroupChatMemoryEntity(
                    id = UUID.randomUUID().toString(),
                    groupChatId = groupChatId,
                    assistantId = assistantId,
                    summary = summary,
                    expiresAt = expiresAt,
                    spaceId = spaceId,
                )
                resultOf {
                    dao.saveDistinctSummary(memory, dedupWindowMs) {
                        check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation && isAuthorized()) {
                            "Group memory authorization changed"
                        }
                    }
                }.onError { _, error ->
                    Logger.w(TAG, "群聊记忆写入失败 (${error?.javaClass?.simpleName ?: "Unknown"})")
                }.getOrThrow()
            }
        }
    }

    /**
     * 取指定助手最近 N 条群聊记忆(按 createdAt 降序)。
     *
     * **A-09 修复后仅供兼容**:不限定群聊,会把该助手在**所有**群聊的摘要混回一起,
     * 是"跨群记忆串台"的读取根因之一。SystemPromptAssembler 的 prompt 注入一律改走
     * [getByAssistantAndChat](限定当前群聊),本方法不再用于注入。
     */
    suspend fun getByAssistant(assistantId: String, limit: Int = 10): List<GroupChatMemoryEntity> = withContext(Dispatchers.IO) {
        resultOf { dao.getByAssistant(assistantId, limit) }
            .onError { msg, t -> Logger.w(TAG, "读取群聊记忆失败: $msg", t) }
            .getOrNull() ?: emptyList()
    }

    /**
     * 取指定助手在**指定群聊**最近 N 条群聊记忆(按 createdAt 降序)。
     *
     * **A-09 修复**:带群聊隔离的注入读取,供 SystemPromptAssembler 只注入当前群聊的记忆。
     */
    suspend fun getByAssistantAndChat(
        assistantId: String,
        groupChatId: String,
        limit: Int = 10,
        spaceId: String = "default",
    ): List<GroupChatMemoryEntity> = withContext(Dispatchers.IO) {
        resultOf { dao.getByAssistantAndChat(assistantId, groupChatId, limit, spaceId) }
            .onError { msg, t -> Logger.w(TAG, "读取群聊记忆失败: $msg", t) }
            .getOrNull() ?: emptyList()
    }

    internal suspend fun arePromptRowsCurrent(
        assistantId: String,
        groupChatId: String,
        spaceId: String,
        included: List<GroupChatMemoryEntity>,
    ): Boolean = withContext(Dispatchers.IO) {
        // 只核对本次发送选中的记录，后续新增摘要不会改变既有快照。
        dao.getPromptRows(assistantId, groupChatId, spaceId, included.map { it.id }).toSet() == included.toSet()
    }

    /** 取指定群聊的全部记忆(供群聊详情页展示)。 */
    suspend fun getByGroupChat(groupChatId: String): List<GroupChatMemoryEntity> = withContext(Dispatchers.IO) {
        resultOf { dao.getByGroupChat(groupChatId) }
            .onError { msg, t -> Logger.w(TAG, "读取群聊记忆失败: $msg", t) }
            .getOrNull() ?: emptyList()
    }

    /**
     * 清理 [days] 天前的群聊记忆(默认 30 天)。
     * 供定期清理任务调用,避免记忆无限膨胀。
     */
    suspend fun cleanupOlderThan(days: Int = 30) = withContext(Dispatchers.IO) {
        val before = System.currentTimeMillis() - days * 86_400_000L
        resultOf { dao.deleteOlderThan(before) }
            .onError { msg, t -> Logger.w(TAG, "清理群聊记忆失败: $msg", t) }
    }

    /** 删除指定群聊的全部记忆(群聊删除时级联调用)。 */
    suspend fun deleteByGroupChat(groupChatId: String) = withContext(Dispatchers.IO) {
        resultOf { dao.deleteByGroupChat(groupChatId) }
            .onError { msg, t -> Logger.w(TAG, "删除群聊记忆失败: $msg", t) }
    }

    /** v1.0.72: 查询全部群聊记忆(记忆中心展示)。 */
    suspend fun getAll(): List<GroupChatMemoryEntity> = withContext(Dispatchers.IO) {
        resultOf { dao.getAll() }
            .onError { msg, t -> Logger.w(TAG, "读取全部群聊记忆失败: $msg", t) }
            .getOrThrow()
    }

    /** v1.0.72: 删除单条群聊记忆(记忆中心单条删除)。 */
    suspend fun deleteById(id: String) = withContext(Dispatchers.IO) {
        resultOf { dao.deleteById(id) }
            .onError { msg, t -> Logger.w(TAG, "删除单条群聊记忆失败: $msg", t) }
    }

    /** v1.0.72: 清空全部群聊记忆(记忆中心一键清空)。 */
    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        resultOf { dao.deleteAll() }
            .onError { msg, t -> Logger.w(TAG, "清空全部群聊记忆失败: $msg", t) }
    }
}
