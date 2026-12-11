@file:Suppress(
    "FunctionNaming",
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooManyFunctions",
    "UseCheckOrError",
)

@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package io.zer0.muse.ui.groupchat

import io.zer0.muse.ui.common.surface.MuseDivider
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.zer0.common.AppJson
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.schedule.GroupRoundPhase
import io.zer0.muse.data.agentbot.BotAnnotationEntity
import io.zer0.muse.data.agentbot.visibleAssistantReactions
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.decodeGroupAttachments
import io.zer0.muse.ui.chat.AssistantVideoCard
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.chat.StickerAwareMarkdownBody
import io.zer0.muse.ui.chat.formatMessageTime
import io.zer0.muse.ui.chat.isSameDay
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleSkinResolver
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.bubbleOutline
import io.zer0.muse.ui.theme.bubblePadding
import io.zer0.muse.ui.theme.bubbleShape
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.common.chat.AssistantMessageSurface
import io.zer0.muse.ui.common.chat.AssistantReactionBubbleCorner
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.messageMenuAccess
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.rememberBubbleColors
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * 群聊消息气泡 — 区分 user(右侧)/ assistant(左侧 + 头像)。
 *
 * @param message 消息实体
 * @param assistants 全部助手列表(查找头像用)
 * @param chatPrefs 聊天偏好(控制 mood/reasoning 显示与默认展开)
 * @param isMoodExpanded mood 块外部受控展开状态(null 表示使用默认)
 * @param isReasoningExpanded reasoning 块外部受控展开状态(null 表示使用默认)
 * @param onToggleMoodExpanded mood 块展开切换回调
 * @param onToggleReasoningExpanded reasoning 块展开切换回调
 */
@Composable
internal fun GroupChatMessageBubble(
    message: GroupChatMessageEntity,
    assistants: List<AssistantEntity>,
    chatPrefs: io.zer0.muse.data.ChatPreferences = io.zer0.muse.data.ChatPreferences(),
    isMoodExpanded: Boolean? = null,
    isReasoningExpanded: Boolean? = null,
    onToggleMoodExpanded: () -> Unit = {},
    onToggleReasoningExpanded: () -> Unit = {},
    onOpenMenu: () -> Unit = {},
    // v1.0.74 fix (前端审计 1.4): 搜索跳转高亮 — 目标消息短暂高亮提示用户定位
    highlighted: Boolean = false,
    // v1.x: 多选模式
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onSelectToggle: () -> Unit = {},
    /** HTML/SVG 代码块全屏预览回调。 */
    onHtmlPreview: (String) -> Unit = {},
    /**
     * 卡片回传回调。
     *
     * 群聊里的卡片与单聊是同一套卡片实现，不应该因为“在群聊里”就变成静态图片 ——
     * 卡片内的开关/滑块/按钮点不动，用户只会以为坏了。这里把回调接出去，
     * 由群聊层把回传落成一条群聊消息（群聊的上下文就是群聊，不该跳去单聊）。
     */
    onCardAction: ((io.zer0.muse.ui.markdown.CardAction) -> Unit)? = null,
    /** Host-owned bubble skin; null keeps the existing group-chat appearance. */
    bubbleSkin: io.zer0.muse.ui.theme.BubbleSkin? = null,
    replyExcerpt: String? = null,
    onOpenReplySource: (() -> Unit)? = null,
    onOpenAttachment: ((Int) -> Unit)? = null,
    assistantReactions: List<BotAnnotationEntity> = emptyList(),
    reactionNames: Map<String, String> = emptyMap(),
    userAvatarUri: String? = null,
    userInitial: String = "U",
) {
    val isUser = message.senderType == "user"
    val radius = chatPrefs.bubbleRadius.coerceIn(0, 28).toFloat()
    val attachments = remember(message.fileAttachmentsJson) { decodeGroupAttachments(message.fileAttachmentsJson) }
    val role = if (isUser) BubbleRole.USER else BubbleRole.GROUP_ASSISTANT
    val dark = LocalIsDarkTheme.current
    val skinStyle = remember(bubbleSkin, role, dark) {
        bubbleSkin?.let { BubbleSkinResolver.resolve(it, role, dark).style }
    }
    val bodyStyle = ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, chatPrefs, skinStyle?.fontScale ?: 1f)
    val bubblePadding = skinStyle?.bubblePadding() ?: MusePaddings.cardInner
    val bubbleShape = skinStyle?.bubbleShape(role) ?: if (isUser) {
        MuseBubbleStyles.userBubbleShape(radius)
    } else {
        MuseBubbleStyles.assistantBubbleShape(radius)
    }
    val colorRole = if (isUser || message.senderType == "assistant") role else BubbleRole.SYSTEM
    val colors = rememberBubbleColors(chatPrefs, colorRole, skinStyle)
    val bubbleBorder = if (selected) {
        androidx.compose.foundation.BorderStroke(
            MuseBorderWidth.medium,
            if (colors.customSurface != null) colors.content else MaterialTheme.colorScheme.primary,
        )
    } else {
        skinStyle?.bubbleOutline() ?: colors.customOutline?.let {
            androidx.compose.foundation.BorderStroke(MuseBorderWidth.hairline, it)
        }
    }
    // v1.0.74 fix (前端审计 6.1): 气泡最大宽按屏宽 70%,大屏/横屏/大字体下不再过窄
    val maxBubbleWidth = with(androidx.compose.ui.platform.LocalConfiguration.current) {
        (screenWidthDp * (skinStyle?.maxWidthFraction ?: 0.7f)).dp
    }
    val bubbleInteraction = if (selectionMode) {
        Modifier.combinedClickable(indication = null, interactionSource = null, onClick = onSelectToggle, onLongClick = onSelectToggle)
    } else {
        messageMenuAccess(onOpenMenu, onSecondaryClick = onOpenMenu, allowLongPress = message.body.isBlank())
    }
    if (isUser) {
        // 用户消息:右侧气泡
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // v1.0.74 fix: 搜索跳转高亮
                .then(
                    if (highlighted) {
                        Modifier
                            .clip(MuseShapes.semiLarge)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                    } else {
                        Modifier
                    },
                ),
            horizontalArrangement = Arrangement.End,
        ) {
            Column(
                // v1.0.74 fix (前端审计 6.1): 屏宽 70% 替代固定 280dp
                modifier = Modifier.widthIn(max = maxBubbleWidth),
                horizontalAlignment = Alignment.End,
            ) {
                if (chatPrefs.showUserAvatar) {
                    io.zer0.muse.ui.chat.ChatUserAvatar(userAvatarUri, userInitial)
                    Spacer(Modifier.height(MusePaddings.tightGap))
                }
                val visibleReactions = remember(assistantReactions, message.body, message.whisperTargetId) {
                    if (message.whisperTargetId == null) assistantReactions.visibleAssistantReactions(message.body) else emptyList()
                }
                AssistantReactionBubbleCorner(
                    reactions = visibleReactions,
                    assistantNames = reactionNames,
                    showNames = true,
                ) {
                    Surface(
                        shape = bubbleShape,
                        color = colors.surface,
                        border = bubbleBorder,
                        modifier = bubbleInteraction,
                    ) {
                        Column(modifier = Modifier.padding(bubblePadding)) {
                            GroupWhisperLabel(message, assistants, color = colors.customSurface?.let { colors.content })
                            if (message.replyToId != null) GroupReplyQuote(replyExcerpt, onOpenReplySource)
                            if (message.body.isNotBlank()) {
                                SelectableMessageBody(enabled = !selectionMode, onOpenMenu = onOpenMenu) {
                                    Text(text = message.body, style = bodyStyle, color = colors.content)
                                }
                            }
                            // 图片附件
                            MessageImageGrid(
                                imageBase64Json = message.imageBase64Json,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                            GroupAttachmentRows(attachments, onOpenAttachment.takeUnless { selectionMode })
                        }
                    }
                }
                // CHAT-04: 群聊用户消息补时间戳(与单聊一致,右对齐)
                if (chatPrefs.showTimestamp) {
                    Text(
                        text = formatMessageTime(message.timestamp, use24Hour = chatPrefs.use24Hour),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp, end = MusePaddings.tinyGap),
                    )
                }
            }
        }
    } else {
        val bubbleless = chatPrefs.assistantBubbleless
        val assistant = remember(message.senderId, assistants) { assistants.find { it.id == message.senderId } }
        val senderLabel = if (chatPrefs.showTimestamp) {
            "${message.senderName} · ${formatMessageTime(message.timestamp, use24Hour = chatPrefs.use24Hour)}"
        } else {
            message.senderName
        }
        GroupAssistantMessageLayout(
            assistant = assistant,
            name = senderLabel,
            fallbackInitial = message.senderName.firstOrNull()?.toString() ?: "A",
            modifier = if (highlighted) {
                Modifier.clip(MuseShapes.semiLarge).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            } else {
                Modifier
            },
            maxWidth = maxBubbleWidth,
            fullWidth = bubbleless || (chatPrefs.bubbleFullWidth && skinStyle == null),
            onAvatarLongClick = if (selectionMode) onSelectToggle else onOpenMenu,
        ) {
            // v1.46: MOOD 标签胶囊(Agent 内部腹稿,可折叠)
            if (chatPrefs.showMoodBlock) {
                message.mood?.takeIf { it.isNotBlank() }?.let { mood ->
                    val moodExpanded = isMoodExpanded ?: chatPrefs.moodExpandedByDefault
                    MoodCapsule(
                        mood = mood,
                        expanded = moodExpanded,
                        onToggle = onToggleMoodExpanded,
                    )
                }
            }
            // v1.46: 思考过程块(统一 MuseThinkingPanel)
            if (chatPrefs.showReasoning) {
                message.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
                    val reasoningExpanded = isReasoningExpanded ?: chatPrefs.reasoningExpandedByDefault
                    io.zer0.muse.ui.common.chat.MuseThinkingPanel(
                        reasoning = reasoning,
                        expanded = reasoningExpanded,
                        onToggle = onToggleReasoningExpanded,
                        isThinkingActive = false,
                        reasoningDurationMs = message.reasoningDurationMs,
                        cacheKey = message.id,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = MusePaddings.tightGap),
                    )
                }
            }
            AssistantMessageSurface(
                bubbleless = bubbleless,
                shape = bubbleShape,
                color = colors.surface,
                contentColor = if (!bubbleless && colors.customSurface != null) colors.content
                else androidx.compose.material3.contentColorFor(colors.surface),
                border = bubbleBorder,
                modifier = Modifier.then(if (bubbleless || (chatPrefs.bubbleFullWidth && skinStyle == null)) Modifier.fillMaxWidth() else Modifier)
                    .then(bubbleInteraction),
            ) {
                Column(modifier = if (bubbleless) Modifier.fillMaxWidth() else Modifier.padding(bubblePadding)) {
                    GroupWhisperLabel(message, color = colors.customSurface?.takeUnless { bubbleless }?.let { colors.content })
                    if (message.replyToId != null) GroupReplyQuote(replyExcerpt, onOpenReplySource)
                    // v2.x: 表情包标记 [[sticker:分类]] → 纯图片卡片(群聊与单聊同管线)
                    SelectableMessageBody(enabled = !selectionMode, onOpenMenu = onOpenMenu) {
                        CompositionLocalProvider(
                            LocalBubbleSurfaceColor provides colors.customSurface.takeUnless { bubbleless },
                        ) {
                            StickerAwareMarkdownBody(
                                text = message.body,
                                stickerSeed = message.id.hashCode().toLong(),
                                style = bodyStyle,
                                color = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content,
                                disableLinks = selectionMode,
                                onHtmlPreview = onHtmlPreview,
                                onCardAction = onCardAction.takeIf { message.whisperTargetId == null },
                                cardId = message.id,
                            )
                        }
                    }
                    // 图片附件
                    MessageImageGrid(
                        imageBase64Json = message.imageBase64Json,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    GroupAttachmentRows(attachments, onOpenAttachment.takeUnless { selectionMode })
                    // v2.x 遗留收尾:群聊生成视频结果卡片(generate_video 写入的 videoFileUri)
                    // 复用单聊 AssistantVideoCard,点击调起系统播放器。
                    message.videoFileUri?.takeIf { it.isNotBlank() }?.let { videoUri ->
                        AssistantVideoCard(
                            videoUri = videoUri,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    // 07①: 操作入口落在气泡右下角。原来只能长按才出菜单，用户找不到；
                    // 这里复用长按同一套菜单与锚点，不另发明一组动作。作者头像仍在左侧不动。
                    if (!selectionMode) Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        MuseTactileButton(
                            icon = MuseIcons.moreVertical,
                            onClick = onOpenMenu,
                            contentDescription = stringResource(R.string.action_more),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = MuseIconSizes.touchTarget,
                            iconSize = MuseIconSizes.iconSmall,
                        )
                    }
                }
            }
            io.zer0.muse.ui.common.chat.replyReasoningMetadata(
                message.reasoningReceiptJson,
                showModel = chatPrefs.showModelName,
                showReceipt = chatPrefs.showReasoningReceipt,
            )?.let { metadata ->
                Text(
                    text = metadata,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MusePaddings.tinyGap),
                )
            }
        }
    }
}

@Composable
internal fun GroupAssistantMessageLayout(
    assistant: AssistantEntity?,
    name: String,
    fallbackInitial: String?,
    modifier: Modifier = Modifier,
    nameModifier: Modifier = Modifier,
    maxWidth: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp.Unspecified,
    fullWidth: Boolean = false,
    onAvatarLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().then(modifier),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        val avatarModifier = if (onAvatarLongClick == null) {
            Modifier.clearAndSetSemantics {}
        } else {
            Modifier.combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
                onLongClick = onAvatarLongClick,
            )
        }
        Box(
            modifier = Modifier
                .size(MuseAvatarSize.inline)
                .clip(CircleShape)
                .then(if (assistant == null) Modifier.background(MaterialTheme.colorScheme.surfaceVariant) else Modifier)
                .then(avatarModifier),
            contentAlignment = Alignment.Center,
        ) {
            when {
                assistant != null -> AssistantAvatar(
                    assistant = assistant,
                    avatarSize = MuseAvatarSize.inline,
                    showBuiltInBotPortrait = true,
                )
                fallbackInitial != null -> Text(
                    text = fallbackInitial,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Icon(
                    imageVector = MuseIcons.robot,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
        val guideColor = MaterialTheme.colorScheme.outlineVariant
        val guideWidth = io.zer0.muse.ui.theme.MuseSpacing.xxs
        Column(modifier = if (fullWidth) Modifier.weight(1f) else Modifier.widthIn(max = maxWidth)) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = nameModifier.padding(start = MusePaddings.tightGap, bottom = MusePaddings.tinyGap),
            )
            Column(
                modifier = Modifier
                    .drawBehind {
                        val stroke = guideWidth.toPx()
                        drawRoundRect(
                            color = guideColor,
                            topLeft = androidx.compose.ui.geometry.Offset.Zero,
                            size = androidx.compose.ui.geometry.Size(stroke, size.height),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(stroke / 2f, stroke / 2f),
                        )
                    }
                    .padding(start = io.zer0.muse.ui.theme.MuseSpacing.sm),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun GroupReplyQuote(excerpt: String?, onOpenSource: (() -> Unit)?) {
    val openLabel = stringResource(R.string.quote_open_source)
    Surface(
        modifier = Modifier
            .padding(bottom = MusePaddings.tightGap)
            .clip(MuseShapes.small)
            .then(if (onOpenSource != null) Modifier.clickable(onClickLabel = openLabel, onClick = onOpenSource) else Modifier),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MuseShapes.small,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
        ) {
            if (excerpt != null) {
                Text(
                    text = excerpt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(openLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * MOOD 标签胶囊 — 浅绿色背景,品牌色文字,可展开查看完整腹稿。
 */
@Composable
internal fun MoodCapsule(mood: String, expanded: Boolean, onToggle: () -> Unit) {
    io.zer0.muse.ui.common.chat.MuseMoodCard(
        mood = mood,
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.padding(bottom = MusePaddings.tightGap),
    )
}

/**
 * 群聊可折叠块 — 用于 MOOD / 思考过程。
 */
@Composable
internal fun GroupChatExpandableBlock(
    title: String,
    content: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    titleColor: Color,
    containerColor: Color,
) {
    Surface(
        color = containerColor,
        shape = MuseShapes.medium,
        tonalElevation = 0.dp,
        modifier = Modifier
            .widthIn(max = 360.dp)
            .padding(bottom = 6.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle() }
                    .padding(vertical = MusePaddings.tinyGap),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = titleColor,
                    // ST-10 (A11Y-03): 同上 — 标题可换行 + 2 行上限,图标不被挤压
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    contentDescription = if (expanded) {
                        stringResource(R.string.groupchat_collapse)
                    } else {
                        stringResource(R.string.common_expand)
                    },
                    tint = titleColor,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
            }
            if (expanded) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 消息图片网格 — 在气泡内展示用户/Agent 发送的图片附件。
 */
@Composable
internal fun MessageImageGrid(imageBase64Json: String, modifier: Modifier = Modifier) {
    val images = remember(imageBase64Json) {
        // L4: 用 resultOf 替代 runCatching,getOrNull 替代 getOrDefault
        resultOf {
            AppJson.decodeFromString(ListSerializer(String.serializer()), imageBase64Json)
        }.getOrNull() ?: emptyList()
    }
    if (images.isEmpty()) return
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        itemsIndexed(images, key = { idx, image -> "$idx:${image.hashCode()}" }) { _, image ->
            SmartImage(
                model = image,
                contentDescription = stringResource(R.string.groupchat_image),
                modifier = Modifier
                    .size(120.dp)
                    .clip(MuseShapes.semiLarge),
            )
        }
    }
}

@Composable
internal fun GroupWhisperLabel(
    message: GroupChatMessageEntity,
    assistants: List<AssistantEntity> = emptyList(),
    color: Color? = null,
) {
    val targetId = message.whisperTargetId ?: return
    val recipientName = assistants.firstOrNull { it.id == targetId }?.name
    val label = when {
        message.senderType == "assistant" -> stringResource(R.string.groupchat_whisper_reply)
        recipientName != null -> stringResource(R.string.groupchat_whisper_to, recipientName)
        else -> stringResource(R.string.groupchat_whisper)
    }
    GroupWhisperLabel(label, color = color ?: MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun GroupWhisperLabel(
    label: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        modifier = modifier.padding(bottom = MusePaddings.tightGap),
    ) {
        Icon(
            imageVector = MuseIcons.lock,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(MuseIconSizes.iconTiny),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

internal data class GroupRoundFold(
    val messageIds: List<String>,
    val expanded: Boolean,
) {
    val hiddenCount: Int get() = messageIds.size - 3
}

internal data class GroupRoundFolds(
    val byAnchor: Map<Int, GroupRoundFold>,
    val byHiddenIndex: Map<Int, GroupRoundFold>,
)

internal fun groupRoundFolds(
    messages: List<GroupChatMessageEntity>,
    expandedMessageIds: Set<String>,
): GroupRoundFolds {
    val anchors = mutableMapOf<Int, GroupRoundFold>()
    val hidden = mutableMapOf<Int, GroupRoundFold>()
    var start = 0
    for (index in 0..messages.size) {
        val message = messages.getOrNull(index)
        val publicReply = message?.takeIf {
            it.senderType == "assistant" && it.messageType == "normal" &&
                it.whisperTargetId == null && it.replyToId == null
        }
        if (publicReply != null && (index == start || isSameDay(messages[start].timestamp, publicReply.timestamp))) continue
        if (index - start >= 4) {
            val ids = messages.subList(start, index).map(GroupChatMessageEntity::id)
            val fold = GroupRoundFold(ids, expanded = ids.any(expandedMessageIds::contains))
            anchors[start + 1] = fold
            if (!fold.expanded) {
                for (hiddenIndex in start + 2 until index - 1) hidden[hiddenIndex] = fold
            }
        }
        start = if (publicReply == null) index + 1 else index
    }
    return GroupRoundFolds(anchors, hidden)
}

@Composable
internal fun GroupRoundFoldBar(fold: GroupRoundFold, onToggle: () -> Unit) {
    Surface(
        onClick = onToggle,
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen),
    ) {
        Text(
            text = if (fold.expanded) {
                stringResource(R.string.groupchat_collapse_round)
            } else {
                stringResource(R.string.groupchat_collapsed_round, fold.hiddenCount)
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = MusePaddings.tightGap),
        )
    }
}

/**
 * v2.x: 表决票卡片 — messageType=="vote" 专属渲染。
 *
 * 表决与讨论视觉区分:带"表决"徽章 + 发言人名 + 票面内容卡片。
 */
@Composable
internal fun GroupVoteCard(message: GroupChatMessageEntity, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen),
        verticalAlignment = Alignment.Top,
    ) {
        // "表决"徽章
        Surface(
            shape = MuseShapes.small,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Icon(
                    imageVector = MuseIcons.check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(12.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.groupchat_vote_card_title),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = message.senderName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Surface(
                shape = MuseShapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(
                    io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
                    MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = message.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

/**
 * v2.x: 讨论总结卡片 — messageType=="summary" 的专属渲染。
 *
 * 总结不再以普通气泡展示:改为带标题、内文与三个落地动作(复制/分享/存为共享文档)
 * 的结构化卡片 — 补上"讨论 → 可执行物"的最后一公里。
 * 存为共享文档后,下次讨论时全员 agent 会在 system prompt 中自动看到它。
 */
@Composable
internal fun GroupSummaryCard(
    message: GroupChatMessageEntity,
    body: String,
    onCopy: () -> Unit = {},
    onShare: () -> Unit = {},
    onSaveAsSharedDoc: () -> Unit = {},
    onContinue: () -> Unit = {},
    modifier: Modifier = Modifier,
    showActions: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 标题行:图标 + "讨论总结" + 总结者
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = MuseIcons.fileText,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.groupchat_summary_card_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = message.senderName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 正文卡片
        Surface(
            shape = MuseShapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(
                io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
                MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(MusePaddings.cardInner),
            )
        }
        // 落地动作行：FlowRow + fillWidth = false 防止第一颗按钮占满整行挤掉后续操作。
        if (showActions && body.isNotBlank()) FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            MuseCapsuleButton(
                text = stringResource(R.string.common_copy),
                onClick = onCopy,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.common_share),
                onClick = onShare,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.groupchat_summary_save_doc),
                onClick = onSaveAsSharedDoc,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
            )
            // v2.x: 继续落实 — 把总结带回输入框,用户可补充指令或 @成员后继续推进
            MuseCapsuleButton(
                text = stringResource(R.string.groupchat_summary_continue),
                onClick = onContinue,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
            )
        }
    }
}


@Composable
internal fun GroupRoundControls(
    phase: GroupRoundPhase,
    upcomingSpeakers: List<String>,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onSkip: () -> Unit,
) {
    if (upcomingSpeakers.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tinyGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
    ) {
        val status = when (phase) {
            GroupRoundPhase.RUNNING -> null
            GroupRoundPhase.PAUSE_REQUESTED -> R.string.groupchat_round_pausing
            GroupRoundPhase.PAUSED -> R.string.groupchat_round_paused
            GroupRoundPhase.SKIP_REQUESTED -> R.string.groupchat_round_ending
        }
        if (status != null) {
            Text(
                text = stringResource(status),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (phase != GroupRoundPhase.SKIP_REQUESTED) {
            Text(
                text = stringResource(R.string.groupchat_round_upcoming) + " " + upcomingSpeakers.joinToString(" → "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                val running = phase == GroupRoundPhase.RUNNING
                MuseCapsuleButton(
                    text = stringResource(if (running) R.string.groupchat_round_pause else R.string.groupchat_round_resume),
                    onClick = if (running) onPause else onResume,
                    variant = if (running) IosCapsuleButtonVariant.Text else IosCapsuleButtonVariant.Primary,
                    fillWidth = false,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.groupchat_round_skip),
                    onClick = onSkip,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        }
    }
}


/**
 * v2.x: 群聊会议操作面板 — 从加号菜单中提升的一级入口。
 *
 * 承载讨论控制类高频操作:发起表决 / 总结讨论 / @提及成员 / 成员列表 / 群聊上下文 / 编辑群聊。
 * 原实现深埋于加号菜单的第十屏横向滚动位置,用户反馈"按钮藏得太深",故拆出独立面板。
 */
@Composable
internal fun GroupChatMeetingSheet(
    onOpenMembers: () -> Unit,
    onLaunchVote: () -> Unit,
    onLaunchSummary: () -> Unit,
    onOpenContext: () -> Unit,
    onMentionMember: () -> Unit,
    onWhisper: () -> Unit,
    onEditGroup: () -> Unit,
    onDismiss: () -> Unit,
) {
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = {
            Text(
                text = stringResource(R.string.groupchat_meeting),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = MusePaddings.contentGap),
            )
        },
    ) {
        GroupChatToolRow(MuseIcons.check, stringResource(R.string.groupchat_tool_vote)) {
            onDismiss()
            onLaunchVote()
        }
        GroupChatToolRow(MuseIcons.fileText, stringResource(R.string.groupchat_tool_summary)) {
            onDismiss()
            onLaunchSummary()
        }
        GroupChatToolRow(MuseIcons.at, stringResource(R.string.groupchat_tool_mention)) {
            onDismiss()
            onMentionMember()
        }
        GroupChatToolRow(MuseIcons.lock, stringResource(R.string.groupchat_whisper)) {
            onDismiss()
            onWhisper()
        }
        GroupChatToolRow(MuseIcons.users, stringResource(R.string.groupchat_tool_members)) {
            onDismiss()
            onOpenMembers()
        }
        GroupChatToolRow(MuseIcons.folder, stringResource(R.string.groupchat_tool_context)) {
            onDismiss()
            onOpenContext()
        }
        GroupChatToolRow(MuseIcons.edit, stringResource(R.string.groupchat_edit_cd)) {
            onDismiss()
            onEditGroup()
        }
    }
}


@Composable
internal fun GroupChatToolRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surface,
        shape = MuseShapes.semiLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MusePaddings.itemGap, vertical = MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(MuseIconSizes.icon),
            )
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Icon(
                imageVector = MuseIcons.arrowRight,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** v1.112: 群聊工具菜单分隔线。 */
@Composable
internal fun GroupChatToolDivider() {
    MuseDivider(
        startIndent = 0.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        thickness = 0.5.dp,
    )
}
