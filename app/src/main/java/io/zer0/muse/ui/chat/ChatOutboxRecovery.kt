package io.zer0.muse.ui.chat

import io.zer0.muse.data.session.MessageOutboxEntity

// A manual retry can only reclaim the original pending request, never the next queued question.
internal fun firstRecoverableSend(sessionId: String, rows: List<MessageOutboxEntity>, retry: ChatRetryTarget? = null): RestoredSend? =
    rows.firstNotNullOfOrNull { row ->
        if (row.sessionId != sessionId || (
                retry != null &&
                    (retry.sessionId != sessionId || retry.pendingSendId != row.id || retry.questionId.toString() != row.userMessageId)
                )
        ) {
            null
        } else {
            row.restoreSubmittedSend()
        }
    }
