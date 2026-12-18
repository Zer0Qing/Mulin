package io.zer0.muse.data.agentbot

import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.terminal.TerminalJobOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotTaskReceiptContractTest {

    @Test
    fun fourOutcomeLabelsMatchUserFacingContract() {
        assertEquals("办好了", BotTaskReceiptOutcome.DONE.userLabel)
        assertEquals("没办成", BotTaskReceiptOutcome.FAILED.userLabel)
        assertEquals("已停止", BotTaskReceiptOutcome.STOPPED.userLabel)
        assertEquals("结果待核实", BotTaskReceiptOutcome.NEEDS_VERIFICATION.userLabel)
        assertEquals(4, BotTaskReceiptOutcome.entries.size)
        assertTrue(BotTaskReceiptOutcome.NEEDS_VERIFICATION.requiresUserVerification)
        assertFalse(BotTaskReceiptOutcome.DONE.requiresUserVerification)
    }

    @Test
    fun terminalOutcomeMappingDoesNotConflateProcessExitZeroWithVerifiedTaskSuccess() {
        assertEquals(
            BotTaskReceiptOutcome.NEEDS_VERIFICATION,
            BotTaskReceiptContract.outcomeFromTerminal(TerminalJobOutcome.EXITED_OK, outputVerified = false),
        )
        assertEquals(
            BotTaskReceiptOutcome.DONE,
            BotTaskReceiptContract.outcomeFromTerminal(TerminalJobOutcome.EXITED_OK, outputVerified = true),
        )
        assertEquals(
            BotTaskReceiptOutcome.FAILED,
            BotTaskReceiptContract.outcomeFromTerminal(TerminalJobOutcome.EXITED_NONZERO, outputVerified = true),
        )
        assertEquals(
            BotTaskReceiptOutcome.STOPPED,
            BotTaskReceiptContract.outcomeFromTerminal(TerminalJobOutcome.STOPPED_BY_USER, outputVerified = true),
        )
        assertEquals(
            BotTaskReceiptOutcome.NEEDS_VERIFICATION,
            BotTaskReceiptContract.outcomeFromTerminal(TerminalJobOutcome.RESULT_UNKNOWN_LOST, outputVerified = true),
        )
    }

    @Test
    fun deduplicatorProducesOneVisibleRecordAndBlocksReplayOnDuplicateOrRestart() {
        val identity = BotTaskReceiptIdentity(
            assistantId = "bot-1",
            originSessionId = "session-1",
            taskId = "task-100",
            runId = "run-1",
            deliveryTarget = BotReceiptDeliveryTarget.OriginConversation,
        )
        val firstReceipt = BotTaskReceipt(
            identity = identity,
            outcome = BotTaskReceiptOutcome.DONE,
            summary = "报表已生成",
            executionPlace = ExecutionPlace.PairedComputer("pc-workstation"),
            artifactRefs = listOf("artifact://report-q3.csv"),
            createdAtMs = 1_000L,
        )
        val deduplicator = BotTaskReceiptDeduplicator()

        val firstResult = deduplicator.record(firstReceipt)
        check(firstResult is ReceiptRecordResult.Accepted)
        assertTrue(firstResult.allowSideEffectDelivery)

        val duplicateEvent = firstReceipt.copy(
            outcome = BotTaskReceiptOutcome.FAILED,
            summary = "重复终态事件",
            createdAtMs = 2_000L,
        )
        val secondResult = deduplicator.record(duplicateEvent)
        check(secondResult is ReceiptRecordResult.DuplicateSuppressed)
        assertFalse(secondResult.allowSideEffectDelivery)
        assertEquals(BotTaskReceiptOutcome.DONE, secondResult.existing.outcome)
        assertEquals(1, deduplicator.visibleReceiptsForSession("session-1").size)

        // 模拟进程重启后恢复已登记回执，再收到相同终态事件仍不得重复落库或重放外部副作用。
        val restarted = BotTaskReceiptDeduplicator(deduplicator.exportReceipts())
        val afterRestart = restarted.record(firstReceipt)
        check(afterRestart is ReceiptRecordResult.DuplicateSuppressed)
        assertFalse(afterRestart.allowSideEffectDelivery)
        assertEquals(1, restarted.visibleReceiptsForSession("session-1").size)
        assertTrue(restarted.hasRecorded(identity))
        assertEquals(firstReceipt, restarted.receiptFor(identity))
    }

    @Test
    fun unknownOutcomeBlocksAutomaticSideEffectDeliveryEvenOnFirstRecord() {
        val identity = BotTaskReceiptIdentity(
            assistantId = "bot-1",
            originSessionId = "session-1",
            taskId = "task-unknown",
            runId = "run-1",
            deliveryTarget = BotReceiptDeliveryTarget.ExternalChannel("feishu", "值班群"),
        )
        val receipt = BotTaskReceipt(
            identity = identity,
            outcome = BotTaskReceiptOutcome.NEEDS_VERIFICATION,
            summary = "连接断开，外部投递结果未知",
            externalDeliveryStatus = ExternalDeliveryStatus.OUTCOME_UNKNOWN,
        )
        val deduplicator = BotTaskReceiptDeduplicator()

        val result = deduplicator.record(receipt)
        check(result is ReceiptRecordResult.Accepted)
        assertFalse(result.allowSideEffectDelivery)
    }

    @Test
    fun rejectedOrOfflineExternalChannelKeepsOriginConversationReceiptSeparate() {
        val deduplicator = BotTaskReceiptDeduplicator()
        val channelReceipt = BotTaskReceipt(
            identity = BotTaskReceiptIdentity(
                assistantId = "bot-1",
                originSessionId = "session-1",
                taskId = "task-200",
                runId = "run-1",
                deliveryTarget = BotReceiptDeliveryTarget.ExternalChannel("webhook", "项目通知群"),
            ),
            outcome = BotTaskReceiptOutcome.FAILED,
            summary = "外部渠道离线，发送失败",
            externalDeliveryStatus = ExternalDeliveryStatus.CHANNEL_OFFLINE,
        )
        val originReceipt = BotTaskReceipt(
            identity = BotTaskReceiptIdentity(
                assistantId = "bot-1",
                originSessionId = "session-1",
                taskId = "task-200",
                runId = "run-1",
                deliveryTarget = BotReceiptDeliveryTarget.OriginConversation,
            ),
            outcome = BotTaskReceiptOutcome.DONE,
            summary = "结果已保留在原对话",
            externalDeliveryStatus = ExternalDeliveryStatus.NOT_APPLICABLE,
        )

        val channelResult = deduplicator.record(channelReceipt)
        val originResult = deduplicator.record(originReceipt)
        assertTrue(channelResult is ReceiptRecordResult.Accepted)
        assertTrue(originResult is ReceiptRecordResult.Accepted)
        assertEquals(2, deduplicator.visibleReceiptsForSession("session-1").size)
    }

    @Test
    fun notificationPolicySuppressesNoiseByForegroundStateAndPreservesDeepLink() {
        val doneReceipt = sampleReceipt(BotTaskReceiptOutcome.DONE, "汇总已完成")
        val failedReceipt = sampleReceipt(BotTaskReceiptOutcome.FAILED, "下载超时")
        val stoppedReceipt = sampleReceipt(BotTaskReceiptOutcome.STOPPED, "已按要求停止")

        // 前台正在看同一会话：成功与失败均压制系统通知并保留原任务回跳深链。
        for (receipt in listOf(doneReceipt, failedReceipt)) {
            val decision = BotTaskReceiptContract.evaluateNotification(
                receipt = receipt,
                foregroundState = AppForegroundState.WATCHING_SAME_SESSION,
            )
            assertEquals(NotificationDeliveryChannel.SUPPRESSED_IN_ACTIVE_SESSION, decision.channel)
            assertFalse(decision.shouldPostSystemNotification)
            assertFalse(decision.shouldPlaySoundOrAlert)
            assertEquals(receipt.deepLink, decision.deepLink)
            assertTrue(decision.deepLink.routeUri.contains(receipt.identity.taskId))
        }

        // 前台看别处：改为应用内横幅，避免弹出系统通知栏刷屏，同时保留回跳深链。
        for (receipt in listOf(doneReceipt, failedReceipt)) {
            val decision = BotTaskReceiptContract.evaluateNotification(
                receipt = receipt,
                foregroundState = AppForegroundState.WATCHING_OTHER_SESSION,
            )
            assertEquals(NotificationDeliveryChannel.IN_APP_BANNER, decision.channel)
            assertFalse(decision.shouldPostSystemNotification)
            assertEquals(receipt.deepLink, decision.deepLink)
        }

        // 后台状态：系统通知开启时发系统通知；停止回执静音；系统权限关闭时给出回原对话提示。
        val bgDone = BotTaskReceiptContract.evaluateNotification(doneReceipt, AppForegroundState.BACKGROUND)
        assertEquals(NotificationDeliveryChannel.SYSTEM_NOTIFICATION, bgDone.channel)
        assertTrue(bgDone.shouldPostSystemNotification)
        assertTrue(bgDone.shouldPlaySoundOrAlert)
        assertEquals(doneReceipt.deepLink, bgDone.deepLink)

        val bgFailed = BotTaskReceiptContract.evaluateNotification(failedReceipt, AppForegroundState.BACKGROUND)
        assertEquals(NotificationDeliveryChannel.SYSTEM_NOTIFICATION, bgFailed.channel)
        assertTrue(bgFailed.shouldPostSystemNotification)
        assertEquals("没办成", bgFailed.title)
        assertEquals(failedReceipt.deepLink, bgFailed.deepLink)

        val bgStopped = BotTaskReceiptContract.evaluateNotification(stoppedReceipt, AppForegroundState.BACKGROUND)
        assertEquals(NotificationDeliveryChannel.SYSTEM_NOTIFICATION, bgStopped.channel)
        assertTrue(bgStopped.shouldPostSystemNotification)
        assertFalse(bgStopped.shouldPlaySoundOrAlert)

        val bgDenied = BotTaskReceiptContract.evaluateNotification(
            receipt = doneReceipt,
            foregroundState = AppForegroundState.BACKGROUND,
            systemNotificationsEnabled = false,
        )
        assertFalse(bgDenied.shouldPostSystemNotification)
        assertNotNull(bgDenied.fallbackOriginHint)
        assertEquals(doneReceipt.deepLink, bgDenied.deepLink)

        val taskOff = BotTaskReceiptContract.evaluateNotification(
            receipt = doneReceipt,
            foregroundState = AppForegroundState.BACKGROUND,
            taskNotificationsEnabled = false,
        )
        assertFalse(taskOff.shouldPostSystemNotification)
        assertNotNull(taskOff.fallbackOriginHint)
        assertEquals(doneReceipt.deepLink, taskOff.deepLink)
    }

    @Test
    fun structuredOutputValidatorAcceptsValidPayloadAndBlocksInvalidDownstreamWrites() {
        val schema = StructuredOutputSchema(
            schemaId = "monthly-report-v1",
            fields = listOf(
                StructuredFieldRule("status", StructuredFieldType.STRING, allowedStringValues = setOf("ok", "error")),
                StructuredFieldRule("count", StructuredFieldType.NUMBER),
                StructuredFieldRule("published", StructuredFieldType.BOOLEAN),
                StructuredFieldRule("meta", StructuredFieldType.OBJECT),
                StructuredFieldRule("items", StructuredFieldType.ARRAY),
                StructuredFieldRule("note", StructuredFieldType.STRING, required = false),
            ),
            allowAdditionalProperties = false,
        )

        val validJson = """{"status":"ok","count":12,"published":true,"meta":{"source":"local"},"items":[1,2]}"""
        val validResult = BotTaskReceiptContract.validateStructuredOutput(validJson, schema)
        check(validResult is StructuredOutputValidationResult.Valid)
        assertTrue(validResult.allowDownstreamWrites)
        assertTrue(BotTaskReceiptContract.canProceedToDownstreamWrite(validResult))
        assertNull(validResult.parsedObject["note"])

        val blankResult = BotTaskReceiptContract.validateStructuredOutput("   ", schema)
        check(blankResult is StructuredOutputValidationResult.Invalid)
        assertFalse(blankResult.allowDownstreamWrites)
        assertFalse(BotTaskReceiptContract.canProceedToDownstreamWrite(blankResult))
        assertTrue(blankResult.failureExplanation.contains("已阻止后续写入操作"))

        val malformedResult = BotTaskReceiptContract.validateStructuredOutput("{not-json", schema)
        check(malformedResult is StructuredOutputValidationResult.Invalid)
        assertFalse(BotTaskReceiptContract.canProceedToDownstreamWrite(malformedResult))
        assertTrue(malformedResult.violations.isNotEmpty())

        val arrayRootResult = BotTaskReceiptContract.validateStructuredOutput("""[{"status":"ok"}]""", schema)
        check(arrayRootResult is StructuredOutputValidationResult.Invalid)
        assertFalse(BotTaskReceiptContract.canProceedToDownstreamWrite(arrayRootResult))

        val badTypesAndExtra = """{"status":"pending","count":"12","published":"yes","meta":[],"items":{},"extra":1}"""
        val invalidFields = BotTaskReceiptContract.validateStructuredOutput(badTypesAndExtra, schema)
        check(invalidFields is StructuredOutputValidationResult.Invalid)
        assertFalse(invalidFields.allowDownstreamWrites)
        assertFalse(BotTaskReceiptContract.canProceedToDownstreamWrite(invalidFields))
        assertTrue(invalidFields.violations.any { it.contains("status") })
        assertTrue(invalidFields.violations.any { it.contains("count") })
        assertTrue(invalidFields.violations.any { it.contains("published") })
        assertTrue(invalidFields.violations.any { it.contains("meta") })
        assertTrue(invalidFields.violations.any { it.contains("items") })
        assertTrue(invalidFields.violations.any { it.contains("extra") })
    }

    private fun sampleReceipt(outcome: BotTaskReceiptOutcome, summary: String): BotTaskReceipt = BotTaskReceipt(
        identity = BotTaskReceiptIdentity(
            assistantId = "bot-alpha",
            originSessionId = "session-alpha",
            taskId = "task-42",
            runId = "run-7",
        ),
        outcome = outcome,
        summary = summary,
    )

    @Test
    fun delimiterCharactersInIdentityDoNotMergeDifferentOriginsOrNotificationKeys() {
        val receipt = sampleReceipt(BotTaskReceiptOutcome.DONE, "ready")
        val first = receipt.copy(identity = receipt.identity.copy(assistantId = "a|b", originSessionId = "c"))
        val second = receipt.copy(identity = receipt.identity.copy(assistantId = "a", originSessionId = "b|c"))
        val ledger = BotTaskReceiptDeduplicator(listOf(first))
        assertTrue(ledger.record(second) is ReceiptRecordResult.Accepted)
        assertFalse(first.identity.noticeKey() == second.identity.noticeKey())
        assertEquals(first.identity.noticeKey(), first.copy(summary = "updated").identity.noticeKey())
        assertFalse(first.identity.noticeKey() == first.identity.copy(runId = "another").noticeKey())
    }
}
