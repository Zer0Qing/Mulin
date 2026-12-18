package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class FirstSendRecoveryTest {
    private val checkpoint = FirstSendCheckpoint(requestId = "request-1", sessionId = "session-1")

    @Test
    fun killedBeforeCreateReturnsVerifiesFirstAndDoesNotSend() {
        val plan = planFirstSendRecovery(checkpoint, foundSessionId = null)
        assertEquals(FirstSendRecoveryPlan.VerifyFirst, plan)
    }

    @Test
    fun verifiedAbsentSessionCreatesOnceThenSends() {
        val plan = planFirstSendRecovery(checkpoint, foundSessionId = null, verifiedAbsent = true)
        assertEquals(FirstSendRecoveryPlan.CreateSessionThenSend("request-1"), plan)
    }

    @Test
    fun killedAfterCreateBeforeSendOnlyResendsTheMissingFirstMessage() {
        val created = checkpoint.withSession("session-1")
        val plan = planFirstSendRecovery(created, foundSessionId = "session-1")
        assertEquals(FirstSendRecoveryPlan.SendFirstMessageOnly("request-1", "session-1"), plan)
    }

    @Test
    fun killedAfterServerReceivedButBeforeReceiptNeverResends() {
        val delivered = planFirstSendRecovery(checkpoint, foundSessionId = "session-1", deliveredRequestIds = setOf("request-1"))
        assertEquals(FirstSendRecoveryPlan.Complete, delivered)
        val withReceipt = planFirstSendRecovery(checkpoint.withReceipt("receipt-1"), foundSessionId = "session-1")
        assertEquals(FirstSendRecoveryPlan.Complete, withReceipt)
    }

    @Test
    fun aDifferentExistingSessionIsVerifiedInsteadOfBlindlySending() {
        val plan = planFirstSendRecovery(checkpoint.withSession("session-1"), foundSessionId = "session-2")
        assertEquals(FirstSendRecoveryPlan.VerifyFirst, plan)
    }

    @Test
    fun legacyIncompleteTraceWithoutCreatedRequestIsNeverTreatedAsMissingSend() {
        // 会话存在但交办请求没落库（旧残缺）：不能当成“只缺首条消息”去重发。
        val plan = planFirstSendRecovery(checkpoint, foundSessionId = "session-1")
        assertEquals(FirstSendRecoveryPlan.VerifyFirst, plan)
    }

    @Test
    fun receiptOutlivesRestartAndBlocksDuplicateFirstSend() {
        val receipted = checkpoint.withSession("session-1").withReceipt("sent:request-1")
        assertEquals(
            FirstSendRecoveryPlan.Complete,
            planFirstSendRecovery(receipted, foundSessionId = "session-1"),
        )
    }
}
