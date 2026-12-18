package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.ai.core.CallReceipt
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlin.uuid.Uuid

/** 一条尚未写进会话的通话回执。 */
@Serializable
internal data class PendingCallReceiptRecord(
    val sessionId: String,
    val assistantId: String,
    val restoreGeneration: Long,
    val receipt: CallReceipt,
    val savedAtMs: Long,
)

/**
 * 尚未落库的通话回执的落盘队列。
 *
 * 通话中断或进程在写入前退出时，已经展示给用户的时长、逐字稿与已确认任务先记在这里，
 * 重开应用后仍能找回同一张卡并重试写入。只保存回执本身，不保存任何原始录音。
 */
internal class PendingCallReceiptStore(context: Context) {
    private val preferences by lazy {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    }

    @Synchronized
    fun remember(origin: VoiceConversationOrigin, receipt: CallReceipt): Boolean {
        val record = PendingCallReceiptRecord(
            sessionId = origin.sessionId,
            assistantId = origin.assistantId,
            restoreGeneration = origin.restoreGeneration,
            receipt = receipt,
            savedAtMs = System.currentTimeMillis(),
        )
        val next = (load().filterNot { it.receipt.callId == receipt.callId } + record).takeLast(MAX_PENDING)
        return write(next)
    }

    @Synchronized
    fun remove(callId: Uuid): Boolean = write(load().filterNot { it.receipt.callId == callId })

    @Synchronized
    fun forgetSession(sessionId: String): Boolean = write(load().filterNot { it.sessionId == sessionId })

    fun load(): List<PendingCallReceiptRecord> {
        val raw = preferences.getString(KEY_PENDING, null) ?: return emptyList()
        return resultOf { AppJson.decodeFromString(ListSerializer(PendingCallReceiptRecord.serializer()), raw) }
            .onError { _, error -> Logger.w(TAG, "待写入通话回执解析失败", error) }
            .getOrNull()
            .orEmpty()
    }

    /**
     * 取出某个会话尚未落库的回执，并换成当前写入代次：
     * 上次进程的代次已经失效，继续用旧代次会被写入守卫一律拒绝。
     */
    fun loadFor(sessionId: String, generation: Long): List<PendingCallReceipt> =
        load().filter { it.sessionId == sessionId }.map { record ->
            PendingCallReceipt(
                VoiceConversationOrigin(record.sessionId, record.assistantId, generation),
                record.receipt,
            )
        }

    private fun write(records: List<PendingCallReceiptRecord>): Boolean = preferences.edit()
        .putString(KEY_PENDING, AppJson.encodeToString(ListSerializer(PendingCallReceiptRecord.serializer()), records))
        .commit()

    internal companion object {
        fun onDatabaseReplaced(context: Context) {
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().remove(KEY_PENDING).apply()
            val dir = java.io.File(context.filesDir, "selection-followup")
            dir.listFiles()?.filter { it.isFile && it.name.matches(Regex("followup-[0-9a-fA-F]{64}[.]txt")) }
                ?.forEach { if (!it.delete()) Logger.w(TAG, "Could not clear followup origin") }
        }

        private const val PREFERENCES = "muse_pending_call_receipts"
        private const val KEY_PENDING = "pending"
        private const val MAX_PENDING = 20
        private const val TAG = "PendingCallReceiptStore"
    }
}
