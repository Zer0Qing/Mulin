package io.zer0.muse.data.agentbot

import android.content.Context
import io.zer0.common.Logger

/**
 * 回信去向账本的本地持久化副本（仅自己的一份小文件，不读写全局设置）。
 *
 * 同一回信只响一次的记账必须在进程重开后仍成立；读写失败时退回内存记账，不阻塞投递。
 */
internal object BotReceiptChannelStore {
    private const val PREFS = "task_receipt_channels"
    private const val KEY = "claims"
    private const val LIMIT = 256
    private const val TAG = "BotReceiptChannels"

    fun load(context: Context): Set<String> {
        val prefs = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
            .onFailure { Logger.w(TAG, "回信去向账本不可用，仅用内存记账", it) }
            .getOrNull() ?: return emptySet()
        return runCatching {
            prefs.getString(KEY, "").orEmpty().split('\n').filter(String::isNotBlank).takeLast(LIMIT).toSet()
        }.onFailure { Logger.w(TAG, "回信去向账本读取失败", it) }.getOrDefault(emptySet())
    }

    fun save(context: Context, keys: Set<String>) {
        val prefs = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
            .onFailure { Logger.w(TAG, "回信去向账本不可写", it) }
            .getOrNull() ?: return
        runCatching {
            check(prefs.edit().putString(KEY, keys.toList().takeLast(LIMIT).joinToString("\n")).commit())
        }.onFailure { Logger.w(TAG, "回信去向账本写入失败", it) }
    }
}
