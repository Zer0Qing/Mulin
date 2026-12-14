package io.zer0.muse.ui.media

import io.zer0.muse.R
import io.zer0.muse.data.media.MediaTaskRecovery

internal data class MediaFailedTaskPresentation(
    val summaryRes: Int,
    val recoveryActionRes: Int?,
    val canRefreshLink: Boolean,
)

internal fun mediaFailedTaskPresentation(
    recovery: MediaTaskRecovery,
    stopped: Boolean,
    mayRetry: Boolean,
): MediaFailedTaskPresentation {
    val summary = when (recovery) {
        MediaTaskRecovery.SUBMISSION_UNCERTAIN -> R.string.media_studio_submission_unknown
        MediaTaskRecovery.REFERENCES_REQUIRED -> R.string.media_studio_references_required
        MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE -> R.string.media_studio_image_download_unavailable
        MediaTaskRecovery.DOWNLOAD_VIDEO, MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH ->
            if (stopped) R.string.media_studio_task_stopped else R.string.media_video_waiting_for_download
        MediaTaskRecovery.DOWNLOAD_IMAGES ->
            if (stopped) R.string.media_studio_task_stopped else R.string.media_studio_task_image_download_incomplete
        MediaTaskRecovery.QUERY_VIDEO ->
            if (stopped) R.string.media_studio_task_stopped else R.string.media_studio_task_result_unconfirmed
        MediaTaskRecovery.RETRY ->
            if (stopped) R.string.media_studio_task_stopped else R.string.media_studio_task_generation_failed
    }
    val action = when (recovery) {
        MediaTaskRecovery.RETRY -> R.string.media_studio_task_retry
        MediaTaskRecovery.QUERY_VIDEO -> R.string.media_studio_task_query_video
        MediaTaskRecovery.DOWNLOAD_VIDEO, MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH, MediaTaskRecovery.DOWNLOAD_IMAGES ->
            R.string.media_studio_task_download_video
        MediaTaskRecovery.SUBMISSION_UNCERTAIN, MediaTaskRecovery.REFERENCES_REQUIRED, MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE -> null
    }
    return MediaFailedTaskPresentation(
        summaryRes = summary,
        recoveryActionRes = action.takeIf { mayRetry },
        canRefreshLink = mayRetry && recovery == MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH,
    )
}

private val mediaFailureHttpStatusPattern = Regex("""\bHTTP\s+([45]\d{2})\b""", RegexOption.IGNORE_CASE)

internal fun mediaFailureHttpStatus(message: String?): Int? =
    message?.let { mediaFailureHttpStatusPattern.find(it)?.groupValues?.get(1)?.toInt() }
