package io.zer0.muse.ui.speech

/**
 * 语音输入交互模式：区分说完即发送与听写后可编辑。
 */
enum class VoiceInputMode {
    /** 按住说话，松手后进入发送流程（未取消时）。 */
    HOLD_TO_SEND,

    /** 听写转成文字，结果先进入可编辑预览，由用户确认后再发送。 */
    DICTATE_TO_EDIT,
}

/**
 * 语音识别引擎类型，用于向界面明确当前生效的识别路径。
 */
enum class AsrEngineMode {
    /** 本机离线识别模型，不上传原始音频。 */
    LOCAL_OFFLINE,

    /** 云端流式识别，需要网络与显式音频上传授权。 */
    CLOUD_STREAMING,

    /** 录完后离线或云端一次性转写，再进入可选文本整理。 */
    RECORD_THEN_TRANSCRIBE,
}

/**
 * 触发语音录制的入口来源。
 */
enum class VoiceTriggerSource {
    TOUCH_COMPOSER,
    HARDWARE_SHORTCUT,
    SETTINGS_TOUCH_ENTRY,
}

/**
 * 录音手势结束原因。
 */
enum class VoiceCaptureOutcome {
    COMPLETED,
    SLIDE_UP_CANCELLED,
    PERMISSION_DENIED,
    CAPTURE_ERROR,
}

/**
 * 语音输入结束后的处理决策，保证取消或权限被拒时零消息发出且原草稿不丢失。
 */
sealed interface VoiceInputDecision {
    /** 仅用于 [VoiceInputMode.HOLD_TO_SEND] 正常完成且有有效内容时直接发送。 */
    data class SendImmediately(
        val transcript: String,
        val source: VoiceTriggerSource,
    ) : VoiceInputDecision

    /** 写入可编辑预览/草稿，不自动发送，不另起后台任务。 */
    data class PopulateEditablePreview(
        val editableDraft: String,
        val rawTranscript: String,
        val shouldAutoSend: Boolean = false,
    ) : VoiceInputDecision

    /** 取消或失败后的安全终止：零消息发送，完整保留原有草稿。 */
    data class CancelledPreserveDraft(
        val preservedDraft: String,
        val reason: VoiceCancelReason,
        val sentMessageCount: Int = 0,
        val spawnedBackgroundTask: Boolean = false,
    ) : VoiceInputDecision
}

enum class VoiceCancelReason {
    USER_SLIDE_UP_CANCEL,
    MIC_PERMISSION_DENIED,
    EMPTY_TRANSCRIPT,
    CAPTURE_FAILED,
}

/**
 * 统一判定按住说话、听写预览与上滑取消行为。
 *
 * - 上滑取消、麦克风权限拒绝、录制异常一律返回 [VoiceInputDecision.CancelledPreserveDraft]，
 *   确保不发送任何消息、不触发后台任务，也不覆盖用户已有输入草稿。
 * - [VoiceInputMode.DICTATE_TO_EDIT] 模式永远落入可编辑预览，由用户主动确认发送。
 */
fun resolveVoiceInputAction(
    mode: VoiceInputMode,
    outcome: VoiceCaptureOutcome,
    recognizedText: String,
    existingDraft: String,
    source: VoiceTriggerSource = VoiceTriggerSource.TOUCH_COMPOSER,
): VoiceInputDecision {
    when (outcome) {
        VoiceCaptureOutcome.SLIDE_UP_CANCELLED -> {
            return VoiceInputDecision.CancelledPreserveDraft(
                preservedDraft = existingDraft,
                reason = VoiceCancelReason.USER_SLIDE_UP_CANCEL,
            )
        }
        VoiceCaptureOutcome.PERMISSION_DENIED -> {
            return VoiceInputDecision.CancelledPreserveDraft(
                preservedDraft = existingDraft,
                reason = VoiceCancelReason.MIC_PERMISSION_DENIED,
            )
        }
        VoiceCaptureOutcome.CAPTURE_ERROR -> {
            return VoiceInputDecision.CancelledPreserveDraft(
                preservedDraft = existingDraft,
                reason = VoiceCancelReason.CAPTURE_FAILED,
            )
        }
        VoiceCaptureOutcome.COMPLETED -> {
            val cleaned = recognizedText.trim()
            if (cleaned.isEmpty()) {
                return VoiceInputDecision.CancelledPreserveDraft(
                    preservedDraft = existingDraft,
                    reason = VoiceCancelReason.EMPTY_TRANSCRIPT,
                )
            }
            return when (mode) {
                VoiceInputMode.HOLD_TO_SEND -> VoiceInputDecision.SendImmediately(
                    transcript = cleaned,
                    source = source,
                )
                VoiceInputMode.DICTATE_TO_EDIT -> {
                    val merged = if (existingDraft.isBlank()) {
                        cleaned
                    } else {
                        "${existingDraft.trimEnd()} $cleaned"
                    }
                    VoiceInputDecision.PopulateEditablePreview(
                        editableDraft = merged,
                        rawTranscript = cleaned,
                        shouldAutoSend = false,
                    )
                }
            }
        }
    }
}

/**
 * 录后转写与可选文本整理的结果：后处理失败时必须保留可见原始转写，允许继续编辑和发送。
 */
data class TranscriptPostProcessResult(
    val visibleText: String,
    val rawTranscript: String,
    val usedPostProcessedText: Boolean,
    val canEditAndSend: Boolean,
    val postProcessError: String?,
    /** 润色改动了数字、代码或英文专名时拒绝采用，原稿保持可编辑、可还原。 */
    val protectedContentRewritten: Boolean = false,
)

/** 原稿中必须逐字保留的片段：数字、代码/英文标识与符号串。 */
private val PROTECTED_TRANSCRIPT_TOKEN = Regex("[A-Za-z0-9_#@+\\-./]+")

internal fun protectedTranscriptTokens(text: String): List<String> =
    PROTECTED_TRANSCRIPT_TOKEN.findAll(text).map { it.value }.toList()

/** 润色结果必须按顺序完整保留原稿里的数字、代码与英文专名。 */
internal fun preservesProtectedTranscriptTokens(raw: String, polished: String): Boolean {
    val tokens = protectedTranscriptTokens(raw)
    if (tokens.isEmpty()) return true
    var cursor = 0
    for (token in tokens) {
        val index = polished.indexOf(token, cursor)
        if (index < 0) return false
        cursor = index + token.length
    }
    return true
}

fun resolveTranscriptPostProcess(
    rawTranscript: String,
    postProcessedText: String?,
    postProcessError: String?,
): TranscriptPostProcessResult {
    val normalizedRaw = rawTranscript.trim()
    val normalizedProcessed = postProcessedText?.trim().orEmpty()
    val rewritten = postProcessError == null && normalizedProcessed.isNotEmpty() &&
        !preservesProtectedTranscriptTokens(normalizedRaw, normalizedProcessed)
    val succeeded = postProcessError == null && normalizedProcessed.isNotEmpty() && !rewritten
    return if (rewritten) {
        TranscriptPostProcessResult(
            visibleText = normalizedRaw,
            rawTranscript = normalizedRaw,
            usedPostProcessedText = false,
            canEditAndSend = normalizedRaw.isNotEmpty(),
            postProcessError = "PROTECTED_CONTENT_REWRITTEN",
            protectedContentRewritten = true,
        )
    } else if (succeeded) {
        TranscriptPostProcessResult(
            visibleText = normalizedProcessed,
            rawTranscript = normalizedRaw,
            usedPostProcessedText = true,
            canEditAndSend = normalizedProcessed.isNotEmpty(),
            postProcessError = null,
        )
    } else {
        TranscriptPostProcessResult(
            visibleText = normalizedRaw,
            rawTranscript = normalizedRaw,
            usedPostProcessedText = false,
            canEditAndSend = normalizedRaw.isNotEmpty(),
            postProcessError = postProcessError ?: if (normalizedRaw.isNotEmpty()) {
                "POST_PROCESS_EMPTY_RESULT"
            } else {
                null
            },
        )
    }
}

/**
 * 语音隐私与留存的独立授权状态：云端音频上传、通话摘要、逐字原话各自独立开关。
 */
data class VoicePrivacyConsent(
    val cloudAudioUploadApproved: Boolean = false,
    val callSummaryPersistenceApproved: Boolean = false,
    val verbatimTranscriptApproved: Boolean = false,
)

/**
 * 音色配置来源，确保试听、播放与通话沿用明确配置，不发生静默替换。
 */
enum class VoiceProfileSource {
    GLOBAL_DEFAULT,
    ASSISTANT_OVERRIDE,
    CALL_EXPLICIT_OVERRIDE,
}

data class VoiceProfileConfig(
    val voiceId: String,
    val source: VoiceProfileSource,
    val previewUsesSameConfig: Boolean = true,
)

/**
 * ASR/TTS 就绪度与无声回退判定输入。
 */
data class VoiceFallbackRequest(
    val preferredAsrMode: AsrEngineMode,
    val micPermissionGranted: Boolean,
    val networkAvailable: Boolean,
    val localOfflineModelReady: Boolean,
    val cloudStreamingReady: Boolean,
    val recordThenTranscribeReady: Boolean,
    val voiceReplyEnabledForAssistant: Boolean,
    val ttsReady: Boolean,
    val ttsFailureReason: String? = null,
    val configuredVoice: VoiceProfileConfig? = null,
    val consent: VoicePrivacyConsent = VoicePrivacyConsent(),
    val activeTaskId: String? = null,
    val existingDraft: String = "",
)

/**
 * ASR 可用性与回退原因。
 */
enum class VoiceFallbackReason {
    NONE,
    MIC_PERMISSION_MISSING,
    CLOUD_AUDIO_CONSENT_REQUIRED,
    CLOUD_UNAVAILABLE_FALLBACK_OFFLINE,
    ASR_MODEL_UNAVAILABLE_TEXT_ONLY,
    TTS_DISABLED_FOR_ASSISTANT,
    TTS_UNAVAILABLE_TEXT_ONLY,
}

/**
 * 无声回退综合判定结果。
 *
 * 关键不变量：
 * 1. 麦克风权限缺失、识别模型缺失/超时或 TTS 失败时，始终保留文字交付能力（[deliverAsText] = true），
 *    且不丢弃 [preservedTaskId] 与 [preservedDraft]。
 * 2. TTS 失败时绝不自动替换音色（[autoSubstitutedVoice] 恒为 false），保留原 [configuredVoiceId]。
 * 3. 云端音频上传必须经过 [VoicePrivacyConsent.cloudAudioUploadApproved] 显式同意。
 */
data class VoiceFallbackDecision(
    val canCaptureVoice: Boolean,
    val effectiveAsrMode: AsrEngineMode?,
    val cloudAudioUploadAllowed: Boolean,
    val canPlayVoiceReply: Boolean,
    val deliverAsText: Boolean,
    val configuredVoiceId: String?,
    val configuredVoiceSource: VoiceProfileSource?,
    val autoSubstitutedVoice: Boolean,
    val preservedTaskId: String?,
    val preservedDraft: String,
    val asrFallbackReason: VoiceFallbackReason,
    val ttsFallbackReason: VoiceFallbackReason,
    val ttsFailureDetail: String?,
)

fun resolveVoiceFallback(request: VoiceFallbackRequest): VoiceFallbackDecision {
    val cloudUploadAllowed = request.consent.cloudAudioUploadApproved

    val asrOutcome: Pair<AsrEngineMode?, VoiceFallbackReason> = when {
        !request.micPermissionGranted -> null to VoiceFallbackReason.MIC_PERMISSION_MISSING
        else -> when (request.preferredAsrMode) {
            AsrEngineMode.LOCAL_OFFLINE -> {
                if (request.localOfflineModelReady) {
                    AsrEngineMode.LOCAL_OFFLINE to VoiceFallbackReason.NONE
                } else {
                    null to VoiceFallbackReason.ASR_MODEL_UNAVAILABLE_TEXT_ONLY
                }
            }
            AsrEngineMode.CLOUD_STREAMING -> {
                when {
                    !cloudUploadAllowed -> {
                        if (request.localOfflineModelReady) {
                            AsrEngineMode.LOCAL_OFFLINE to VoiceFallbackReason.CLOUD_AUDIO_CONSENT_REQUIRED
                        } else {
                            null to VoiceFallbackReason.CLOUD_AUDIO_CONSENT_REQUIRED
                        }
                    }
                    request.networkAvailable && request.cloudStreamingReady -> {
                        AsrEngineMode.CLOUD_STREAMING to VoiceFallbackReason.NONE
                    }
                    request.localOfflineModelReady -> {
                        AsrEngineMode.LOCAL_OFFLINE to VoiceFallbackReason.CLOUD_UNAVAILABLE_FALLBACK_OFFLINE
                    }
                    else -> {
                        null to VoiceFallbackReason.ASR_MODEL_UNAVAILABLE_TEXT_ONLY
                    }
                }
            }
            AsrEngineMode.RECORD_THEN_TRANSCRIBE -> {
                when {
                    request.localOfflineModelReady -> {
                        AsrEngineMode.RECORD_THEN_TRANSCRIBE to VoiceFallbackReason.NONE
                    }
                    request.recordThenTranscribeReady && request.networkAvailable && cloudUploadAllowed -> {
                        AsrEngineMode.RECORD_THEN_TRANSCRIBE to VoiceFallbackReason.NONE
                    }
                    request.recordThenTranscribeReady && !cloudUploadAllowed -> {
                        null to VoiceFallbackReason.CLOUD_AUDIO_CONSENT_REQUIRED
                    }
                    else -> {
                        null to VoiceFallbackReason.ASR_MODEL_UNAVAILABLE_TEXT_ONLY
                    }
                }
            }
        }
    }

    val (effectiveAsrMode, asrReason) = asrOutcome
    val canCaptureVoice = effectiveAsrMode != null

    val (canPlayVoiceReply, ttsReason, ttsDetail) = when {
        !request.voiceReplyEnabledForAssistant -> Triple(
            false,
            VoiceFallbackReason.TTS_DISABLED_FOR_ASSISTANT,
            null,
        )
        request.ttsReady && request.ttsFailureReason == null && request.configuredVoice != null -> Triple(
            true,
            VoiceFallbackReason.NONE,
            null,
        )
        else -> Triple(
            false,
            VoiceFallbackReason.TTS_UNAVAILABLE_TEXT_ONLY,
            request.ttsFailureReason ?: if (request.configuredVoice == null) {
                "VOICE_PROFILE_NOT_CONFIGURED"
            } else {
                "TTS_ENGINE_UNAVAILABLE"
            },
        )
    }

    return VoiceFallbackDecision(
        canCaptureVoice = canCaptureVoice,
        effectiveAsrMode = effectiveAsrMode,
        cloudAudioUploadAllowed = cloudUploadAllowed,
        canPlayVoiceReply = canPlayVoiceReply,
        deliverAsText = true,
        configuredVoiceId = request.configuredVoice?.voiceId,
        configuredVoiceSource = request.configuredVoice?.source,
        autoSubstitutedVoice = false,
        preservedTaskId = request.activeTaskId,
        preservedDraft = request.existingDraft,
        asrFallbackReason = asrReason,
        ttsFallbackReason = ttsReason,
        ttsFailureDetail = ttsDetail,
    )
}

/**
 * 实时双向语音通话入口就绪判定：仅在入口可达、双向流就绪且权限满足时允许开启，
 * 其余情况保留文字聊天与回执能力并列明缺失前提。
 */
data class LiveCallReadinessInput(
    val entryExposedToUser: Boolean,
    val bidirectionalStreamingReady: Boolean,
    val micPermissionGranted: Boolean,
    val networkAvailable: Boolean,
    val cloudAudioUploadApproved: Boolean,
    /** 供应商至少配置了一个支持流式输出的模型；只有非流式模型时不能拨通。 */
    val streamingModelConfigured: Boolean = true,
    /** 语音回复引擎可用；不可用时保留文字、听写与只看字幕。 */
    val ttsReady: Boolean = true,
)

enum class LiveCallMissingPrerequisite {
    ENTRY_HIDDEN,
    BIDIRECTIONAL_STREAM_UNAVAILABLE,
    MIC_PERMISSION_DENIED,
    NETWORK_UNAVAILABLE,
    CLOUD_AUDIO_CONSENT_MISSING,
    STREAMING_MODEL_UNAVAILABLE,
    TTS_UNAVAILABLE,
}

data class LiveCallReadinessResult(
    val canStartLiveCall: Boolean,
    val textChatRemainsAvailable: Boolean,
    val missingPrerequisites: List<LiveCallMissingPrerequisite>,
    val dictationOnlyFallbackAvailable: Boolean = true,
    val captionsOnlyFallbackAvailable: Boolean = true,
)

fun evaluateLiveCallReadiness(input: LiveCallReadinessInput): LiveCallReadinessResult {
    val missing = buildList {
        if (!input.entryExposedToUser) add(LiveCallMissingPrerequisite.ENTRY_HIDDEN)
        if (!input.bidirectionalStreamingReady) add(LiveCallMissingPrerequisite.BIDIRECTIONAL_STREAM_UNAVAILABLE)
        if (!input.micPermissionGranted) add(LiveCallMissingPrerequisite.MIC_PERMISSION_DENIED)
        if (!input.networkAvailable) add(LiveCallMissingPrerequisite.NETWORK_UNAVAILABLE)
        if (!input.cloudAudioUploadApproved) add(LiveCallMissingPrerequisite.CLOUD_AUDIO_CONSENT_MISSING)
        if (!input.streamingModelConfigured) add(LiveCallMissingPrerequisite.STREAMING_MODEL_UNAVAILABLE)
        if (!input.ttsReady) add(LiveCallMissingPrerequisite.TTS_UNAVAILABLE)
    }
    return LiveCallReadinessResult(
        canStartLiveCall = missing.isEmpty(),
        textChatRemainsAvailable = true,
        missingPrerequisites = missing,
    )
}

/**
 * 通话回执记录，绑定原会话、任务与来源别名，且摘要与逐字稿受独立授权控制。
 */
data class CallReceiptPayload(
    val receiptId: String,
    val callId: String,
    val sessionId: String,
    val linkedTaskId: String?,
    val alias: String,
    val sourceLabel: String,
    val summaryText: String?,
    val verbatimTranscript: String?,
    val createdAtMs: Long,
)

/**
 * 经隐私授权过滤后实际允许落盘的通话回执。
 */
data class PersistedCallReceipt(
    val receiptId: String,
    val callId: String,
    val sessionId: String,
    val linkedTaskId: String?,
    val alias: String,
    val sourceLabel: String,
    val summaryText: String?,
    val verbatimTranscript: String?,
    val createdAtMs: Long,
)

sealed interface CallReceiptSaveResult {
    data class Saved(val receipt: PersistedCallReceipt) : CallReceiptSaveResult
    data class AlreadySaved(val existing: PersistedCallReceipt) : CallReceiptSaveResult
    data class BlockedByConsent(val reason: String) : CallReceiptSaveResult
}

/**
 * 幂等通话回执账本：
 * - 同一 `(sessionId, receiptId)` 或同一 `(sessionId, callId)` 重复保存只写入一次；
 * - 摘要与逐字原话遵循各自独立授权，且支持单独清除逐字原话或摘要而不破坏任务回跳。
 */
class CallReceiptLedger {
    private val receiptsByKey = LinkedHashMap<String, PersistedCallReceipt>()
    private val keyBySessionAndCallId = LinkedHashMap<String, String>()

    fun saveIdempotent(
        payload: CallReceiptPayload,
        consent: VoicePrivacyConsent,
    ): CallReceiptSaveResult {
        val receiptKey = "${payload.sessionId}::${payload.receiptId}"
        val callKey = "${payload.sessionId}::call::${payload.callId}"

        receiptsByKey[receiptKey]?.let { return CallReceiptSaveResult.AlreadySaved(it) }
        keyBySessionAndCallId[callKey]?.let { existingKey ->
            receiptsByKey[existingKey]?.let { return CallReceiptSaveResult.AlreadySaved(it) }
        }

        val allowedSummary = if (consent.callSummaryPersistenceApproved) {
            payload.summaryText?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val allowedVerbatim = if (consent.verbatimTranscriptApproved) {
            payload.verbatimTranscript?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        if (allowedSummary == null && allowedVerbatim == null) {
            return CallReceiptSaveResult.BlockedByConsent(
                reason = "CALL_SUMMARY_AND_VERBATIM_NOT_APPROVED",
            )
        }

        val persisted = PersistedCallReceipt(
            receiptId = payload.receiptId,
            callId = payload.callId,
            sessionId = payload.sessionId,
            linkedTaskId = payload.linkedTaskId,
            alias = payload.alias,
            sourceLabel = payload.sourceLabel,
            summaryText = allowedSummary,
            verbatimTranscript = allowedVerbatim,
            createdAtMs = payload.createdAtMs,
        )
        receiptsByKey[receiptKey] = persisted
        keyBySessionAndCallId[callKey] = receiptKey
        return CallReceiptSaveResult.Saved(persisted)
    }

    /** 单独清除逐字稿，保留摘要与任务关联。 */
    fun clearVerbatimTranscript(sessionId: String, receiptId: String): PersistedCallReceipt? {
        val key = "$sessionId::$receiptId"
        val current = receiptsByKey[key] ?: return null
        val updated = current.copy(verbatimTranscript = null)
        receiptsByKey[key] = updated
        return updated
    }

    /** 单独清除摘要，保留已授权的逐字稿或元数据。 */
    fun clearSummary(sessionId: String, receiptId: String): PersistedCallReceipt? {
        val key = "$sessionId::$receiptId"
        val current = receiptsByKey[key] ?: return null
        val updated = current.copy(summaryText = null)
        receiptsByKey[key] = updated
        return updated
    }

    fun listForSession(sessionId: String): List<PersistedCallReceipt> =
        receiptsByKey.values.filter { it.sessionId == sessionId }

    fun find(sessionId: String, receiptId: String): PersistedCallReceipt? =
        receiptsByKey["$sessionId::$receiptId"]
}
