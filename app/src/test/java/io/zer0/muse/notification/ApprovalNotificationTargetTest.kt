package io.zer0.muse.notification

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class ApprovalNotificationTargetTest {

    private fun identity(
        assistantId: String = "assistant-a",
        sessionId: String = "session-a",
        approvalId: String = "approval-a",
        taskId: String = "task-a",
        actionId: String = "call-a",
    ) = ApprovalNotificationIdentity(
        assistantId = assistantId,
        sessionId = sessionId,
        approvalId = approvalId,
        taskId = taskId,
        actionId = actionId,
    )

    @Test
    fun `same approval has a stable tag and every scope field separates targets`() {
        val base = identity()
        assertEquals(base.requestKey, identity().requestKey)
        assertTrue(base.requestKey.startsWith("tool-approval:"))
        assertNotEquals(base.requestKey, identity(assistantId = "assistant-b").requestKey)
        assertNotEquals(base.requestKey, identity(sessionId = "session-b").requestKey)
        assertNotEquals(base.requestKey, identity(approvalId = "approval-b").requestKey)
        assertNotEquals(base.requestKey, identity(taskId = "task-b").requestKey)
        assertNotEquals(base.requestKey, identity(actionId = "call-b").requestKey)
    }

    @Test
    fun `length prefixed hashing prevents delimiter collisions`() {
        val first = identity(approvalId = "a:b", actionId = "c")
        val second = identity(approvalId = "a", actionId = "b:c")
        assertNotEquals(first.requestKey, second.requestKey)
    }

    @Test
    fun `deep link round trip keeps all identifiers`() {
        val original = identity(
            approvalId = "request:with/slash?&=+%",
            taskId = "task/with:punctuation&approvalAssistantId=evil",
            actionId = "call/with:punctuation&approvalTaskId=evil",
        )
        val decoded = ApprovalNotificationIdentity.parse(ApprovalNotificationTarget(original).deepLink)
        assertEquals(original, decoded)
    }

    @Test
    fun `parser rejects legacy partial links and ambiguous parameters`() {
        val target = ApprovalNotificationTarget(identity())
        assertTrue(ApprovalNotificationIdentity.isExtendedApprovalLink(target.deepLink))
        assertFalse(ApprovalNotificationIdentity.isExtendedApprovalLink(MuseNotificationTarget.ToolApproval("session-a", "approval-a").deepLink))
        assertNull(ApprovalNotificationIdentity.parse(target.deepLink.buildUpon().appendQueryParameter("extra", "1").build()))
        assertNull(
            ApprovalNotificationIdentity.parse(
                target.deepLink.buildUpon()
                    .appendQueryParameter(ApprovalNotificationIdentity.PARAM_APPROVAL_ID, "approval-b")
                    .build(),
            ),
        )
        assertNull(ApprovalNotificationIdentity.parse(MuseNotificationTarget.ToolApproval("session-a", "approval-a").deepLink))
        assertNull(
            ApprovalNotificationIdentity.parse(
                target.deepLink.buildUpon()
                    .appendQueryParameter(ApprovalNotificationIdentity.PARAM_ASSISTANT_ID, "assistant-b")
                    .build(),
            ),
        )
        assertNotNull(ApprovalNotificationIdentity.parse(target.deepLink))
    }
}
