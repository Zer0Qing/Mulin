package io.zer0.muse.ui.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceFallbackAndReceiptContractTest {

    @Test
    fun `hold to send dispatches immediately on completed capture`() {
        val decision = resolveVoiceInputAction(
            mode = VoiceInputMode.HOLD_TO_SEND,
            outcome = VoiceCaptureOutcome.COMPLETED,
            recognizedText = "  今天下午三点提醒我开会  ",
            existingDraft = "草稿",
            source = VoiceTriggerSource.TOUCH_COMPOSER,
        )
        check(decision is VoiceInputDecision.SendImmediately)
        assertEquals("今天下午三点提醒我开会", decision.transcript)
        assertEquals(VoiceTriggerSource.TOUCH_COMPOSER, decision.source)
    }

    @Test
    fun `dictate to edit populates editable preview without auto sending`() {
        val decision = resolveVoiceInputAction(
            mode = VoiceInputMode.DICTATE_TO_EDIT,
            outcome = VoiceCaptureOutcome.COMPLETED,
            recognizedText = "补充明天的日程",
            existingDraft = "待办：",
            source = VoiceTriggerSource.HARDWARE_SHORTCUT,
        )
        check(decision is VoiceInputDecision.PopulateEditablePreview)
        assertEquals("待办： 补充明天的日程", decision.editableDraft)
        assertEquals("补充明天的日程", decision.rawTranscript)
        assertFalse(decision.shouldAutoSend)
    }

    @Test
    fun `slide up cancel guarantees zero messages and preserves existing draft`() {
        val decision = resolveVoiceInputAction(
            mode = VoiceInputMode.HOLD_TO_SEND,
            outcome = VoiceCaptureOutcome.SLIDE_UP_CANCELLED,
            recognizedText = "误录的文本",
            existingDraft = "原本正在编辑的内容",
        )
        check(decision is VoiceInputDecision.CancelledPreserveDraft)
        assertEquals(VoiceCancelReason.USER_SLIDE_UP_CANCEL, decision.reason)
        assertEquals("原本正在编辑的内容", decision.preservedDraft)
        assertEquals(0, decision.sentMessageCount)
        assertFalse(decision.spawnedBackgroundTask)
    }

    @Test
    fun `mic permission denied cancels safely without losing draft`() {
        val decision = resolveVoiceInputAction(
            mode = VoiceInputMode.DICTATE_TO_EDIT,
            outcome = VoiceCaptureOutcome.PERMISSION_DENIED,
            recognizedText = "",
            existingDraft = "重要草稿",
            source = VoiceTriggerSource.HARDWARE_SHORTCUT,
        )
        check(decision is VoiceInputDecision.CancelledPreserveDraft)
        assertEquals(VoiceCancelReason.MIC_PERMISSION_DENIED, decision.reason)
        assertEquals("重要草稿", decision.preservedDraft)
        assertEquals(0, decision.sentMessageCount)
        assertFalse(decision.spawnedBackgroundTask)
    }

    @Test
    fun `post process failure preserves raw editable transcript`() {
        val result = resolveTranscriptPostProcess(
            rawTranscript = "原始识别内容保留",
            postProcessedText = null,
            postProcessError = "TIMEOUT",
        )
        assertEquals("原始识别内容保留", result.visibleText)
        assertEquals("原始识别内容保留", result.rawTranscript)
        assertFalse(result.usedPostProcessedText)
        assertTrue(result.canEditAndSend)
        assertEquals("TIMEOUT", result.postProcessError)
    }

    @Test
    fun `cloud streaming falls back to confirmed offline model when network is lost`() {
        val decision = resolveVoiceFallback(
            VoiceFallbackRequest(
                preferredAsrMode = AsrEngineMode.CLOUD_STREAMING,
                micPermissionGranted = true,
                networkAvailable = false,
                localOfflineModelReady = true,
                cloudStreamingReady = false,
                recordThenTranscribeReady = true,
                voiceReplyEnabledForAssistant = true,
                ttsReady = true,
                configuredVoice = VoiceProfileConfig("voice-alpha", VoiceProfileSource.ASSISTANT_OVERRIDE),
                consent = VoicePrivacyConsent(cloudAudioUploadApproved = true),
                activeTaskId = "task-42",
                existingDraft = "保留草稿",
            ),
        )
        assertTrue(decision.canCaptureVoice)
        assertEquals(AsrEngineMode.LOCAL_OFFLINE, decision.effectiveAsrMode)
        assertEquals(VoiceFallbackReason.CLOUD_UNAVAILABLE_FALLBACK_OFFLINE, decision.asrFallbackReason)
        assertTrue(decision.deliverAsText)
        assertEquals("task-42", decision.preservedTaskId)
        assertEquals("保留草稿", decision.preservedDraft)
    }

    @Test
    fun `cloud streaming blocks audio upload without explicit consent`() {
        val decision = resolveVoiceFallback(
            VoiceFallbackRequest(
                preferredAsrMode = AsrEngineMode.CLOUD_STREAMING,
                micPermissionGranted = true,
                networkAvailable = true,
                localOfflineModelReady = false,
                cloudStreamingReady = true,
                recordThenTranscribeReady = true,
                voiceReplyEnabledForAssistant = false,
                ttsReady = false,
                consent = VoicePrivacyConsent(cloudAudioUploadApproved = false),
                activeTaskId = "task-consent",
                existingDraft = "未发草稿",
            ),
        )
        assertFalse(decision.canCaptureVoice)
        assertNull(decision.effectiveAsrMode)
        assertFalse(decision.cloudAudioUploadAllowed)
        assertEquals(VoiceFallbackReason.CLOUD_AUDIO_CONSENT_REQUIRED, decision.asrFallbackReason)
        assertTrue(decision.deliverAsText)
        assertEquals("task-consent", decision.preservedTaskId)
        assertEquals("未发草稿", decision.preservedDraft)
    }

    @Test
    fun `tts failure falls back to text without auto substituting voice profile`() {
        val decision = resolveVoiceFallback(
            VoiceFallbackRequest(
                preferredAsrMode = AsrEngineMode.RECORD_THEN_TRANSCRIBE,
                micPermissionGranted = true,
                networkAvailable = true,
                localOfflineModelReady = true,
                cloudStreamingReady = false,
                recordThenTranscribeReady = true,
                voiceReplyEnabledForAssistant = true,
                ttsReady = false,
                ttsFailureReason = "MODEL_QUOTA_EXCEEDED",
                configuredVoice = VoiceProfileConfig("custom-voice-01", VoiceProfileSource.ASSISTANT_OVERRIDE),
                activeTaskId = "task-99",
                existingDraft = "继续任务",
            ),
        )
        assertTrue(decision.canCaptureVoice)
        assertEquals(AsrEngineMode.RECORD_THEN_TRANSCRIBE, decision.effectiveAsrMode)
        assertFalse(decision.canPlayVoiceReply)
        assertTrue(decision.deliverAsText)
        assertFalse(decision.autoSubstitutedVoice)
        assertEquals("custom-voice-01", decision.configuredVoiceId)
        assertEquals(VoiceProfileSource.ASSISTANT_OVERRIDE, decision.configuredVoiceSource)
        assertEquals(VoiceFallbackReason.TTS_UNAVAILABLE_TEXT_ONLY, decision.ttsFallbackReason)
        assertEquals("MODEL_QUOTA_EXCEEDED", decision.ttsFailureDetail)
        assertEquals("task-99", decision.preservedTaskId)
    }

    @Test
    fun `live call readiness reports missing prerequisites and keeps text chat available`() {
        val result = evaluateLiveCallReadiness(
            LiveCallReadinessInput(
                entryExposedToUser = false,
                bidirectionalStreamingReady = false,
                micPermissionGranted = false,
                networkAvailable = true,
                cloudAudioUploadApproved = false,
            ),
        )
        assertFalse(result.canStartLiveCall)
        assertTrue(result.textChatRemainsAvailable)
        assertTrue(LiveCallMissingPrerequisite.ENTRY_HIDDEN in result.missingPrerequisites)
        assertTrue(LiveCallMissingPrerequisite.BIDIRECTIONAL_STREAM_UNAVAILABLE in result.missingPrerequisites)
        assertTrue(LiveCallMissingPrerequisite.MIC_PERMISSION_DENIED in result.missingPrerequisites)
        assertTrue(LiveCallMissingPrerequisite.CLOUD_AUDIO_CONSENT_MISSING in result.missingPrerequisites)
    }

    @Test
    fun `call receipt ledger enforces separate summary and verbatim consent and deduplicates saves`() {
        val ledger = CallReceiptLedger()
        val payload = CallReceiptPayload(
            receiptId = "rcpt-1",
            callId = "call-100",
            sessionId = "sess-a",
            linkedTaskId = "task-77",
            alias = "项目同步通话",
            sourceLabel = "语音回执",
            summaryText = "确认了周五发布清单",
            verbatimTranscript = "用户：周五发布吗？助手：是的，已核对。",
            createdAtMs = 1_700_000_000_000L,
        )

        val blocked = ledger.saveIdempotent(
            payload = payload,
            consent = VoicePrivacyConsent(
                callSummaryPersistenceApproved = false,
                verbatimTranscriptApproved = false,
            ),
        )
        assertTrue(blocked is CallReceiptSaveResult.BlockedByConsent)
        assertTrue(ledger.listForSession("sess-a").isEmpty())

        val summaryOnly = ledger.saveIdempotent(
            payload = payload,
            consent = VoicePrivacyConsent(
                callSummaryPersistenceApproved = true,
                verbatimTranscriptApproved = false,
            ),
        )
        check(summaryOnly is CallReceiptSaveResult.Saved)
        val savedReceipt = summaryOnly.receipt
        assertEquals("确认了周五发布清单", savedReceipt.summaryText)
        assertNull(savedReceipt.verbatimTranscript)
        assertEquals("task-77", savedReceipt.linkedTaskId)

        val duplicate = ledger.saveIdempotent(
            payload = payload.copy(receiptId = "rcpt-1-dup-card"),
            consent = VoicePrivacyConsent(
                callSummaryPersistenceApproved = true,
                verbatimTranscriptApproved = true,
            ),
        )
        assertTrue(duplicate is CallReceiptSaveResult.AlreadySaved)
        assertEquals(1, ledger.listForSession("sess-a").size)
    }

    @Test
    fun `polish keeps names code and numbers and refuses rewritten ones`() {
        val kept = resolveTranscriptPostProcess(
            rawTranscript = "把 v2.1 发给张三，房间号 3021，调用 send_voice()",
            postProcessedText = "把 v2.1 发给张三，房间号 3021，调用 send_voice()。",
            postProcessError = null,
        )
        assertTrue(kept.usedPostProcessedText)
        assertFalse(kept.protectedContentRewritten)
        assertEquals("把 v2.1 发给张三，房间号 3021，调用 send_voice()。", kept.visibleText)

        val rewritten = resolveTranscriptPostProcess(
            rawTranscript = "把 v2.1 发给张三，房间号 3021，调用 send_voice()",
            postProcessedText = "把 v2.2 发给张三，房间号 3022，调用 sendVoice()。",
            postProcessError = null,
        )
        assertTrue(rewritten.protectedContentRewritten)
        assertFalse(rewritten.usedPostProcessedText)
        assertEquals("把 v2.1 发给张三，房间号 3021，调用 send_voice()", rewritten.visibleText)
        assertTrue(rewritten.canEditAndSend)
        assertEquals("PROTECTED_CONTENT_REWRITTEN", rewritten.postProcessError)
    }

    @Test
    fun `non streaming model and missing tts block a blank call but keep text and dictation`() {
        val modelBlocked = evaluateLiveCallReadiness(
            LiveCallReadinessInput(
                entryExposedToUser = true,
                bidirectionalStreamingReady = true,
                micPermissionGranted = true,
                networkAvailable = true,
                cloudAudioUploadApproved = true,
                streamingModelConfigured = false,
                ttsReady = true,
            ),
        )
        assertFalse(modelBlocked.canStartLiveCall)
        assertTrue(LiveCallMissingPrerequisite.STREAMING_MODEL_UNAVAILABLE in modelBlocked.missingPrerequisites)
        assertTrue(modelBlocked.textChatRemainsAvailable)
        assertTrue(modelBlocked.dictationOnlyFallbackAvailable)
        assertTrue(modelBlocked.captionsOnlyFallbackAvailable)

        val ttsBlocked = evaluateLiveCallReadiness(
            LiveCallReadinessInput(
                entryExposedToUser = true,
                bidirectionalStreamingReady = true,
                micPermissionGranted = true,
                networkAvailable = true,
                cloudAudioUploadApproved = true,
                ttsReady = false,
            ),
        )
        assertFalse(ttsBlocked.canStartLiveCall)
        assertTrue(LiveCallMissingPrerequisite.TTS_UNAVAILABLE in ttsBlocked.missingPrerequisites)
        assertTrue(ttsBlocked.textChatRemainsAvailable)
    }

    @Test
    fun `clearing verbatim transcript preserves summary and linked task`() {
        val ledger = CallReceiptLedger()
        val payload = CallReceiptPayload(
            receiptId = "rcpt-2",
            callId = "call-200",
            sessionId = "sess-b",
            linkedTaskId = "task-88",
            alias = "复盘通话",
            sourceLabel = "通话笔记",
            summaryText = "复盘结论",
            verbatimTranscript = "完整逐字稿内容",
            createdAtMs = 1_700_000_100_000L,
        )
        ledger.saveIdempotent(
            payload = payload,
            consent = VoicePrivacyConsent(
                callSummaryPersistenceApproved = true,
                verbatimTranscriptApproved = true,
            ),
        )

        val cleared = ledger.clearVerbatimTranscript("sess-b", "rcpt-2")
        assertNull(cleared?.verbatimTranscript)
        assertEquals("复盘结论", cleared?.summaryText)
        assertEquals("task-88", cleared?.linkedTaskId)
        assertEquals("复盘通话", cleared?.alias)
    }
}
