package io.zer0.muse.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerAndRoutineContractTest {

    @Test
    fun `classifyRunTiming distinguishes on-time missed-past-window and dry-run test`() {
        val scheduled = 1_700_000_000_000L
        val tolerance = 60_000L

        assertEquals(
            RoutineRunStatus.ON_TIME,
            classifyRunTiming(
                scheduledAtMs = scheduled,
                actualStartedAtMs = scheduled + 15_000L,
                toleranceWindowMs = tolerance,
            ),
        )
        assertEquals(
            RoutineRunStatus.MISSED_PAST_WINDOW,
            classifyRunTiming(
                scheduledAtMs = scheduled,
                actualStartedAtMs = scheduled + 120_000L,
                toleranceWindowMs = tolerance,
            ),
        )
        assertEquals(
            RoutineRunStatus.MISSED_PAST_WINDOW,
            classifyRunTiming(
                scheduledAtMs = scheduled,
                actualStartedAtMs = null,
                toleranceWindowMs = tolerance,
            ),
        )
        assertEquals(
            RoutineRunStatus.DRY_RUN_TEST,
            classifyRunTiming(
                scheduledAtMs = scheduled,
                actualStartedAtMs = scheduled + 999_000L,
                toleranceWindowMs = tolerance,
                isDryRun = true,
            ),
        )
    }

    @Test
    fun `timelineRecord retains scheduled actualStarted and notified timestamps independently`() {
        val record = UnifiedRunTimelineRecord(
            runId = "run-1",
            ruleId = "rule-morning",
            assistantId = "assistant-daily",
            scheduledAtMs = 1_000L,
            actualStartedAtMs = 4_500L,
            notifiedAtMs = 5_200L,
            status = RoutineRunStatus.MISSED_PAST_WINDOW,
        )

        assertEquals(1_000L, record.scheduledAtMs)
        assertEquals(4_500L, record.actualStartedAtMs)
        assertEquals(5_200L, record.notifiedAtMs)
        assertEquals(RoutineRunStatus.MISSED_PAST_WINDOW, record.status)
    }

    @Test
    fun `reconcileInterruptedRun marks non-terminal runs unknown after process kill while preserving terminal runs`() {
        val inFlight = UnifiedRunTimelineRecord(
            runId = "run-live",
            ruleId = "rule-sync",
            assistantId = "assistant-1",
            scheduledAtMs = 10_000L,
            actualStartedAtMs = 10_050L,
            notifiedAtMs = null,
            status = RoutineRunStatus.ON_TIME,
            hasExternalSideEffects = true,
        )

        val killed = reconcileInterruptedRun(inFlight, processKilledBeforeCommit = true)
        assertEquals(RoutineRunStatus.UNKNOWN_AFTER_PROCESS_KILL, killed.status)
        assertTrue(killed.status.isTerminal)

        val completed = inFlight.copy(status = RoutineRunStatus.COMPLETED)
        assertEquals(RoutineRunStatus.COMPLETED, reconcileInterruptedRun(completed, true).status)

        val cancelled = inFlight.copy(status = RoutineRunStatus.CANCELLED)
        assertEquals(RoutineRunStatus.CANCELLED, reconcileInterruptedRun(cancelled, true).status)

        val failed = inFlight.copy(status = RoutineRunStatus.FAILED)
        assertEquals(RoutineRunStatus.FAILED, reconcileInterruptedRun(failed, true).status)
    }

    @Test
    fun `canAutoReplaySideEffects never blindly replays unknown after process kill or side-effecting failures`() {
        val base = UnifiedRunTimelineRecord(
            runId = "run-x",
            ruleId = "rule-webhook",
            assistantId = "assistant-ops",
            scheduledAtMs = 20_000L,
            actualStartedAtMs = 20_010L,
            notifiedAtMs = null,
            status = RoutineRunStatus.UNKNOWN_AFTER_PROCESS_KILL,
            hasExternalSideEffects = true,
        )

        assertFalse(canAutoReplaySideEffects(base))
        assertFalse(canAutoReplaySideEffects(base.copy(hasExternalSideEffects = false)))
        assertFalse(canAutoReplaySideEffects(base.copy(status = RoutineRunStatus.COMPLETED)))
        assertFalse(canAutoReplaySideEffects(base.copy(status = RoutineRunStatus.CANCELLED)))
        assertFalse(canAutoReplaySideEffects(base.copy(status = RoutineRunStatus.DRY_RUN_TEST)))
        assertFalse(canAutoReplaySideEffects(base.copy(status = RoutineRunStatus.FAILED, hasExternalSideEffects = true)))
        assertTrue(canAutoReplaySideEffects(base.copy(status = RoutineRunStatus.FAILED, hasExternalSideEffects = false)))
    }

    @Test
    fun `eventTriggerLedger deduplicates repeated events across reconnect by triple key`() {
        val ledger = EventTriggerLedger()
        val firstEvent = ExternalTriggerEvent(
            sourceConnectorId = "feishu-bot",
            externalEventId = "evt-9001",
            targetRuleId = "rule-triage",
            receivedAtMs = 1_000L,
            filterScopeSummary = "channel=#alerts",
        )

        val firstDecision = ledger.evaluateAndRecord(firstEvent)
        assertEquals(
            EventTriggerDecision.Enqueued(
                key = EventTriggerKey("feishu-bot", "evt-9001", "rule-triage"),
                allowsProductionWrite = true,
            ),
            firstDecision,
        )

        // Same event replayed after network reconnect must be suppressed.
        val duplicateDecision = ledger.evaluateAndRecord(firstEvent.copy(receivedAtMs = 2_500L))
        assertEquals(
            EventTriggerDecision.DuplicateSuppressed(
                key = EventTriggerKey("feishu-bot", "evt-9001", "rule-triage"),
                firstSeenAtMs = 1_000L,
            ),
            duplicateDecision,
        )

        // Different target rule or different connector is a distinct key and enqueues independently.
        val otherRuleDecision = ledger.evaluateAndRecord(firstEvent.copy(targetRuleId = "rule-archive"))
        assertTrue(otherRuleDecision is EventTriggerDecision.Enqueued)
        assertEquals(2, ledger.recordedCount())
    }

    @Test
    fun `eventTriggerLedger blocks dry-run preview from production writes without polluting ledger`() {
        val ledger = EventTriggerLedger()
        val previewEvent = ExternalTriggerEvent(
            sourceConnectorId = "tasker",
            externalEventId = "evt-sample-1",
            targetRuleId = "rule-home",
            receivedAtMs = 3_000L,
            isDryRunPreview = true,
            filterScopeSummary = "wifi=HomeNet",
        )

        val previewDecision = ledger.evaluateAndRecord(previewEvent)
        assertEquals(
            EventTriggerDecision.PreviewOnlyNoWrite(
                key = EventTriggerKey("tasker", "evt-sample-1", "rule-home"),
                filterScopeSummary = "wifi=HomeNet",
            ),
            previewDecision,
        )
        assertFalse(ledger.hasProcessed(EventTriggerKey("tasker", "evt-sample-1", "rule-home")))
        assertEquals(0, ledger.recordedCount())

        // Subsequent real production event with the same ID must still enqueue cleanly.
        val liveDecision = ledger.evaluateAndRecord(previewEvent.copy(isDryRunPreview = false, receivedAtMs = 4_000L))
        assertTrue(liveDecision is EventTriggerDecision.Enqueued)
        assertEquals(1, ledger.recordedCount())
    }

    @Test
    fun `eventTriggerLedger enforces capacity bound and clears entries per connector`() {
        val ledger = EventTriggerLedger(maxEntries = 2)
        ledger.evaluateAndRecord(ExternalTriggerEvent("conn-a", "e1", "r1", 10L))
        ledger.evaluateAndRecord(ExternalTriggerEvent("conn-a", "e2", "r1", 20L))
        ledger.evaluateAndRecord(ExternalTriggerEvent("conn-b", "e3", "r1", 30L))

        assertEquals(2, ledger.recordedCount())
        assertFalse(ledger.hasProcessed(EventTriggerKey("conn-a", "e1", "r1")))
        assertTrue(ledger.hasProcessed(EventTriggerKey("conn-a", "e2", "r1")))
        assertTrue(ledger.hasProcessed(EventTriggerKey("conn-b", "e3", "r1")))

        val removed = ledger.clearForConnector("conn-a")
        assertEquals(1, removed)
        assertEquals(1, ledger.recordedCount())
        assertTrue(ledger.hasProcessed(EventTriggerKey("conn-b", "e3", "r1")))
    }

    @Test
    fun `routineWakeupGuard stops autonomous loop after three consecutive no-progress wakeups`() {
        var clock = 100L
        val guard = RoutineWakeupGuard(nowMs = { clock })

        val first = guard.recordWakeup("routine-1", madeProgress = false)
        assertEquals(1, first.consecutiveNoProgressCount)
        assertFalse(first.stoppedByCircuitBreaker)
        assertEquals(WakeupLoopAction.CONTINUE, first.action)

        clock = 200L
        val second = guard.recordWakeup("routine-1", madeProgress = false)
        assertEquals(2, second.consecutiveNoProgressCount)
        assertFalse(second.stoppedByCircuitBreaker)
        assertEquals(WakeupLoopAction.CONTINUE, second.action)

        clock = 300L
        val third = guard.recordWakeup("routine-1", madeProgress = false)
        assertEquals(3, third.consecutiveNoProgressCount)
        assertTrue(third.stoppedByCircuitBreaker)
        assertEquals(WakeupLoopAction.STOPPED_NO_PROGRESS_LIMIT, third.action)
        assertEquals(300L, third.lastEvaluatedAtMs)
    }

    @Test
    fun `routineWakeupGuard resets streak on progress and manual reset`() {
        val guard = RoutineWakeupGuard(nowMs = { 500L })

        guard.recordWakeup("routine-2", madeProgress = false)
        guard.recordWakeup("routine-2", madeProgress = false)
        val afterProgress = guard.recordWakeup("routine-2", madeProgress = true)
        assertEquals(0, afterProgress.consecutiveNoProgressCount)
        assertFalse(afterProgress.stoppedByCircuitBreaker)
        assertEquals(WakeupLoopAction.CONTINUE, afterProgress.action)

        repeat(3) { guard.recordWakeup("routine-2", madeProgress = false) }
        assertTrue(guard.stateOf("routine-2").stoppedByCircuitBreaker)

        val reset = guard.reset("routine-2")
        assertEquals(0, reset.consecutiveNoProgressCount)
        assertFalse(reset.stoppedByCircuitBreaker)
        assertEquals(WakeupLoopAction.CONTINUE, reset.action)
    }

    @Test
    fun `routineWakeupGuard reports device and OS restriction state without inflating no-progress count`() {
        val guard = RoutineWakeupGuard(nowMs = { 900L })

        guard.recordWakeup("routine-3", madeProgress = false)
        val restricted = guard.recordWakeup(
            ruleId = "routine-3",
            madeProgress = false,
            deviceRestriction = DeviceRestrictionState.BACKGROUND_RESTRICTED,
        )

        assertEquals(WakeupLoopAction.DEFERRED_DEVICE_RESTRICTED, restricted.action)
        assertEquals(DeviceRestrictionState.BACKGROUND_RESTRICTED, restricted.deviceRestriction)
        assertEquals(1, restricted.consecutiveNoProgressCount)
        assertFalse(restricted.stoppedByCircuitBreaker)

        val doze = guard.recordWakeup(
            ruleId = "routine-3",
            madeProgress = false,
            deviceRestriction = DeviceRestrictionState.DOZE_OR_STANDBY,
        )
        assertEquals(DeviceRestrictionState.DOZE_OR_STANDBY, doze.deviceRestriction)
        assertEquals(WakeupLoopAction.DEFERRED_DEVICE_RESTRICTED, doze.action)
    }

    @Test
    fun `resolveBackgroundPermissionDecision honors denied pending inherited and unknown capabilities`() {
        val summary = InheritedPermissionSummary(
            ruleId = "rule-digest",
            source = PermissionInheritanceSource.ASSISTANT_PROFILE,
            inheritedCapabilities = setOf("web.read", "note.write", "mail.send"),
            pendingCapabilities = setOf("note.write"),
            deniedCapabilities = setOf("mail.send"),
            settingsRouteId = "settings/automation",
        )

        assertEquals(PermissionInheritanceSource.ASSISTANT_PROFILE, summary.source)
        assertEquals("settings/automation", summary.settingsRouteId)
        assertEquals(BackgroundPermissionDecision.GRANTED, resolveBackgroundPermissionDecision(summary, "web.read"))
        assertEquals(
            BackgroundPermissionDecision.PENDING_APPROVAL,
            resolveBackgroundPermissionDecision(summary, "note.write"),
        )
        assertEquals(BackgroundPermissionDecision.DENIED, resolveBackgroundPermissionDecision(summary, "mail.send"))
        assertEquals(
            BackgroundPermissionDecision.PENDING_APPROVAL,
            resolveBackgroundPermissionDecision(summary, "shell.exec"),
        )
    }

    @Test
    fun `selectRunForContinuation anchors to chosen historical failed or succeeded run rather than next schedule`() {
        val run1Failed = UnifiedRunTimelineRecord(
            runId = "run-01",
            ruleId = "rule-briefing",
            assistantId = "assistant-editor",
            scheduledAtMs = 10_000L,
            actualStartedAtMs = 10_020L,
            notifiedAtMs = 10_500L,
            status = RoutineRunStatus.FAILED,
        )
        val run2Completed = UnifiedRunTimelineRecord(
            runId = "run-02",
            ruleId = "rule-briefing",
            assistantId = "assistant-editor",
            scheduledAtMs = 20_000L,
            actualStartedAtMs = 20_015L,
            notifiedAtMs = 20_400L,
            status = RoutineRunStatus.COMPLETED,
        )
        val nextScheduledAtMs = 30_000L
        val history = listOf(run1Failed, run2Completed)

        val fromFailed = selectRunForContinuation(history, targetRunId = "run-01")
        assertNotNull(fromFailed)
        assertEquals(
            RunContinuationRef(
                assistantId = "assistant-editor",
                ruleId = "rule-briefing",
                runId = "run-01",
                runTimestampMs = 10_020L,
                outcome = RoutineRunStatus.FAILED,
            ),
            fromFailed,
        )
        assertNotEquals(nextScheduledAtMs, fromFailed?.runTimestampMs)

        val fromCompleted = selectRunForContinuation(history, targetRunId = "run-02")
        assertEquals(
            RunContinuationRef(
                assistantId = "assistant-editor",
                ruleId = "rule-briefing",
                runId = "run-02",
                runTimestampMs = 20_015L,
                outcome = RoutineRunStatus.COMPLETED,
            ),
            fromCompleted,
        )
    }

    @Test
    fun `buildRunContinuationRef falls back to scheduled timestamp when missed run never started`() {
        val missed = UnifiedRunTimelineRecord(
            runId = "run-missed",
            ruleId = "rule-alert",
            assistantId = "assistant-ops",
            scheduledAtMs = 50_000L,
            actualStartedAtMs = null,
            notifiedAtMs = null,
            status = RoutineRunStatus.MISSED_PAST_WINDOW,
        )

        val ref = buildRunContinuationRef(missed)
        assertEquals(50_000L, ref.runTimestampMs)
        assertEquals(RoutineRunStatus.MISSED_PAST_WINDOW, ref.outcome)
    }

    @Test
    fun `deviceDisplayName shows the actual device and falls back when unavailable`() {
        assertEquals("Google Pixel 7", deviceDisplayName("Google", "Pixel 7", "Current device"))
        assertEquals("Google Pixel 7", deviceDisplayName("Google", "Google Pixel 7", "Current device"))
        assertEquals("Google Pixel 7", deviceDisplayName("google", "Google Pixel 7", "Current device"))
        assertEquals("Google", deviceDisplayName("Google", null, "Current device"))
        assertEquals("Current device", deviceDisplayName(null, "  ", "Current device"))
    }

    @Test
    fun `selectRunForContinuation returns null when target run is absent from history`() {
        val ref = selectRunForContinuation(emptyList(), targetRunId = "run-missing")
        assertNull(ref)
    }
}
