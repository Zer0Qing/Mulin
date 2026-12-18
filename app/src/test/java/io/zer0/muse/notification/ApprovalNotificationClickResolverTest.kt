package io.zer0.muse.notification

import android.net.Uri
import android.os.Build
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class ApprovalNotificationClickResolverTest {

    private val identity = ApprovalNotificationIdentity(
        assistantId = "assistant-a",
        sessionId = "session-a",
        approvalId = "approval-a",
        taskId = "task-a",
        actionId = "call-a",
    )
    private val receipt = ApprovalReceiptLocation.AgentTask("session-a", "task-a")

    @Test
    fun `pending target only opens the source and never encodes a decision`() = runTest {
        val resolver = ApprovalNotificationClickResolver(
            source(ApprovalNotificationState.Pending(expiresAtEpochMs = 2_000L, receipt = receipt)),
            now = { 1_000L },
        )
        assertEquals(
            ApprovalNotificationClick.OpenPending(identity, receipt),
            resolver.resolve(identity),
        )
    }

    @Test
    fun `expired or settled target resolves to a verifiable receipt`() = runTest {
        val pending = ApprovalNotificationState.Pending(expiresAtEpochMs = 1_000L, receipt = receipt)
        val expired = ApprovalNotificationClickResolver(source(pending), now = { 1_000L }).resolve(identity)
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                identity,
                ApprovalClosedStatus.EXPIRED,
                receipt,
                expiredReason = EXPIRED_REASON_DEADLINE,
            ),
            expired,
        )

        val approved = ApprovalNotificationClickResolver(
            source(ApprovalNotificationState.Closed(ApprovalClosedStatus.APPROVED, receipt)),
            now = { 1_000L },
        ).resolve(identity)
        assertEquals(
            ApprovalNotificationClick.OpenClosed(identity, ApprovalClosedStatus.APPROVED, receipt),
            approved,
        )
    }

    @Test
    fun `missing and changed targets do not fall back to a live approval`() = runTest {
        val missing = ApprovalNotificationClickResolver(source(ApprovalNotificationState.Missing))
            .resolve(identity)
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.MISSING),
            missing,
        )
        val changed = ApprovalNotificationClickResolver(source(ApprovalNotificationState.ScopeChanged))
            .resolve(identity)
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.SCOPE_CHANGED),
            changed,
        )
    }

    @Test
    fun `malformed URI never reaches state lookup`() = runTest {
        var reads = 0
        val resolver = ApprovalNotificationClickResolver(
            ApprovalNotificationStateSource {
                reads += 1
                ApprovalNotificationState.Pending(receipt = receipt)
            },
        )
        val result = resolver.resolve(Uri.parse("muse://session/session-a?approvalCallId=approval-a"))
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.INVALID_TARGET),
            result,
        )
        assertEquals(0, reads)
    }

    private fun source(state: ApprovalNotificationState) = ApprovalNotificationStateSource { state }

    @Test
    fun `closed notice keeps who answered and why it expired`() = runTest {
        val answered = ApprovalNotificationClickResolver(
            source(
                ApprovalNotificationState.Closed(
                    ApprovalClosedStatus.APPROVED,
                    receipt,
                    answeredDevice = "desktop-1",
                ),
            ),
            now = { 1_000L },
        ).resolve(identity)
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                identity,
                ApprovalClosedStatus.APPROVED,
                receipt,
                answeredDevice = "desktop-1",
            ),
            answered,
        )

        val unknown = ApprovalNotificationClickResolver(
            source(
                ApprovalNotificationState.Closed(
                    ApprovalClosedStatus.APPROVED,
                    receipt,
                    answeredDevice = ANSWERED_DEVICE_UNKNOWN,
                ),
            ),
            now = { 1_000L },
        ).resolve(identity)
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                identity,
                ApprovalClosedStatus.APPROVED,
                receipt,
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            unknown,
        )

        val timedOut = ApprovalNotificationClickResolver(
            source(
                ApprovalNotificationState.Closed(
                    ApprovalClosedStatus.EXPIRED,
                    receipt,
                    expiredReason = "timeout",
                ),
            ),
            now = { 1_000L },
        ).resolve(identity)
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                identity,
                ApprovalClosedStatus.EXPIRED,
                receipt,
                expiredReason = "timeout",
            ),
            timedOut,
        )
    }
}
