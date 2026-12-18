package io.zer0.muse.notification

import android.net.Uri

internal data class BotLiveProgressNotificationTarget(
    val sessionId: String,
    val eventId: String,
) : MuseNotificationTarget {
    override val deepLink: Uri = MuseNotificationTarget.Session(sessionId).deepLink.buildUpon()
        .appendQueryParameter(EVENT_QUERY_PARAMETER, eventId)
        .build()
    override val requestKey: String = "bot-live-progress:$sessionId:$eventId"

    companion object {
        const val EVENT_QUERY_PARAMETER = "botLiveProgressEventId"
    }
}
