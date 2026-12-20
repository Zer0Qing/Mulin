package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.chat.ChatIntentRules

/** Match the entire direct utterance. Never strip commands, mentions, quotes or another clause. */
internal enum class TaskInquiry {
    PROGRESS, CONTINUE;

    companion object {
        fun parse(text: String): TaskInquiry? {
            if (text.length > 72 || text.isBlank()) return null
            if (ChatIntentRules.isContinueCommand(text)) return CONTINUE
            return PROGRESS.takeIf { ChatIntentRules.isTaskProgressQuestion(text) }
        }
    }
}
