package io.zer0.muse.intent

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.assistant.AssistantCardImportBridge
import io.zer0.muse.notification.MuseNotificationTarget
import io.zer0.muse.proactive.proactiveDeliveryTarget
import io.zer0.muse.ui.channel.copyChannelValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HomeLaunchRequestTest {
    private val handler = ShareIntentHandler(ApplicationProvider.getApplicationContext())

    @Test
    fun startupPromptsStayOutOfTheWayAfterExternalDeliveryUntilANormalLaunch() {
        val requests = LaunchRequests()
        assertFalse(requests.deferStartupPrompts)
        requests.onExternalLaunch()
        requests.enqueue { handler.handle(Intent(Intent.ACTION_VIEW, Uri.parse("muse://new"))) }
        requests.consume(requireNotNull(requests.head))
        assertTrue(requests.deferStartupPrompts)
        assertFalse(LaunchRequests().deferStartupPrompts)
    }

    @Test
    fun repeatedIdenticalIntentsRemainDistinctAndWaitForTheirPredecessor() {
        val queue = LaunchRequests()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("muse://new"))
        queue.enqueue { handler.handle(intent) }
        val first = requireNotNull(queue.head)
        queue.enqueue { handler.handle(intent) }
        assertSame(first, queue.head)
        queue.consume(first)
        val second = requireNotNull(queue.head)
        assertNotSame(first, second)
        queue.consume(first)
        assertSame(second, queue.head)
        queue.consume(second)
        assertNull(queue.head)
    }

    @Test
    fun identicalExternalCardsCannotConsumeTheNextPreview() {
        val uri = Uri.parse("content://fixture/card")
        AssistantCardImportBridge.offer(uri)
        val first = requireNotNull(AssistantCardImportBridge.pending.value.firstOrNull())
        AssistantCardImportBridge.offer(uri)
        assertSame(first, AssistantCardImportBridge.pending.value.firstOrNull())
        AssistantCardImportBridge.consume(first)
        AssistantCardImportBridge.consume(first)
        val second = requireNotNull(AssistantCardImportBridge.pending.value.firstOrNull())
        assertNotSame(first, second)
        AssistantCardImportBridge.consume(second)
        assertNull(AssistantCardImportBridge.pending.value.firstOrNull())
    }

    @Test
    fun notificationDeepLinksRoundTripAndRejectAmbiguousTargets() = runTest {
        suspend fun open(uri: Uri) = handler.handle(Intent(Intent.ACTION_VIEW, uri))
        val approval = MuseNotificationTarget.ToolApproval("session_a", "call/one+two")
        val stage = MuseNotificationTarget.ToolStage("session_a", "stage", approval.callId, true)
        assertEquals(approval.deepLink, stage.deepLink)
        assertNotEquals(approval.requestKey, approval.copy(sessionId = "session_b").requestKey)
        assertEquals(ShareIntentHandler.ShareResult.OpenSession("session_a", approvalCallId = approval.callId), open(approval.deepLink))
        assertEquals(
            ShareIntentHandler.ShareResult.None,
            open(approval.deepLink.buildUpon().appendQueryParameter("approvalCallId", "another").build()),
        )
        assertEquals(ShareIntentHandler.ShareResult.None, open(Uri.parse("muse://session/a/b")))
        assertEquals(ShareIntentHandler.ShareResult.OpenDailyBriefing, open(MuseNotificationTarget.DailyBriefing.deepLink))
    }

    @Test
    fun proactiveInboxNotificationsKeepTheirMessageIdentityAndLegacyInboxLink() = runTest {
        suspend fun open(uri: Uri) = handler.handle(Intent(Intent.ACTION_VIEW, uri))
        val first = MuseNotificationTarget.ProactiveInbox("outcome-first")
        val second = MuseNotificationTarget.ProactiveInbox("outcome-second")

        assertNotEquals(first.deepLink, second.deepLink)
        assertNotEquals(first.requestKey, second.requestKey)
        assertEquals(ShareIntentHandler.ShareResult.OpenProactiveInbox("outcome-first"), open(first.deepLink))
        assertEquals(ShareIntentHandler.ShareResult.OpenProactiveInbox("outcome-second"), open(second.deepLink))
        assertEquals(ShareIntentHandler.ShareResult.OpenUserInbox, open(Uri.parse("muse://inbox")))
        assertEquals(
            ShareIntentHandler.ShareResult.OpenUserInbox,
            open(Uri.parse("muse://inbox?proactiveOutcomeId=invalid%2Fid")),
        )

        val initial = proactiveDeliveryTarget("session-1", "outcome-first", "proactive-inbox:message-1")
        val recovery = proactiveDeliveryTarget("session-1", "outcome-first", "proactive-inbox:message-1")
        val restarted = proactiveDeliveryTarget("session-1", "outcome-first", "proactive-inbox:message-1")
        assertEquals(first, initial)
        assertEquals(initial, recovery)
        assertEquals(initial, restarted)
        assertEquals(initial.deepLink, recovery.deepLink)
        assertEquals(initial.requestKey, restarted.requestKey)
    }

    @Test
    fun missingClipboardCannotReportSuccess() {
        val context = mockk<Context>()
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns null
        assertFalse(copyChannelValue(context, "permission"))
    }
}
