package io.zer0.muse.diagnostic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickEntryAndDeviceContextContractTest {

    @Test
    fun `quick entry validates target assistant hides lockscreen private content and recovers expired draft`() {
        val lockedDecision = QuickEntryLaunchContract.evaluateLaunch(
            QuickEntryLaunchRequest(
                targetAssistantId = "assistant-main",
                targetSessionId = "sess-main",
                availableAssistantIds = setOf("assistant-main"),
                isDeviceLocked = true,
                pendingDraftText = "帮我总结今天的会议纪要",
                draftSavedAtMs = 1_000L,
                nowMs = 1_000L + 45L * 60L * 1000L,
                draftTtlMs = 30L * 60L * 1000L,
            ),
        )
        assertEquals(QuickEntryTargetStatus.READY, lockedDecision.targetStatus)
        assertTrue(lockedDecision.canOpenTargetSession)
        assertFalse(lockedDecision.showPrivateContent)
        assertTrue(lockedDecision.requireUnlockForHistory)
        check(lockedDecision.draftState is QuickAskDraftState.ExpiredRecoverable)
        assertEquals("帮我总结今天的会议纪要", lockedDecision.draftState.recoverableText)
        assertEquals("sess-main", lockedDecision.draftState.targetSessionId)

        val missingAssistant = QuickEntryLaunchContract.evaluateLaunch(
            QuickEntryLaunchRequest(
                targetAssistantId = "deleted-assistant",
                targetSessionId = "sess-orphan",
                availableAssistantIds = setOf("assistant-main"),
            ),
        )
        assertEquals(QuickEntryTargetStatus.ASSISTANT_MISSING, missingAssistant.targetStatus)
        assertFalse(missingAssistant.canOpenTargetSession)
        assertNull(missingAssistant.resolvedSessionId)
        assertTrue(missingAssistant.shouldOfferRebuildShortcut)
    }

    @Test
    fun `quick entry cancel never auto sends and preserves recoverable draft`() {
        val cancelled = QuickEntryLaunchContract.handleUserAction(
            action = QuickEntryUserAction.CANCEL_KEEP_DRAFT,
            draftText = "还没写完的提问",
            targetSessionId = "sess-main",
        )
        assertFalse(cancelled.autoSent)
        assertNull(cancelled.sentMessage)
        assertEquals("还没写完的提问", cancelled.preservedRecoverableDraft)
        assertEquals("sess-main", cancelled.returnToSessionId)

        val generatingDraft = QuickEntryLaunchContract.resolveQuickAskDraft(
            draftText = "追问下一条",
            draftSavedAtMs = 100L,
            nowMs = 200L,
            draftTtlMs = 60_000L,
            targetSessionId = "sess-main",
            sessionIsGenerating = true,
        )
        check(generatingDraft is QuickAskDraftState.HeldWhileGenerating)
        assertEquals("追问下一条", generatingDraft.recoverableText)
    }

    @Test
    fun `app update guard blocks downgrade abi mismatch and unopted beta channel`() {
        val downgrade = RuntimeRollbackGuard.validateAppUpdate(
            AppUpdateCandidate(
                installedVersionCode = 20730L,
                candidateVersionCode = 20729L,
                candidateAbi = "arm64-v8a",
                supportedDeviceAbis = listOf("arm64-v8a"),
                channel = UpdateReleaseChannel.STABLE,
                userOptedInBeta = false,
            ),
        )
        assertTrue(downgrade is AppUpdateValidationResult.BlockedDowngrade)

        val abiMismatch = RuntimeRollbackGuard.validateAppUpdate(
            AppUpdateCandidate(
                installedVersionCode = 20730L,
                candidateVersionCode = 20731L,
                candidateAbi = "x86_64",
                supportedDeviceAbis = listOf("arm64-v8a"),
                channel = UpdateReleaseChannel.STABLE,
                userOptedInBeta = false,
            ),
        )
        assertTrue(abiMismatch is AppUpdateValidationResult.BlockedAbiMismatch)

        val betaBlocked = RuntimeRollbackGuard.validateAppUpdate(
            AppUpdateCandidate(
                installedVersionCode = 20730L,
                candidateVersionCode = 20732L,
                candidateAbi = "arm64-v8a",
                supportedDeviceAbis = listOf("arm64-v8a"),
                channel = UpdateReleaseChannel.BETA,
                userOptedInBeta = false,
            ),
        )
        assertTrue(betaBlocked is AppUpdateValidationResult.BlockedBetaNotOptedIn)

        val eligible = RuntimeRollbackGuard.validateAppUpdate(
            AppUpdateCandidate(
                installedVersionCode = 20730L,
                candidateVersionCode = 20732L,
                candidateAbi = "arm64-v8a",
                supportedDeviceAbis = listOf("arm64-v8a", "armeabi-v7a"),
                channel = UpdateReleaseChannel.STABLE,
                userOptedInBeta = false,
            ),
        )
        assertTrue(eligible is AppUpdateValidationResult.Eligible)
    }

    @Test
    fun `runtime atomic pointer keeps previous healthy version active on checksum or self check failure`() {
        val healthy = RuntimePointerState(
            activeVersion = "rt-1.2.0",
            activeVersionCode = 120L,
            activeAbi = "arm64-v8a",
            previousHealthyVersion = "rt-1.1.0",
            previousHealthyVersionCode = 110L,
        )

        val checksumFailed = RuntimeRollbackGuard.commitRuntimeInstall(
            current = healthy,
            candidate = RuntimeCandidateInstall(
                version = "rt-1.3.0",
                versionCode = 130L,
                abi = "arm64-v8a",
                supportedDeviceAbis = listOf("arm64-v8a"),
                checksumVerified = false,
                selfCheckPassed = true,
            ),
        )
        check(checksumFailed is RuntimeCommitResult.RejectedKeptPreviousPointer)
        assertEquals(RuntimeInstallFailureStage.CHECKSUM_VERIFY, checksumFailed.failureStage)
        assertEquals("rt-1.2.0", checksumFailed.preservedPointer.activeVersion)

        val selfCheckFailed = RuntimeRollbackGuard.commitRuntimeInstall(
            current = healthy,
            candidate = RuntimeCandidateInstall(
                version = "rt-1.3.0",
                versionCode = 130L,
                abi = "arm64-v8a",
                supportedDeviceAbis = listOf("arm64-v8a"),
                checksumVerified = true,
                selfCheckPassed = false,
            ),
        )
        check(selfCheckFailed is RuntimeCommitResult.RejectedKeptPreviousPointer)
        assertEquals(RuntimeInstallFailureStage.SELF_CHECK, selfCheckFailed.failureStage)
        assertEquals("rt-1.2.0", selfCheckFailed.preservedPointer.activeVersion)

        val committed = RuntimeRollbackGuard.commitRuntimeInstall(
            current = healthy,
            candidate = RuntimeCandidateInstall(
                version = "rt-1.3.0",
                versionCode = 130L,
                abi = "arm64-v8a",
                supportedDeviceAbis = listOf("arm64-v8a"),
                checksumVerified = true,
                selfCheckPassed = true,
            ),
        )
        check(committed is RuntimeCommitResult.Committed)
        assertEquals("rt-1.3.0", committed.updatedPointer.activeVersion)
        assertEquals("rt-1.2.0", committed.updatedPointer.previousHealthyVersion)

        val rolledBack = RuntimeRollbackGuard.rollbackToPreviousHealthy(committed.updatedPointer)
        assertEquals("rt-1.2.0", rolledBack?.activeVersion)
    }

    @Test
    fun `diagnostic hang classifier separates background freeze main thread stall and missing logs`() {
        val bgFrozen = classifyDiagnosticHang(
            DiagnosticHangSample(
                logsAvailable = true,
                isAppForeground = false,
                osBackgroundFrozenDetected = true,
                wallClockJumpMs = 90_000L,
                cpuElapsedMs = 10L,
                mainThreadHeartbeatLagMs = 90_000L,
            ),
        )
        assertEquals(DiagnosticHangClassification.OS_BACKGROUND_FROZEN, bgFrozen)

        val fgStalled = classifyDiagnosticHang(
            DiagnosticHangSample(
                logsAvailable = true,
                isAppForeground = true,
                osBackgroundFrozenDetected = false,
                wallClockJumpMs = 7_500L,
                cpuElapsedMs = 6_800L,
                mainThreadHeartbeatLagMs = 7_500L,
            ),
        )
        assertEquals(DiagnosticHangClassification.MAIN_THREAD_STALLED, fgStalled)

        val missingLogs = classifyDiagnosticHang(
            DiagnosticHangSample(
                logsAvailable = false,
                isAppForeground = true,
                osBackgroundFrozenDetected = false,
                wallClockJumpMs = 12_000L,
                cpuElapsedMs = 12_000L,
                mainThreadHeartbeatLagMs = 12_000L,
            ),
        )
        assertEquals(DiagnosticHangClassification.LOGS_UNAVAILABLE, missingLogs)

        val healthy = classifyDiagnosticHang(
            DiagnosticHangSample(
                logsAvailable = true,
                isAppForeground = true,
                osBackgroundFrozenDetected = false,
                wallClockJumpMs = 200L,
                cpuElapsedMs = 180L,
                mainThreadHeartbeatLagMs = 200L,
            ),
        )
        assertEquals(DiagnosticHangClassification.HEALTHY, healthy)
    }

    @Test
    fun `device context guard enforces per source opt in ttl expiry and immediate purge on revoke`() {
        val guard = DeviceContextSnapshotGuard()

        assertTrue(
            guard.readSnapshot(DeviceContextSourceKind.CITY_WEATHER, "bot-1", 10_000L)
                is DeviceContextReadResult.DeniedNotOptedIn,
        )
        assertFalse(
            guard.storeSnapshot(
                DeviceContextSnapshot(
                    source = DeviceContextSourceKind.CITY_WEATHER,
                    summaryText = "杭州 22°C 多云",
                    capturedAtMs = 1_000L,
                    ttlMs = 60_000L,
                ),
            ),
        )

        guard.grantSource(DeviceContextSourceKind.CITY_WEATHER, allowedAssistantIds = setOf("bot-1"))
        guard.grantSource(DeviceContextSourceKind.HEALTH_SUMMARY)
        assertTrue(
            guard.storeSnapshot(
                DeviceContextSnapshot(
                    source = DeviceContextSourceKind.CITY_WEATHER,
                    summaryText = "杭州 22°C 多云",
                    capturedAtMs = 1_000L,
                    ttlMs = 60_000L,
                ),
            ),
        )
        assertTrue(
            guard.storeSnapshot(
                DeviceContextSnapshot(
                    source = DeviceContextSourceKind.HEALTH_SUMMARY,
                    summaryText = "今日步数 6800",
                    capturedAtMs = 1_000L,
                    ttlMs = 60_000L,
                ),
            ),
        )

        assertTrue(
            guard.readSnapshot(DeviceContextSourceKind.CITY_WEATHER, "bot-1", 20_000L)
                is DeviceContextReadResult.Available,
        )
        assertTrue(
            guard.readSnapshot(DeviceContextSourceKind.CITY_WEATHER, "bot-2", 20_000L)
                is DeviceContextReadResult.DeniedAssistantNotAuthorized,
        )
        assertTrue(
            guard.readSnapshot(DeviceContextSourceKind.CITY_WEATHER, "bot-1", 90_000L)
                is DeviceContextReadResult.Expired,
        )

        assertTrue(guard.revokeSource(DeviceContextSourceKind.HEALTH_SUMMARY))
        assertFalse(guard.hasCachedSnapshot(DeviceContextSourceKind.HEALTH_SUMMARY))
        assertTrue(guard.hasCachedSnapshot(DeviceContextSourceKind.CITY_WEATHER))

        val promptContext = guard.buildAuthorizedPromptContext(assistantId = "bot-1", nowMs = 20_000L)
        assertEquals(setOf(DeviceContextSourceKind.CITY_WEATHER), promptContext.keys)
    }

    @Test
    fun `continuous whole device activity tracking is explicitly blocked by policy`() {
        val guard = DeviceContextSnapshotGuard()
        for (kind in DeferredActivityTrackingKind.entries) {
            val decision = guard.evaluateActivityTrackingRequest(kind)
            assertFalse("Deferred tracking $kind must stay blocked", decision.allowed)
            assertTrue(decision.reason.contains("BLOCKED"))
        }
    }

    @Test
    fun `paired node compatibility lists affected capabilities while keeping compatible ones usable`() {
        val report = evaluatePairedNodeCompatibility(
            localProtocolVersion = 3,
            remoteProtocolVersion = 2,
            capabilityMinVersion = mapOf(
                "file_sync" to 1,
                "shell_exec" to 2,
                "browser_stream" to 3,
            ),
        )
        assertEquals(listOf("file_sync", "shell_exec"), report.compatibleCapabilities)
        assertEquals(listOf("browser_stream"), report.incompatibleCapabilities)
    }
}
