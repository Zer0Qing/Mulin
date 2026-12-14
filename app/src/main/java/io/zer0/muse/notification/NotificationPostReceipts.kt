package io.zer0.muse.notification

import android.content.Context
import io.zer0.common.Logger
import java.util.UUID

/** 业务账本写回前若进程中断，已被划走的通知也能按原轮次去重。只保留有限条目摘要。 */
internal object NotificationPostReceipts {
    private const val LIMIT = 128
    private const val TAG = "NotificationReceipts"

    @Synchronized
    fun post(context: Context, occurrence: String, submit: () -> Boolean): Boolean {
        val key = UUID.nameUUIDFromBytes(occurrence.toByteArray(Charsets.UTF_8)).toString()
        val prefs = runCatching { context.getSharedPreferences("notification_post_receipts", Context.MODE_PRIVATE) }
            .onFailure { Logger.w(TAG, "通知回执不可用，保留原投递路径", it) }.getOrNull() ?: return submit()
        val previous = runCatching { prefs.getString("recent", "").orEmpty().split(',').filter(String::isNotBlank) }
            .onFailure { Logger.w(TAG, "通知回执读取失败，保留原投递路径", it) }.getOrDefault(emptyList())
        if (key in previous) return true
        if (!submit()) return false
        // 系统接受后立即写回。回执不可写时仍让主账本结束本轮，避免主动制造重试。
        runCatching {
            val recent = (previous + key).takeLast(LIMIT).joinToString(",")
            check(prefs.edit().putString("recent", recent).commit())
        }.onFailure { Logger.w(TAG, "通知回执写入失败", it) }
        return true
    }
}
