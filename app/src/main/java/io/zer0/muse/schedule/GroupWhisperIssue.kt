package io.zer0.muse.schedule

import androidx.annotation.StringRes
import io.zer0.muse.R

internal enum class GroupWhisperIssue(@StringRes val messageRes: Int) {
    BUSY(R.string.groupchat_meeting_busy),
    RESTORING(R.string.groupchat_meeting_restoring),
    RECIPIENT_UNAVAILABLE(R.string.groupchat_whisper_recipient_unavailable),
    SEND_FAILED(R.string.groupchat_send_failed),
    REPLY_FAILED(R.string.groupchat_whisper_reply_failed),
}
