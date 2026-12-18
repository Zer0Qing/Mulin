package io.zer0.muse.ui.channel

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.channel.CHANNEL_REPLY_DELIVERY_UNKNOWN
import io.zer0.muse.channel.REPLY_WINDOW_EXPIRED_BY_QUEUE

internal fun channelFailureText(resources: Resources, code: String): String = resources.getString(
    when (code) {
        CHANNEL_REPLY_DELIVERY_UNKNOWN -> R.string.channel_reply_delivery_unknown
        REPLY_WINDOW_EXPIRED_BY_QUEUE, "context_token_unavailable", "rate_limit_deadline" -> R.string.channel_reply_source_unavailable
        "bot_owner_unavailable" -> R.string.channel_owner_unavailable
        "bot_model_unavailable" -> R.string.channel_bot_model_unavailable
        "legacy_reply_requires_review" -> R.string.channel_legacy_review_required
        else -> R.string.channel_reply_failed_detail
    },
)
