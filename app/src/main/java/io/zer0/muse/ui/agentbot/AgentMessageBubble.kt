package io.zer0.muse.ui.agentbot

import io.zer0.muse.ui.chat.withoutPendingReplyMarker
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotAnnotationEntity
import io.zer0.muse.data.agentbot.BotGoalPlanDraft
import io.zer0.muse.data.agentbot.toAgentTranscriptMessage
import io.zer0.muse.data.agentbot.BotReasoningSummary
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.chat.AssistantReplyBubbles
import io.zer0.muse.ui.chat.AssistantReplyReveal
import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.chat.TextSelectionPanel
import io.zer0.muse.ui.chat.chatShareBody
import io.zer0.muse.ui.chat.copyChatText
import io.zer0.muse.ui.chat.rememberAssistantReplyParts
import io.zer0.muse.ui.chat.rememberSingleMessageShare
import io.zer0.muse.ui.common.chat.AssistantMessageSurface
import io.zer0.muse.ui.common.chat.ChatMessageBodyColors
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.chatMessageBodyColors
import io.zer0.muse.ui.common.chat.messageMenuAccess
import io.zer0.muse.ui.common.chat.replyReasoningMetadata
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.MessageImageGallery
import io.zer0.muse.ui.common.media.photoSendArrival
import io.zer0.muse.ui.common.media.chatImageModels
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.BubbleColors
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.rememberBubbleColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class AgentReactionPreset(
    val value: String,
    val icon: ImageVector,
    @StringRes val label: Int,
)

private val quickReactions by lazy {
    listOf(
        AgentReactionPreset("👌", MuseIcons.circleCheck, R.string.chat_reaction_agree),
        AgentReactionPreset("👍", MuseIcons.thumbUp, R.string.chat_reaction_like),
        AgentReactionPreset("❤️", MuseIcons.heart, R.string.chat_reaction_love),
        AgentReactionPreset("👀", MuseIcons.eye, R.string.chat_reaction_notice),
        AgentReactionPreset("🤔", MuseIcons.brain, R.string.chat_reaction_think),
        AgentReactionPreset("🎉", MuseIcons.sparkle, R.string.chat_reaction_celebrate),
    )
}

private data class AgentMessageBubbleAppearance(
    val displayText: String,
    val inlineLinks: List<SourceLinkItem>,
    val bubbleShape: androidx.compose.ui.graphics.Shape,
    val colors: BubbleColors,
    val bodyStyle: androidx.compose.ui.text.TextStyle,
)

@Composable
internal fun ReadOnlyHistoryMessageBubble(
    message: UIMessage,
    chatPreferences: ChatPreferences,
    onOpenMediaViewer: (List<String>, Int) -> Unit,
) {
    AgentMessageBubble(
        message = message.toAgentTranscriptMessage(),
        reactions = emptyList(),
        chatPreferences = chatPreferences,
        showReplyModelName = chatPreferences.showModelName,
        onDelete = {},
        onReact = {},
        onRemoveReaction = {},
        onOpenMediaViewer = onOpenMediaViewer,
        readOnly = true,
    )
}

@Composable
private fun rememberAgentMessageBubbleAppearance(
    message: AgentBotUiState.PublishedMessage,
    isUser: Boolean,
    chatPreferences: ChatPreferences,
    showPublishedSources: Boolean,
    goalPlanDraft: BotGoalPlanDraft?,
): AgentMessageBubbleAppearance {
    val displayText = remember(message.text, isUser, goalPlanDraft) {
        if (isUser) {
            io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.displayText(message.text)
        } else {
            val source = goalPlanDraft?.withoutPlanBlock(message.text) ?: message.text
            io.zer0.muse.transformer.InternalMarkupSanitizer.displayContent(source)
        }
    }
    val inlineLinks = remember(displayText, message.citationUrls, showPublishedSources) {
        val inline = extractInlineSourceLinks(io.zer0.muse.ui.markdown.withoutNativeTaskCards(displayText))
        if (!showPublishedSources) return@remember inline
        val citations = message.citationUrls.mapNotNull { url ->
            val parsed = Uri.parse(url)
            parsed.host?.takeIf { parsed.scheme == "http" || parsed.scheme == "https" }
                ?.let { SourceLinkItem(it, url) }
        }
        (inline + citations).distinctBy { it.url }.take(3)
    }
    val bubbleRadius = chatPreferences.bubbleRadius.coerceIn(0, 28).toFloat()
    val bubbleShape = if (isUser) {
        MuseBubbleStyles.userBubbleShape(bubbleRadius)
    } else {
        MuseBubbleStyles.assistantBubbleShape(bubbleRadius)
    }
    val colors = rememberBubbleColors(chatPreferences, if (isUser) BubbleRole.USER else BubbleRole.ASSISTANT)
    val baseBodyStyle = MaterialTheme.typography.bodyMedium
    val bodyStyle = remember(baseBodyStyle, chatPreferences.messageFontScale, chatPreferences.messageLetterSpacingEm) {
        ChatBodyTypography.style(baseBodyStyle, chatPreferences)
    }
    return AgentMessageBubbleAppearance(
        displayText = displayText,
        inlineLinks = inlineLinks,
        bubbleShape = bubbleShape,
        colors = colors,
        bodyStyle = bodyStyle,
    )
}

/**
 * 沉浸式对话气泡，支持气泡底角压边悬浮 Emoji 反应贴纸、内联来源链接胶囊与长按快捷菜单。
 *
 * 与主对话气泡共用 [ChatPreferences]（圆角、字号缩放、字距、通栏、时间戳、模型名、思考展开）与假液态玻璃质感。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun AgentMessageBubble(
    message: AgentBotUiState.PublishedMessage,
    reactions: List<AgentBotUiState.MessageReactionUi>,
    onRetry: (() -> Unit)? = null,
    onDelete: () -> Unit,
    onReact: (String) -> Unit,
    onRemoveReaction: (String) -> Unit,
    onQuote: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onSaveAsRoutine: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    chatPreferences: ChatPreferences = ChatPreferences(),
    onOpenMediaViewer: ((List<String>, Int) -> Unit)? = null,
    onSavePreference: (() -> Unit)? = null,
    onSaveSkill: (() -> Unit)? = null,
    onHandoffToAssistant: (() -> Unit)? = null,
    readOnly: Boolean = false,
    showPublishedSources: Boolean = false,
    assistantReplyReveal: AssistantReplyReveal? = null,
    onAssistantBubbleRevealed: () -> Unit = {},
    showReplyModelName: Boolean = chatPreferences.agentShowModelName,
    onOpenGoalPlan: ((BotGoalPlanDraft) -> Unit)? = null,
    onRelateToGoal: (() -> Unit)? = null,
) {
    val isUser = message.role == AgentBotUiState.Role.USER
    val replyMetadata = if (isUser) {
        null
    } else {
        replyReasoningMetadata(
            raw = remember(message.reasoningReceiptJson, showReplyModelName, chatPreferences.showReasoningReceipt) {
                if (showReplyModelName || chatPreferences.showReasoningReceipt) {
                    message.reasoningReceiptJson?.let(BotReasoningSummary::requestReceipt)
                } else {
                    null
                }
            },
            showModel = showReplyModelName,
            modelLabel = message.modelId,
            showReceipt = chatPreferences.showReasoningReceipt,
        )
    }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuExpanded by remember(message.messageId) { mutableStateOf(false) }
    io.zer0.muse.ui.common.chat.KeepMessagePosition(menuExpanded)
    val pageSelection = io.zer0.muse.ui.chat.LocalConversationSelection.current
    var textSelection by remember(message.messageId) { mutableStateOf<String?>(null) }
    val copyBody = remember(message.text, isUser) { chatShareBody(message.text, isUser).takeIf(String::isNotBlank) }
    val visibleReasoning = remember(message.reasoningReceiptJson, isUser, chatPreferences.agentShowThinking) {
        if (isUser || !chatPreferences.agentShowThinking) "" else BotReasoningSummary.read(message.reasoningReceiptJson)
    }
    val shareMessage = rememberSingleMessageShare(message.messageId, if (readOnly) "" else copyBody.orEmpty())
    fun copyText(text: String) {
        scope.launch { copyChatText(context, text) }
    }
    var reasoningExpanded by rememberSaveable(message.messageId) {
        mutableStateOf(chatPreferences.reasoningExpandedByDefault)
    }
    var moodExpanded by rememberSaveable(message.messageId) {
        mutableStateOf(chatPreferences.moodExpandedByDefault)
    }
    val visibleMood = remember(message.mood, message.text, message.reasoning, isUser) {
        if (isUser) {
            null
        } else {
            message.mood.takeIf { it.isNotBlank() }
                ?: InternalMarkupSanitizer.extractMood(message.text)
                ?: InternalMarkupSanitizer.extractMood(message.reasoning)
        }
    }
    val bubbleless = !isUser && chatPreferences.assistantBubbleless
    val parsePlanDraft = !readOnly && (onOpenGoalPlan != null || !chatPreferences.botPlanVisible)
    val goalPlanDraft = remember(message.messageId, message.goalPlanDraftSource, message.role, message.text, parsePlanDraft) {
        if (parsePlanDraft) message.goalPlanDraft() else null
    }
    val appearance = rememberAgentMessageBubbleAppearance(message, isUser, chatPreferences, showPublishedSources, goalPlanDraft)
    val splitParts = rememberAssistantReplyParts(
        enabled = goalPlanDraft == null && !isUser && chatPreferences.showAssistantReplyBubbles &&
            message.imageUrls.isEmpty() && message.imageBase64List.isEmpty() &&
            message.ragCitations.isEmpty() && appearance.inlineLinks.isEmpty(),
        text = appearance.displayText,
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                bottom = if (reactions.isNotEmpty()) MusePaddings.auxGap else MusePaddings.tinyGap,
            ),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        val auxWidthModifier = if (bubbleless || chatPreferences.bubbleFullWidth) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
        }
        if (!isUser && chatPreferences.agentShowMood && !visibleMood.isNullOrBlank()) {
            io.zer0.muse.ui.common.chat.MuseMoodCard(
                mood = visibleMood,
                expanded = moodExpanded,
                onToggle = { moodExpanded = !moodExpanded },
                translucentBackground = chatPreferences.translucentMoodBackground,
                modifier = auxWidthModifier,
            )
        }
        if (visibleReasoning.isNotBlank()) {
            io.zer0.muse.ui.common.chat.MuseThinkingPanel(
                reasoning = visibleReasoning,
                expanded = reasoningExpanded,
                onToggle = { reasoningExpanded = !reasoningExpanded },
                translucentBackground = chatPreferences.translucentMoodBackground,
                isThinkingActive = false,
                reasoningDurationMs = message.reasoningDurationMs,
                cacheKey = message.messageId,
                modifier = auxWidthModifier,
            )
        }
        AgentMessageBubbleContent(
            layout = AgentMessageBubbleLayout(
                message = message,
                readOnly = readOnly,
                reactions = reactions,
                isUser = isUser,
                reasoningExpanded = reasoningExpanded,
                onToggleReasoning = { reasoningExpanded = !reasoningExpanded },
                onOpenMenu = if (!readOnly || copyBody != null) {
                    (
                        {
                            if (chatPreferences.hapticFeedback) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuExpanded = true
                        }
                        )
                } else {
                    null
                },
                bubbleShape = appearance.bubbleShape,
                colors = appearance.colors,
                chatPreferences = chatPreferences,
                bodyStyle = appearance.bodyStyle,
                displayText = appearance.displayText,
                inlineLinks = appearance.inlineLinks,
                replyMetadata = replyMetadata,
                bubbleFullWidth = chatPreferences.bubbleFullWidth,
                bubbleless = bubbleless,
                showThinking = chatPreferences.agentShowThinking,
                showTimestamp = chatPreferences.showTimestamp,
                use24Hour = chatPreferences.use24Hour,
                onOpenMediaViewer = onOpenMediaViewer,
                context = context,
                splitParts = splitParts,
                assistantReplyReveal = assistantReplyReveal,
                onAssistantBubbleRevealed = onAssistantBubbleRevealed,
                goalPlanCard = if (chatPreferences.botPlanVisible && goalPlanDraft != null && onOpenGoalPlan != null) {
                    { AgentBotGoalPlanCard(goalPlanDraft) { onOpenGoalPlan(goalPlanDraft) } }
                } else {
                    null
                },
            ),
            actions = AgentMessageBubbleActions(
                onCopy = copyBody?.let { text -> { copyText(text) } },
                onSelectText = copyBody?.let { text ->
                    {
                        if (pageSelection == null) textSelection = text
                        else pageSelection.open(message.messageId, message.publicationId, text)
                    }
                },
                onShare = shareMessage.takeUnless { readOnly || copyBody == null },
                onRetry = onRetry.takeUnless { readOnly },
                onDelete = onDelete.takeUnless { readOnly },
                onReact = onReact.takeUnless { readOnly },
                onRemoveReaction = onRemoveReaction,
                onQuote = onQuote?.takeIf { !readOnly && copyBody != null },
                onEdit = onEdit.takeUnless { readOnly },
                onSaveAsRoutine = if (!readOnly && copyBody != null && onSaveAsRoutine != null) ({ onSaveAsRoutine(copyBody) }) else null,
                onSavePreference = onSavePreference.takeUnless { readOnly },
                onSaveSkill = onSaveSkill.takeUnless { readOnly },
                onHandoffToAssistant = onHandoffToAssistant.takeUnless { readOnly },
                onRelateToGoal = onRelateToGoal.takeUnless { readOnly },
            ),
            hasText = copyBody != null,
            menuExpanded = menuExpanded,
            onMenuExpandedChange = { menuExpanded = it },
        )
    }
    textSelection?.let { selectedText ->
        TextSelectionPanel(
            text = selectedText,
            onDismiss = { textSelection = null },
            onCopyAll = {
                textSelection = null
                copyText(selectedText)
            },
        )
    }
}

private data class AgentMessageBubbleLayout(
    val readOnly: Boolean,
    val message: AgentBotUiState.PublishedMessage,
    val reactions: List<AgentBotUiState.MessageReactionUi>,
    val isUser: Boolean,
    val reasoningExpanded: Boolean,
    val onToggleReasoning: () -> Unit,
    val onOpenMenu: (() -> Unit)?,
    val bubbleShape: androidx.compose.ui.graphics.Shape,
    val colors: BubbleColors,
    val chatPreferences: ChatPreferences,
    val bodyStyle: androidx.compose.ui.text.TextStyle,
    val displayText: String,
    val inlineLinks: List<SourceLinkItem>,
    val replyMetadata: String?,
    val bubbleFullWidth: Boolean,
    val bubbleless: Boolean,
    val showThinking: Boolean,
    val showTimestamp: Boolean,
    val use24Hour: Boolean,
    val onOpenMediaViewer: ((List<String>, Int) -> Unit)?,
    val context: android.content.Context,
    val splitParts: List<String>,
    val assistantReplyReveal: AssistantReplyReveal?,
    val onAssistantBubbleRevealed: () -> Unit,
    val goalPlanCard: (@Composable () -> Unit)?,
)

private data class AgentMessageBubbleActions(
    val onCopy: (() -> Unit)?,
    val onSelectText: (() -> Unit)?,
    val onShare: (() -> Unit)?,
    val onRetry: (() -> Unit)?,
    val onDelete: (() -> Unit)?,
    val onReact: ((String) -> Unit)?,
    val onRemoveReaction: (String) -> Unit,
    val onQuote: (() -> Unit)?,
    val onEdit: (() -> Unit)?,
    val onSaveAsRoutine: (() -> Unit)?,
    val onSavePreference: (() -> Unit)?,
    val onSaveSkill: (() -> Unit)?,
    val onHandoffToAssistant: (() -> Unit)?,
    val onRelateToGoal: (() -> Unit)? = null,
)

@Composable
private fun AgentMessageBubbleContent(
    layout: AgentMessageBubbleLayout,
    actions: AgentMessageBubbleActions,
    hasText: Boolean,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (layout.isUser) Arrangement.End else Arrangement.Start,
    ) {
        Box {
            Box(
                modifier = if (layout.bubbleless || (layout.bubbleFullWidth && !layout.isUser)) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
                },
            ) {
                if (layout.splitParts.isEmpty()) {
                    AgentMessageBubbleSurface(
                        readOnly = layout.readOnly,
                        message = layout.message,
                        isUser = layout.isUser,
                        bubbleless = layout.bubbleless,
                        reasoningExpanded = layout.reasoningExpanded,
                        onToggleReasoning = layout.onToggleReasoning,
                        bubbleShape = layout.bubbleShape,
                        colors = layout.colors,
                        chatPreferences = layout.chatPreferences,
                        bodyStyle = layout.bodyStyle,
                        displayText = layout.displayText,
                        inlineLinks = layout.inlineLinks,
                        replyMetadata = layout.replyMetadata,
                        showThinking = layout.showThinking,
                        showTimestamp = layout.showTimestamp,
                        use24Hour = layout.use24Hour,
                        onOpenMenu = layout.onOpenMenu,
                        onOpenMediaViewer = layout.onOpenMediaViewer,
                        context = layout.context,
                        reactions = layout.reactions,
                        goalPlanCard = layout.goalPlanCard,
                    )
                } else {
                    SegmentedAgentMessageBody(layout)
                }
                if (layout.reactions.isNotEmpty()) {
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = MusePaddings.tightGap)) {
                        ReactionCornerBadge(
                            reactions = layout.reactions,
                            isUserMessage = layout.isUser,
                            onTapReaction = { reaction ->
                                if (reaction.actorType == BotAnnotationEntity.ACTOR_USER) {
                                    actions.onRemoveReaction(reaction.id)
                                } else {
                                    layout.onOpenMenu?.invoke()
                                }
                            },
                        )
                    }
                }
            }
            AgentMessageActionMenu(
                expanded = menuExpanded,
                hasText = hasText,
                isUser = layout.isUser,
                onDismiss = { onMenuExpandedChange(false) },
                onReact = actions.onReact,
                onQuote = actions.onQuote,
                onCopy = actions.onCopy,
                onSelectText = actions.onSelectText,
                onEdit = actions.onEdit,
                onRetry = actions.onRetry,
                onSaveAsRoutine = actions.onSaveAsRoutine,
                onSavePreference = actions.onSavePreference,
                onSaveSkill = actions.onSaveSkill,
                onHandoffToAssistant = actions.onHandoffToAssistant,
                onRelateToGoal = actions.onRelateToGoal,
                onShare = actions.onShare,
                onDelete = actions.onDelete,
            )
        }
    }
}

@Composable
private fun SegmentedAgentMessageBody(layout: AgentMessageBubbleLayout) {
    val colors = layout.colors
    val contentColor = if (layout.bubbleless) MaterialTheme.colorScheme.onSurface else colors.content
    val interaction = layout.onOpenMenu?.let { messageMenuAccess(it, onSecondaryClick = it) } ?: Modifier
    Column(
        modifier = interaction.padding(bottom = if (layout.reactions.isNotEmpty()) MusePaddings.contentGap else MusePaddings.tinyGap),
    ) {
        AssistantReplyBubbles(
            parts = layout.splitParts,
            reveal = layout.assistantReplyReveal,
            bubbleless = layout.bubbleless,
            fullWidth = layout.bubbleFullWidth,
            shape = layout.bubbleShape,
            surface = colors.surface,
            color = contentColor,
            chatPreferences = layout.chatPreferences,
            role = BubbleRole.ASSISTANT,
            customSurface = colors.customSurface.takeUnless { layout.bubbleless },
            border = BorderStroke(MuseBorderWidth.hairline, colors.customOutline ?: MuseBubbleStyles.assistantBorderColor()),
            padding = MusePaddings.bubbleInner,
            style = layout.bodyStyle,
            citationUrls = layout.message.citationUrls,
            onOpenMenu = layout.onOpenMenu,
            onReveal = layout.onAssistantBubbleRevealed,
            trailing = {
                MessageBubbleFooter(
                    message = layout.message,
                    replyMetadata = layout.replyMetadata,
                    showTimestamp = layout.showTimestamp,
                    use24Hour = layout.use24Hour,
                    contentColor = contentColor,
                )
            },
        )
    }
}

@Composable
private fun AgentMessageBubbleSurface(
    readOnly: Boolean,
    message: AgentBotUiState.PublishedMessage,
    isUser: Boolean,
    bubbleless: Boolean,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    bubbleShape: androidx.compose.ui.graphics.Shape,
    colors: BubbleColors,
    chatPreferences: ChatPreferences,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    displayText: String,
    inlineLinks: List<SourceLinkItem>,
    replyMetadata: String?,
    showThinking: Boolean,
    showTimestamp: Boolean,
    use24Hour: Boolean,
    onOpenMenu: (() -> Unit)?,
    onOpenMediaViewer: ((List<String>, Int) -> Unit)?,
    context: android.content.Context,
    reactions: List<AgentBotUiState.MessageReactionUi>,
    goalPlanCard: (@Composable () -> Unit)?,
) {
    val contentColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content
    val drawBubble: @Composable (
        AgentBotUiState.PublishedMessage,
        String,
        List<SourceLinkItem>,
        Boolean,
        List<AgentBotUiState.MessageReactionUi>,
    ) -> Unit = { piece, pieceText, pieceLinks, pieceTimestamp, pieceReactions ->
        val bareGallery = pieceText.isBlank() && piece.reasoning.isBlank() && pieceLinks.isEmpty() &&
            piece.imageUrls.size + piece.imageBase64List.size > 1
        AssistantMessageSurface(
            bubbleless = bubbleless || bareGallery,
            color = colors.surface,
            contentColor = contentColor,
            shape = bubbleShape,
            border = BorderStroke(
                width = MuseBorderWidth.hairline,
                color = colors.customOutline ?: if (isUser) MuseBubbleStyles.userBorderColor() else MuseBubbleStyles.assistantBorderColor(),
            ),
            modifier = Modifier
                .padding(bottom = if (pieceReactions.isNotEmpty()) MusePaddings.contentGap else MusePaddings.tinyGap)
                .then(if (bubbleless) Modifier.fillMaxWidth() else if (bareGallery) Modifier else Modifier.clip(bubbleShape))
                .then(
                    if (onOpenMenu != null) {
                        messageMenuAccess(
                            onOpenMenu,
                            onSecondaryClick = onOpenMenu,
                            allowLongPress = pieceText.isBlank() && piece.reasoning.isBlank(),
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            AgentMessageBubbleBody(
                readOnly = readOnly,
                message = piece,
                isUser = isUser,
                bubbleless = bubbleless || bareGallery,
                reasoningExpanded = reasoningExpanded,
                onToggleReasoning = onToggleReasoning,
                contentColor = contentColor,
                customSurface = colors.customSurface.takeUnless { bubbleless },
                messageColors = chatMessageBodyColors(
                    preferences = chatPreferences,
                    role = if (isUser) BubbleRole.USER else BubbleRole.ASSISTANT,
                    bubbleSurface = colors.surface.takeUnless { bubbleless || bareGallery },
                ),
                bodyStyle = bodyStyle,
                displayText = pieceText,
                inlineLinks = pieceLinks,
                replyMetadata = replyMetadata,
                showThinking = showThinking,
                showTimestamp = pieceTimestamp,
                use24Hour = use24Hour,
                onOpenMenu = onOpenMenu,
                onOpenMediaViewer = onOpenMediaViewer,
                context = context,
                goalPlanCard = goalPlanCard,
            )
        }
    }
    val parts = remember(isUser, message.text, message.userBubbles) {
        message.userBubbles.takeIf { bubbles ->
            isUser && bubbles.size > 1 && bubbles.all { it.imageCount == 0 && it.attachmentCount == 0 } &&
                bubbles.joinToString("\n\n") { it.content } == message.text
        }.orEmpty()
    }
    if (parts.isEmpty()) {
        drawBubble(message, displayText, inlineLinks, showTimestamp, reactions)
    } else {
        Column(horizontalAlignment = Alignment.End) {
            parts.forEachIndexed { index, part ->
                val last = index == parts.lastIndex
                val text = chatShareBody(part.content, isUser = true)
                drawBubble(
                    message.copy(text = part.content, userBubbles = emptyList()),
                    text,
                    extractInlineSourceLinks(text).distinctBy { it.url }.take(3),
                    last && showTimestamp,
                    if (last) reactions else emptyList(),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentMessageBubbleBody(
    readOnly: Boolean,
    message: AgentBotUiState.PublishedMessage,
    isUser: Boolean,
    bubbleless: Boolean,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    contentColor: Color,
    customSurface: Color?,
    messageColors: ChatMessageBodyColors?,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    displayText: String,
    inlineLinks: List<SourceLinkItem>,
    replyMetadata: String?,
    showThinking: Boolean,
    showTimestamp: Boolean,
    use24Hour: Boolean,
    onOpenMenu: (() -> Unit)?,
    onOpenMediaViewer: ((List<String>, Int) -> Unit)?,
    context: android.content.Context,
    goalPlanCard: (@Composable () -> Unit)?,
) {
    Column(
        modifier = if (bubbleless) Modifier.fillMaxWidth() else Modifier.padding(MusePaddings.bubbleInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        val imageModels = remember(message.imageUrls, message.imageBase64List) {
            chatImageModels(message.imageBase64List, message.imageUrls)
        }
        val sendingMessageId = message.messageId.takeIf { isUser }
        if (imageModels.size > 1) {
            MessageImageGallery(
                images = imageModels,
                outgoing = isUser,
                onOpenImage = { onOpenMediaViewer?.invoke(imageModels, it) },
                sendingMessageId = sendingMessageId,
                modifier = Modifier.align(if (isUser) Alignment.End else Alignment.Start),
                enabled = onOpenMediaViewer != null,
            )
        } else if (imageModels.size == 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                item {
                    val arrival = photoSendArrival(sendingMessageId, 0, 1)
                    SmartImage(
                        model = imageModels.first(),
                        onImageReady = arrival.onImageReady,
                        contentDescription = stringResource(R.string.chat_image_page_cd, 1, 1),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(MusePaddings.previewThumb)
                            .then(arrival.modifier)
                            .clip(MuseShapes.medium)
                            .clickable(enabled = onOpenMediaViewer != null) {
                                onOpenMediaViewer?.invoke(imageModels, 0)
                            },
                    )
                }
            }
        }
        if (displayText.isNotBlank()) {
            SelectableMessageBody(onOpenMenu = onOpenMenu) {
                CompositionLocalProvider(
                    LocalBubbleSurfaceColor provides customSurface,
                    io.zer0.muse.ui.markdown.LocalSilentCardActions provides !readOnly,
                ) {
                    MarkdownText(
                        text = displayText,
                        style = bodyStyle,
                        color = contentColor,
                        citationUrls = message.citationUrls,
                        cardId = message.messageId,
                        hideHeadingRule = !isUser,
                        messageColors = messageColors,
                    )
                }
            }
        }
        goalPlanCard?.invoke()
        if (!isUser && message.ragCitations.isNotEmpty()) {
            io.zer0.muse.ui.chat.KnowledgeCitationsWithPreview(message.ragCitations, message.text, message.messageId)
        }
        if (!isUser && inlineLinks.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                inlineLinks.forEach { link ->
                    ConfirmedSourceChip(link.label, link.url) { url ->
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }
            }
        }
        MessageBubbleFooter(
            message = message,
            replyMetadata = replyMetadata,
            showTimestamp = showTimestamp,
            use24Hour = use24Hour,
            contentColor = contentColor,
        )
    }
}

@Composable
private fun MessageBubbleFooter(
    message: AgentBotUiState.PublishedMessage,
    replyMetadata: String?,
    showTimestamp: Boolean,
    use24Hour: Boolean,
    contentColor: Color,
) {
    val showTime = showTimestamp && message.createdAt > 0L
    if (!showTime && replyMetadata == null) return
    val footerText = remember(message.createdAt, replyMetadata, showTime, use24Hour) {
        buildList {
            replyMetadata?.let(::add)
            if (showTime) {
                val pattern = if (use24Hour) MuseDateFormats.TIME_SHORT else MuseDateFormats.TIME_12H
                add(SimpleDateFormat(pattern, Locale.getDefault()).format(Date(message.createdAt)))
            }
        }.joinToString(" · ")
    }
    Text(
        text = footerText,
        style = MaterialTheme.typography.labelSmall,
        color = contentColor.copy(alpha = MuseAlpha.subtleBorder),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentMessageActionMenu(
    expanded: Boolean,
    hasText: Boolean,
    isUser: Boolean,
    onDismiss: () -> Unit,
    onReact: ((String) -> Unit)?,
    onQuote: (() -> Unit)?,
    onCopy: (() -> Unit)?,
    onSelectText: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onSaveAsRoutine: (() -> Unit)?,
    onSavePreference: (() -> Unit)?,
    onSaveSkill: (() -> Unit)?,
    onHandoffToAssistant: (() -> Unit)?,
    onRelateToGoal: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    if (!expanded) return
    val quickActions = if (onReact != null) {
        quickReactions.map { reaction ->
            ChatQuickAction(reaction.value, reaction.icon, stringResource(reaction.label)) {
                onDismiss()
                onReact(reaction.value)
            }
        }
    } else {
        emptyList()
    }
    val common = listOfNotNull(
        messageAction("quote", MuseIcons.reply, R.string.message_action_quote, onDismiss, onQuote),
        messageAction(
            "handoff",
            MuseIcons.forward,
            R.string.hana_handoff_action,
            onDismiss,
            onHandoffToAssistant.takeIf { hasText },
        ),
        messageAction("copy", MuseIcons.copy, R.string.common_copy, onDismiss, onCopy),
        messageAction("select", MuseIcons.square, R.string.action_select_text, onDismiss, onSelectText),
        messageAction("edit", MuseIcons.edit, R.string.common_edit, onDismiss, onEdit.takeIf { isUser }),
        messageAction(
            "retry",
            MuseIcons.refresh,
            if (isUser) R.string.agent_message_resend else R.string.agent_screen_retry_message,
            onDismiss,
            onRetry,
        ),
    )
    val content = listOfNotNull(
        messageAction(
            "preference",
            MuseIcons.brain,
            R.string.agent_about_you_preference_from_message,
            onDismiss,
            onSavePreference.takeIf { isUser && hasText },
        ),
        messageAction("skill", MuseIcons.bookOpen, R.string.agent_chat_skill_create, onDismiss, onSaveSkill.takeIf { hasText }),
        messageAction("routine", MuseIcons.bolt, R.string.agent_hub_mission_save_routine, onDismiss, onSaveAsRoutine.takeIf { hasText }),
        messageAction("goal", MuseIcons.bookmark, R.string.audit03_goal_relate_action, onDismiss, onRelateToGoal),
        messageAction("share", MuseIcons.share, R.string.chat_share_message_text, onDismiss, onShare),
        onDelete?.let { delete ->
            ChatMoreRow.Action("delete", MuseIcons.trash, stringResource(R.string.agent_screen_delete_message), destructive = true) {
                onDismiss()
                delete()
            }
        },
    )
    ChatMoreActionSheet(
        quickActions = quickActions,
        sessionRows = common,
        toolRows = content,
        sessionTitle = stringResource(R.string.chat_message_menu_actions),
        toolTitle = stringResource(R.string.chat_message_menu_content),
        dangerTitle = stringResource(R.string.chat_message_menu_danger),
        onDismiss = onDismiss,
    )
}

@Composable
private fun messageAction(key: String, icon: ImageVector, label: Int, onDismiss: () -> Unit, action: (() -> Unit)?): ChatMoreRow.Action? =
    action?.let {
        ChatMoreRow.Action(key, icon, stringResource(label)) {
            onDismiss()
            it()
        }
    }

@Composable
private fun ReactionCornerBadge(
    reactions: List<AgentBotUiState.MessageReactionUi>,
    isUserMessage: Boolean,
    onTapReaction: (AgentBotUiState.MessageReactionUi) -> Unit,
) {
    io.zer0.muse.ui.common.chat.ReactionCornerSurface {
        Row(
            modifier = Modifier.padding(
                horizontal = MusePaddings.contentGap,
                vertical = MusePaddings.tinyGap,
            ),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            reactions.take(3).forEach { item ->
                if (isUserMessage && item.actorType == BotAnnotationEntity.ACTOR_BOT &&
                    item.kind == io.zer0.muse.data.agentbot.AnnotationKind.REACTION && item.emoji.removeSuffix("\uFE0F") == "👌"
                ) {
                    val label = stringResource(R.string.bot98_ack_reaction_description)
                    Text(
                        text = item.emoji,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = label },
                    )
                    return@forEach
                }
                val reaction = quickReactions.firstOrNull {
                    it.value.removeSuffix("\uFE0F") == item.emoji.removeSuffix("\uFE0F")
                }
                val action = Modifier.clickable(enabled = item.actorType == BotAnnotationEntity.ACTOR_USER) {
                    onTapReaction(item)
                }
                if (reaction == null) {
                    Text(text = item.emoji, style = MaterialTheme.typography.bodyMedium, modifier = action)
                } else {
                    Icon(
                        imageVector = reaction.icon,
                        contentDescription = stringResource(reaction.label),
                        modifier = action.size(MuseIconSizes.iconSmall),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ConfirmedSourceChip(label: String, url: String, open: (String) -> Unit) {
    var confirming by remember(url) { mutableStateOf(false) }
    val failure = stringResource(R.string.persona_source_open_failed)
    if (confirming) {
        MuseDialog(
            title = stringResource(R.string.markdown_open_link_confirm_title),
            content = { Text(url) },
            confirmText = stringResource(R.string.markdown_open_link_confirm_open),
            onConfirm = {
                confirming = false
                runCatching { open(url) }.onFailure { MuseToast.show(failure) }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirming = false },
            onDismissRequest = { confirming = false },
        )
    }
    InlineSourceChip(label) { confirming = true }
}

@Composable
private fun InlineSourceChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = MusePaddings.contentGap,
                vertical = MusePaddings.tightGap,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Icon(
                imageVector = MuseIcons.globe,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconTiny),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = MusePaddings.maxInlineWidth),
            )
        }
    }
}

internal fun AgentBotUiState.StreamingBubble.hasVisibleAgentContent(preferences: ChatPreferences): Boolean =
    active && (
        InternalMarkupSanitizer.displayContent(text).withoutPendingReplyMarker().isNotBlank() ||
            (preferences.agentShowThinking && InternalMarkupSanitizer.displayContent(reasoning).isNotBlank()) ||
            (preferences.agentShowMood && mood.isNotBlank())
        )

/** 正在流式输出的回复气泡（含可折叠思考过程）。 */
@Composable
fun AgentStreamingBubble(
    streaming: AgentBotUiState.StreamingBubble,
    modifier: Modifier = Modifier,
    chatPreferences: ChatPreferences = ChatPreferences(),
    awaitingApproval: Boolean = false,
    replyKey: String? = null,
) {
    if (!streaming.hasVisibleAgentContent(chatPreferences)) return
    var reasoningExpanded by rememberSaveable(replyKey) {
        mutableStateOf(chatPreferences.reasoningExpandedByDefault)
    }
    var moodExpanded by rememberSaveable(replyKey) { mutableStateOf(chatPreferences.moodExpandedByDefault) }
    val bubbleless = chatPreferences.assistantBubbleless
    val bubbleRadius = chatPreferences.bubbleRadius.coerceIn(0, 28).toFloat()
    val bubbleShape = MuseBubbleStyles.assistantBubbleShape(bubbleRadius)
    val colors = rememberBubbleColors(chatPreferences, BubbleRole.ASSISTANT)
    val body = remember(streaming.text) {
        InternalMarkupSanitizer.displayContent(streaming.text).withoutPendingReplyMarker()
    }
    val parts = rememberAssistantReplyParts(
        chatPreferences.showAssistantReplyBubbles, body, streaming = true, messageKey = replyKey,
    )
    val visibleReasoning = remember(streaming.reasoning, chatPreferences.agentShowThinking) {
        if (chatPreferences.agentShowThinking) InternalMarkupSanitizer.displayContent(streaming.reasoning) else ""
    }
    val baseBodyStyle = MaterialTheme.typography.bodyMedium
    val bodyStyle = remember(baseBodyStyle, chatPreferences.messageFontScale, chatPreferences.messageLetterSpacingEm) {
        ChatBodyTypography.style(baseBodyStyle, chatPreferences)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        val streamWidthModifier = if (bubbleless || chatPreferences.bubbleFullWidth) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
        }
        if (chatPreferences.agentShowMood && streaming.mood.isNotBlank()) {
            io.zer0.muse.ui.common.chat.MuseMoodCard(
                mood = streaming.mood,
                expanded = moodExpanded,
                onToggle = { moodExpanded = !moodExpanded },
                translucentBackground = chatPreferences.translucentMoodBackground,
                isStreaming = streaming.text.isBlank(),
                modifier = streamWidthModifier,
            )
        }
        if (visibleReasoning.isNotBlank()) {
            io.zer0.muse.ui.common.chat.MuseThinkingPanel(
                reasoning = visibleReasoning,
                expanded = reasoningExpanded,
                onToggle = { reasoningExpanded = !reasoningExpanded },
                translucentBackground = chatPreferences.translucentMoodBackground,
                isThinkingActive = !awaitingApproval && streaming.isThinkingActive,
                reasoningStartedAtMs = streaming.reasoningStartedAtMs,
                reasoningDurationMs = streaming.reasoningDurationMs,
                cacheKey = replyKey,
                modifier = streamWidthModifier,
            )
        }
        if (parts.isNotEmpty()) {
            AssistantReplyBubbles(
                parts = parts,
                reveal = null,
                streaming = true,
                bubbleless = bubbleless,
                fullWidth = chatPreferences.bubbleFullWidth,
                shape = bubbleShape,
                surface = colors.surface,
                color = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content,
                chatPreferences = chatPreferences,
                role = BubbleRole.ASSISTANT,
                customSurface = colors.customSurface.takeUnless { bubbleless },
                border = BorderStroke(MuseBorderWidth.hairline, colors.customOutline ?: MuseBubbleStyles.assistantBorderColor()),
                padding = MusePaddings.bubbleInner,
                style = bodyStyle,
                citationUrls = streaming.citationUrls,
            )
        } else if (body.isNotBlank()) {
            AssistantMessageSurface(
                bubbleless = bubbleless,
                color = colors.surface,
                contentColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content,
                shape = bubbleShape,
                border = BorderStroke(
                    MuseBorderWidth.hairline,
                    colors.customOutline ?: MuseBubbleStyles.assistantBorderColor(),
                ),
                modifier = streamWidthModifier,
            ) {
                AgentStreamingBubbleContent(
                    streaming = streaming,
                    body = body,
                    bubbleless = bubbleless,
                    bodyStyle = bodyStyle,
                    customSurface = colors.customSurface.takeUnless { bubbleless },
                    messageColors = chatMessageBodyColors(
                        chatPreferences,
                        BubbleRole.ASSISTANT,
                        colors.surface.takeUnless { bubbleless },
                    ),
                )
            }
        }
    }
}

@Composable
private fun AgentStreamingBubbleContent(
    body: String,
    streaming: AgentBotUiState.StreamingBubble,
    bubbleless: Boolean,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    customSurface: Color?,
    messageColors: ChatMessageBodyColors?,
) {
    Column(
        modifier = if (bubbleless) Modifier.fillMaxWidth() else Modifier.padding(MusePaddings.bubbleInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        CompositionLocalProvider(LocalBubbleSurfaceColor provides customSurface) {
            MarkdownText(
                text = body,
                style = bodyStyle,
                color = androidx.compose.material3.LocalContentColor.current,
                isStreaming = true,
                citationUrls = streaming.citationUrls,
                hideHeadingRule = true,
                messageColors = messageColors,
            )
        }
    }
}

private data class SourceLinkItem(val label: String, val url: String)

private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]{1,40})]\\((https?://[^)\\s]+)\\)")

private fun extractInlineSourceLinks(text: String): List<SourceLinkItem> {
    if (!text.contains("http")) return emptyList()
    return MARKDOWN_LINK_REGEX.findAll(text)
        .map { match ->
            SourceLinkItem(
                label = match.groupValues[1].trim(),
                url = match.groupValues[2].trim(),
            )
        }
        .distinctBy { it.url }
        .take(3)
        .toList()
}
