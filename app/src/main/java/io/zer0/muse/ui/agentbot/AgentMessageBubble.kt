package io.zer0.muse.ui.agentbot

import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.chat.AssistantMessageSurface
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.messageMenuAccess
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotAnnotationEntity
import io.zer0.muse.data.agentbot.toAgentTranscriptMessage
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.chat.TextSelectionPanel
import io.zer0.muse.ui.chat.chatShareBody
import io.zer0.muse.ui.chat.copyChatText
import io.zer0.muse.ui.chat.shareChatMessageText
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleColors
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.rememberBubbleColors
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.pill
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
): AgentMessageBubbleAppearance {
    val displayText = remember(message.text, isUser) {
        if (isUser) {
            io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.displayText(message.text)
        } else {
            io.zer0.muse.transformer.InternalMarkupSanitizer.displayContent(message.text)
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
fun AgentMessageBubble(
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
    readOnly: Boolean = false,
    showPublishedSources: Boolean = false,
) {
    val isUser = message.role == AgentBotUiState.Role.USER
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuExpanded by remember(message.messageId) { mutableStateOf(false) }
    var textSelection by remember(message.messageId) { mutableStateOf<String?>(null) }
    val copyBody = remember(message.text, isUser) { chatShareBody(message.text, isUser).takeIf(String::isNotBlank) }
    val copyReasoning = remember(message.reasoning, isUser, chatPreferences.agentShowThinking) {
        if (isUser || !chatPreferences.agentShowThinking) "" else MoodSkinParser.cleanForExport(message.reasoning)
    }
    val shareLabel = stringResource(R.string.chat_share_message_text)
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
                ?: io.zer0.muse.transformer.InternalMarkupSanitizer.extractMood(message.text)
                ?: io.zer0.muse.transformer.InternalMarkupSanitizer.extractMood(message.reasoning)
        }
    }
    val bubbleless = !isUser && chatPreferences.assistantBubbleless
    val appearance = rememberAgentMessageBubbleAppearance(message, isUser, chatPreferences, showPublishedSources)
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
                modifier = auxWidthModifier,
            )
        }
        if (!isUser && chatPreferences.agentShowThinking && message.reasoning.isNotBlank()) {
            io.zer0.muse.ui.common.chat.MuseThinkingPanel(
                reasoning = message.reasoning,
                expanded = reasoningExpanded,
                onToggle = { reasoningExpanded = !reasoningExpanded },
                isThinkingActive = false,
                reasoningDurationMs = message.reasoningDurationMs,
                cacheKey = message.messageId,
                modifier = auxWidthModifier,
            )
        }
        AgentMessageBubbleContent(
            layout = AgentMessageBubbleLayout(
                message = message,
                reactions = reactions,
                isUser = isUser,
                reasoningExpanded = reasoningExpanded,
                onToggleReasoning = { reasoningExpanded = !reasoningExpanded },
                onOpenMenu = if (!readOnly || copyBody != null) ({
                    if (chatPreferences.hapticFeedback) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuExpanded = true
                }) else null,
                bubbleShape = appearance.bubbleShape,
                colors = appearance.colors,
                bodyStyle = appearance.bodyStyle,
                displayText = appearance.displayText,
                inlineLinks = appearance.inlineLinks,
                modelLabel = message.modelId.takeIf { chatPreferences.agentShowModelName }.orEmpty(),
                showReasoningReceipt = chatPreferences.showReasoningReceipt,
                bubbleFullWidth = chatPreferences.bubbleFullWidth,
                bubbleless = bubbleless,
                showThinking = chatPreferences.agentShowThinking,
                showTimestamp = chatPreferences.showTimestamp,
                use24Hour = chatPreferences.use24Hour,
                onOpenMediaViewer = onOpenMediaViewer,
                context = context,
            ),
            actions = AgentMessageBubbleActions(
                onCopy = copyBody?.let { text -> { copyText(text) } },
                onCopyReasoning = copyReasoning.takeIf { it.isNotBlank() }?.let { text -> { copyText(text) } },
                onSelectText = copyBody?.let { text -> { textSelection = text } },
                onShare = copyBody?.takeUnless { readOnly }?.let { text -> { scope.launch { shareChatMessageText(context, text, shareLabel) } } },
                onRetry = onRetry.takeUnless { readOnly },
                onDelete = onDelete.takeUnless { readOnly },
                onReact = onReact.takeUnless { readOnly },
                onRemoveReaction = onRemoveReaction,
                onQuote = onQuote?.takeIf { !readOnly && copyBody != null },
                onEdit = onEdit.takeUnless { readOnly },
                onSaveAsRoutine = if (!readOnly && copyBody != null && onSaveAsRoutine != null) ({ onSaveAsRoutine(copyBody) }) else null,
                onSavePreference = onSavePreference.takeUnless { readOnly },
                onSaveSkill = onSaveSkill.takeUnless { readOnly },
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
    val message: AgentBotUiState.PublishedMessage,
    val reactions: List<AgentBotUiState.MessageReactionUi>,
    val isUser: Boolean,
    val reasoningExpanded: Boolean,
    val onToggleReasoning: () -> Unit,
    val onOpenMenu: (() -> Unit)?,
    val bubbleShape: androidx.compose.ui.graphics.Shape,
    val colors: BubbleColors,
    val bodyStyle: androidx.compose.ui.text.TextStyle,
    val displayText: String,
    val inlineLinks: List<SourceLinkItem>,
    val modelLabel: String,
    val showReasoningReceipt: Boolean,
    val bubbleFullWidth: Boolean,
    val bubbleless: Boolean,
    val showThinking: Boolean,
    val showTimestamp: Boolean,
    val use24Hour: Boolean,
    val onOpenMediaViewer: ((List<String>, Int) -> Unit)?,
    val context: android.content.Context,
)

private data class AgentMessageBubbleActions(
    val onCopy: (() -> Unit)?,
    val onCopyReasoning: (() -> Unit)?,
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
                AgentMessageBubbleSurface(
                    message = layout.message,
                    isUser = layout.isUser,
                    bubbleless = layout.bubbleless,
                    reasoningExpanded = layout.reasoningExpanded,
                    onToggleReasoning = layout.onToggleReasoning,
                    bubbleShape = layout.bubbleShape,
                    colors = layout.colors,
                    bodyStyle = layout.bodyStyle,
                    displayText = layout.displayText,
                    inlineLinks = layout.inlineLinks,
                    modelLabel = layout.modelLabel,
                    showReasoningReceipt = layout.showReasoningReceipt,
                    showThinking = layout.showThinking,
                    showTimestamp = layout.showTimestamp,
                    use24Hour = layout.use24Hour,
                    onOpenMenu = layout.onOpenMenu,
                    onOpenMediaViewer = layout.onOpenMediaViewer,
                    context = layout.context,
                    reactions = layout.reactions,
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = layout.reactions.isNotEmpty(),
                    enter = fadeIn() + scaleIn(
                        animationSpec = MuseMotion.springSpec(MuseSpringTier.BOUNCY),
                        initialScale = 0.6f,
                    ),
                    exit = fadeOut() + scaleOut(targetScale = 0.7f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = MusePaddings.tightGap),
                ) {
                    ReactionCornerBadge(
                        reactions = layout.reactions,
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
            AgentMessageActionMenu(
                expanded = menuExpanded,
                hasText = hasText,
                isUser = layout.isUser,
                onDismiss = { onMenuExpandedChange(false) },
                onReact = actions.onReact,
                onQuote = actions.onQuote,
                onCopy = actions.onCopy,
                onCopyReasoning = actions.onCopyReasoning,
                onSelectText = actions.onSelectText,
                onEdit = actions.onEdit,
                onRetry = actions.onRetry,
                onSaveAsRoutine = actions.onSaveAsRoutine,
                onSavePreference = actions.onSavePreference,
                onSaveSkill = actions.onSaveSkill,
                onShare = actions.onShare,
                onDelete = actions.onDelete,
            )
        }
    }
}

@Composable
private fun AgentMessageBubbleSurface(
    message: AgentBotUiState.PublishedMessage,
    isUser: Boolean,
    bubbleless: Boolean,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    bubbleShape: androidx.compose.ui.graphics.Shape,
    colors: BubbleColors,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    displayText: String,
    inlineLinks: List<SourceLinkItem>,
    modelLabel: String,
    showReasoningReceipt: Boolean,
    showThinking: Boolean,
    showTimestamp: Boolean,
    use24Hour: Boolean,
    onOpenMenu: (() -> Unit)?,
    onOpenMediaViewer: ((List<String>, Int) -> Unit)?,
    context: android.content.Context,
    reactions: List<AgentBotUiState.MessageReactionUi>,
) {
    val contentColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content
    AssistantMessageSurface(
        bubbleless = bubbleless,
        color = colors.surface,
        contentColor = contentColor,
        shape = bubbleShape,
        border = BorderStroke(
            width = MuseBorderWidth.hairline,
            color = colors.customOutline ?: if (isUser) MuseBubbleStyles.userBorderColor() else MuseBubbleStyles.assistantBorderColor(),
        ),
        modifier = Modifier
            .padding(bottom = if (reactions.isNotEmpty()) MusePaddings.contentGap else MusePaddings.tinyGap)
            .then(if (bubbleless) Modifier.fillMaxWidth() else Modifier.clip(bubbleShape))
            .then(if (onOpenMenu != null) {
                messageMenuAccess(
                    onOpenMenu,
                    onSecondaryClick = onOpenMenu,
                    allowLongPress = displayText.isBlank() && message.reasoning.isBlank(),
                )
            } else Modifier),
    ) {
        AgentMessageBubbleBody(
            message = message,
            isUser = isUser,
            bubbleless = bubbleless,
            reasoningExpanded = reasoningExpanded,
            onToggleReasoning = onToggleReasoning,
            contentColor = contentColor,
            customSurface = colors.customSurface.takeUnless { bubbleless },
            bodyStyle = bodyStyle,
            displayText = displayText,
            inlineLinks = inlineLinks,
            modelLabel = modelLabel,
            showReasoningReceipt = showReasoningReceipt,
            showThinking = showThinking,
            showTimestamp = showTimestamp,
            use24Hour = use24Hour,
            onOpenMenu = onOpenMenu,
            onOpenMediaViewer = onOpenMediaViewer,
            context = context,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentMessageBubbleBody(
    message: AgentBotUiState.PublishedMessage,
    isUser: Boolean,
    bubbleless: Boolean,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    contentColor: Color,
    customSurface: Color?,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    displayText: String,
    inlineLinks: List<SourceLinkItem>,
    modelLabel: String,
    showReasoningReceipt: Boolean,
    showThinking: Boolean,
    showTimestamp: Boolean,
    use24Hour: Boolean,
    onOpenMenu: (() -> Unit)?,
    onOpenMediaViewer: ((List<String>, Int) -> Unit)?,
    context: android.content.Context,
) {
    Column(
        modifier = if (bubbleless) Modifier.fillMaxWidth() else Modifier.padding(MusePaddings.bubbleInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        val imageModels = message.imageUrls + message.imageBase64List.map { "data:image/jpeg;base64,$it" }
        if (imageModels.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                itemsIndexed(items = imageModels, key = { index, img -> "$index:${img.hashCode()}" }) { index, image ->
                    SmartImage(
                        model = image,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(MusePaddings.previewThumb)
                            .clip(MuseShapes.medium)
                            .clickable(enabled = onOpenMediaViewer != null) {
                                onOpenMediaViewer?.invoke(imageModels, index)
                            },
                    )
                }
            }
        }
        if (displayText.isNotBlank()) {
            SelectableMessageBody(onOpenMenu = onOpenMenu) {
                CompositionLocalProvider(LocalBubbleSurfaceColor provides customSurface) {
                    MarkdownText(
                        text = displayText,
                        style = bodyStyle,
                        color = contentColor,
                        citationUrls = message.citationUrls,
                        cardId = message.messageId,
                        hideHeadingRule = !isUser,
                    )
                }
            }
        }
        if (!isUser && message.ragCitations.isNotEmpty()) {
            io.zer0.muse.ui.chat.KnowledgeCitationsWithPreview(message.ragCitations, message.text, message.messageId)
        }
        if (!isUser && inlineLinks.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.labelVerticalGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                inlineLinks.forEach { link ->
                    InlineSourceChip(
                        label = link.label,
                        onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url))) }
                                .onFailure { Logger.w("AgentBubble", "打开来源链接失败: ${it.message}") }
                        },
                    )
                }
            }
        }
        MessageBubbleFooter(
            message = message,
            isUser = isUser,
            modelLabel = modelLabel,
            showReasoningReceipt = showReasoningReceipt,
            showTimestamp = showTimestamp,
            use24Hour = use24Hour,
            contentColor = contentColor,
        )
    }
}

@Composable
private fun MessageBubbleFooter(
    message: AgentBotUiState.PublishedMessage,
    isUser: Boolean,
    modelLabel: String,
    showReasoningReceipt: Boolean,
    showTimestamp: Boolean,
    use24Hour: Boolean,
    contentColor: Color,
) {
    val showTime = showTimestamp && message.createdAt > 0L
    val modelMetadata = if (isUser) null else io.zer0.muse.ui.common.chat.replyReasoningMetadata(
        message.reasoningReceiptJson,
        modelLabel.isNotBlank(),
        modelLabel,
        showReceipt = showReasoningReceipt,
    )
    if (!showTime && modelMetadata == null) return
    val footerText = remember(message.createdAt, modelMetadata, showTime, use24Hour) {
        buildList {
            modelMetadata?.let(::add)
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
    onCopyReasoning: (() -> Unit)?,
    onSelectText: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onSaveAsRoutine: (() -> Unit)?,
    onSavePreference: (() -> Unit)?,
    onSaveSkill: (() -> Unit)?,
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
    } else emptyList()
    val common = listOfNotNull(
        messageAction("quote", MuseIcons.reply, R.string.message_action_quote, onDismiss, onQuote),
        messageAction("copy", MuseIcons.copy, R.string.common_copy, onDismiss, onCopy),
        messageAction("select", MuseIcons.square, R.string.action_select_text, onDismiss, onSelectText),
        messageAction("edit", MuseIcons.edit, R.string.common_edit, onDismiss, onEdit.takeIf { isUser }),
        messageAction(
            "retry", MuseIcons.refresh,
            if (isUser) R.string.agent_message_resend else R.string.agent_screen_retry_message,
            onDismiss, onRetry,
        ),
    )
    val content = listOfNotNull(
        messageAction("reasoning", MuseIcons.atom, R.string.message_quick_copy_reasoning, onDismiss, onCopyReasoning),
        messageAction(
            "preference", MuseIcons.brain, R.string.agent_about_you_preference_from_message,
            onDismiss, onSavePreference.takeIf { isUser && hasText },
        ),
        messageAction("skill", MuseIcons.bookOpen, R.string.agent_chat_skill_create, onDismiss, onSaveSkill.takeIf { hasText }),
        messageAction("routine", MuseIcons.bolt, R.string.agent_hub_mission_save_routine, onDismiss, onSaveAsRoutine.takeIf { hasText }),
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
private fun messageAction(
    key: String,
    icon: ImageVector,
    label: Int,
    onDismiss: () -> Unit,
    action: (() -> Unit)?,
): ChatMoreRow.Action? = action?.let {
    ChatMoreRow.Action(key, icon, stringResource(label)) {
        onDismiss()
        it()
    }
}

@Composable
private fun ReactionCornerBadge(
    reactions: List<AgentBotUiState.MessageReactionUi>,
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

/** 正在流式输出的回复气泡（含可折叠思考过程）。 */
@Composable
fun AgentStreamingBubble(
    streaming: AgentBotUiState.StreamingBubble,
    modifier: Modifier = Modifier,
    chatPreferences: ChatPreferences = ChatPreferences(),
    awaitingApproval: Boolean = false,
    replyKey: String? = null,
) {
    if (!streaming.active) return
    var reasoningExpanded by rememberSaveable(replyKey) {
        mutableStateOf(chatPreferences.reasoningExpandedByDefault)
    }
    var moodExpanded by rememberSaveable(replyKey) { mutableStateOf(chatPreferences.moodExpandedByDefault) }
    val bubbleless = chatPreferences.assistantBubbleless
    val bubbleRadius = chatPreferences.bubbleRadius.coerceIn(0, 28).toFloat()
    val bubbleShape = MuseBubbleStyles.assistantBubbleShape(bubbleRadius)
    val colors = rememberBubbleColors(chatPreferences, BubbleRole.ASSISTANT)
    val hasReply = streaming.text.isNotBlank()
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
                isStreaming = streaming.text.isBlank(),
                modifier = streamWidthModifier,
            )
        }
        if (chatPreferences.agentShowThinking && streaming.reasoning.isNotBlank()) {
            io.zer0.muse.ui.common.chat.MuseThinkingPanel(
                reasoning = streaming.reasoning,
                expanded = reasoningExpanded,
                onToggle = { reasoningExpanded = !reasoningExpanded },
                isThinkingActive = !awaitingApproval && streaming.isThinkingActive && streaming.text.isBlank(),
                reasoningStartedAtMs = streaming.reasoningStartedAtMs,
                reasoningDurationMs = streaming.reasoningDurationMs,
                cacheKey = "agent-stream-${streaming.reasoningStartedAtMs ?: 0L}",
                modifier = streamWidthModifier,
            )
        }
        if (hasReply) {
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
                    bubbleless = bubbleless,
                    reasoningExpanded = reasoningExpanded,
                    onToggleReasoning = { reasoningExpanded = !reasoningExpanded },
                    showThinking = chatPreferences.agentShowThinking,
                    awaitingApproval = awaitingApproval,
                    bodyStyle = bodyStyle,
                    customSurface = colors.customSurface.takeUnless { bubbleless },
                )
            }
        }
    }
}

@Composable
private fun AgentStreamingBubbleContent(
    streaming: AgentBotUiState.StreamingBubble,
    bubbleless: Boolean,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    showThinking: Boolean,
    awaitingApproval: Boolean,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    customSurface: Color?,
) {
    Column(
        modifier = if (bubbleless) Modifier.fillMaxWidth() else Modifier.padding(MusePaddings.bubbleInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        if (streaming.text.isNotBlank()) {
            CompositionLocalProvider(LocalBubbleSurfaceColor provides customSurface) {
                MarkdownText(
                    text = streaming.text,
                    style = bodyStyle,
                    color = androidx.compose.material3.LocalContentColor.current,
                    isStreaming = true,
                    citationUrls = streaming.citationUrls,
                    hideHeadingRule = true,
                )
            }
        } else if (!awaitingApproval && (!showThinking || streaming.reasoning.isBlank())) {
            io.zer0.muse.ui.common.chat.MuseReplyWaiting(R.string.reply_waiting_response)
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
