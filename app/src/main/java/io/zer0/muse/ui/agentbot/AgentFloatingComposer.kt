package io.zer0.muse.ui.agentbot

import io.zer0.muse.ui.common.chat.TaskInquiry

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ComposerKeyboardState
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentMentionDispatch
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.chat.ComposerDraftActions
import io.zer0.muse.ui.chat.ComposerLayout
import io.zer0.muse.ui.chat.ComposerSlot
import io.zer0.muse.ui.chat.ComposerVoiceButton
import io.zer0.muse.ui.chat.ComposerWidth
import io.zer0.muse.ui.chat.DraftComposerActions
import io.zer0.muse.ui.chat.MentionHighlightTransformation
import io.zer0.muse.ui.chat.MuseToolSheet
import io.zer0.muse.ui.chat.SavedTextQueue
import io.zer0.muse.ui.chat.SavedTextQueueControls
import io.zer0.muse.ui.chat.ToolEntry
import io.zer0.muse.ui.chat.VoiceRecordingInlineBar
import io.zer0.muse.ui.chat.composerSlot
import io.zer0.muse.ui.chat.rememberComposerExpanded
import io.zer0.muse.ui.chat.rememberComposerExpansion
import io.zer0.muse.ui.chat.showsVoiceStatus
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseIconContainer
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.PendingImagesShelf
import io.zer0.muse.ui.common.surface.MuseIsland
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseComposerSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import androidx.compose.animation.AnimatedVisibility
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.composer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 底部独立悬浮药丸输入岛。
 *
 * 外层不铺背景底条，直接叠浮在全屏对话流之上；
 * 与常规对话输入岛统一材质、按钮节奏与加号工具抽屉，后台任务执行期间仍不锁定输入。
 */
@Composable
internal fun AgentFloatingComposer(
    composer: AgentBotUiState.Composer,
    busy: AgentBotUiState.Busy,
    isStreaming: Boolean,
    errorText: String?,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onPickImages: () -> Unit,
    onPickGalleryImages: (List<android.net.Uri>) -> Unit = {},
    onCapturePhoto: () -> Unit,
    onRemoveImage: (String) -> Unit,
    onVoiceInput: () -> Unit = {},
    onOpenWorkbench: () -> Unit,
    onStartTeach: () -> Unit,
    onOpenModel: (() -> Unit)?,
    onOpenProviderSettings: (() -> Unit)?,
    onOpenRuntimeInstall: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enterToSend: Boolean = false,
    showExpandButton: Boolean = false,
    isWebSearchEnabled: Boolean = false,
    isRecording: Boolean = false,
    asrStatus: ASRStatus = ASRStatus.Idle,
    asrErrorMessage: String? = null,
    recordingAmplitudes: State<List<Float>>? = null,
    showMic: Boolean = true,
    onStartRecording: (() -> Boolean)? = null,
    onStopRecording: (() -> Unit)? = null,
    onCancelRecording: (() -> Unit)? = null,
    onClearQuote: () -> Unit = {},
    onCancelEdit: () -> Unit = {},
    onToggleWebSearch: () -> Unit = {},
    onOpenKnowledgePicker: () -> Unit = {},
    onPreviewPendingImage: (Int) -> Unit = {},
    replyPreference: String? = null,
    onOpenReplyPreference: (() -> Unit)? = null,
    reasoning: io.zer0.muse.data.ReasoningDecision? = null,
    onOpenReasoning: (() -> Unit)? = null,
    onClearReplyPreference: () -> Unit = {},
    selectedSkillName: String? = null,
    onClearSelectedSkill: () -> Unit = {},
    onOpenWorkspaceScope: (() -> Unit)? = null,
    onOpenConversationBackground: (() -> Unit)? = null,
    requestInputFocus: Boolean = false,
    onInputFocusConsumed: () -> Unit = {},
    draftActions: ComposerDraftActions? = null,
    savedTextControls: SavedTextQueueControls? = null,
    savingTextDrafts: Boolean = false,
    prediction: String? = null,
    onAcceptPrediction: () -> Boolean = { false },
) {
    val imeKeyboard = remember { ComposerKeyboardState() }
    var showToolSheet by rememberSaveable { mutableStateOf(false) }
    var showFullscreenEditor by rememberSaveable { mutableStateOf(false) }
    var showAccessories by remember { mutableStateOf(false) }
    val compactForKeyboard = LocalAgentCompactConversation.current
    val samples = recordingAmplitudes ?: remember { mutableStateOf(emptyList<Float>()) }
    var isSlideCancelling by remember(samples) { mutableStateOf(false) }
    var voiceCancelApproach by remember(samples) { mutableFloatStateOf(0f) }
    val localizedResources = LocalResources.current
    val hapticFeedback = LocalHapticFeedback.current
    val glassConfig = LocalLiquidGlass.current
    val voiceStatusActive = asrStatus.showsVoiceStatus(isRecording)
    val hasInput = composer.text.isNotBlank() || composer.pendingImages.isNotEmpty()
    val blockStreamingSend = isStreaming && (composer.pendingImages.isNotEmpty() || composer.editingMessageId != null ||
        composer.quotedMessage != null || composer.fromPrediction || TaskInquiry.parse(composer.text) == null)
    val canSend = hasInput && !savingTextDrafts && !voiceStatusActive
    val visibleDraftActions = draftActions?.takeIf { hasInput && !voiceStatusActive }
    val plusCd = stringResource(R.string.agent_hub_plus_cd)
    val voiceCd = stringResource(R.string.agent_hub_voice_cd)
    val sendCd = stringResource(R.string.action_send)
    val mentionTargets = rememberMentionTargets(excludeBotId = composer.botId)
    val mentionQuery = remember(composer.text) { AgentMentionDispatch.activeQuery(composer.text) }
    val mentionMatches = remember(mentionQuery, mentionTargets) {
        if (mentionQuery == null) {
            emptyList()
        } else {
            AgentMentionDispatch.filter(mentionTargets, mentionQuery.query)
        }
    }
    LaunchedEffect(voiceStatusActive) {
        if (voiceStatusActive) showToolSheet = false
    }
    LaunchedEffect(asrStatus, asrErrorMessage) {
        if (asrStatus == ASRStatus.Error) {
            val message = asrErrorMessage?.takeIf { it.isNotBlank() }
                ?: localizedResources.getString(R.string.chat_recording_start_failed)
            MuseToast.show(message)
        }
    }
    val mentionColor = MaterialTheme.colorScheme.primary
    val mentionTransform = remember(mentionColor) { MentionHighlightTransformation(mentionColor) }

    val hasAccessories = !errorText.isNullOrBlank() || replyPreference != null && onOpenReplyPreference != null ||
        selectedSkillName != null || !composer.editingMessageId.isNullOrBlank() || composer.quotedMessage != null ||
        mentionMatches.isNotEmpty() || savedTextControls?.items?.isNotEmpty() == true
    LaunchedEffect(hasAccessories) { if (!hasAccessories) showAccessories = false }
    val draftControls: @Composable () -> Unit = {
        if (visibleDraftActions != null) {
            DraftComposerActions(
                visibleDraftActions,
                savedTextControls?.sessionId,
                canSplit = composer.text.isNotBlank(),
                saving = savingTextDrafts || busy.sending,
            )
        }
    }
    val accessories: @Composable () -> Unit = {
        if (!errorText.isNullOrBlank()) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = MusePaddings.contentGap),
            )
        }

        if (replyPreference != null && onOpenReplyPreference != null) {
            MuseIsland(modifier = Modifier.fillMaxWidth(), backgroundAlpha = 1f) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.bubbleInner),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.agent_reply_preference_preview, replyPreference),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).clickable(onClick = onOpenReplyPreference),
                    )
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        contentDescription = stringResource(R.string.agent_reply_preference_remove),
                        onClick = onClearReplyPreference,
                    )
                }
            }
        }
        selectedSkillName?.let { skillName ->
            MuseIsland(modifier = Modifier.fillMaxWidth(), backgroundAlpha = 1f) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.bubbleInner),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.agent_chat_skill_selected, skillName),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        contentDescription = stringResource(R.string.agent_chat_skill_remove_from_draft),
                        onClick = onClearSelectedSkill,
                    )
                }
            }
        }

        val editingActive = !composer.editingMessageId.isNullOrBlank()
        if (editingActive) {
            MuseIsland(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onCancelEdit,
                    ),
                backgroundAlpha = 1f,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.bubbleInner),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.common_edit),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = MuseIcons.x,
                        contentDescription = stringResource(R.string.common_cancel),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
            }
        } else {
            composer.quotedMessage?.let { quoted ->
                MuseIsland(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClearQuote,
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
                                    if (quoted.role == AgentBotUiState.Role.USER) {
                                        R.string.quote_label_user
                                    } else {
                                        R.string.quote_label_assistant
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = agentMessageExcerpt(quoted),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            contentDescription = stringResource(R.string.quote_clear),
                            onClick = onClearQuote,
                        )
                    }
                }
            }
        }

        if (mentionMatches.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                itemsIndexed(
                    items = mentionMatches,
                    key = { _, target -> target.botId },
                ) { _, target ->
                    MuseCapsuleButton(
                        text = target.displayName,
                        onClick = {
                            mentionQuery?.let { query ->
                                MuseHaptics.light(hapticFeedback)
                                onTextChange(
                                    AgentMentionDispatch.applySelection(
                                        text = composer.text,
                                        query = query,
                                        target = target,
                                    ),
                                )
                            }
                        },
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                        leadingIcon = MuseIcons.users,
                    )
                }
            }
        }

        if (savedTextControls != null) SavedTextQueue(savedTextControls)
        if (showAccessories) draftControls()
    }
    val sidePadding = if (compactForKeyboard) MusePaddings.tightGap else MusePaddings.inputIslandHorizontal
    Column(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .padding(
                start = sidePadding,
                end = sidePadding,
                top = MusePaddings.tightGap,
                bottom = if (compactForKeyboard) MusePaddings.tightGap else MusePaddings.inputIslandBottomGap,
            ),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.inputStackGap),
    ) {
        AnimatedVisibility(
            visible = !compactForKeyboard && hasAccessories && !showAccessories,
            enter = MuseMotion.expandFadeEnter(MuseAnimation.FAST_MS),
            exit = MuseMotion.expandFadeExit(MuseAnimation.FAST_MS),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.inputStackGap)) { accessories() }
        }
        PendingImagesShelf(
            images = composer.pendingImages,
            onPreview = onPreviewPendingImage,
            onRemove = { index -> onRemoveImage(composer.pendingImages[index]) },
            modifier = Modifier.padding(horizontal = MusePaddings.tightGap),
        )
        val composerFocused = remember { mutableStateOf(false) }
        var acceptFocused by remember { mutableStateOf(false) }
        var caretAtEndTick by remember { mutableIntStateOf(0) }
        val preview = prediction?.takeIf {
            composer.text.isEmpty() && composer.pendingImages.isEmpty() && composer.quotedMessage == null &&
                composer.editingMessageId == null && !voiceStatusActive && !isStreaming && !busy.sending &&
                !savingTextDrafts && !showToolSheet && !showFullscreenEditor && !showAccessories
        }
        val showAccept = preview != null && (composerFocused.value || acceptFocused)
        LaunchedEffect(showAccept) { if (!showAccept) acceptFocused = false }
        val inputControlsFocused = rememberUpdatedState(composerFocused.value || acceptFocused)
        AgentConversationKeyboardWindow(inputControlsFocused.value)
        val composerExpanded = rememberComposerExpanded(inputControlsFocused) && !voiceStatusActive && !compactForKeyboard
        val animatedExpansion = rememberComposerExpansion(composerExpanded)
        val collapsedExpansion = rememberUpdatedState(0f)
        val fullWidth = rememberUpdatedState(1f)
        val composerExpansion = if (compactForKeyboard) collapsedExpansion else animatedExpansion
        val voiceWidthExpansion = rememberComposerExpansion(voiceStatusActive)
        val hasExpansion by remember(composerExpansion) { derivedStateOf { composerExpansion.value > 0f } }
        val expandedControls = (composerExpanded || hasExpansion) && !voiceStatusActive
        val draftActionWidth = if (visibleDraftActions == null) 0f else MuseIconSizes.touchTarget.value
        val predictionActionWidth = if (showAccept) MusePaddings.maxInlineWidth.value else 0f
        val hasToolbarRoom = LocalConfiguration.current.screenWidthDp >=
            io.zer0.muse.ui.theme.MuseQuickActionSizes.singleRowMinWidth.value + draftActionWidth + predictionActionWidth
        val glassEnabled = glassConfig.enabled
        val islandModifier: Modifier = if (glassEnabled) {
            io.zer0.muse.ui.theme.glassSurfaceModifier(
                shape = MuseShapes.composer,
                surfaceColor = MaterialTheme.colorScheme.surface,
                config = glassConfig,
                role = io.zer0.muse.ui.theme.GlassRole.COMPOSER,
            )
        } else {
            Modifier
        }
        ComposerWidth(
            if (compactForKeyboard) fullWidth else composerExpansion,
            voiceExpansion = voiceWidthExpansion,
        ) { width ->
            Surface(
                color = if (glassEnabled) Color.Transparent else MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = MuseShapes.composer,
                border = if (glassEnabled) null else BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = if (glassEnabled) MuseElevation.none else MuseElevation.medium,
                modifier = width.then(islandModifier),
            ) {
                val islandContentColor = LocalContentColor.current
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
                    val inputFocus = remember { FocusRequester() }
                    val keyboard = LocalSoftwareKeyboardController.current
                    val inputWritable = !voiceStatusActive && !savingTextDrafts
                    LaunchedEffect(requestInputFocus, inputWritable) {
                        if (requestInputFocus && inputWritable) {
                            withFrameNanos { }
                            if (inputFocus.requestFocus()) {
                                withFrameNanos { }
                                keyboard?.show()
                            }
                            onInputFocusConsumed()
                        }
                    }
                    if (voiceStatusActive) {
                        VoiceRecordingInlineBar(
                            asrStatus = asrStatus,
                            amplitudes = samples,
                            isSlideCancelling = isSlideCancelling,
                            cancelApproach = { voiceCancelApproach },
                            modifier = Modifier.composerSlot(ComposerSlot.Input),
                        )
                    }
                    if (!voiceStatusActive) {
                        MuseTactileButton(
                            icon = MuseIcons.plus,
                            contentDescription = plusCd,
                            tint = islandContentColor,
                            modifier = Modifier.composerSlot(ComposerSlot.Start),
                            onClick = {
                                MuseHaptics.light(hapticFeedback)
                                showToolSheet = true
                            },
                        )
                        if (compactForKeyboard && hasAccessories) {
                            MuseTactileButton(
                                icon = if (errorText.isNullOrBlank()) MuseIcons.stack else MuseIcons.info,
                                contentDescription = stringResource(R.string.chat_draft_unsent),
                                container = MuseIconContainer.Neutral,
                                iconSize = MuseIconSizes.iconSmall,
                                modifier = Modifier.composerSlot(ComposerSlot.Start),
                                onClick = { showAccessories = true },
                            )
                        }
                    }
                    MuseTextField(
                        value = composer.text,
                        readOnly = !inputWritable,
                        onValueChange = onTextChange,
                        onTextEdit = { previous, next ->
                            imeKeyboard.onCompositionChanged(next.composition != null, SystemClock.uptimeMillis())
                            if (previous.composition != null || next.composition != null) {
                                next
                            } else {
                                io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
                                    .repairEdit(previous.text, next.text)?.let { (text, cursor) ->
                                        TextFieldValue(text, TextRange(cursor))
                                    } ?: next
                            }
                        },
                        containerColor = Color.Transparent,
                        textColor = if (glassConfig.enabled) islandContentColor else null,
                        visualTransformation = mentionTransform,
                        focusRequester = inputFocus,
                        caretAtEndTick = caretAtEndTick,
                        minLines = if (composerExpanded) 2 else 1,
                        maxLines = if (composerExpanded) 5 else 1,
                        placeholder = {
                            Text(
                                text = preview ?: stringResource(R.string.chat_placeholder_simple),
                                color = if (preview != null && !glassConfig.enabled) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else if (preview != null) {
                                    islandContentColor.copy(alpha = MuseAlpha.mutedSurface)
                                } else if (glassConfig.enabled) {
                                    islandContentColor
                                } else {
                                    islandContentColor.copy(
                                        alpha = MuseAlpha.mutedSurface,
                                    )
                                },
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
                                if (canSend && !blockStreamingSend && inputWritable && imeKeyboard.canAcceptImeSend(SystemClock.uptimeMillis())) {
                                    MuseHaptics.medium(hapticFeedback)
                                    onSend()
                                }
                            },
                        ),
                        modifier = Modifier
                            .composerSlot(if (voiceStatusActive) ComposerSlot.Hidden else ComposerSlot.Input)
                            .onFocusChanged {
                                if (!it.hasFocus) imeKeyboard.reset()
                                composerFocused.value = it.hasFocus
                            }
                            .heightIn(min = MuseIconSizes.inputMinHeight, max = MusePaddings.maxMessageFieldHeight),
                        onPreviewFieldKey = { event, value, applyEdit ->
                            imeKeyboard.handleHardwareEnter(
                                event.nativeKeyEvent, value, enterToSend, blockStreamingSend, canSend, applyEdit, onSend,
                            )
                        },
                    )

                    if (showExpandButton && expandedControls && hasToolbarRoom) {
                        MuseTactileButton(
                            icon = MuseIcons.maximize,
                            contentDescription = stringResource(R.string.chat_input_action_fullscreen),
                            tint = islandContentColor.copy(alpha = MuseAlpha.disabledContent),
                            modifier = Modifier.composerSlot(ComposerSlot.ExpandedEnd)
                                .graphicsLayer { alpha = composerExpansion.value },
                            enabled = composerExpanded,
                            onClick = { showFullscreenEditor = true },
                        )
                    }

                    if (expandedControls && !isStreaming && hasToolbarRoom) {
                        MuseTactileButton(
                            icon = MuseIcons.bookOpen,
                            contentDescription = stringResource(R.string.chat_tool_knowledge),
                            modifier = Modifier.composerSlot(ComposerSlot.Tools)
                                .graphicsLayer { alpha = composerExpansion.value },
                            enabled = composerExpanded,
                            onClick = onOpenKnowledgePicker,
                        )
                        onOpenModel?.let { open ->
                            MuseTactileButton(
                                icon = MuseIcons.memoryChip,
                                contentDescription = stringResource(R.string.model_switch_title),
                                modifier = Modifier.composerSlot(ComposerSlot.Tools)
                                    .graphicsLayer { alpha = composerExpansion.value },
                                enabled = composerExpanded,
                                onClick = open,
                            )
                        }
                    }
                    if ((voiceStatusActive || showMic) &&
                        onStartRecording != null && onStopRecording != null && onCancelRecording != null
                    ) {
                        key(samples) {
                            ComposerVoiceButton(
                                isRecording,
                                asrStatus,
                                isSlideCancelling,
                                { voiceCancelApproach },
                                onSlide = { cancelling, progress ->
                                    isSlideCancelling = cancelling
                                    voiceCancelApproach = progress
                                },
                                onStart = onStartRecording,
                                onStop = onStopRecording,
                                onCancel = onCancelRecording,
                                enabled = !savingTextDrafts && !voiceStatusActive,
                            )
                        }
                    }
                    if (!(compactForKeyboard && hasAccessories) && !showAccessories) draftControls()
                    if (showMic && !composerExpanded && !voiceStatusActive && onStartRecording == null) {
                        MuseTactileButton(
                            icon = MuseIcons.microphone,
                            contentDescription = voiceCd,
                            tint = islandContentColor.copy(alpha = MuseAlpha.disabledContent),
                            onClick = {
                                MuseHaptics.light(hapticFeedback)
                                onVoiceInput()
                            },
                        )
                    }
                    if (showAccept) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.bot98_composebox_accept),
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                            labelMaxLines = 2,
                            modifier = Modifier
                                .heightIn(min = MuseIconSizes.touchTarget)
                                .widthIn(max = MusePaddings.maxInlineWidth)
                                .onFocusChanged { acceptFocused = it.hasFocus },
                            onClick = {
                                if (onAcceptPrediction()) {
                                    MuseHaptics.light(hapticFeedback)
                                    caretAtEndTick++
                                    if (inputFocus.requestFocus()) keyboard?.show()
                                }
                            },
                        )
                    }
                    MuseTactileButton(
                        icon = MuseIcons.arrowUp,
                        contentDescription = sendCd,
                        enabled = canSend,
                        container = if (canSend) MuseIconContainer.Solid else MuseIconContainer.Neutral,
                        visualSize = MuseIconSizes.stopButton,
                        iconSize = MuseIconSizes.iconSmall,
                        onClick = {
                            MuseHaptics.medium(hapticFeedback)
                            onSend()
                        },
                    )
                }
            }
        }
    }

    if (showAccessories && hasAccessories) {
        MuseBottomSheet(onDismissRequest = { showAccessories = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.inputStackGap)) { accessories() }
        }
    }

    if (showFullscreenEditor) {
        MuseDialog(
            onDismissRequest = { showFullscreenEditor = false },
            title = stringResource(R.string.chat_input_action_fullscreen),
            content = {
                MuseTextField(
                    value = composer.text,
                    onValueChange = { text ->
                        val edit = io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.repairEdit(composer.text, text)
                        onTextChange(edit?.first ?: text)
                    },
                    placeholder = { Text(stringResource(R.string.chat_placeholder_simple)) },
                    minLines = 6,
                    maxLines = 14,
                    visualTransformation = mentionTransform,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmText = if (canSend) stringResource(R.string.action_send) else stringResource(R.string.common_done),
            onConfirm = {
                showFullscreenEditor = false
                if (canSend) onSend()
            },
            dismissText = stringResource(R.string.common_close),
            onDismiss = { showFullscreenEditor = false },
        )
    }

    if (showToolSheet) {
        val workbenchTitle = stringResource(R.string.agent_hub_quick_workbench)
        val teachTitle = stringResource(R.string.agent_hub_quick_teach)
        val webSearchTitle = stringResource(R.string.chat_web_search_cd)
        val knowledgeTitle = stringResource(R.string.chat_tool_knowledge)
        val fullscreenTitle = stringResource(R.string.chat_input_action_fullscreen)
        val modelTitle = stringResource(R.string.chat_select_provider)
        val providerTitle = stringResource(R.string.agent_screen_provider_settings)
        val runtimeTitle = stringResource(R.string.agent_screen_runtime_install)
        val toolEntries = buildList {
            add(
                ToolEntry(
                    icon = MuseIcons.computer,
                    title = workbenchTitle,
                    titleRes = R.string.agent_hub_quick_workbench,
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        showToolSheet = false
                        onOpenWorkbench()
                    },
                ),
            )
            add(
                ToolEntry(
                    icon = MuseIcons.globe,
                    title = webSearchTitle,
                    titleRes = R.string.chat_web_search_cd,
                    isActive = isWebSearchEnabled,
                    showArrow = false,
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        onToggleWebSearch()
                    },
                ),
            )
            add(
                ToolEntry(
                    icon = MuseIcons.book,
                    title = knowledgeTitle,
                    titleRes = R.string.chat_tool_knowledge,
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        showToolSheet = false
                        onOpenKnowledgePicker()
                    },
                ),
            )
            if (onOpenWorkspaceScope != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.folder,
                        title = stringResource(R.string.workspace_session_scope),
                        titleRes = R.string.workspace_session_scope,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenWorkspaceScope()
                        },
                    ),
                )
            }
            if (reasoning != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.brain,
                        title = stringResource(R.string.chat_deep_thinking_cd),
                        titleRes = R.string.chat_deep_thinking_cd,
                        isActive = reasoning.effective?.let { it != io.zer0.ai.core.ReasoningLevel.OFF } == true,
                        enabled = onOpenReasoning != null,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenReasoning?.invoke()
                        },
                    ),
                )
            }
            if (onOpenReplyPreference != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.sliders,
                        title = stringResource(R.string.agent_reply_preference_title),
                        titleRes = R.string.agent_reply_preference_title,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenReplyPreference()
                        },
                    ),
                )
            }
            if (onOpenConversationBackground != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.image,
                        title = stringResource(R.string.chat_conversation_background),
                        titleRes = R.string.chat_conversation_background,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenConversationBackground()
                        },
                    ),
                )
            }
            add(
                ToolEntry(
                    icon = MuseIcons.handFinger,
                    title = teachTitle,
                    titleRes = R.string.agent_hub_quick_teach,
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        showToolSheet = false
                        onStartTeach()
                    },
                ),
            )
            add(
                ToolEntry(
                    icon = MuseIcons.maximize,
                    title = fullscreenTitle,
                    onClick = {
                        MuseHaptics.light(hapticFeedback)
                        showToolSheet = false
                        showFullscreenEditor = true
                    },
                ),
            )
            if (onOpenModel != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.memoryChip,
                        title = modelTitle,
                        titleRes = R.string.chat_select_provider,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenModel()
                        },
                    ),
                )
            }
            if (onOpenProviderSettings != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.sliders,
                        title = providerTitle,
                        titleRes = R.string.agent_screen_provider_settings,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenProviderSettings()
                        },
                    ),
                )
            }
            if (onOpenRuntimeInstall != null) {
                add(
                    ToolEntry(
                        icon = MuseIcons.terminal,
                        title = runtimeTitle,
                        titleRes = R.string.agent_screen_runtime_install,
                        onClick = {
                            MuseHaptics.light(hapticFeedback)
                            showToolSheet = false
                            onOpenRuntimeInstall()
                        },
                    ),
                )
            }
        }
        MuseToolSheet(
            hapticFeedback = hapticFeedback,
            onPickImage = {
                showToolSheet = false
                onPickImages()
            },
            onPickGalleryImages = { uris ->
                showToolSheet = false
                onPickGalleryImages(uris)
            },
            onCapturePhoto = {
                showToolSheet = false
                onCapturePhoto()
            },
            entries = toolEntries,
            onDismiss = { showToolSheet = false },
            featuredTitleRes = listOf(
                R.string.agent_hub_quick_workbench,
                R.string.chat_web_search_cd,
            ),
        )
    }
}

/**
 * 输入框 `@` 胶囊条的队友数据源。
 *
 * 只读取已启用且昵称非空的助手；当前正在对话的助手不出现在候选里，
 * 避免用户 @ 自己形成一次无意义的转派。仓储从容器按需取，预览或极早初始化阶段
 * 取不到时退化为空列表，由输入框保持普通文本行为。
 */
@Composable
private fun rememberMentionTargets(excludeBotId: String): List<AgentMentionDispatch.Target> {
    val repository = remember {
        org.koin.core.context.GlobalContext.getOrNull()
            ?.getOrNull<io.zer0.muse.data.assistant.AssistantRepository>()
    }
    val assistantsFlow: Flow<List<AssistantEntity>> = remember(repository) {
        repository?.observeAll ?: flowOf(emptyList())
    }
    val assistants by assistantsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val unavailableFlow = remember {
        org.koin.core.context.GlobalContext.getOrNull()
            ?.getOrNull<io.zer0.muse.data.agentbot.AgentBotRepository>()
            ?.observeUnavailableMentionTargets() ?: flowOf(emptySet<String>())
    }
    val unavailable by unavailableFlow.collectAsStateWithLifecycle(initialValue = emptySet())
    return remember(assistants, excludeBotId, unavailable) {
        assistants.asSequence()
            .filter { it.enabled && it.id.isNotBlank() && it.id != excludeBotId && it.id !in unavailable && it.name.isNotBlank() }
            .map { assistant ->
                AgentMentionDispatch.Target(
                    botId = assistant.id,
                    displayName = assistant.name.trim(),
                )
            }
            .toList()
    }
}
