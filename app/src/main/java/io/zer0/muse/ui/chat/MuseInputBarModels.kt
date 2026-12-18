package io.zer0.muse.ui.chat

import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.image.ImageGenParams
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.data.quickmsg.QuickMessageEntity

/**
 * B7-07: InputBar 输入状态聚合。
 *
 * 把原来 50+ 个平铺参数中的「数据/开关」收敛为一个不可变状态对象,
 * 回调统一放进 [InputBarCallbacks],输入框只需两个参数。
 */
internal data class MuseInputState(
    val text: String = "",
    val assistantName: String = BUILT_IN_ASSISTANT_NAME,
    val isStreaming: Boolean = false,
    val isQueueSaving: Boolean = false,
    val isDrawMode: Boolean = false,
    val isWebSearchEnabled: Boolean = false,
    val allowReasoningSelection: Boolean = true,
    val reasoningSessionId: String? = null,
    val isDeepThinkingEnabled: Boolean = false,
    val deepThinkingLevel: ReasoningLevel = ReasoningLevel.HIGH,
    val reasoningDecision: io.zer0.muse.data.ReasoningDecision? = null,
    val showExpandButton: Boolean = false,
    val imageGenParams: ImageGenParams = ImageGenParams(),
    val showRestartContext: Boolean = false,
    val assistants: List<AssistantEntity> = emptyList(),
    val enterToSend: Boolean = false,
    val quickMessages: List<QuickMessageEntity> = emptyList(),
    val pendingImages: List<String> = emptyList(),
    val pendingDocuments: List<PendingDocument> = emptyList(),
    val pendingVideo: VideoAttachment? = null,
    val replyingTo: UIMessage? = null,
    val replyQuoteOverride: String? = null,
    val isRecording: Boolean = false,
    val asrStatus: ASRStatus = ASRStatus.Idle,
    val asrErrorMessage: String? = null,
    val recordingAmplitudes: List<Float> = emptyList(),
    val showMic: Boolean = true,
    val toolCallCompleted: Int = 0,
    val toolCallTotal: Int = 0,
    val autoFocus: Boolean = true,
    val pasteAsFileEnabled: Boolean = true,
    val pasteAsFileThreshold: Int = 2000,
    /** v2.6: 液态玻璃效果 — true 时输入岛启用玻璃(真玻璃或降级假玻璃)。 */
    val glassActive: Boolean = false,
    /** v2.5.0: 玻璃风格与档位配置。 */
    val glassConfig: io.zer0.muse.ui.theme.LiquidGlassConfig = io.zer0.muse.ui.theme.LiquidGlassConfig(),
    val imageInputSupported: Boolean? = null,
    val visionHelperEnabled: Boolean = false,
    val draftFiles: Map<String, DraftAttachmentAvailability> = emptyMap(),
)

internal fun MuseInputState.canSelectReasoning(): Boolean = allowReasoningSelection && !isDrawMode && !isRecording && !isStreaming

/** B7-07: InputBar 全部回调收敛。 */
internal data class InputBarCallbacks(
    val onSelectReasoning: (ReasoningLevel?) -> Unit = {},
    val onImageGenParamsChange: (ImageGenParams) -> Unit = {},
    val onTextChanged: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onStop: () -> Unit = {},
    /** A8: 流式中输入非空时,发送按钮变为"插话"(打断当前生成并重定向)。 */
    val onInterject: () -> Unit = {},
    val draftActions: ComposerDraftActions? = null,
    val onScheduleMessage: (() -> Unit)? = null,
    val onNavigateInputHistory: (Int) -> Boolean = { false },
    val onPickDocument: () -> Unit = {},
    val onToggleDrawMode: () -> Unit = {},
    val onToggleWebSearch: () -> Unit = {},
    val onToggleDeepThinking: () -> Unit = {},
    val onRestartContext: () -> Unit = {},
    val onDelegateToAssistant: () -> Unit = {},
    val onPickKnowledge: () -> Unit = {},
    val onOpenPromptTemplates: () -> Unit = {},
    val promptInjectionModeAction: PromptInjectionModeAction? = null,
    val onOpenSkills: () -> Unit = {},
    val onOpenModelSelection: (() -> Unit)? = null,
    val onInsertQuickMessage: (QuickMessageEntity) -> Unit = {},
    val onPickImage: (Boolean) -> Unit = {},
    val onPickGalleryImages: (List<android.net.Uri>) -> Unit = {},
    val onCapturePhoto: () -> Unit = {},
    val onRemovePendingImage: (Int) -> Unit = {},
    val onMovePendingImage: ((List<String>, Int, Int) -> Boolean)? = null,
    val beginImageAnnotation: (String) -> (suspend (String) -> Boolean)? = { null },
    val onRemovePendingDocument: (PendingDocument) -> Unit = {},
    val onPickVideo: () -> Unit = {},
    val onRemovePendingVideo: () -> Unit = {},
    val onClearReply: () -> Unit = {},
    val onOpenReplySource: (() -> Unit)? = null,
    val onEditReply: (String) -> Unit = {},
    val onStartRecording: () -> Boolean = { false },
    val onStopRecording: () -> Unit = {},
    val onCancelRecording: () -> Unit = {},
    val onShowToolCalls: () -> Unit = {},
    val onAddPastedTextAsDocument: suspend (String) -> Boolean = { false },
    val onOpenMediaStudio: (() -> Unit)? = null,
)
