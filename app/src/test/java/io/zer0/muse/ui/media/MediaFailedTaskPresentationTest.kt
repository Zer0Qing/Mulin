package io.zer0.muse.ui.media

import io.zer0.muse.R
import io.zer0.muse.data.media.MediaTaskRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MediaFailedTaskPresentationTest {
    @Test
    fun availableRecoveryUsesTheExistingActionsForEachKindOfFailure() {
        val expected = mapOf(
            MediaTaskRecovery.RETRY to R.string.media_studio_task_retry,
            MediaTaskRecovery.QUERY_VIDEO to R.string.media_studio_task_query_video,
            MediaTaskRecovery.DOWNLOAD_VIDEO to R.string.media_studio_task_download_video,
            MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH to R.string.media_studio_task_download_video,
            MediaTaskRecovery.DOWNLOAD_IMAGES to R.string.media_studio_task_download_video,
            MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE to null,
            MediaTaskRecovery.SUBMISSION_UNCERTAIN to null,
            MediaTaskRecovery.REFERENCES_REQUIRED to null,
        )
        assertEquals(MediaTaskRecovery.entries.toSet(), expected.keys)
        for ((recovery, action) in expected) {
            val present = mediaFailedTaskPresentation(recovery, stopped = false, mayRetry = true)
            val blocked = mediaFailedTaskPresentation(recovery, stopped = false, mayRetry = false)
            assertEquals(recovery.name, action, present.recoveryActionRes)
            assertEquals(recovery == MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH, present.canRefreshLink)
            assertNull(blocked.recoveryActionRes)
            assertFalse(blocked.canRefreshLink)
        }
    }

    @Test
    fun knownRecoveryGuidanceAndStoppedStatusRemainVisibleWithoutExceptionText() {
        val expected = mapOf(
            MediaTaskRecovery.SUBMISSION_UNCERTAIN to R.string.media_studio_submission_unknown,
            MediaTaskRecovery.REFERENCES_REQUIRED to R.string.media_studio_references_required,
            MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE to R.string.media_studio_image_download_unavailable,
            MediaTaskRecovery.QUERY_VIDEO to R.string.media_studio_task_result_unconfirmed,
            MediaTaskRecovery.DOWNLOAD_VIDEO to R.string.media_video_waiting_for_download,
            MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH to R.string.media_video_waiting_for_download,
            MediaTaskRecovery.DOWNLOAD_IMAGES to R.string.media_studio_task_image_download_incomplete,
        )
        expected.forEach { (recovery, summary) ->
            assertEquals(summary, mediaFailedTaskPresentation(recovery, stopped = false, mayRetry = true).summaryRes)
        }
        assertEquals(R.string.media_studio_task_stopped, mediaFailedTaskPresentation(MediaTaskRecovery.RETRY, true, true).summaryRes)
        assertEquals(R.string.media_studio_task_generation_failed, mediaFailedTaskPresentation(MediaTaskRecovery.RETRY, false, true).summaryRes)
        assertEquals(
            R.string.media_studio_submission_unknown,
            mediaFailedTaskPresentation(MediaTaskRecovery.SUBMISSION_UNCERTAIN, stopped = true, mayRetry = true).summaryRes,
        )
    }

    @Test
    fun diagnosticExtractsOnlyAnHttpFailureCodeFromLegacyErrors() {
        assertEquals(429, mediaFailureHttpStatus("Generation failed: HTTP 429: private provider response"))
        assertEquals(503, mediaFailureHttpStatus("http 503"))
        assertNull(mediaFailureHttpStatus("Provider did not return an image"))
        assertNull(mediaFailureHttpStatus("HTTP 200 followed by a malformed payload"))
        assertNull(mediaFailureHttpStatus("HTTP 4290"))
        assertNull(mediaFailureHttpStatus(null))
    }
}
