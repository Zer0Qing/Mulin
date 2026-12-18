package io.zer0.muse.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class ApprovalNotificationPublisherTest {

    @Test
    fun `duplicate reports replace one redacted notification`() = runTest {
        val fixture = fixture(ApprovalNotificationState.Pending(expiresAtEpochMs = 5_000L, receipt = receipt()))
        assertEquals(ApprovalNotificationPostOutcome.POSTED, fixture.publisher.publish(fixture.identity))
        assertEquals(ApprovalNotificationPostOutcome.POSTED, fixture.publisher.publish(fixture.identity))

        val entries = fixture.platform.activeNotifications
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(ApprovalNotificationTarget(fixture.identity).requestKey, entry.tag)
        val notice = entry.notification
        assertEquals(Notification.VISIBILITY_SECRET, notice.visibility)
        assertEquals(Notification.FLAG_ONLY_ALERT_ONCE, notice.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        assertEquals(Notification.FLAG_LOCAL_ONLY, notice.flags and Notification.FLAG_LOCAL_ONLY)
        assertNull(notice.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(notice.actions.isNullOrEmpty())

        val publicVersion = checkNotNull(notice.publicVersion)
        assertEquals(Notification.VISIBILITY_PUBLIC, publicVersion.visibility)
        assertNull(publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
        val visibleCopy = listOf(
            notice.extras.getString(Notification.EXTRA_TITLE).orEmpty(),
            publicVersion.extras.getString(Notification.EXTRA_TITLE).orEmpty(),
        ).joinToString(" ")
        assertFalse(visibleCopy.contains(fixture.identity.sessionId))
        assertFalse(visibleCopy.contains(fixture.identity.approvalId))
        assertFalse(visibleCopy.contains(fixture.identity.taskId))
    }

    @Test
    fun `late reports after close cancel instead of reviving the notice`() = runTest {
        val fixture = fixture(ApprovalNotificationState.Pending(expiresAtEpochMs = 5_000L, receipt = receipt()))
        assertEquals(ApprovalNotificationPostOutcome.POSTED, fixture.publisher.publish(fixture.identity))

        fixture.state.value = ApprovalNotificationState.Closed(ApprovalClosedStatus.APPROVED, receipt())
        assertEquals(
            ApprovalNotificationPostOutcome.NOT_ACTIONABLE,
            fixture.publisher.publish(fixture.identity),
        )
        assertTrue(fixture.platform.activeNotifications.isEmpty())
    }

    @Test
    fun `past deadline is never posted`() = runTest {
        val fixture = fixture(
            ApprovalNotificationState.Pending(expiresAtEpochMs = 999L, receipt = receipt()),
            now = 1_000L,
        )
        assertEquals(
            ApprovalNotificationPostOutcome.NOT_ACTIONABLE,
            fixture.publisher.publish(fixture.identity),
        )
        assertTrue(fixture.platform.activeNotifications.isEmpty())
    }

    @Test
    fun `different scopes coexist and replacement removes the legacy tag`() = runTest {
        val fixture = fixture(ApprovalNotificationState.Pending(expiresAtEpochMs = 5_000L, receipt = receipt()))
        val legacy = MuseNotificationTarget.ToolApproval(fixture.identity.sessionId, fixture.identity.approvalId)
        assertTrue(fixture.notifications.notifyChatPendingApproval(legacy))

        val otherTask = fixture.identity.copy(taskId = "task-b")
        assertEquals(ApprovalNotificationPostOutcome.POSTED, fixture.publisher.publish(fixture.identity))
        assertEquals(ApprovalNotificationPostOutcome.POSTED, fixture.publisher.publish(otherTask))

        assertEquals(
            setOf(
                ApprovalNotificationTarget(fixture.identity).requestKey,
                ApprovalNotificationTarget(otherTask).requestKey,
            ),
            fixture.platform.activeNotifications.mapNotNull { it.tag }.toSet(),
        )
    }

    private fun receipt() = ApprovalReceiptLocation.AgentTask("session-a", "task-a")

    private fun fixture(
        initialState: ApprovalNotificationState,
        now: Long = 1_000L,
    ): Fixture {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val platform = context.getSystemService(NotificationManager::class.java)
        platform.cancelAll()
        val notifications = MuseNotificationManager(context)
        notifications.ensureChannels()
        val state = MutableState(initialState)
        return Fixture(
            identity = ApprovalNotificationIdentity(
                assistantId = "assistant-a",
                sessionId = "session-a",
                approvalId = "approval-a",
                taskId = "task-a",
                actionId = "call-a",
            ),
            state = state,
            platform = platform,
            notifications = notifications,
            publisher = ApprovalNotificationPublisher(
                context = context,
                notifications = notifications,
                states = ApprovalNotificationStateSource { state.value },
                now = { now },
            ),
        )
    }

    private class MutableState(var value: ApprovalNotificationState)

    private class Fixture(
        val identity: ApprovalNotificationIdentity,
        val state: MutableState,
        val platform: NotificationManager,
        val notifications: MuseNotificationManager,
        val publisher: ApprovalNotificationPublisher,
    )
}
