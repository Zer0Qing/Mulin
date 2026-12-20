@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.chat

import io.zer0.muse.ui.common.chat.TaskInquiry

import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.Ref
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.ui.assistant.reasoningLevelLabelRes
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.PendingImageOrderPreview
import io.zer0.muse.ui.common.media.PendingImagesShelf
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseComposerSizes
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseInlineTextStyles
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.composer

/**
 * v1.131: @mention 高亮正则 — 文件级常量,避免每次 [MentionHighlightTransformation.filter]
 * 重组都新建(输入框文本变化时 filter 会被高频调用)。
 * 匹配 @ 后跟中文/英文/数字/下划线序列(避免误高亮邮箱)。
 */
private val MENTION_HIGHLIGHT_REGEX = Regex("@[\\u4e00-\\u9fa5\\w]+")

/**
 * v0.22 极简胶囊输入栏 — 极简胶囊设计。
 *
 * 输入栏把附件入口、编辑区和提交动作放在同一块区域。
 *  - 整体:浅色圆角长条(圆角 24dp),背景 surfaceVariant
 *  - 左侧:圆形 + 号按钮 → 展开附件/图片/绘图/联网搜索菜单
 *  - 中间:无边框 TextField,占位文字"发送消息…"
 *  - 右侧:麦克风(空文本时) / 发送按钮(有文本时)
 *  - 流式中:右侧变为停止按钮
 *
 * 功能保留:
 *  - 附件、图片(OCR/视觉)、语音输入、绘图模式、联网搜索
 *  - 快捷消息 chips、模式选择器、待发送图片预览
 *  - 边缘到边缘安全区由 Chat 页面 bottom bar 统一处理
 */

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun InputBar(
    state: MuseInputState = MuseInputState(),
    callbacks: InputBarCallbacks = InputBarCallbacks(),
    host: ComposerHostOptions = ComposerHostOptions(),
    voiceAmplitudes: State<List<Float>>? = null,
    useTonalContainer: Boolean = false,
) {
    val hapticFeedback = LocalHapticFeedback.current
    // B7-07: 从聚合状态/回调中解包,保持函数体原有逻辑不变
    val text = state.text
    val assistantName = state.assistantName.ifBlank { BUILT_IN_ASSISTANT_NAME }
    val isStreaming = state.isStreaming || host.stopProgressLabel != null
    val usesConversationTools = host.onOpenTools == null
    val isQueueSaving = state.isQueueSaving
    val isDrawMode = state.isDrawMode
    val isWebSearchEnabled = state.isWebSearchEnabled
    val isDeepThinkingEnabled = state.isDeepThinkingEnabled
    val deepThinkingLevel = state.deepThinkingLevel
    val canSelectReasoning = state.canSelectReasoning() && host.stopProgressLabel == null
    var showReasoningSelector by rememberSaveable(canSelectReasoning, state.reasoningSessionId) { mutableStateOf(false) }
    val showExpandButton = state.showExpandButton
    val imageGenParams = state.imageGenParams
    val showRestartContext = state.showRestartContext
    val assistants = state.assistants
    val enterToSend = state.enterToSend
    val quickMessages = state.quickMessages
    val pendingImages = state.pendingImages
    val pendingDocuments = state.pendingDocuments
    val imagePreview = remember(pendingImages, state.imageInputSupported, state.visionHelperEnabled) {
        val entries = pendingImages.mapIndexed { index, image ->
            DraftAttachmentEntry("pending-image-$index", "", ComposerMediaKind.IMAGE, "image/*", 0L, index, corrupted = image.isBlank())
        }
        previewDraftAttachmentSend(
            draft = ScopedComposerDraft(ComposerDraftKey("composer", "preview"), attachments = entries),
            capabilities = ModelMediaCapabilities(
                supportsImageInput = state.imageInputSupported == true,
                supportsVideoInput = false,
                supportsAudioInput = false,
            ),
            visionHelperEnabled = state.visionHelperEnabled,
        )
    }
    var previewDocumentPath by rememberSaveable { mutableStateOf<String?>(null) }
    pendingDocuments.firstOrNull { previewDocumentPath != null && it.workspacePath == previewDocumentPath }?.let { document ->
        val attachment = remember(document) { document.toAttachmentRef() }
        WorkspaceAttachmentPreview(attachment, onDismiss = { previewDocumentPath = null }, sessionId = state.reasoningSessionId)
    }
    val pendingVideo = state.pendingVideo
    val replyingTo = state.replyingTo
    val replyQuoteOverride = state.replyQuoteOverride
    val isRecording = state.isRecording
    val asrStatus = state.asrStatus
    val asrErrorMessage = state.asrErrorMessage
    val recordingAmplitudes = voiceAmplitudes ?: rememberUpdatedState(state.recordingAmplitudes)
    val showMic = state.showMic
    val autoFocus = state.autoFocus
    val pasteAsFileEnabled = state.pasteAsFileEnabled
    val pasteAsFileThreshold = state.pasteAsFileThreshold
    val onImageGenParamsChange = callbacks.onImageGenParamsChange
    val onTextChanged = callbacks.onTextChanged
    val onSend = callbacks.onSend
    val onStop = callbacks.onStop
    val onInterject = callbacks.onInterject
    val onNavigateInputHistory = callbacks.onNavigateInputHistory
    val onPickDocument = callbacks.onPickDocument
    val onToggleDrawMode = callbacks.onToggleDrawMode
    val onToggleWebSearch = callbacks.onToggleWebSearch
    val onToggleDeepThinking = callbacks.onToggleDeepThinking
    val onRestartContext = callbacks.onRestartContext
    val onDelegateToAssistant = callbacks.onDelegateToAssistant
    val onPickKnowledge = callbacks.onPickKnowledge
    val onOpenPromptTemplates = callbacks.onOpenPromptTemplates
    val onOpenSkills = callbacks.onOpenSkills
    val onInsertQuickMessage = callbacks.onInsertQuickMessage
    val onPickImage = callbacks.onPickImage
    val onRemovePendingImage = callbacks.onRemovePendingImage
    val onRemovePendingDocument = callbacks.onRemovePendingDocument
    val onPickVideo = callbacks.onPickVideo
    val onRemovePendingVideo = callbacks.onRemovePendingVideo
    val onClearReply = callbacks.onClearReply
    val onOpenReplySource = callbacks.onOpenReplySource
    val onEditReply = callbacks.onEditReply
    val onStartRecording = callbacks.onStartRecording
    val onStopRecording = callbacks.onStopRecording
    val onCancelRecording = callbacks.onCancelRecording
    val hasSendableContent = text.isNotBlank() || pendingImages.isNotEmpty() ||
        pendingDocuments.isNotEmpty() || pendingVideo != null || host.hasAttachments
    val drawingInputReady = !isDrawMode || canSubmitDrawing(text, pendingImages.size, pendingDocuments.size)
    var pendingPaste by remember(text) { mutableStateOf<ComposerTextChange?>(null) }
    val latestDraft by rememberUpdatedState(text)
    val canEditDraft by rememberUpdatedState(!isQueueSaving && host.inputEnabled)
    fun editText(previous: TextFieldValue, next: TextFieldValue): TextFieldValue {
        if (pendingPaste != null || isQueueSaving || !host.inputEnabled) return previous
        if (previous.composition != null || next.composition != null || !usesConversationTools || next.text == previous.text) {
            return next
        }
        io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.repairEdit(previous.text, next.text)?.let { (text, cursor) ->
            return TextFieldValue(text, TextRange(cursor))
        }
        val change = ComposerTextChange.between(previous.text, next.text, previous.selection)
        if (pasteAsFileEnabled && change.insertedLength >= pasteAsFileThreshold) {
            pendingPaste = change
            return previous
        }
        if (change.inlineInsertedLength == change.insertedLength) return next
        return TextFieldValue(change.inlineText, TextRange(change.inlineEnd))
    }
    pendingPaste?.let { paste ->
        ComposerPasteDialog(
            paste = paste,
            onAttach = { insertion ->
                pendingPaste === paste && canEditDraft && paste.matchesDraft(latestDraft) &&
                    callbacks.onAddPastedTextAsDocument(insertion)
            },
            onPasteInline = {
                if (pendingPaste === paste) {
                    pendingPaste = null
                    if (canEditDraft) paste.partialPasteInto(latestDraft)?.let(onTextChanged)
                }
            },
            onClose = { if (pendingPaste === paste) pendingPaste = null },
        )
    }
    val onShowToolCalls = callbacks.onShowToolCalls
    val toolCallCompleted = state.toolCallCompleted
    val toolCallTotal = state.toolCallTotal
    val localizedResources = LocalResources.current
    val canChooseReasoning = !isStreaming && !isDrawMode && !isRecording && state.allowReasoningSelection
    LaunchedEffect(canChooseReasoning) {
        if (!canChooseReasoning) showReasoningSelector = false
    }
    var isSlideCancelling by remember(recordingAmplitudes) { mutableStateOf(false) }
    var voiceCancelApproach by remember(recordingAmplitudes) { mutableFloatStateOf(0f) }
    val voiceStatusActive = asrStatus.showsVoiceStatus(isRecording)
    val streamingInquiry = usesConversationTools && state.isStreaming && host.stopProgressLabel == null && !isQueueSaving &&
        !isDrawMode && !voiceStatusActive && pendingImages.isEmpty() && pendingDocuments.isEmpty() &&
        pendingVideo == null && replyingTo == null && replyQuoteOverride == null && TaskInquiry.parse(text) != null
    val canSend = drawingInputReady && hasSendableContent && !isStreaming && !voiceStatusActive && !isQueueSaving && host.sendEnabled
    LaunchedEffect(asrStatus, asrErrorMessage) {
        if (asrStatus == ASRStatus.Error) {
            val message = asrErrorMessage?.takeIf { it.isNotBlank() }
                ?: localizedResources.getString(R.string.chat_recording_start_failed)
            MuseToast.show(message)
        }
    }
    var expanded by remember { mutableStateOf(false) }
    // 长按输入栏弹出的动作菜单(全屏输入模式入口)
    // v2.4.5 fix: 斜杠命令内联补全 — 输入 "/xxx"(尚未含空格)时在输入岛上方给出候选。
    // 此前 SlashCommand.allCommandNames() 只定义、从未被调用,用户输入 / 看不到任何提示。
    val slashQuery = text.takeIf {
        usesConversationTools && it.startsWith("/") && !it.contains(' ') && !it.contains('\n')
    }?.removePrefix("/")
    val slashMatches = remember(slashQuery) {
        if (slashQuery == null) {
            emptyList()
        } else {
            io.zer0.muse.ui.chat.SlashCommand.entries.filter {
                it.command.startsWith(slashQuery, ignoreCase = true)
            }
        }
    }
    // F-3: 长按加号展开/收起的快捷工具栏状态(rememberSaveable,旋转/后台保持)。
    // 无现成持久化开关,按任务要求用 rememberSaveable 即可。
    var quickBarExpanded by rememberSaveable { mutableStateOf(false) }
    if (expanded) {
        MuseExpandedInputEditor(
            text = text,
            assistantName = assistantName,
            canSend = canSend && !isDrawMode,
            readOnly = isQueueSaving,
            onTextChanged = onTextChanged,
            onTextEdit = ::editText,
            onSend = onSend,
            onClose = { expanded = false },
        )
        return
    }
    // 进入聊天页时自动聚焦输入框(仅在文本为空且允许自动聚焦时,避免打断已有草稿)
    val focusRequester = remember { FocusRequester() }
    val composerFocused = remember { mutableStateOf(false) }
    val composerExpanded = rememberComposerExpanded(composerFocused) && !voiceStatusActive
    val composerExpansion = rememberComposerExpansion(composerExpanded)
    val voiceWidthExpansion = rememberComposerExpansion(voiceStatusActive)
    val hasExpansion by remember(composerExpansion) { derivedStateOf { composerExpansion.value > 0f } }
    val expandedControls = (composerExpanded || hasExpansion) && !voiceStatusActive
    val visibleDraftActions = callbacks.draftActions?.takeIf {
        hasSendableContent && !isDrawMode && pendingVideo == null
    }
    val draftActionWidth = if (visibleDraftActions == null) 0f else MuseIconSizes.touchTarget.value
    val hasToolbarRoom = LocalConfiguration.current.screenWidthDp >=
        io.zer0.muse.ui.theme.MuseQuickActionSizes.singleRowMinWidth.value + draftActionWidth

    var annotation by remember(state.reasoningSessionId) {
        mutableStateOf<Pair<String, suspend (String) -> Boolean>?>(null)
    }
    val annotationUnavailable = stringResource(R.string.chat_annotation_unavailable)
    fun annotateImage(image: String) {
        val save = callbacks.beginImageAnnotation(image)
        if (save != null) annotation = image to save else MuseToast.show(annotationUnavailable)
    }
    var pendingPreviewIndex by remember(state.reasoningSessionId, pendingImages.isEmpty()) { mutableStateOf<Int?>(null) }
    pendingPreviewIndex?.let { index ->
        PendingImageOrderPreview(
            images = pendingImages,
            initialIndex = index,
            onDismiss = { pendingPreviewIndex = null },
            onMove = callbacks.onMovePendingImage,
            onAnnotate = { image ->
                pendingPreviewIndex = null
                annotateImage(image)
            },
        )
    }
    annotation?.let { (image, saveCopy) ->
        if (image in pendingImages) {
            ChatImageAnnotationDialog(image, saveCopy) { annotation = null }
        } else {
            LaunchedEffect(image) { annotation = null }
        }
    }
    // v1.0.74 fix: 等一帧再请求焦点,避免焦点系统未就绪崩溃(华为 Android 10 实测)
    io.zer0.muse.ui.common.focus.SafeAutoFocusEffect({ autoFocus && text.isEmpty() }, focusRequester)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // v1.99: 大R角/曲面屏设备横向安全区避让(displayCutout 在非 cutout 设备上返回 0,安全)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            // 为输入岛保留横向和纵向外边距。
            .padding(
                horizontal = MusePaddings.inputIslandHorizontal,
                vertical = MusePaddings.inputIslandVertical,
            )
            // v2.4.5: 底部悬浮间距 — 让输入岛离开底边/导航栏一点,不再贴着底。
            .padding(bottom = MusePaddings.inputIslandBottomGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        if (showReasoningSelector && canSelectReasoning) {
            state.reasoningDecision?.let { decision ->
                io.zer0.muse.ui.common.chat.ReasoningSelector(
                    decision = decision,
                    onDismiss = { showReasoningSelector = false },
                    onSelect = callbacks.onSelectReasoning,
                )
            }
        }
        // QuickMessages 气泡
        if (quickMessages.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.inputStackGap),
            ) {
                quickMessages.forEach { qm ->
                    MuseChip(
                        chipRole = MuseChipRole.Button,
                        selected = false,
                        onClick = { onInsertQuickMessage(qm) },
                        label = qm.name.ifBlank { stringResource(R.string.chat_unnamed) },
                    )
                }
            }
        }
        // v2.6.11: 这里原本有一颗「工具 22/23」胶囊。
        // 它和输入栏上方的过程扁条说的是同一件事，两条一起出现既重复又挤竖向空间。
        // 现在执行态统一由 ActiveProcessBar 承担（点它看明细），这里不再重复。
        // F-3: 长按加号展开的快捷工具栏(横向一排,点击某项后收起)。
        if (usesConversationTools && quickBarExpanded && !isStreaming) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                QuickBarAction(
                    // v2.x: 联网搜索图标从"翻译"语义(languages)修正为 globe
                    icon = MuseIcons.globe,
                    contentDescription = stringResource(R.string.settings141_chat_global_search),
                    showLabel = true,
                    active = isWebSearchEnabled,
                    onClick = {
                        onToggleWebSearch()
                        quickBarExpanded = false
                    },
                )
                QuickBarAction(
                    icon = MuseIcons.paperclip,
                    contentDescription = stringResource(R.string.chat_tool_attachment),
                    active = false,
                    onClick = {
                        quickBarExpanded = false
                        onPickDocument()
                    },
                )
                QuickBarAction(
                    icon = MuseIcons.book,
                    contentDescription = stringResource(R.string.chat_tool_knowledge),
                    active = false,
                    onClick = {
                        quickBarExpanded = false
                        onPickKnowledge()
                    },
                )
                QuickBarAction(
                    icon = MuseIcons.wrench,
                    contentDescription = stringResource(R.string.chat_tool_skills),
                    active = false,
                    onClick = {
                        quickBarExpanded = false
                        onOpenSkills()
                    },
                )
                QuickBarAction(
                    icon = MuseIcons.brush,
                    contentDescription = stringResource(R.string.chat_tool_draw_mode),
                    active = isDrawMode,
                    onClick = {
                        quickBarExpanded = false
                        onToggleDrawMode()
                    },
                )
            }
        }
        PendingImagesShelf(
            images = pendingImages,
            onPreview = { pendingPreviewIndex = it },
            onRemove = onRemovePendingImage,
            isAnnotated = AnnotatedChatImage::isCopy,
            sendLabel = { index ->
                if (isDrawMode) null else stringResource(
                    imagePreview.getOrNull(index)?.label?.labelRes() ?: R.string.chat_draft_image_not_sent,
                )
            },
        )

        if (pendingImages.isNotEmpty() && !isDrawMode && state.imageInputSupported == false && !state.visionHelperEnabled) {
            Text(
                text = stringResource(R.string.settings_model_ability_no_image_input),
                modifier = Modifier.padding(horizontal = MuseSpacing.sm).semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // v1.136 T10: 待发送文档预览(可移除的文件芯片)
        if (pendingDocuments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = MusePaddings.tightGap),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pendingDocuments.forEach { doc ->
                    Surface(
                        shape = MuseShapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier
                            .padding(top = MusePaddings.tightGap)
                            .clip(MuseShapes.medium)
                            .clickable(
                                enabled = doc.workspacePath != null,
                                onClick = { previewDocumentPath = doc.workspacePath },
                            ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.labelVerticalGap),
                        ) {
                            Icon(
                                imageVector = if (doc.mimeType.startsWith("video/")) MuseIcons.video else MuseIcons.fileText,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                            )
                            Spacer(Modifier.width(MusePaddings.tightGap))
                            Column {
                                Text(
                                    text = doc.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = MusePaddings.maxInlineWidth),
                                )
                                Text(
                                    text = docChipSubtitle(doc),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val availability = state.draftFiles[doc.workspacePath]
                                Text(
                                    text = stringResource(doc.sendLabelRes(availability)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (availability?.originalUsable == false) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.widthIn(max = MusePaddings.maxInlineWidth),
                                )
                            }
                            Spacer(Modifier.width(MusePaddings.tightGap))
                            io.zer0.muse.ui.common.media.AttachmentRemoveButton(
                                contentDescription = stringResource(R.string.composer_remove_attachment_named, doc.name),
                                onClick = { onRemovePendingDocument(doc) },
                            )
                        }
                    }
                }
            }
        }

        // 待发送视频预览(与图片预览样式一致,叠加时长 + 播放图标提示视频类型)
        pendingVideo?.let { va ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = MusePaddings.tightGap),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(MusePaddings.previewThumb)
                        .clip(MuseShapes.medium),
                ) {
                    // 缩略图缺失时降级为深色占位 + 视频图标,避免空白
                    val thumb = va.thumbnail
                    if (!thumb.isNullOrBlank()) {
                        SmartImage(
                            model = "data:image/jpeg;base64,$thumb",
                            contentDescription = stringResource(R.string.chat_pending_video_cd),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = MuseIcons.video,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconLarge),
                            )
                        }
                    }
                    // 中央播放图标,提示这是视频而非图片
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(MuseIconSizes.iconVideo)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MuseIcons.play,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    }
                    // 移除按钮(同图片预览,触摸目标 48dp,Icon 居中)
                    val removeVideoInteractionSource = remember { MutableInteractionSource() }
                    val isRemoveVideoPressed by removeVideoInteractionSource.collectIsPressedAsState()
                    val removeVideoBgColor by animateColorAsState(
                        targetValue = if (isRemoveVideoPressed) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                        } else {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                        },
                        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS, easing = MuseAnimation.EaseOutCubic),
                        label = "removeVideoBg",
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(MuseIconSizes.touchTarget)
                            .clip(CircleShape)
                            .background(removeVideoBgColor)
                            .clickable(
                                interactionSource = removeVideoInteractionSource,
                                indication = null,
                            ) { onRemovePendingVideo() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MuseIcons.x,
                            contentDescription = stringResource(R.string.chat_remove_video_cd),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    }
                }
                // 右侧显示视频元信息:时长 + 分辨率,帮助用户确认附件
                Column {
                    Text(
                        text = formatVideoDuration(va.durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (va.width > 0 && va.height > 0) {
                        Text(
                            text = "${va.width}x${va.height}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 引用回复:输入框上方显示被引用消息摘要
        replyingTo?.let { msg ->
            val openLabel = stringResource(R.string.quote_open_source)
            io.zer0.muse.ui.common.surface.MuseIsland(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = if (onOpenReplySource != null) openLabel else stringResource(R.string.quote_clear),
                        onClick = onOpenReplySource ?: onClearReply,
                    ),
                backgroundAlpha = 1f,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.bubbleInner),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(
                                if (msg.role == MessageRole.USER) {
                                    R.string.quote_label_user
                                } else {
                                    R.string.quote_label_assistant
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = io.zer0.muse.transformer.InternalMarkupSanitizer.plainTextPreview(replyQuoteOverride ?: msg.content),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (onOpenReplySource != null) {
                            Text(openLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    // v1.0.72: 清除引用按钮 — 加大点击区(48dp) + 图标更大更清晰
                    Box(
                        modifier = Modifier
                            .size(MuseIconSizes.touchTarget)
                            .clip(RoundedCornerShape(MuseCornerRadius.BUTTON.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onClearReply,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MuseIcons.x,
                            contentDescription = stringResource(R.string.quote_clear),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    }
                }
            }
        }

        // v0.34: 绘图模式参数面板(临时覆盖设置默认值)
        if (isDrawMode) {
            if (pendingImages.isNotEmpty() || pendingDocuments.isNotEmpty()) {
                Text(stringResource(R.string.media_draw_input_hint), style = MaterialTheme.typography.bodySmall)
            }
            ImageGenParamsPanel(
                params = imageGenParams,
                onParamsChange = onImageGenParamsChange,
                onOpenStudio = callbacks.onOpenMediaStudio,
            )
        }

        // v1.0.53: 思考强度胶囊已合并到加号菜单的"深度思考"开关 —
        // 点击 toggle 开关,长按循环切换级别 (LOW → MED → HIGH → XHIGH)。

        if (slashMatches.isNotEmpty() && !isStreaming && !isDrawMode && !isQueueSaving) {
            SlashCommandSuggestions(
                commands = slashMatches,
                onPick = { cmd -> onTextChanged("/${cmd.command} ") },
            )
        }

        val colors = MaterialTheme.colorScheme
        val containerColor = if (useTonalContainer) colors.surfaceContainer else colors.surface
        val glassEnabled = state.glassActive && state.glassConfig.enabled
        val placeholderColor = when {
            glassEnabled -> colors.onSurface
            useTonalContainer -> colors.onSurfaceVariant
            else -> colors.outline
        }
        val islandModifier: Modifier = if (glassEnabled) {
            io.zer0.muse.ui.theme.glassSurfaceModifier(
                shape = MuseShapes.composer,
                surfaceColor = containerColor,
                config = state.glassConfig,
                role = io.zer0.muse.ui.theme.GlassRole.COMPOSER,
            )
        } else {
            Modifier
        }
        ComposerWidth(composerExpansion, voiceExpansion = voiceWidthExpansion) { width ->
            Surface(
                color = if (glassEnabled) Color.Transparent else containerColor,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = MuseShapes.composer,
                border = if (glassEnabled) null else BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = if (glassEnabled) MuseElevation.none else MuseElevation.medium,
                modifier = width.then(islandModifier),
            ) {
                // v0.52: @mention 高亮转换(把 @文档名 染为 primary 色,提示引用了知识库)
                val mentionColor = MaterialTheme.colorScheme.primary
                val mentionTransform = remember(mentionColor) { MentionHighlightTransformation(mentionColor) }
                var showToolSheet by remember { mutableStateOf(false) }
                LaunchedEffect(voiceStatusActive) {
                    if (voiceStatusActive) showToolSheet = false
                }
                host.anchoredContent?.invoke()
                ComposerLayout(
                    expanded = composerExpanded,
                    expansion = composerExpansion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = MuseComposerSizes.height)
                        .padding(
                            horizontal = MusePaddings.inputIslandInnerHorizontal,
                            vertical = MusePaddings.inputIslandRowVertical,
                        ),
                ) {
                    if (voiceStatusActive) {
                        VoiceRecordingInlineBar(
                            asrStatus = asrStatus,
                            amplitudes = recordingAmplitudes,
                            isSlideCancelling = isSlideCancelling,
                            cancelApproach = { voiceCancelApproach },
                            modifier = Modifier.composerSlot(ComposerSlot.Input),
                        )
                    }
                    if (!voiceStatusActive) {
                        Box(modifier = Modifier.composerSlot(ComposerSlot.Start).size(MuseIconSizes.touchTarget)) {
                            if (isStreaming && !isRecording) {
                                StopComposerGeneration(progressLabel = host.stopProgressLabel ?: host.sendProgressLabel) {
                                    MuseHaptics.medium(hapticFeedback)
                                    onStop()
                                }
                            } else {
                                // 左侧: + 号按钮 → 点击弹工具底部栏;长按展开/收起快捷工具栏(F-3)
                                // F-3: 用 combinedClickable 同时承载单击(弹 Sheet)与长按(切快捷工具栏)。
                                Box(
                                    modifier = Modifier
                                        .size(MuseIconSizes.touchTarget)
                                        .clip(CircleShape)
                                        .combinedClickable(
                                            enabled = !isStreaming && host.toolsEnabled,
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                val openTools = host.onOpenTools
                                                if (openTools == null) showToolSheet = true else openTools()
                                            },
                                            onLongClick = if (usesConversationTools) {
                                                {
                                                    MuseHaptics.medium(hapticFeedback)
                                                    quickBarExpanded = !quickBarExpanded
                                                    MuseToast.show(
                                                        localizedResources.getString(
                                                            if (quickBarExpanded) R.string.chat_quickbar_hint_on else R.string.chat_quickbar_hint_off,
                                                        ),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = MuseIcons.plus,
                                        contentDescription = stringResource(R.string.chat_tools_cd),
                                        // v1.79 (L-I7): 禁用态降低 alpha,提供视觉反馈
                                        // F-3: 快捷工具栏展开时加号高亮为 primary 色,提供可见反馈
                                        tint = when {
                                            isStreaming || !host.toolsEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                                alpha = 0.38f,
                                            )
                                            quickBarExpanded -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                                    )
                                }
                            }
                            if (usesConversationTools && showToolSheet) {
                                val deepThinkingLabel = stringResource(R.string.chat_deep_thinking_cd)
                                val decision = state.reasoningDecision
                                val thinkingLevelLabel = if (decision != null) {
                                    io.zer0.muse.ui.common.chat.reasoningEffectiveLabel(decision)
                                } else if (isDeepThinkingEnabled) {
                                    stringResource(reasoningLevelLabelRes(deepThinkingLevel))
                                } else {
                                    null
                                }
                                val thinkingActive = decision?.effective?.let { it != io.zer0.ai.core.ReasoningLevel.OFF }
                                    ?: isDeepThinkingEnabled
                                val toolEntries = buildList {
                                    add(
                                        ToolEntry(
                                            // v2.x: 联网搜索图标修正为 globe(原 languages 是翻译语义)
                                            icon = MuseIcons.globe,
                                            title = stringResource(R.string.chat_web_search_cd),
                                            titleRes = R.string.chat_web_search_cd,
                                            subtitle = stringResource(R.string.settings141_chat_global),
                                            isActive = isWebSearchEnabled,
                                            showArrow = false,
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                onToggleWebSearch()
                                            },
                                        ),
                                    )
                                    if (state.allowReasoningSelection) {
                                        add(
                                            ToolEntry(
                                                icon = MuseIcons.brain,
                                                title = deepThinkingLabel,
                                                titleRes = R.string.chat_deep_thinking_cd,
                                                subtitle = thinkingLevelLabel,
                                                isActive = thinkingActive,
                                                enabled = canSelectReasoning,
                                                showArrow = decision != null && canSelectReasoning,
                                                onClick = {
                                                    MuseHaptics.light(hapticFeedback)
                                                    if (!canChooseReasoning) {
                                                        MuseToast.show(
                                                            localizedResources.getString(
                                                                if (isDrawMode) R.string.bot_exit_draw_first else R.string.bot_chat_busy,
                                                            ),
                                                        )
                                                    } else if (decision == null) {
                                                        onToggleDeepThinking()
                                                    } else {
                                                        showToolSheet = false
                                                        showReasoningSelector = true
                                                    }
                                                },
                                            ),
                                        )
                                    }
                                    callbacks.onOpenModelSelection?.let { open ->
                                        add(
                                            ComposerTool.MODEL.entry(
                                                onClick = {
                                                    showToolSheet = false
                                                    open()
                                                },
                                            ),
                                        )
                                    }
                                    // 全屏输入：原来挂在「长按输入栏」上，会和麦克风长按抢手势，
                                    // 移到「+」菜单后既保留了入口，也不再干扰录音。
                                    add(
                                        ComposerTool.FULLSCREEN.entry(
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                showToolSheet = false
                                                expanded = true
                                            },
                                        ),
                                    )
                                    callbacks.onScheduleMessage?.let { scheduleMessage ->
                                        add(
                                            ToolEntry(
                                                icon = MuseIcons.calendarTime,
                                                title = stringResource(R.string.chat_schedule_message_action),
                                                titleRes = R.string.chat_schedule_message_action,
                                                onClick = {
                                                    showToolSheet = false
                                                    scheduleMessage()
                                                },
                                            ),
                                        )
                                    }
                                    add(
                                        ComposerTool.ATTACHMENT.entry(
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                showToolSheet = false
                                                onPickDocument()
                                            },
                                        ),
                                    )
                                    add(
                                        ComposerTool.KNOWLEDGE.entry(
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                showToolSheet = false
                                                onPickKnowledge()
                                            },
                                        ),
                                    )
                                    add(
                                        ComposerTool.PROMPT_TEMPLATES.entry(
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                showToolSheet = false
                                                onOpenPromptTemplates()
                                            },
                                        ),
                                    )
                                    callbacks.promptInjectionModeAction?.let { action ->
                                        add(
                                            ToolEntry(
                                                icon = MuseIcons.sliders,
                                                title = stringResource(R.string.chat_prompt_mode_title),
                                                titleRes = R.string.chat_prompt_mode_title,
                                                subtitle = action.currentLabel,
                                                onClick = {
                                                    showToolSheet = false
                                                    action.onOpen()
                                                },
                                            ),
                                        )
                                    }
                                    add(
                                        ComposerTool.SKILLS.entry(
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                showToolSheet = false
                                                onOpenSkills()
                                            },
                                        ),
                                    )
                                    add(
                                        ToolEntry(
                                            icon = MuseIcons.brush,
                                            title = stringResource(R.string.chat_tool_draw_mode),
                                            titleRes = R.string.chat_tool_draw_mode,
                                            subtitle = if (isDrawMode) {
                                                stringResource(
                                                    R.string.chat_tool_draw_mode_subtitle_on,
                                                )
                                            } else {
                                                stringResource(R.string.chat_tool_draw_mode_subtitle)
                                            },
                                            isActive = isDrawMode,
                                            showArrow = !isDrawMode,
                                            onClick = {
                                                MuseHaptics.light(hapticFeedback)
                                                showToolSheet = false
                                                onToggleDrawMode()
                                            },
                                        ),
                                    )
                                    if (assistants.isNotEmpty()) {
                                        add(
                                            ToolEntry(
                                                // 委托是把活儿交给另一个助手,与"群组/成员"不是一回事;
                                                // 进程列表里 delegate/subagent/agent 早已画成 robot,这里同一口径。
                                                icon = MuseIcons.robot,
                                                title = stringResource(R.string.chat_delegate_action),
                                                onClick = {
                                                    MuseHaptics.light(hapticFeedback)
                                                    if (isDrawMode) {
                                                        MuseToast.show(localizedResources.getString(R.string.bot_exit_draw_first))
                                                    } else {
                                                        showToolSheet = false
                                                        onDelegateToAssistant()
                                                    }
                                                },
                                            ),
                                        )
                                    }
                                    if (showRestartContext) {
                                        add(
                                            ToolEntry(
                                                icon = MuseIcons.refresh,
                                                title = stringResource(R.string.chat_tool_restart_context),
                                                onClick = {
                                                    MuseHaptics.light(hapticFeedback)
                                                    showToolSheet = false
                                                    onRestartContext()
                                                },
                                            ),
                                        )
                                    }
                                }
                                MuseToolSheet(
                                    galleryActionLabel = stringResource(R.string.settings_common_add),
                                    hapticFeedback = hapticFeedback,
                                    onPickImage = { asOcr ->
                                        showToolSheet = false
                                        onPickImage(asOcr)
                                    },
                                    onPickGalleryImages = { uris ->
                                        showToolSheet = false
                                        callbacks.onPickGalleryImages(uris)
                                    },
                                    onCapturePhoto = {
                                        showToolSheet = false
                                        callbacks.onCapturePhoto()
                                    },
                                    entries = toolEntries,
                                    onDismiss = { showToolSheet = false },
                                )
                            }
                        }

                        // v1.0.47 P5-4: 抽取 MessageInputField 子组件,隔离输入框高频重组,
                        // 避免 onValueChange 触发整个 InputBar(含工具 Sheet/图片预览等)重组。
                    }
                    MessageInputField(
                        text = text,
                        expansion = composerExpansion,
                        visible = !voiceStatusActive,
                        onFocusChanged = { composerFocused.value = it },
                        placeholderColor = placeholderColor,
                        canSend = canSend || streamingInquiry,
                        isStreaming = isStreaming && !streamingInquiry,
                        enabled = host.inputEnabled || isQueueSaving,
                        readOnly = isQueueSaving,
                        caretAtEndTick = host.caretAtEndTick,
                        canExpand = showExpandButton && !isStreaming,
                        isDrawMode = isDrawMode,
                        enterToSend = enterToSend,
                        focusRequester = focusRequester,
                        mentionTransform = if (usesConversationTools) mentionTransform else VisualTransformation.None,
                        onTextChanged = onTextChanged,
                        onTextEdit = ::editText,
                        onSend = if (streamingInquiry) onInterject else onSend,
                        onNavigateInputHistory = onNavigateInputHistory,
                        onExpand = { expanded = true },
                    )
                    if (expandedControls && !isStreaming && host.expandedLeadingAction != null) {
                        Box(
                            modifier = Modifier.composerSlot(ComposerSlot.Tools)
                                .graphicsLayer { alpha = composerExpansion.value },
                        ) {
                            host.expandedLeadingAction.invoke(composerExpanded)
                        }
                    }
                    if (expandedControls && !isStreaming && usesConversationTools && hasToolbarRoom) {
                        Row(
                            modifier = Modifier.composerSlot(ComposerSlot.Tools)
                                .graphicsLayer { alpha = composerExpansion.value },
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                        ) {
                            MuseTactileButton(
                                icon = MuseIcons.bookOpen,
                                contentDescription = stringResource(R.string.chat_tool_knowledge),
                                onClick = onPickKnowledge,
                            )
                            MuseTactileButton(
                                icon = MuseIcons.wand,
                                contentDescription = stringResource(R.string.chat_tool_skills),
                                onClick = onOpenSkills,
                            )
                            callbacks.onOpenModelSelection?.let { open ->
                                MuseTactileButton(
                                    icon = MuseIcons.memoryChip,
                                    contentDescription = stringResource(R.string.model_switch_title),
                                    onClick = open,
                                )
                            }
                        }
                    }
                    if (visibleDraftActions != null && !voiceStatusActive) {
                        DraftComposerActions(
                            actions = visibleDraftActions,
                            sessionId = state.reasoningSessionId,
                            canSplit = text.isNotBlank(),
                            saving = isQueueSaving,
                        )
                    }
                    var lastStreamActionMs by remember { mutableStateOf(0L) }
                    if (isStreaming && !isRecording) {
                        if (hasSendableContent && usesConversationTools && !isDrawMode) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // A8 插话按钮:打断当前生成并重定向(发送按钮位置,主色纸飞机)。
                                val interjectInteractionSource = remember { MutableInteractionSource() }
                                val interjectPressed by interjectInteractionSource.collectIsPressedAsState()
                                val interjectScale by animateFloatAsState(
                                    targetValue = if (interjectPressed) 0.9f else 1f,
                                    animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
                                    label = "interjectScale",
                                )
                                Box(
                                    modifier = Modifier
                                        .size(MuseIconSizes.touchTarget)
                                        .clickable(
                                            interactionSource = interjectInteractionSource,
                                            indication = null,
                                            enabled = !isQueueSaving,
                                            onClick = {
                                                val now = android.os.SystemClock.uptimeMillis()
                                                if (now - lastStreamActionMs < 350L) return@clickable
                                                lastStreamActionMs = now
                                                MuseHaptics.medium(hapticFeedback)
                                                onInterject()
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(MuseIconSizes.stopButton)
                                            .graphicsLayer {
                                                scaleX = interjectScale
                                                scaleY = interjectScale
                                            }
                                            .clip(CircleShape)
                                            .background(MuseActionColors.container),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = MuseIcons.send,
                                            contentDescription = stringResource(R.string.chat_interject_cd),
                                            tint = MuseActionColors.content,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (voiceStatusActive || (showMic && !isStreaming)) {
                        key(recordingAmplitudes) {
                            ComposerVoiceButton(
                                isRecording = isRecording,
                                status = asrStatus,
                                cancelling = isSlideCancelling,
                                cancelApproach = { voiceCancelApproach },
                                onSlide = { cancelling, progress ->
                                    isSlideCancelling = cancelling
                                    voiceCancelApproach = progress
                                },
                                onStart = onStartRecording,
                                onStop = onStopRecording,
                                onCancel = onCancelRecording,
                                enabled = host.inputEnabled && !isQueueSaving && !voiceStatusActive,
                            )
                        }
                    }
                    if (!isStreaming && !voiceStatusActive && (expandedControls || hasSendableContent || !showMic)) {
                        val sendInteractionSource = remember { MutableInteractionSource() }
                        val sendPressed by sendInteractionSource.collectIsPressedAsState()
                        val sendScale by animateFloatAsState(
                            targetValue = if (sendPressed) 0.9f else 1f,
                            animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
                            label = "sendScale",
                        )
                        Box(
                            modifier = (
                                if (hasSendableContent || !showMic) {
                                    Modifier
                                } else {
                                    Modifier
                                        .composerSlot(ComposerSlot.ExpandedEnd)
                                        .graphicsLayer { alpha = composerExpansion.value }
                                }
                                )
                                .size(MuseIconSizes.touchTarget)
                                .clickable(
                                    interactionSource = sendInteractionSource,
                                    indication = null,
                                    enabled = canSend,
                                    onClick = {
                                        MuseHaptics.medium(hapticFeedback)
                                        onSend()
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier =
                                Modifier
                                    .size(MuseComposerSizes.iconButtonSize)
                                    .graphicsLayer {
                                        scaleX = sendScale
                                        scaleY = sendScale
                                    }
                                    .clip(CircleShape)
                                    .background(
                                        // UI-FIX A: 可发送=实心，不可发送=不透明中性底（不再用 38% 半透明主色）
                                        if (canSend || host.sendProgressLabel != null) {
                                            MuseActionColors.container
                                        } else {
                                            MuseActionColors.neutralContainer
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                val progressLabel = host.sendProgressLabel
                                if (progressLabel != null) {
                                    MuseSpinner(
                                        size = MuseIconSizes.iconSmall,
                                        color = MuseActionColors.content,
                                        modifier = Modifier.semantics { contentDescription = progressLabel },
                                    )
                                } else {
                                    Icon(
                                        imageVector = MuseIcons.arrowUp,
                                        contentDescription = stringResource(R.string.action_send),
                                        tint = if (canSend) MuseActionColors.content else MuseActionColors.mutedContent,
                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 录音波形条:把最近振幅历史渲染成竖条。
 * v1.91: 振幅改为归一化 Float(0-1f),无需再除以 32768。
 */
/** Hides the stored document identifier while keeping cursor offsets valid. */
internal class MentionHighlightTransformation(
    private val highlightColor: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val labels = io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.labels(text.text).toList()
        val builder = AnnotatedString.Builder()
        val originalToVisible = IntArray(text.length + 1)
        val visibleToOriginal = mutableListOf(0)
        val style = MuseInlineTextStyles.medium.copy(color = highlightColor)
        var read = 0
        var written = 0

        fun append(value: String, sourceStart: Int) {
            builder.append(value)
            value.indices.forEach { index ->
                written++
                originalToVisible[sourceStart + index + 1] = written
                visibleToOriginal += sourceStart + index + 1
            }
        }

        for (label in labels) {
            append(text.text.substring(read, label.range.first), read)
            val start = written
            append("@" + label.groupValues[1], label.range.first)
            builder.addStyle(style, start, written)
            read = label.range.last + 1
            for (hidden in label.range.first + 1 + label.groupValues[1].length..read) {
                originalToVisible[hidden] = written
            }
            visibleToOriginal[written] = read
        }
        append(text.text.substring(read), read)
        MENTION_HIGHLIGHT_REGEX.findAll(text.text).filter { match ->
            labels.none { match.range.first in it.range }
        }.forEach { match ->
            builder.addStyle(style, originalToVisible[match.range.first], originalToVisible[match.range.last + 1])
        }
        val offsets = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = originalToVisible[offset]
            override fun transformedToOriginal(offset: Int): Int = visibleToOriginal[offset]
        }
        return TransformedText(builder.toAnnotatedString(), offsets)
    }
}

/**
 * 视频时长格式化:毫秒 → "M:SS"(超过 1 小时则 "H:MM:SS")。
 * 仅用于 UI 预览,无业务逻辑依赖。
 */
private fun formatVideoDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSec = durationMs / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * v2.6.13: 附件芯片的副标题。
 *
 * 普通附件已改为「原件落工作区 + 消息里一行引用」，正文不再读进来，所以优先显示
 * 文件大小；纯文本附件（读到了正文）才显示字数，两者都没有时退到引用路径末段。
 */
internal fun PendingDocument.sendLabelRes(availability: DraftAttachmentAvailability?): Int = when {
    workspacePath.isNullOrBlank() -> R.string.chat_draft_inline_text
    availability == null -> R.string.chat_draft_file_checking
    availability.action == DraftAttachmentRecoveryAction.RESTORE_WORKSPACE_SCOPE -> R.string.finish_d_chat_attachment_preflight_scope
    availability.action == DraftAttachmentRecoveryAction.REGRANT_ACCESS -> R.string.chat_draft_file_regrant
    availability.action == DraftAttachmentRecoveryAction.RECONNECT_COMPUTER -> R.string.chat_draft_file_reconnect
    availability.origin == DraftAttachmentOrigin.PREVIEW_ONLY -> R.string.chat_draft_file_preview
    !availability.originalUsable -> R.string.chat_draft_file_missing
    availability.origin == DraftAttachmentOrigin.REMOTE_ORIGINAL -> R.string.chat_draft_file_remote
    else -> R.string.chat_draft_file_link
}

private fun DraftAttachmentSendLabel.labelRes(): Int = when (this) {
    DraftAttachmentSendLabel.ORIGINAL -> R.string.draft_attachment_label_original
    DraftAttachmentSendLabel.LINK -> R.string.draft_attachment_label_link
    DraftAttachmentSendLabel.VISUAL_DESCRIPTION -> R.string.draft_attachment_label_visual
}

@Composable
private fun docChipSubtitle(doc: io.zer0.muse.ui.chat.PendingDocument): String = when {
    doc.charCount > 0 -> stringResource(R.string.chat_doc_char_count, doc.charCount)
    doc.sizeBytes > 0 -> io.zer0.common.FileSizeFormatter.format(doc.sizeBytes)
    else -> doc.workspacePath.orEmpty()
}

/**
 * v1.0.47 P5-4: 消息输入框子组件 — 渲染隔离。
 *
 * 从 [InputBar] 抽取的独立 Composable,封装:
 *  - 草稿标记
 *  - TextField(含 @mention 高亮、回车发送、箭头历史导航)
 *  - 长文本粘贴检测 + 转文件对话框
 *  - 展开按钮(全屏输入)
 *
 * 渲染隔离原理:
 *  - Compose 编译器对参数稳定的 Composable 生成 skippable 代码
 *  - 当 InputBar 其他参数变化(如 toolCallCompleted/isStreaming)时,
 *    只要 MessageInputField 的参数未变,它不会被重新组合
 *  - 反之,当 text 变化时,只有本组件重组,InputBar 中的工具 Sheet/
 *    图片预览/文档芯片等(已抽取为独立 Composable 或 if 块)不受影响
 *
 * 内部状态(粘贴检测)随组件生命周期管理,切会话时随 InputBar 重组自动重置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageInputField(
    text: String,
    expansion: State<Float>,
    visible: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    placeholderColor: Color,
    canSend: Boolean,
    isStreaming: Boolean,
    enabled: Boolean,
    readOnly: Boolean,
    caretAtEndTick: Int,
    canExpand: Boolean,
    isDrawMode: Boolean,
    enterToSend: Boolean,
    focusRequester: FocusRequester,
    mentionTransform: VisualTransformation,
    onTextChanged: (String) -> Unit,
    onTextEdit: (TextFieldValue, TextFieldValue) -> TextFieldValue,
    onSend: () -> Unit,
    onNavigateInputHistory: (Int) -> Boolean,
    onExpand: () -> Unit,
) {
    val bodyLineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
    val maxFieldHeight = MusePaddings.maxMessageFieldHeight
    val compactHeight = (bodyLineHeight + MuseSpacing.lg * 2).coerceIn(MuseComposerSizes.height, maxFieldHeight)
    val expandedHeight = remember(text, bodyLineHeight) { Ref<Int>() }
    val keyboard = remember { ComposerKeyboardState() }
    MuseTextField(
        value = text,
        onValueChange = onTextChanged,
        onTextEdit = { previous, next ->
            val accepted = onTextEdit(previous, next)
            keyboard.onCompositionChanged(accepted.composition != null, android.os.SystemClock.uptimeMillis())
            accepted
        },
        enabled = enabled,
        caretAtEndTick = caretAtEndTick,
        readOnly = readOnly || !visible,
        minLines = 2,
        maxLines = 5,
        // v1.0.72: 输入框背景透明 — 岛背景就是容器,避免输入框实色块叠成"白块"
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier
            .composerSlot(if (visible) ComposerSlot.Input else ComposerSlot.Hidden)
            .layout { measurable, constraints ->
                val fraction = expansion.value
                val maxFieldHeightPx = maxFieldHeight.roundToPx()
                // A draft can wrap as the island narrows. Use its last open height to keep the viewport shrinking.
                val openHeight = if (fraction == 1f) maxFieldHeightPx else expandedHeight.value ?: maxFieldHeightPx
                val maxHeight = lerp(compactHeight.roundToPx(), openHeight, fraction)
                    .coerceIn(constraints.minHeight, constraints.maxHeight)
                val field = measurable.measure(constraints.copy(maxHeight = maxHeight))
                if (fraction == 1f) expandedHeight.value = field.height
                layout(field.width, field.height) { field.placeRelative(0, 0) }
            }
            .focusRequester(focusRequester)
            .onFocusChanged {
                if (!it.hasFocus) keyboard.reset()
                onFocusChanged(it.hasFocus)
            },
        onPreviewFieldKey = fieldKey@{ event, value, applyEdit ->
            val key = event.nativeKeyEvent
            if (key.action != KeyEvent.ACTION_DOWN || !visible) return@fieldKey false
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> key.hasNoModifiers() && !keyboard.isComposing && onNavigateInputHistory(-1)
                KeyEvent.KEYCODE_DPAD_DOWN -> key.hasNoModifiers() && !keyboard.isComposing && onNavigateInputHistory(1)
                else -> keyboard.handleHardwareEnter(key, value, enterToSend, isStreaming, canSend, applyEdit, onSend)
            }
        },
        placeholder = {
            // 空输入框必须给出可输入提示：此前完全空白，新用户不知道这里能打字。
            // 文案用短句，且有内容时自动消失，不会长期占用横向空间。
            Text(
                text = if (isDrawMode) {
                    stringResource(R.string.chat_placeholder_draw)
                } else {
                    stringResource(R.string.chat_placeholder_simple)
                },
                color = placeholderColor,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        keyboardOptions = KeyboardOptions(
            imeAction = if (enterToSend) ImeAction.Send else ImeAction.Default,
        ),
        keyboardActions = KeyboardActions(
            onSend = {
                if (canSend && enabled && !readOnly && visible &&
                    keyboard.canAcceptImeSend(android.os.SystemClock.uptimeMillis())
                ) onSend()
            },
        ),
        visualTransformation = mentionTransform,
    )

    // ── 展开按钮(全屏输入) ──────────────────────────────────────────
    if (canExpand) {
        MuseTactileButton(
            icon = MuseIcons.maximize,
            onClick = onExpand,
            contentDescription = stringResource(R.string.chat_expand_input_cd),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            size = MuseIconSizes.touchTarget,
            iconSize = MuseIconSizes.iconMedium,
        )
    }
}

/**
 * F-3: 快捷工具栏单项按钮(圆角小方块,激活态用 primary 色高亮)。
 */
@Composable
private fun QuickBarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    showLabel: Boolean = false,
    onClick: () -> Unit,
) {
    // v2.x: 交互动效 — 按压缩放 + 激活态颜色过渡(自绘反馈,无涟漪)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "quickBarPress",
    )
    val bgColor by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "quickBarBg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "quickBarFg",
    )
    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .then(
                if (showLabel) Modifier.heightIn(min = MuseIconSizes.touchTarget).semantics { selected = active }
                else Modifier.size(MuseIconSizes.touchTarget),
            )
            .clip(RoundedCornerShape(MuseCornerRadius.BUTTON.dp))
            .background(bgColor)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = if (showLabel) Modifier.padding(horizontal = MuseSpacing.sm) else Modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription.takeUnless { showLabel },
                tint = fgColor,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            if (showLabel) Text(contentDescription, style = MaterialTheme.typography.labelMedium, color = fgColor)
        }
    }
}

/**
 * v2.4.5: 斜杠命令内联补全 — 输入 `/` 开头(未含空格)时在输入岛上方浮出候选。
 *
 * 此前 [io.zer0.muse.ui.chat.SlashCommand.allCommandNames] 只定义、从未被任何 UI 调用,
 * 用户输入 `/` 看不到任何提示;这里把命令表接回输入栏。
 * 命令描述复用既有 `slash_command_*` 资源(零新增翻译)。
 */
@Composable
private fun SlashCommandSuggestions(
    commands: List<io.zer0.muse.ui.chat.SlashCommand>,
    onPick: (io.zer0.muse.ui.chat.SlashCommand) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
        tonalElevation = MuseElevation.low,
    ) {
        Column(
            modifier = Modifier.heightIn(max = MusePaddings.maxMessageFieldHeight)
                .verticalScroll(rememberScrollState())
                .padding(vertical = MusePaddings.tightGap),
        ) {
            commands.take(6).forEach { cmd ->
                Row(
                    modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { onPick(cmd) },
                        )
                        .padding(horizontal = MusePaddings.screen, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(cmd.descriptionResId),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun StopComposerGeneration(progressLabel: String? = null, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "stopScale",
    )
    Box(
        modifier = Modifier.size(MuseIconSizes.touchTarget).clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = progressLabel == null,
            role = Role.Button,
            onClick = onClick,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(MuseIconSizes.stopButton)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.error),
            contentAlignment = Alignment.Center,
        ) {
            if (progressLabel != null) {
                MuseSpinner(
                    size = MuseIconSizes.iconSmall,
                    color = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.semantics { contentDescription = progressLabel },
                )
            } else {
                Icon(
                    imageVector = MuseIcons.square,
                    contentDescription = stringResource(R.string.chat_stop_generation_cd),
                    tint = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
    }
}
