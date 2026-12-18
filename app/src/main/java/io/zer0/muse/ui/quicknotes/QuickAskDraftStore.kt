package io.zer0.muse.ui.quicknotes

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.diagnostic.QuickAskDraftState
import io.zer0.muse.diagnostic.QuickEntryLaunchContract
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** 一条可恢复的快速提问旧稿。 */
@Serializable
internal data class QuickAskDraftRecord(
    val id: String,
    val text: String,
    val savedAtMs: Long,
    val targetSessionId: String? = null,
)

/** 打开快捷输入时应呈现的状态：期限内续写，过期后空框但旧稿可找回。 */
internal data class QuickAskDraftOpening(
    val inputText: String,
    val recoverable: List<QuickAskDraftRecord>,
    val targetSessionId: String? = null,
)

/**
 * 快捷输入的旧稿存储。
 *
 * 只保存用户主动写下的草稿文本，不保存锁屏正文展示；超时后不再自动填入输入框，
 * 但仍保留在可恢复列表里，由用户显式找回或删除。
 */
internal class QuickAskDraftStore(context: Context, private val ttlMs: Long = DEFAULT_TTL_MS) {
    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun save(text: String, savedAtMs: Long, targetSessionId: String? = null): Boolean {
        if (text.isBlank()) return false
        val record = QuickAskDraftRecord(
            id = "draft-$savedAtMs-${text.hashCode()}",
            text = text,
            savedAtMs = savedAtMs,
            targetSessionId = targetSessionId,
        )
        val next = (load().filterNot { it.id == record.id } + record).takeLast(MAX_DRAFTS)
        return write(next)
    }

    fun load(): List<QuickAskDraftRecord> {
        val raw = preferences.getString(KEY_DRAFTS, null) ?: return emptyList()
        return resultOf { AppJson.decodeFromString(ListSerializer(QuickAskDraftRecord.serializer()), raw) }
            .onError { _, error -> Logger.w(TAG, "快捷输入旧稿解析失败", error) }
            .getOrNull()
            .orEmpty()
    }

    fun remove(id: String): Boolean = write(load().filterNot { it.id == id })

    /** 提交成功后只清掉内容相同的旧稿，保留其他可找回的草稿。 */
    fun clearSubmitted(text: String): Boolean = write(load().filterNot { it.text == text })

    fun clear() = write(emptyList())

    /** 按当前时间与锁屏状态决定打开时显示什么；锁屏时绝不返回正文。 */
    fun opening(nowMs: Long, locked: Boolean): QuickAskDraftOpening {
        val drafts = load().sortedByDescending { it.savedAtMs }
        if (locked) return QuickAskDraftOpening(inputText = "", recoverable = emptyList())
        val latest = drafts.firstOrNull() ?: return QuickAskDraftOpening("", emptyList())
        val state = QuickEntryLaunchContract.resolveQuickAskDraft(
            draftText = latest.text,
            draftSavedAtMs = latest.savedAtMs,
            nowMs = nowMs,
            draftTtlMs = ttlMs,
            targetSessionId = latest.targetSessionId,
            sessionIsGenerating = false,
        )
        return when (state) {
            is QuickAskDraftState.ActiveRestorable -> QuickAskDraftOpening(state.text, drafts.drop(1), latest.targetSessionId)
            is QuickAskDraftState.ExpiredRecoverable,
            is QuickAskDraftState.HeldWhileGenerating,
            -> QuickAskDraftOpening("", drafts, latest.targetSessionId)
            QuickAskDraftState.Empty -> QuickAskDraftOpening("", emptyList())
        }
    }

    private fun write(records: List<QuickAskDraftRecord>): Boolean =
        preferences.edit().putString(KEY_DRAFTS, AppJson.encodeToString(ListSerializer(QuickAskDraftRecord.serializer()), records)).commit()

    internal companion object {
        const val DEFAULT_TTL_MS = 30L * 60L * 1000L
        private const val PREFERENCES = "muse_quick_ask_drafts"
        private const val KEY_DRAFTS = "drafts"
        private const val MAX_DRAFTS = 10
        private const val TAG = "QuickAskDraftStore"
    }
}
