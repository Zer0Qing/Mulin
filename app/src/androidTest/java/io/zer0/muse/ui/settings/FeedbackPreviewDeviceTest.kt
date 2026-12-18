package io.zer0.muse.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.feedback.AndroidFeedbackAttachmentStore
import io.zer0.muse.feedback.FeedbackAttachment
import io.zer0.muse.feedback.FeedbackAttachmentKind
import io.zer0.muse.feedback.feedbackLogPreviewChunks
import io.zer0.muse.feedback.feedbackSha256
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FeedbackPreviewDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun almostOneMiBLogCanReachItsLastLineAndCloseOrRemove() {
        val activity = compose.activity
        val line = "2026-12-15T00:00:00Z WARN [other] error=unknown stack=no\n"
        val endMarker = "END-OF-FIXTURE"
        val text = line.repeat((1_048_576 - endMarker.length) / line.length) + endMarker
        val bytes = text.encodeToByteArray()
        val id = UUID.randomUUID().toString()
        val storageName = "$id.txt"
        val directory = File(activity.filesDir, "feedback_attachments").apply { mkdirs() }
        val local = File(directory, storageName).apply { writeBytes(bytes) }
        val attachment = FeedbackAttachment(
            id, FeedbackAttachmentKind.DEBUG_LOG, "debug-log.txt", "text/plain",
            bytes.size.toLong(), feedbackSha256(bytes), storageName,
        )
        val open = mutableStateOf(true)
        var removed = false
        try {
            compose.setContent {
                MuseTheme {
                    if (open.value) {
                        FeedbackPreview(
                            file = attachment,
                            store = AndroidFeedbackAttachmentStore(activity),
                            onClose = { open.value = false },
                            onRemove = { removed = true; open.value = false },
                        )
                    }
                }
            }
            val scroller = "feedback-log-preview"
            compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithTag(scroller).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(scroller).performScrollToIndex(feedbackLogPreviewChunks(text).size)
            compose.onNodeWithText(endMarker, substring = true).assertExists()
            compose.onNodeWithText(activity.getString(R.string.feedback_close)).performClick()
            compose.onNodeWithTag(scroller).assertDoesNotExist()
            compose.runOnIdle { open.value = true }
            compose.onNodeWithText(activity.getString(R.string.feedback_remove)).performClick()
            compose.runOnIdle { assertTrue(removed) }
        } finally {
            local.delete()
        }
    }
}
