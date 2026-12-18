package io.zer0.muse.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundUsageAccountingContractTest {

    @Test
    fun `provider omitted records never fabricate token counts`() {
        val normalized = TokenUsageMeasurement.normalized(
            status = TokenUsageStatus.PROVIDER_OMITTED,
            inputTokens = 999L,
            outputTokens = 888L,
        )
        val record = recordBackgroundUsage(
            attempt = UsageAttemptKey("req-omitted", attemptIndex = 1),
            workType = BackgroundWorkType.SUMMARY,
            route = UsageRouteAttribution("assistant-a", "provider-1", "model-small"),
            triggerReason = "rolling_summary",
            usage = normalized,
            recordedAtMs = 1_000L,
        )

        assertNull(record.inputTokens)
        assertNull(record.outputTokens)
        assertEquals(0L, record.knownTotalTokens())

        assertThrows(IllegalArgumentException::class.java) {
            TokenUsageMeasurement(
                status = TokenUsageStatus.PROVIDER_OMITTED,
                inputTokens = 10L,
                outputTokens = null,
            )
        }
    }

    @Test
    fun `deduplicates retry callbacks without double counting and tracks all work types separately`() {
        val primaryRoute = UsageRouteAttribution("assistant-a", "prov-1", "model-primary")
        val fallbackRoute = UsageRouteAttribution(
            assistantId = "assistant-a",
            providerId = "prov-1",
            modelId = "model-fallback",
            fallbackFromModelId = "model-primary",
        )
        val assistantBRoute = UsageRouteAttribution("assistant-b", "prov-2", "model-mini")

        val records = listOf(
            // 同一次请求第 1 次尝试超时且未返回用量
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-1", attemptIndex = 1),
                workType = BackgroundWorkType.SUMMARY,
                route = primaryRoute,
                triggerReason = "session_summary",
                usage = TokenUsageMeasurement(TokenUsageStatus.PROVIDER_OMITTED),
                recordedAtMs = 1_000L,
                succeeded = false,
            ),
            // 第 2 次尝试切到备选模型并成功上报（先发估算再发正式上报，同 attemptIndex 应去重且取高精度）
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-1", attemptIndex = 2),
                workType = BackgroundWorkType.SUMMARY,
                route = fallbackRoute,
                triggerReason = "session_summary_retry",
                usage = TokenUsageMeasurement(TokenUsageStatus.ESTIMATED, inputTokens = 400L, outputTokens = 100L),
                recordedAtMs = 1_500L,
                succeeded = true,
            ),
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-1", attemptIndex = 2),
                workType = BackgroundWorkType.SUMMARY,
                route = fallbackRoute,
                triggerReason = "session_summary_retry",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 420L, outputTokens = 130L),
                recordedAtMs = 1_510L,
                succeeded = true,
            ),
            // 重复重放同一条 REPORTED 记录，不得双计
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-1", attemptIndex = 2),
                workType = BackgroundWorkType.SUMMARY,
                route = fallbackRoute,
                triggerReason = "session_summary_retry",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 420L, outputTokens = 130L),
                recordedAtMs = 1_520L,
                succeeded = true,
            ),
            // 其余工作类型：CHAT / BACKFILL / REVIEW / PROACTIVE / VOICE
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-chat"),
                workType = BackgroundWorkType.CHAT,
                route = primaryRoute,
                triggerReason = "user_turn",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 1_000L, outputTokens = 500L),
                recordedAtMs = 2_000L,
            ),
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-backfill"),
                workType = BackgroundWorkType.BACKFILL,
                route = assistantBRoute,
                triggerReason = "manual_backfill",
                usage = TokenUsageMeasurement(TokenUsageStatus.ESTIMATED, inputTokens = 300L, outputTokens = 80L),
                recordedAtMs = 3_000L,
            ),
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-review"),
                workType = BackgroundWorkType.REVIEW,
                route = assistantBRoute,
                triggerReason = "fact_conflict_review",
                usage = TokenUsageMeasurement(TokenUsageStatus.PROVIDER_OMITTED),
                recordedAtMs = 4_000L,
            ),
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-proactive"),
                workType = BackgroundWorkType.PROACTIVE,
                route = UsageRouteAttribution("assistant-a", "prov-1", "model-mini"),
                triggerReason = "daily_briefing",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 200L, outputTokens = 50L),
                recordedAtMs = 5_000L,
            ),
            recordBackgroundUsage(
                attempt = UsageAttemptKey("req-voice"),
                workType = BackgroundWorkType.VOICE,
                route = UsageRouteAttribution("assistant-a", "prov-3", "model-voice"),
                triggerReason = "voice_reply",
                usage = TokenUsageMeasurement(TokenUsageStatus.ESTIMATED, inputTokens = 120L, outputTokens = 60L),
                recordedAtMs = 6_000L,
            ),
        )

        val summary = summarizeBackgroundUsage(records)
        assertEquals(6, summary.totals.distinctRequestCount)
        assertEquals(7, summary.totals.totalAttemptCount)
        assertEquals(1, summary.totals.retryAttemptCount)
        assertEquals(1, summary.totals.fallbackCount)
        assertEquals(3, summary.totals.reportedCount)
        assertEquals(1_620L, summary.totals.reportedInputTokens)
        assertEquals(680L, summary.totals.reportedOutputTokens)
        assertEquals(2, summary.totals.estimatedCount)
        assertEquals(420L, summary.totals.estimatedInputTokens)
        assertEquals(140L, summary.totals.estimatedOutputTokens)
        assertEquals(2, summary.totals.providerOmittedCount)
        assertEquals(BackgroundWorkType.entries.toSet(), summary.byWorkType.keys)

        // 按助手筛选
        val assistantB = summarizeBackgroundUsage(records, assistantIdFilter = "assistant-b")
        assertEquals(2, assistantB.totals.distinctRequestCount)
        assertEquals(1, assistantB.totals.estimatedCount)
        assertEquals(1, assistantB.totals.providerOmittedCount)
        assertEquals(0, assistantB.totals.reportedCount)

        // 按模型筛选
        val fallbackModel = summarizeBackgroundUsage(records, modelIdFilter = "model-fallback")
        assertEquals(1, fallbackModel.totals.totalAttemptCount)
        assertEquals(420L, fallbackModel.totals.reportedInputTokens)
        assertEquals(130L, fallbackModel.totals.reportedOutputTokens)
    }

    @Test
    fun `exportable diagnostics strip raw message bodies and credentials`() {
        val rawRecord = recordBackgroundUsage(
            attempt = UsageAttemptKey("req-diag", attemptIndex = 1),
            workType = BackgroundWorkType.REVIEW,
            route = UsageRouteAttribution("assistant-a", "prov-1", "model-1"),
            triggerReason = "retry with Bearer eyJhbGciOiJIUzI1NiJ9.secret " +
                "sk-live1234567890abcdef https://alice:pass123@private.local/api " +
                "<memory_input>我的真实聊天隐私内容</memory_input> prompt=用户私密对话",
            usage = TokenUsageMeasurement(TokenUsageStatus.PROVIDER_OMITTED),
            recordedAtMs = 1_000L,
        )

        val exported = toExportableUsageDiagnostics(listOf(rawRecord, rawRecord))
        assertEquals(1, exported.size)
        val reason = exported.single().sanitizedTriggerReason
        assertFalse(reason.contains("eyJhbGci"))
        assertFalse(reason.contains("sk-live1234567890abcdef"))
        assertFalse(reason.contains("alice:pass123"))
        assertFalse(reason.contains("我的真实聊天隐私内容"))
        assertFalse(reason.contains("用户私密对话"))
        assertTrue(reason.contains("[REDACTED]"))
        assertNull(exported.single().inputTokens)
        assertNull(exported.single().outputTokens)
    }

    @Test
    fun `per-assistant pause and quota gate enforces pause model and daily limits accurately`() {
        val policy = AssistantBackgroundQuotaPolicy(
            assistantId = "assistant-a",
            backgroundPaused = false,
            allowedWorkTypes = setOf(BackgroundWorkType.SUMMARY, BackgroundWorkType.BACKFILL),
            dailyRequestLimit = 2,
            dailyTokenLimit = 1_000L,
        )
        val routeA = UsageRouteAttribution("assistant-a", "p", "m")
        val routeB = UsageRouteAttribution("assistant-b", "p", "m")
        val todayRecords = listOf(
            // 同请求两次重复回调只算 1 次请求、600 Token
            recordBackgroundUsage(
                attempt = UsageAttemptKey("r-1", attemptIndex = 1),
                workType = BackgroundWorkType.SUMMARY,
                route = routeA,
                triggerReason = "summary",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 400L, outputTokens = 200L),
                recordedAtMs = 100L,
            ),
            recordBackgroundUsage(
                attempt = UsageAttemptKey("r-1", attemptIndex = 1),
                workType = BackgroundWorkType.SUMMARY,
                route = routeA,
                triggerReason = "summary",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 400L, outputTokens = 200L),
                recordedAtMs = 101L,
            ),
            // 另一助手的消耗不应计入 assistant-a 的配额
            recordBackgroundUsage(
                attempt = UsageAttemptKey("r-other"),
                workType = BackgroundWorkType.SUMMARY,
                route = routeB,
                triggerReason = "summary",
                usage = TokenUsageMeasurement(TokenUsageStatus.REPORTED, inputTokens = 5_000L, outputTokens = 5_000L),
                recordedAtMs = 102L,
            ),
        )

        val allowed = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.SUMMARY,
            policy = policy,
            globalBackgroundPaused = false,
            modelAvailable = true,
            todayRecordsForAssistant = todayRecords,
        )
        assertTrue(allowed.allowed)
        assertEquals(BackgroundGateReason.ALLOWED, allowed.reason)
        assertEquals(1, allowed.remainingRequests)
        assertEquals(400L, allowed.remainingTokens)

        val globalPaused = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.SUMMARY,
            policy = policy,
            globalBackgroundPaused = true,
            modelAvailable = true,
            todayRecordsForAssistant = todayRecords,
        )
        assertEquals(BackgroundGateReason.GLOBAL_PAUSED, globalPaused.reason)

        val assistantPaused = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.SUMMARY,
            policy = policy.copy(backgroundPaused = true),
            globalBackgroundPaused = false,
            modelAvailable = true,
            todayRecordsForAssistant = todayRecords,
        )
        assertEquals(BackgroundGateReason.ASSISTANT_PAUSED, assistantPaused.reason)

        val workTypeDisabled = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.PROACTIVE,
            policy = policy,
            globalBackgroundPaused = false,
            modelAvailable = true,
            todayRecordsForAssistant = todayRecords,
        )
        assertEquals(BackgroundGateReason.WORK_TYPE_DISABLED, workTypeDisabled.reason)

        val modelUnavailable = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.SUMMARY,
            policy = policy,
            globalBackgroundPaused = false,
            modelAvailable = false,
            todayRecordsForAssistant = todayRecords,
        )
        assertEquals(BackgroundGateReason.MODEL_UNAVAILABLE, modelUnavailable.reason)

        // 达到请求上限
        val secondRequestOmitted = todayRecords + recordBackgroundUsage(
            attempt = UsageAttemptKey("r-2"),
            workType = BackgroundWorkType.BACKFILL,
            route = routeA,
            triggerReason = "backfill",
            usage = TokenUsageMeasurement(TokenUsageStatus.PROVIDER_OMITTED),
            recordedAtMs = 200L,
        )
        val reqLimitHit = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.SUMMARY,
            policy = policy,
            globalBackgroundPaused = false,
            modelAvailable = true,
            todayRecordsForAssistant = secondRequestOmitted,
        )
        assertFalse(reqLimitHit.allowed)
        assertEquals(BackgroundGateReason.DAILY_REQUEST_QUOTA_REACHED, reqLimitHit.reason)
        assertEquals(0, reqLimitHit.remainingRequests)
        assertEquals(400L, reqLimitHit.remainingTokens)

        // 达到 Token 上限
        val tokenLimitHit = evaluateBackgroundCallGate(
            workType = BackgroundWorkType.SUMMARY,
            policy = policy.copy(dailyRequestLimit = 10, dailyTokenLimit = 600L),
            globalBackgroundPaused = false,
            modelAvailable = true,
            todayRecordsForAssistant = todayRecords,
        )
        assertFalse(tokenLimitHit.allowed)
        assertEquals(BackgroundGateReason.DAILY_TOKEN_QUOTA_REACHED, tokenLimitHit.reason)
        assertEquals(0L, tokenLimitHit.remainingTokens)
    }

    @Test
    fun `memory runtime snapshot reports truthful status precedence and preserves last real success`() {
        val paused = resolveMemoryRuntimeSnapshot(
            MemoryRuntimeInput(
                globalMemoryPaused = true,
                assistantMemoryPaused = false,
                hasAvailableModel = false,
                isConsolidating = true,
                activeErrorMessage = "timeout",
            ),
        )
        assertEquals(MemoryRuntimeStatus.PAUSED, paused.status)

        val noModel = resolveMemoryRuntimeSnapshot(
            MemoryRuntimeInput(
                globalMemoryPaused = false,
                assistantMemoryPaused = false,
                hasAvailableModel = false,
                isConsolidating = false,
                lastSuccess = LastConsolidationSuccess(1_000L, "old-model", "session-1"),
            ),
        )
        assertEquals(MemoryRuntimeStatus.MODEL_UNAVAILABLE, noModel.status)
        assertEquals(1_000L, noModel.lastSuccessAtMs)

        val consolidating = resolveMemoryRuntimeSnapshot(
            MemoryRuntimeInput(
                globalMemoryPaused = false,
                assistantMemoryPaused = false,
                hasAvailableModel = true,
                isConsolidating = true,
                pendingConsolidationCount = 3,
            ),
        )
        assertEquals(MemoryRuntimeStatus.CONSOLIDATING, consolidating.status)
        assertEquals(3, consolidating.pendingConsolidationCount)

        val errored = resolveMemoryRuntimeSnapshot(
            MemoryRuntimeInput(
                globalMemoryPaused = false,
                assistantMemoryPaused = false,
                hasAvailableModel = true,
                isConsolidating = false,
                lastSuccess = LastConsolidationSuccess(2_000L, "gpt-4o-mini", "session-ok"),
                activeErrorMessage = "HTTP 401 api_key=sk-secret99999999",
            ),
        )
        assertEquals(MemoryRuntimeStatus.ERROR, errored.status)
        assertEquals(2_000L, errored.lastSuccessAtMs)
        assertEquals("session-ok", errored.lastSuccessSource)
        assertFalse(errored.lastErrorSummary.orEmpty().contains("sk-secret99999999"))

        val idle = resolveMemoryRuntimeSnapshot(
            MemoryRuntimeInput(
                globalMemoryPaused = false,
                assistantMemoryPaused = false,
                hasAvailableModel = true,
                isConsolidating = false,
                lastSuccess = LastConsolidationSuccess(3_000L, "gpt-4o-mini", "session-latest"),
            ),
        )
        assertEquals(MemoryRuntimeStatus.IDLE, idle.status)
        assertNull(idle.lastErrorSummary)
    }
}
