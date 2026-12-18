package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.ai.core.ChatImageInputObserver
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast

internal fun chatImageFeedback(
    context: Context?,
    userInputHasOtherContent: Boolean? = null,
    isVisible: () -> Boolean = { true },
): ChatImageInputObserver {
    var shown = false
    return ChatImageInputObserver(
        onOmitted = {
            if (!shown && context != null && isVisible()) {
                shown = true
                MuseToast.show(context.getString(R.string.chat_images_omitted))
            }
        },
        unavailableMessage = {
            context?.getString(R.string.chat_images_unavailable) ?: "No attached image could be sent to this model."
        },
        userInputHasOtherContent = userInputHasOtherContent,
    )
}
