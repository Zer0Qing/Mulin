package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.session.ReplyTextKind
import io.zer0.muse.data.session.classifyReplyText
import io.zer0.muse.data.session.explicitlyAllowsNoText

/**
 * Checks the final native body after tool completion. The caller owns delivery and retry eligibility.
 * Pass the user-facing text channel as `rawText`.
 */
internal object VisibleReplyPolicy {
    fun hasText(rawText: String): Boolean = classifyReplyText(replyBodyForClassification(rawText)) != ReplyTextKind.EMPTY

    // A reaction is supplemental, whether it arrived as a tool result or in the body.
    // Keep the signal explicit at the call site so an executed reaction is never passed as a payload.
    @Suppress("UNUSED_PARAMETER")
    fun needsAnswer(
        rawText: String,
        userText: String,
        hasReaction: Boolean = false,
        hasVisiblePayload: Boolean = false,
        allowsSilence: Boolean = false,
    ): Boolean {
        if (hasVisiblePayload || allowsSilence) return false
        val body = replyBodyForClassification(rawText)
        if (classifyReplyText(body) == ReplyTextKind.BODY) return false
        return !explicitlyAllowsNoText(userText)
    }
}
