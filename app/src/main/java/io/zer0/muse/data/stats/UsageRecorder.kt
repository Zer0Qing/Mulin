package io.zer0.muse.data.stats

import io.zer0.common.Logger

/**
 * 用量流水写入器。
 *
 * 单一入口，保证每次模型请求的记录口径一致；调用方无需关心去重与异常。
 * 写入失败只记日志、不向上抛——统计是旁路能力，绝不能因为它中断对话。
 */
class UsageRecorder(private val dao: UsageRecordDao) {

    /** 最近已记账的 (requestId, attemptIndex)，有界防止长期运行无限增长。 */
    private val recentAttempts = HashSet<String>()
    private val recentOrder = ArrayDeque<String>()

    /**
     * 记录一次请求。
     *
     * @param source 来源，见 [UsageSource]
     * @param attemptIndex 1 = 首次尝试；>1 表示同一请求的重试
     * @param interrupted 流式响应中断（未收到结束标记）
     * @param freeCall 免费调用（零计费），与本地模型、未知价格分列
     * @param promptTokens 输入 token
     * @param completionTokens 输出 token（已含 reasoning，避免重复计）
     * @param reasoningTokens 推理 token（仅展示）
     * @param cachedTokens 缓存**读取** token（仅展示）
     * @param cacheWriteTokens 缓存**写入** token（仅展示;与读取分列，两者单价不同）
     * @param firstTokenMs 首字延迟；0 表示未记录（非流式）
     * @param durationMs 总耗时；0 表示未记录
     * @param requestId 同一逻辑请求的标识；与 [attemptIndex] 一起用于重放防重，留空保持旧行为
     */
    suspend fun record(
        source: String,
        modelId: String = "",
        providerId: String = "",
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        reasoningTokens: Int = 0,
        cachedTokens: Int = 0,
        cacheWriteTokens: Int = 0,
        firstTokenMs: Long = 0,
        durationMs: Long = 0,
        attemptIndex: Int = 1,
        interrupted: Boolean = false,
        freeCall: Boolean = false,
        requestId: String? = null,
    ) {
        // 全零记录没有统计价值，只会在表里堆垃圾（如本地工具轮、缓存命中回放）。
        if (promptTokens == 0 && completionTokens == 0) return
        // 重试 / 流式中断 / 免费调用编码进 source 字段，不改表结构，聚合仍按基础名识别。
        val taggedSource = io.zer0.muse.data.memory.encodeUsageSourceTag(
            base = source,
            attemptIndex = attemptIndex,
            interrupted = interrupted,
            freeCall = freeCall,
        )
        // 同一次尝试的回调重放/恢复重播只记一次；写入失败时释放占位，允许后续重试补记。
        if (!claimAttempt(requestId, attemptIndex)) return
        val inserted = runCatching {
            dao.insert(
                UsageRecordEntity(
                    createdAt = System.currentTimeMillis(),
                    source = taggedSource,
                    modelId = modelId,
                    providerId = providerId,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    reasoningTokens = reasoningTokens,
                    cachedTokens = cachedTokens,
                    cacheWriteTokens = cacheWriteTokens,
                    firstTokenMs = firstTokenMs.coerceAtLeast(0),
                    durationMs = durationMs.coerceAtLeast(0),
                ),
            )
        }
        inserted.onFailure {
            releaseAttempt(requestId, attemptIndex)
            Logger.w("UsageRecorder", "写入用量记录失败(source=$taggedSource): ${it.message}")
        }
    }

    /** 记录过就返回 false；无 requestId 的旧调用不做去重。 */
    @Synchronized
    private fun claimAttempt(requestId: String?, attemptIndex: Int): Boolean {
        val key = attemptKey(requestId, attemptIndex) ?: return true
        if (!recentAttempts.add(key)) return false
        recentOrder.addLast(key)
        while (recentOrder.size > MAX_TRACKED_ATTEMPTS) {
            recentAttempts.remove(recentOrder.removeFirst())
        }
        return true
    }

    @Synchronized
    private fun releaseAttempt(requestId: String?, attemptIndex: Int) {
        val key = attemptKey(requestId, attemptIndex) ?: return
        recentAttempts.remove(key)
    }

    private fun attemptKey(requestId: String?, attemptIndex: Int): String? =
        requestId?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it#${attemptIndex.coerceAtLeast(1)}" }

    /**
     * 清理过期记录。
     *
     * 用量表只增不减，长期使用会持续增长；保留 [retentionDays] 天足够看趋势。
     */
    suspend fun pruneOlderThan(retentionDays: Int = 180) {
        if (retentionDays <= 0) return
        val cutoff = System.currentTimeMillis() - retentionDays * 24L * 60 * 60 * 1000
        runCatching { dao.deleteBefore(cutoff) }
            .onFailure { Logger.w("UsageRecorder", "清理用量记录失败: ${it.message}") }
    }

    private companion object {
        const val MAX_TRACKED_ATTEMPTS = 512
    }
}
