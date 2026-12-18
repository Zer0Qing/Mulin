package io.zer0.muse.channel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ChannelTakeoverAndRoutingContractTest {

    @Test
    fun `preflight validator reports missing required fields before sending any network request`() {
        val incompleteDingtalk = ChannelConfigPreflightValidator.validate(
            ChannelPreflightConfig(
                channelId = "ch-dt",
                platform = ChannelPlatform.DINGTALK,
                dingtalkAuthMode = DingtalkAuthMode.STREAM_APP,
                appId = "client-key",
            ),
        )
        val dtResult = incompleteDingtalk as? ChannelConfigPreflightResult.Incomplete
            ?: error("Expected Incomplete preflight result")
        assertTrue(dtResult.blockNetworkRequest)
        assertEquals(listOf("corpId", "appSecret"), dtResult.missingFields.map { it.fieldKey })

        val readyWebhook = ChannelConfigPreflightValidator.validate(
            ChannelPreflightConfig(
                channelId = "ch-dt-hook",
                platform = ChannelPlatform.DINGTALK,
                dingtalkAuthMode = DingtalkAuthMode.WEBHOOK,
                webhookUrl = "https://example.invalid/robot/send",
            ),
        )
        assertTrue(readyWebhook is ChannelConfigPreflightResult.Ready)

        val expiredWeclaw = ChannelConfigPreflightValidator.validate(
            ChannelPreflightConfig(
                channelId = "ch-wc",
                platform = ChannelPlatform.WECLAW,
                qrSessionToken = "old-token",
                qrExpired = true,
            ),
        )
        assertTrue(expiredWeclaw is ChannelConfigPreflightResult.ExpiredCredential)
    }

    @Test
    fun `unified status separates platform outage bot invalidity thread disablement and permissions`() {
        val validFeishu = ChannelPreflightConfig(
            channelId = "ch-fs",
            platform = ChannelPlatform.FEISHU,
            appId = "cli_123",
            appSecret = "sec_456",
        )

        val offline = resolveChannelUnifiedStatus(validFeishu, platformOnline = false, botCredentialValid = true)
        assertEquals(ChannelHealthIssue.PLATFORM_OFFLINE, offline.issue)
        assertFalse(offline.canReceiveInbound)

        val badBot = resolveChannelUnifiedStatus(validFeishu, platformOnline = true, botCredentialValid = false)
        assertEquals(ChannelHealthIssue.BOT_CREDENTIAL_INVALID, badBot.issue)

        val disabledThread = resolveChannelUnifiedStatus(
            validFeishu,
            platformOnline = true,
            botCredentialValid = true,
            threadDisabled = true,
        )
        assertEquals(ChannelHealthIssue.THREAD_DISABLED, disabledThread.issue)

        val noMessagePerm = resolveChannelUnifiedStatus(
            validFeishu,
            platformOnline = true,
            botCredentialValid = true,
            hasMessagePermission = false,
        )
        assertEquals(ChannelHealthIssue.MESSAGE_PERMISSION_MISSING, noMessagePerm.issue)
        assertFalse(noMessagePerm.canSendOutbound)

        val noCardPerm = resolveChannelUnifiedStatus(
            validFeishu,
            platformOnline = true,
            botCredentialValid = true,
            hasMessagePermission = true,
            hasCardPermission = false,
        )
        assertEquals(ChannelHealthIssue.CARD_PERMISSION_MISSING, noCardPerm.issue)
        assertTrue(noCardPerm.canSendOutbound)
    }

    @Test
    fun `revoking external connector never affects independent chat channel on same platform and vice versa`() {
        val registry = ChannelConnectorIsolationRegistry()
        registry.grant(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.CHAT_CHANNEL, setOf("im:message"))
        registry.grant(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.EXTERNAL_CONNECTOR, setOf("drive:read"))

        registry.revoke(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.EXTERNAL_CONNECTOR)
        assertEquals(
            IntegrationGrantStatus.REVOKED,
            registry.status(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.EXTERNAL_CONNECTOR),
        )
        assertEquals(
            IntegrationGrantStatus.ACTIVE,
            registry.status(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.CHAT_CHANNEL),
        )
        assertEquals(
            setOf("im:message"),
            registry.scopes(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.CHAT_CHANNEL),
        )

        // Reverse direction: grant connector back, revoke chat channel -> connector stays active.
        registry.grant(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.EXTERNAL_CONNECTOR, setOf("drive:read"))
        registry.revoke(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.CHAT_CHANNEL)
        assertEquals(
            IntegrationGrantStatus.REVOKED,
            registry.status(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.CHAT_CHANNEL),
        )
        assertEquals(
            IntegrationGrantStatus.ACTIVE,
            registry.status(ChannelPlatform.FEISHU, "acct-1", IntegrationGrantKind.EXTERNAL_CONNECTOR),
        )
    }

    @Test
    fun `takeover controller serializes operations blocks automated replies under human takeover and isolates rebound history`() = runBlocking {
        val controller = ChannelTakeoverController()
        val key = ChannelThreadKey(channelId = "tg-main", externalThreadId = "chat-100")

        controller.bindAssistant(key, assistantId = "bot-a", sessionId = "sess-a")
        controller.setChannelPromptRule("bot-a", "tg-main", "concise-telegram-rule")
        controller.setChannelPromptRule("bot-a", "feishu-work", "formal-feishu-rule")

        // Verify strict serialization between an in-flight outbound send and a concurrent human takeover.
        val sendEntered = CompletableDeferred<Unit>()
        val finishSend = CompletableDeferred<Unit>()
        var dispatchCount = 0

        val sendJob = launch(Dispatchers.Default) {
            val res = controller.executeOutboundSend(
                key = key,
                role = OutboundSenderRole.ASSISTANT_AUTO,
                actorId = "bot-a",
                message = "auto-before-takeover",
            ) {
                dispatchCount += 1
                sendEntered.complete(Unit)
                finishSend.await()
            }
            assertTrue(res is TakeoverActionOutcome.Applied)
        }
        withTimeout(3_000L) { sendEntered.await() }

        val takeoverJob = launch(Dispatchers.Default) {
            val res = controller.humanTakeover(key, operatorId = "op-1")
            assertTrue(res is TakeoverActionOutcome.Applied)
        }

        // Release the in-flight send so takeover proceeds strictly afterward.
        finishSend.complete(Unit)
        sendJob.join()
        takeoverJob.join()

        assertEquals(TakeoverControlMode.HUMAN_ACTIVE, controller.currentState(key)?.mode)

        // While human takeover is active, automated assistant reply is blocked without dispatching.
        val blocked = controller.executeOutboundSend(
            key = key,
            role = OutboundSenderRole.ASSISTANT_AUTO,
            actorId = "bot-a",
            message = "should-be-blocked",
        ) {
            dispatchCount += 1
        }
        assertTrue(blocked is TakeoverActionOutcome.BlockedByHumanTakeover)
        assertEquals(1, dispatchCount)

        // Human operator can still send while takeover is active.
        val humanReply = controller.executeOutboundSend(
            key = key,
            role = OutboundSenderRole.HUMAN_OPERATOR,
            actorId = "op-1",
            message = "manual-reply",
        ) {
            dispatchCount += 1
        }
        assertTrue(humanReply is TakeoverActionOutcome.Applied)
        assertEquals(2, dispatchCount)

        // Release takeover -> automated reply resumes.
        assertTrue(controller.releaseTakeover(key, operatorId = "op-1") is TakeoverActionOutcome.Applied)
        val resumed = controller.executeOutboundSend(
            key = key,
            role = OutboundSenderRole.ASSISTANT_AUTO,
            actorId = "bot-a",
            message = "auto-after-release",
        ) {
            dispatchCount += 1
        }
        assertTrue(resumed is TakeoverActionOutcome.Applied)
        assertEquals(3, dispatchCount)

        // Rebind thread to bot-b: history is cleanly isolated and bot-a is rejected.
        controller.bindAssistant(key, assistantId = "bot-b", sessionId = "sess-b")
        assertTrue(controller.activeHistory(key).isEmpty())
        assertEquals(
            listOf("auto-before-takeover", "manual-reply", "auto-after-release"),
            controller.historyForSession("sess-a"),
        )
        val staleAssistant = controller.executeOutboundSend(
            key = key,
            role = OutboundSenderRole.ASSISTANT_AUTO,
            actorId = "bot-a",
            message = "stale-bot-reply",
        )
        assertTrue(staleAssistant is TakeoverActionOutcome.BlockedByOwnershipMismatch)

        val logSequences = controller.operationLog(key).map { it.sequence }
        assertEquals((1L..logSequences.size.toLong()).toList(), logSequences)
        assertEquals("concise-telegram-rule", controller.channelPromptRule("bot-a", "tg-main"))
        assertEquals("formal-feishu-rule", controller.channelPromptRule("bot-a", "feishu-work"))
    }

    @Test
    fun `outbound delivery guard validates ownership size limits and blocks automatic resend after disconnect`() = runBlocking {
        val guard = ChannelOutboundDeliveryGuard()
        val transportCalls = AtomicInteger(0)

        // Cross-assistant target is rejected before calling transport.
        val crossTarget = guard.send(
            OutboundDeliveryRequest(
                deliveryId = "d-cross",
                channelId = "qq-1",
                externalThreadId = "group-9",
                senderAssistantId = "bot-a",
                targetOwnerAssistantId = "bot-b",
                payloadBytes = 128,
                maxPayloadBytes = 4_096,
            ),
        ) {
            transportCalls.incrementAndGet()
            OutboundTransportResult.Confirmed("remote-0")
        }
        assertTrue(crossTarget is OutboundDeliveryDecision.RejectedCrossAssistantTarget)
        assertEquals(0, transportCalls.get())

        // Oversized payload is rejected before calling transport.
        val oversized = guard.send(
            OutboundDeliveryRequest(
                deliveryId = "d-big",
                channelId = "qq-1",
                externalThreadId = "group-9",
                senderAssistantId = "bot-a",
                targetOwnerAssistantId = "bot-a",
                payloadBytes = 8_192,
                maxPayloadBytes = 4_096,
            ),
        ) {
            transportCalls.incrementAndGet()
            OutboundTransportResult.Confirmed("remote-0")
        }
        assertTrue(oversized is OutboundDeliveryDecision.RejectedPayloadTooLarge)
        assertEquals(0, transportCalls.get())

        // Disconnect after dispatch marks UNKNOWN_REMOTE_DELIVERY(requiresManualCheck = true) and blocks resend.
        val disconnectReq = OutboundDeliveryRequest(
            deliveryId = "d-uncertain",
            channelId = "qq-1",
            externalThreadId = "group-9",
            senderAssistantId = "bot-a",
            targetOwnerAssistantId = "bot-a",
            payloadBytes = 256,
            maxPayloadBytes = 4_096,
            replyAnchorId = "evt-77",
            replySequence = 2,
        )
        val firstAttempt = guard.send(disconnectReq) {
            transportCalls.incrementAndGet()
            OutboundTransportResult.DisconnectedAfterDispatch("socket reset after write")
        }
        val uncertain = firstAttempt as? OutboundDeliveryDecision.UnknownRemoteDelivery
            ?: error("Expected UnknownRemoteDelivery decision")
        assertTrue(uncertain.requiresManualCheck)
        assertTrue(uncertain.autoResendBlocked)
        assertEquals(DeliveryRecordStatus.UNKNOWN_REMOTE_DELIVERY, guard.statusOf("d-uncertain"))
        assertEquals(1, transportCalls.get())

        val autoRetry = guard.send(disconnectReq) {
            transportCalls.incrementAndGet()
            OutboundTransportResult.Confirmed("remote-dup")
        }
        val blocked = autoRetry as? OutboundDeliveryDecision.BlockedDuplicateResend
            ?: error("Expected BlockedDuplicateResend decision")
        assertEquals(DeliveryRecordStatus.UNKNOWN_REMOTE_DELIVERY, blocked.priorStatus)
        assertTrue(blocked.requiresManualCheck)
        assertEquals(1, transportCalls.get())

        // Interleaved valid delivery preserves original reply anchor and sequence.
        val confirmed = guard.send(
            OutboundDeliveryRequest(
                deliveryId = "d-ok",
                channelId = "qq-1",
                externalThreadId = "group-9",
                senderAssistantId = "bot-a",
                targetOwnerAssistantId = "bot-a",
                payloadBytes = 64,
                maxPayloadBytes = 4_096,
                replyAnchorId = "evt-88",
                replySequence = 3,
            ),
        ) {
            transportCalls.incrementAndGet()
            OutboundTransportResult.Confirmed("remote-88")
        }
        val delivered = confirmed as? OutboundDeliveryDecision.Delivered
            ?: error("Expected Delivered decision")
        assertEquals("evt-88", delivered.replyAnchorId)
        assertEquals(3, delivered.replySequence)
        assertEquals(2, transportCalls.get())
    }
}
