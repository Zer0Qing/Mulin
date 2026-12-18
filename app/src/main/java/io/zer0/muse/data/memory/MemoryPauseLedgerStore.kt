package io.zer0.muse.data.memory

import io.zer0.common.AppJson
import io.zer0.common.Logger

/** 与记忆开关保存在同一次设置事务中，旧版本缺少区间时沿用最近的停用时间。 */
internal object MemoryPauseLedgerStore {
    fun decode(raw: String?, enabled: Boolean, changedAt: Long): MemoryPauseLedger {
        val ledger = if (raw == null) MemoryPauseLedger() else try {
            AppJson.decodeFromString(MemoryPauseLedger.serializer(), raw)
        } catch (error: IllegalArgumentException) {
            Logger.w("MemoryPauseLedger", "暂停时间记录不可读，停止历史回填", error)
            return MemoryPauseLedger().pause(MemoryPauseScope.Global, 0L)
        }
        return if (enabled) ledger else ledger.pause(MemoryPauseScope.Global, changedAt.coerceAtLeast(0L))
    }

    fun encode(ledger: MemoryPauseLedger): String = AppJson.encodeToString(MemoryPauseLedger.serializer(), ledger)
}

/** 按暂停区间过滤将要进入记忆管线的消息：来源时间落在暂停窗口内的消息被丢弃，不会在次日整理时补回。 */
internal fun <T> filterMessagesOutsidePause(
    items: List<T>,
    ledger: MemoryPauseLedger,
    scopes: Set<MemoryPauseScope>,
    timestampOf: (T) -> Long,
): List<T> = items.filter { item ->
    ledger.evaluateRecording(timestampOf(item), scopes, legacyHistoryKnown = true).allowed
}

