package io.zer0.memory.runtime

/**
 * 记忆暂停闸：按消息/摘要时间戳与作用域判断是否允许进入记忆管线。
 *
 * 未注入（null）时保持旧行为（全部放行）；实现方由宿主提供，按持久化的暂停区间判定。
 */
fun interface MemoryRecordingGate {
    suspend fun allows(timestampMs: Long, assistantId: String, spaceId: String): Boolean

    companion object {
        /** 不参与暂停判定（默认实现/测试替身用）。 */
        val ALLOW_ALL: MemoryRecordingGate = MemoryRecordingGate { _, _, _ -> true }
    }
}

/** 过滤掉落在暂停区间内、不允许进入摘要/回填管线的条目。 */
suspend fun <T> filterRecordableItems(
    items: List<T>,
    assistantId: String,
    spaceId: String,
    gate: MemoryRecordingGate?,
    timestampOf: (T) -> Long,
): List<T> {
    if (gate == null) return items
    return items.filter { gate.allows(timestampOf(it), assistantId, spaceId) }
}
