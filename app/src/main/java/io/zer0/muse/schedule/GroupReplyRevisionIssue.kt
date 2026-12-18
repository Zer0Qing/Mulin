package io.zer0.muse.schedule

import androidx.annotation.StringRes
import io.zer0.muse.R

internal enum class GroupReplyRevisionIssue(@StringRes val messageRes: Int) {
    BUSY(R.string.groupchat_meeting_busy),
    RESTORING(R.string.groupchat_meeting_restoring),
    SOURCE_CHANGED(R.string.groupchat_revision_source_changed),
    MODEL_UNAVAILABLE(R.string.groupchat_model_binding_unavailable),
    FAILED(R.string.groupchat_revision_failed),
}
