@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.chat

import io.zer0.common.avatarInitial
import io.zer0.muse.ui.theme.labelLargeStrong
import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotAnnotationEntity
import io.zer0.muse.data.agentbot.visibleAssistantReactions
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.CHECKLIST_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.PRESENTATION_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.replyChecklistId
import io.zer0.muse.data.artifact.replyPresentationId
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.ui.navigation.LocalNativeChatLinkSource
import io.zer0.muse.ui.navigation.NativeChatLinkSource
import io.zer0.muse.ui.artifact.ArtifactCardList
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.ContextMenuItem
import io.zer0.muse.ui.common.media.DesktopContextMenu
import io.zer0.muse.ui.common.chat.AssistantReactionBubbleCorner
import io.zer0.muse.ui.common.chat.ReplyProcessExpansion
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.common.chat.chatMessageBodyColors
import io.zer0.muse.ui.common.chat.chatMessageSurface
import io.zer0.muse.ui.common.chat.materialChatMessageSurface
import io.zer0.muse.ui.common.chat.withChatTextBackdrop
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.messageMenuAccess
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.media.MessageImageGallery
import io.zer0.muse.ui.common.media.photoSendArrival
import io.zer0.muse.ui.common.media.chatImageModels
import io.zer0.muse.ui.common.media.localChatImageSlots
import io.zer0.muse.ui.common.media.localChatImageSupplements
import io.zer0.muse.ui.common.media.mergedChatImageModels
import io.zer0.muse.ui.common.media.rememberDesktopShortcutsEnabled
import io.zer0.muse.ui.common.saveImageToGallery
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.markdown.CardAction
import io.zer0.muse.ui.screen.MessageActionSurface
import io.zer0.muse.ui.screen.favoriteStarTint
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleSkin
import io.zer0.muse.ui.theme.BubbleSkinResolver
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.DarkInk
import io.zer0.muse.ui.theme.Ink
import io.zer0.muse.ui.theme.bubbleOutline
import io.zer0.muse.ui.theme.bubblePadding
import io.zer0.muse.ui.theme.bubbleShape
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.rememberBubbleColors
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.tiny
import kotlinx.coroutines.launch

/**
 * v2.6.0: 工具卡是否应展示。
 *
 * 普通工具卡受「显示工具调用详情」开关控制;show_card 是内容卡片(非调试信息),
 * 开关关闭时仍照常渲染。
 */
private fun toolPayloadShowing(toolName: String, showToolCallDetails: Boolean): Boolean =
    showToolCallDetails || toolName == "show_card" || toolName == "render_data"

/**
 * 这条消息是否要渲染独立的工具卡。
 *
 * 三个否决条件各自独立:静默工具(表情包/列表情包)、开关关闭(show_card 除外)、
 * 以及产物已由父消息的任务卡画过(否则同一张卡在屏幕上出现两遍)。
 */
internal fun isSilentChatTool(info: io.zer0.ai.core.ToolCallInfo?): Boolean =
    info?.toolName == "send_sticker" || info?.toolName == "list_stickers"

private fun shouldRenderStandaloneToolCard(
    toolInfo: io.zer0.ai.core.ToolCallInfo?,
    isSilentTool: Boolean,
    showToolCallDetails: Boolean,
    cardRenderedByTaskCard: Boolean,
): Boolean {
    if (toolInfo == null || isSilentTool || cardRenderedByTaskCard) return false
    return toolPayloadShowing(toolInfo.toolName, showToolCallDetails)
}

/**
 * 消息单元。
 *
 * - USER: iMessage 灰泡,右对齐,非对称圆角(右下 6dp,其他 20dp),最大宽 280dp
 * - ASSISTANT: 无气泡,全宽文本,左对齐,直接铺在底色上
 * - 推理过程: 正文上方折叠卡片(Phase 8.3,默认折叠,点击展开/收起)
 * - 图片渲染: Phase 5-G,若 imageUrls 非空,用 Coil AsyncImage 展示
 * - 流式光标(阶段 4):末尾 AI 流式消息文本后追加闪烁竖线光标
 * - 长按菜单(阶段 4):整条消息长按弹出操作菜单(编辑/重新生成/翻译/朗读/收藏)
 * - 末尾 AI 快捷按钮(阶段 4):流式结束后显示"重新生成"图标按钮
 */

// v1.x: 产物占位符标记(模型可能直接输出 [artifact:uuid] 引用,但无成对标签内容);
// 渲染层统一剥离,避免把 UUID 明文展示给用户(真实产物由 artifactIds 卡片列表展示)。
private val ARTIFACT_MARKER_RE = Regex("""\[artifact:[0-9a-fA-F-]{36}\]""")

internal fun needsBubbleTextSanitization(text: String): Boolean = "files/stickers/" in text || "[artifact:" in text

internal enum class MessageBubbleRole {
    USER,
    ASSISTANT,
}

internal data class MessageBubbleLayout(
    val widthFraction: Float,
    val hasOpaqueOuterSurface: Boolean,
)

/** 正文渲染所需的派生值（见 [MessageBubble] 里的 bubbleText remember）。 */
internal data class BubbleText(
    val content: String,
    val bodyContent: String,
)

/**
 * 正文渲染所需的派生值。
 *
 * 抽成纯函数是为了能被单测直接覆盖：这段逻辑（贴纸路径剔除、压缩标记剥离、
 * artifact 标记清理）以前写在组合体里，只能靠读代码确认，改动一次就可能悄悄改变渲染结果。
 */
internal fun deriveBubbleText(
    content: String,
    body: String,
    imageUrls: List<String>,
    imageBase64List: List<String>,
    isCompressed: Boolean,
): BubbleText {
    val hasImages = imageUrls.isNotEmpty() || imageBase64List.isNotEmpty()
    val hasStickerPaths =
        if (hasImages || "files/stickers/" !in content) {
            false
        } else {
            extractStickerPaths(content).isNotEmpty()
        }
    val bodyWithoutStickerPaths = if (hasStickerPaths) {
        STICKER_PATH_PATTERN.replace(body, "").trim()
    } else {
        body
    }
    val rawContent = if (isCompressed) {
        body.removePrefix("[COMPRESSED]").trim()
    } else {
        bodyWithoutStickerPaths.ifEmpty { if (hasImages) "" else " " }
    }
    return BubbleText(
        content = rawContent,
        bodyContent = if (needsBubbleTextSanitization(content)) rawContent.replace(ARTIFACT_MARKER_RE, "") else rawContent,
    )
}

internal fun messageBubbleLayout(role: MessageBubbleRole): MessageBubbleLayout = when (role) {
    MessageBubbleRole.USER -> MessageBubbleLayout(MuseBubbleStyles.USER_CONVERSATION_WIDTH, hasOpaqueOuterSurface = true)
    MessageBubbleRole.ASSISTANT -> MessageBubbleLayout(MuseBubbleStyles.ASSISTANT_CONVERSATION_WIDTH, hasOpaqueOuterSurface = false)
}

internal fun isBodylessMessageShell(
    message: UIMessage,
    body: String,
    rendersBody: Boolean,
    taskCard: io.zer0.muse.ui.taskcard.TaskCardData?,
): Boolean {
    if (!rendersBody) return true
    return body.isBlank() &&
        message.imageUrls.isEmpty() &&
        message.imageBase64List.isEmpty() &&
        message.artifactIds.isEmpty() &&
        message.videoFileUri.isNullOrBlank() &&
        (
            message.toolCallInfo != null ||
                taskCard != null ||
                !message.toolCalls.isNullOrEmpty() ||
                message.reasoning?.isNotBlank() == true
            )
}

internal fun messageBubbleNeedsBodyInteraction(rendersBody: Boolean): Boolean = rendersBody

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
// 消息气泡是屏幕级组装点:60+ 参数、1697 行、高圈复杂度均为“单条消息全量载荷”的固有形态,
// 与项目其他大函数(如 ChatScreenComponents / MemoryDialogsDashboard)同口径按点豁免。
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun MessageBubble(
    msg: UIMessage,
    isStreaming: Boolean,
    isLastAssistant: Boolean,
    isTranslating: Boolean,
    nativeTaskSessionId: String? = null,
    toolPkgMessageIndex: Int? = null,
    /**
     * H11: 翻译保留原文 — 译文消息的源消息文本(调用方从源消息解析传入)。
     * 非 null 时译文气泡下方显示"查看原文"折叠,展开可对照原文。
     */
    translationSourceContent: String? = null,
    /**
     * v2.4.6: 该消息的译文映射(语言名 → 译文)。非空时在消息下方以可展开块展示,
     * 样式与 MOOD/思考块一致。空串值表示"翻译中"。
     */
    translations: Map<String, String> = emptyMap(),
    /** v2.4.6: 译文块展开状态(外部受控,切页不丢)。 */
    isTranslationExpanded: Boolean? = null,
    /** v2.4.6: 切换译文块展开。 */
    onToggleTranslationExpanded: () -> Unit = {},
    /**
     * 是否为最后一条用户提问。AI 报错生成失败/空 assistant 消息后，最后一条消息可能是 assistant，
     * 但这条 user 仍是最后提问，重roll按钮必须继续显示，用户不用删掉重发。
     */
    isLastUserMessage: Boolean = false,
    onEdit: (() -> Unit)?,
    onQuote: () -> Unit,
    onOpenQuotedMessage: ((String) -> Unit)? = null,
    onRegenerate: (() -> Unit)?,
    /** B7-04: 流式打断后继续生成入口。 */
    onContinue: (() -> Unit)? = null,
    /** B7-01: 多选模式。 */
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelection: (() -> Unit)? = null,
    onEnterMultiSelect: (() -> Unit)? = null,
    onTranslate: (String) -> Unit,
    onToggleFavorite: () -> Unit = {},
    // 阶段 J: 复制消息内容到剪贴板
    onCopyMessage: (String) -> Unit = {},
    // Phase 8.7: TTS 朗读(仅 AI 消息)
    isSpeaking: Boolean = false,
    onToggleTts: () -> Unit = {},
    isSynthesizingVoice: Boolean = false,
    onVoiceCompleted: (() -> Unit)? = null,
    // Phase 8.8: 任务卡(仅 AI 消息,有工具调用时显示)
    taskCard: io.zer0.muse.ui.taskcard.TaskCardData? = null,
    // Phase 10.1: 任务卡交互回调
    onToggleTaskCardExpand: () -> Unit = {},
    onRetryTaskCardStep: (String) -> Unit = {},
    onCancelTask: () -> Unit = {},
    onToggleTaskCardPause: () -> Unit = {},
    onToggleTaskStepPause: (String) -> Unit = {},
    // v1.25: 长按菜单触发「委托给助手」
    onDelegate: () -> Unit = {},
    onHandOffToAssistant: (() -> Unit)? = null,
    /** 请另一位助手只读复核这条已交付消息。 */
    onRequestMessageReview: (() -> Unit)? = null,
    // v0.29 P0-3: 分享整段对话(导出为 Markdown 通过系统 share sheet)
    // F-2: 跨会话转发 — 将本条消息文本转发到其他会话
    onForward: (() -> Unit)? = null,
    onShareConversation: (() -> Unit)? = null,
    onSaveChecklist: (() -> Unit)? = null,
    onSavePresentation: (() -> Unit)? = null,
    // v1.58: 从此消息分叉对话(复制历史到新会话)
    onFork: () -> Unit = {},
    // v1.48: 长按菜单删除消息(误发消息可从菜单删除)
    onDeleteMessage: () -> Unit = {},
    /** U-16: 删除此消息及其后全部消息(文档 §4「连同后续删除」)。 */
    onDeleteWithFollowing: () -> Unit = {},
    // v0.29 P0-4: AI 消息底部显示模型名 + token 估算。
    modelName: String? = null,
    // v0.31: 聊天行为偏好(控制 MOOD/思考过程/token/模型名/时间戳显示)
    chatPrefs: io.zer0.muse.data.ChatPreferences = io.zer0.muse.data.ChatPreferences(),
    // v0.48: 消息分组 — 连续同角色且时间间隔 < 5 分钟的消息压缩头像 + 时间戳
    showAvatar: Boolean = true,
    showTimestamp: Boolean = true,
    // v0.48: AI 头像来源(从 currentAssistant 取,null 时回退到 muse logo 文字)
    assistant: io.zer0.muse.data.assistant.AssistantEntity? = null,
    displayBody: String? = null,
    userBubbleDisplayBodies: Map<String, String> = emptyMap(),
    // v1.43: 消息关联的产物卡片列表
    artifacts: List<ArtifactEntity> = emptyList(),
    // v1.43: 产物卡片点击回调
    onArtifactClick: (io.zer0.muse.data.artifact.ArtifactEntity) -> Unit = {},
    /** R11: 点击引用 chip 的统一定位入口（历史消息 / 知识库来源）。 */
    onOpenCitation: ((io.zer0.ai.core.RagCitation) -> Unit)? = null,
    /** R11: 引用详情展开状态变化 — 展开时宿主暂停流式自动跟随，保住阅读锚点。 */
    onCitationExpandChanged: (Boolean) -> Unit = {},
    // 功能1: 会话内搜索高亮文本
    highlightText: String? = null,
    // v2.3: debug 模式性能摘要(仅最后一条 assistant 消息底部显示)
    debugInfo: ChatReplyDebugInfo? = null,
    /** P1 UI: Token 统计条(由 ChatScreen 传入,显示在助手消息快捷按钮组下方)。 */
    tokenStats: (@Composable () -> Unit)? = null,
    // v1.55: Agent 工作流计划卡(显示最新的活跃计划,随消息一起滚动)
    agentPlan: AgentPlan? = null,
    // v1.201: 委派链路根节点(仅 AI 消息,有委派时显示)
    delegationChain: List<io.zer0.muse.tools.DelegationChainTracker.ChainNode>? = null,
    // v2.0.1: 图片作品条提示词摘要（跨消息解析：由 ChatScreen 向前找最近的 generate_image 调用）
    imageGenPrompt: String? = null,
    // v1.45: mood/reasoning 折叠状态由外部控制,切页后不丢失
    isMoodExpanded: Boolean? = null,
    isReasoningExpanded: Boolean? = null,
    isReflectionExpanded: Boolean? = null,
    onToggleMoodExpanded: () -> Unit = {},
    onToggleReasoningExpanded: () -> Unit = {},
    onToggleReflectionExpanded: () -> Unit = {},
    /** 过程时间线内各思考块/工具组的展开状态（按 ownerMessageId 持有）。 */
    processExpansion: ReplyProcessExpansion? = null,
    onProcessExpansionChange: ((ReplyProcessExpansion) -> Unit)? = null,
    // HTML/SVG 代码块全屏预览回调(参数为完整 HTML 源码,SVG 已包装)
    onHtmlPreview: (String) -> Unit = {},
    /** v1.0.92: 卡片回传回调(脚本消息/保存工件)。
     *
     * v2.6.8: null 只意味着「没有回传通道」，卡片仍会渲染并运行自己的 JS
     * （JS 与桥已解耦，见 RichContentCard）。
     */
    onCardAction: ((CardAction) -> Unit)? = null,
    /**
     * v2.6.8: 任务卡步骤产物卡的卡片回传处理器 (messageId, action)。
     *
     * 任务卡的步骤里可能有 show_card 之外的产物卡（render_data 等），
     * 它们的卡片身份是「挂任务卡的那条消息 id」，所以需要 messageId 这一维。
     * 不传时回落到 [onCardAction]（卡片身份用本消息 id，与单条内联卡一致）。
     */
    onTaskCardCardAction: ((String, CardAction) -> Unit)? = null,
    // 视频附件(仅 USER 消息):视频缩略图 + 时长 + 播放图标,点击用 ACTION_VIEW 调起系统播放器
    videoAttachment: VideoAttachment? = null,
    // v1.138: 视觉辅助 UI — 分析中进度(null=未在分析)
    visionAssistProgress: io.zer0.muse.vision.VisionProgress? = null,
    // v1.138: 视觉辅助 UI — 是否已对该消息做过视觉辅助(显示"辅助视觉"标签)
    visionAssisted: Boolean = false,
    /**
     * Host-owned bubble skin. Null keeps the built-in appearance byte-for-byte; a
     * non-null skin only changes the bubble shell (color/radius/padding/width), never
     * the message content pipeline. Plugin packages may supply this data but cannot
     * inject rendering code.
     */
    bubbleSkin: BubbleSkin? = null,
    assistantReplyReveal: AssistantReplyReveal? = null,
    onSaveMarkdownTable: ((io.zer0.muse.ui.markdown.MarkdownTableCsv) -> Unit)? = null,
    showUserAvatar: Boolean = false,
    userAvatarText: String = "U",
    /** 2.6.24: 本机用户头像 URI；为空或加载失败时回退到 [userAvatarText] 首字。 */
    userAvatarUri: String? = null,
    /** 2.6.24: 用户显示名；[io.zer0.muse.data.ChatPreferences.showUserName] 打开时画在消息顶部。 */
    userName: String = "",
    /**
     * v2.4.5 fix: 是否展示工具调用过程(设置 → 聊天 → 显示工具调用过程)。
     *
     * 此前只有 ChatScreen 侧的 ToolRunCard / TaskCard / 子代理列表受该开关控制,
     * MessageBubble 内部的孤立 ToolCallCard 未受控:开关关闭时 ChatScreen 把 taskCard
     * 置 null,反而使渲染落到 `toolInfo != null` 分支,卡片照旧弹出。现在由此参数统一门控。
     */
    showToolCallDetails: Boolean = true,
    /**
     * 该消息的产物是否已由所属助手消息上的任务卡渲染。
     *
     * 任务卡的每个步骤都会直接画出产物(show_card 的卡片、生成的图片…)。
     * 工具展示消息是独立的一条消息,若它再画一次,同一张卡就在屏幕上出现两遍
     * (用户反馈"一个卡里面和那个地方展示两个卡片")。true 时跳过产物渲染,
     * 只保留极简的过程标识。
     */
    cardRenderedByTaskCard: Boolean = false,
    /**
     * Long-message projection renders the body in separate lazy rows. The shell
     * keeps actions, metadata and the complete [msg] source without measuring it.
     */
    rendersBody: Boolean = true,
    /** Long-message Footer already renders identity in Header, so it skips this block. */
    rendersHeader: Boolean = true,
    /**
     * v2.x（用户反馈）: 当前会话是否设了背景图。
     *
     * 有背景图时，长文"不进卡"会让正文直接压在图片上（深色壁纸下黑字/白字对比度
     * 丢失，用户实测"没气泡就看不清字"）。因此有背景图时**始终保留气泡底**，
     * 牺牲一点长文阅读节奏换取可读性；纯色/渐变背景仍按长文不进卡处理。
     */
    hasBackgroundImage: Boolean = false,
    /**
     * v2.x（用户反馈）: 会话背景是否偏暗。
     *
     * 用于"正文直接压在背景上"（无气泡底/长文不进卡）时自动反色 —— 暗背景用浅字，
     * 亮背景用深字，避免"深色壁纸下黑字什么都看不见"。有气泡底时不生效（气泡自带底色）。
     */
    backgroundIsDark: Boolean = false,
    /** 当前消息是否正处于实时思考阶段（用于驱动实时思考区间与秒表）。 */
    isThinkingActive: Boolean = false,
    /** 当前思考阶段起始时间戳（epoch ms）。 */
    reasoningStartedAtMs: Long? = null,
    /** 流式期间已冻结的思考耗时（ms），优先于持久态之前的空值。 */
    liveReasoningDurationMs: Long? = null,
    assistantReactions: List<BotAnnotationEntity> = emptyList(),
    reactionNames: Map<String, String> = emptyMap(),
    /** H11：长按菜单选一个反应（null = 清除），写入失败由调用方回滚。 */
    onSelectReaction: ((String?) -> Unit)? = null,
    /** H32：在原文里选一句后，用它发起子对话。 */
    onFollowupSelection: ((start: Int, end: Int, text: String) -> Unit)? = null,
    replyTrace: ChatReplyTrace? = null,
    restartRecoveryNote: Int? = null,
    onPreviewQuotedMessage: ((String) -> Unit)? = null,
    onCompareReplyVersions: (() -> Unit)? = null,
) {
    val isUser = msg.role == MessageRole.USER
    val outerLayout = messageBubbleLayout(
        if (isUser) MessageBubbleRole.USER else MessageBubbleRole.ASSISTANT,
    )
    // Resolve once per role/theme; null skin短路为 null,保证默认外观完全不变。
    val bubbleless = !isUser && chatPrefs.assistantBubbleless
    val resolvedSkin = bubbleSkin?.let { skin ->
        val role = if (isUser) BubbleRole.USER else BubbleRole.ASSISTANT
        BubbleSkinResolver.resolve(
            skin,
            role,
            darkTheme = io.zer0.muse.ui.theme.LocalIsDarkTheme.current,
        )
    }
    // 阶段 4: 长按菜单状态(主菜单 + 翻译语言子菜单)
    // B-AUDIT: 长按菜单/删除确认/信息/表情回应等"瞬时交互状态"改回 remember —
    // rememberSaveable 会被 LazyColumn 的 SaveableStateHolder 按 item 保存/复原,
    // 导致滚离屏幕销毁后再滚回时,已关闭的菜单/对话框"复活"重新弹出。
    // 这类瞬时显隐不应跨旋转/后台/滚动恢复。
    var actionSurface by remember(msg.id) { mutableStateOf(MessageActionSurface.Hidden) }
    val showActionMenu = actionSurface != MessageActionSurface.Hidden
    var showReactionSheet by remember(msg.id) { mutableStateOf(false) }
    var showFollowupSelection by remember(msg.id) { mutableStateOf(false) }
    val showLanguageSubmenu = actionSurface == MessageActionSurface.TranslationLanguages
    // v1.0.72: 长按菜单 — false=精简面板(引用/分享/复制/选择文本/更多),
    // true=展开完整菜单(委托/分支/翻译/收藏/编辑/删除等)
    // 语言子菜单属于完整菜单层；否则快捷翻译会先落到精简点按菜单。
    // 全屏「选择文本」面板：点「选择文本」直接铺满一屏纯文本，长按即出系统菜单。
    // 取代旧行为（只把气泡切到可选 + 弹提示，用户还要在窄气泡里再长按一次）。
    val pageSelection = LocalConversationSelection.current
    var textSelection by remember(msg.id) { mutableStateOf<String?>(null) }
    // P2-13: 桌面端右键上下文菜单(仅 Expanded 窗口 + 物理键盘场景显示)
    var showDesktopContextMenu by remember { mutableStateOf(false) }
    // v1.60-B: 全屏媒体查看器状态 — 图片列表 + 初始索引
    // mediaPreview 为 Pair 类型,自定义 Saver 过于复杂,保持 remember
    var mediaPreview by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    // v2.6.13: 附件预览。附件芯片点开后要拿到原件，所以存整条引用而不是路径。
    var attachmentPreviewId by androidx.compose.runtime.saveable.rememberSaveable(msg.id) { mutableStateOf<String?>(null) }
    // v1.48: 删除消息确认对话框
    var showDeleteConfirm by remember { mutableStateOf(false) }
    // v1.0.92: 消息批注对话框(写入/查看/删除)
    var showAnnotateDialog by remember { mutableStateOf(false) }
    // A5: 消息信息弹层(长按扩展菜单/桌面右键菜单「消息信息」触发)
    var showInfoSheet by remember { mutableStateOf(false) }
    // 末尾 AI 流式时光标显示
    val showStreamingCursor = !isUser && isLastAssistant && isStreaming
    // 触觉反馈句柄(长按菜单 / 复制 / 收藏 / 重新生成 / TTS 切换时触发)
    val hapticFeedback = LocalHapticFeedback.current
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    // 引用回复:解析 content 开头的 `> ` 块,quotedContent 优先(用于编辑/草稿态)
    // v1.42: USER 消息才需要解析引用,Assistant 消息跳过 parseQuotedContent 减少计算。
    val quoteAndBody = remember(msg.content, isUser) {
        if (isUser) {
            parseQuotedContent(io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.displayText(msg.content))
        } else {
            null to msg.content
        }
    }
    val parsedQuote = quoteAndBody.first
    val parsedBody = quoteAndBody.second
    // v1.79 (M-B8): 调用方保证 content 不含引用前缀,此处不再做去重处理
    val quote = msg.quotedContent ?: parsedQuote
    // 最后一道显示层防线：历史消息或异常中转模型可能仍把内部标签留在 content，
    // 正文气泡绝不能把 think/mod/mood 当普通 Markdown 展示。
    // v2.6.7 性能: 正文解析结果改为 remember，并把 4 条媒体状态文案提到外层先读。
    // 旧写法每次重组都要重跑 lines() 全表扫描 + stripCardStateFromMessage 正则，
    // 且每次都新建一个 Set（导致无法用 Set 作为 remember key）。
    val mediaImgGenerating = stringResource(R.string.err_chat_img_generating)
    val mediaImgGenerated = stringResource(R.string.err_chat_img_generated)
    val mediaVidGenerating = stringResource(R.string.err_chat_video_generating)
    val mediaVidGenerated = stringResource(R.string.err_chat_video_generated)
    // 中断/截断记号在清洗层就摘掉了；这里按当前界面语言把那句话补回原来的位置，
    // 切语言时这两行跟着变，不用回头改库里的正文（走查 §十五 三-N4）。
    val interruptedNote = stringResource(R.string.msg_interrupted_note)
    val truncatedNote = stringResource(R.string.err_reply_truncated)
    val missingReplyNote = stringResource(R.string.chat_reply_missing)
    val isMissingReply = !isUser && MessageMarkers.isMissingVisibleReply(msg.content)
    val wasInterrupted = !isUser && MessageMarkers.isInterrupted(msg.content)
    val wasTruncated = !isUser && MessageMarkers.isTruncated(msg.content, truncatedNote)
    val hiddenByRule = displayBody?.isBlank() == true
    val hiddenBodyText = if (hiddenByRule) stringResource(R.string.assistant_regex_hidden_body) else null
    val body =
        remember(
            rendersBody,
            msg.content,
            displayBody,
            msg.quotedContent,
            isUser,
            parsedBody,
            mediaImgGenerating,
            mediaImgGenerated,
            mediaVidGenerating,
            mediaVidGenerated,
            interruptedNote,
            wasInterrupted,
            truncatedNote,
            wasTruncated,
            hiddenBodyText,
            missingReplyNote,
            isMissingReply,
            showStreamingCursor,
        ) {
            if (!rendersBody) return@remember ""
            if (isMissingReply) return@remember missingReplyNote
            val sanitized = hiddenBodyText ?: displayBody ?: if (isUser) {
                // 用户消息不做内部标签清洗（用户可能贴了含 <think> 的代码），但卡片状态尾巴必须剥。
                InternalMarkupSanitizer.stripCardState(if (msg.quotedContent != null) msg.content else parsedBody)
            } else {
                InternalMarkupSanitizer.displayContent(if (msg.quotedContent != null) msg.content else parsedBody)
            }
            val raw = if (showStreamingCursor) sanitized.withoutPendingReplyMarker() else sanitized
            val mediaStatusTexts = setOf(mediaImgGenerating, mediaImgGenerated, mediaVidGenerating, mediaVidGenerated)
                .map { it.trim() }
                .toSet()
            val collapsed = if (!isUser && raw.isNotBlank() &&
                raw.lines().all { it.isBlank() || it.trim() in mediaStatusTexts }
            ) {
                ""
            } else {
                raw
            }
            // 记号在这里换成本地那句话。清洗层刻意不删它：删完正文会变空串，
            // 下游一串「正文为空就不渲染」的判据会把整条气泡吞掉（走查 §十六 实测：
            // 助手气泡只剩操作图标、正文一片空白）。替换而不是追加，正文原本为空时
            // 也能得到一句完整的话，不会出现「中文原样 + 本地提示」两行并存。
            MessageMarkers.localize(collapsed, interruptedNote, truncatedNote).trim()
        }
    // 失败/恢复后的空 assistant 不能渲染成没有内容的白色长条。
    // 等待首个 token 时只显示顶部状态。
    // v2.4.5 fix: toolCallInfo 不能无条件充当“可见载重”——关闭「显示工具调用过程」时
    //   该载荷不渲染,只剩空白正文会变成一条“空消息栏”。此时只有正文/图/视频/产物/
    //   思考/心情/反思/引用/任务卡 才能让消息可渲染。
    val thinkingNow = (replyTrace?.active ?: isLastAssistant) && isStreaming &&
        isThinkingActive && msg.toolCallInfo == null
    val currentReasoningMs = io.zer0.muse.ui.common.chat.rememberReplyElapsed(
        thinkingNow && chatPrefs.showReasoning && !msg.reasoning.isNullOrBlank(),
        reasoningStartedAtMs.takeIf { thinkingNow },
        liveReasoningDurationMs,
    )
    val traceProjection = remember(msg, replyTrace, taskCard?.steps, chatPrefs.showReasoning, currentReasoningMs, thinkingNow) {
        replyTrace?.let {
            projectChatReplyTrace(msg, it, taskCard?.steps.orEmpty(), chatPrefs.showReasoning, currentReasoningMs, thinkingNow)
        }
    }
    val hasTrace = traceProjection?.process?.entries?.isNotEmpty() == true
    val nativeTaskInsideTrace = hasTrace && traceProjection?.taskOperationIds?.isNotEmpty() == true
    val taskCardContent: @Composable (io.zer0.muse.ui.taskcard.TaskCardData) -> Unit = { data ->
        val cardAction = remember(onTaskCardCardAction, onCardAction) {
            onTaskCardCardAction ?: onCardAction?.let { handler -> { _: String, action: CardAction -> handler(action) } }
        }
        io.zer0.muse.ui.taskcard.TaskCard(
            data = data,
            onToggleExpand = onToggleTaskCardExpand,
            onRetryStep = onRetryTaskCardStep,
            onCancel = onCancelTask,
            onTogglePause = onToggleTaskCardPause,
            onToggleStepPause = onToggleTaskStepPause,
            delegationChain = delegationChain,
            onCardAction = cardAction,
        )
    }
    val standaloneTool = shouldRenderStandaloneToolCard(
        msg.toolCallInfo, isSilentChatTool(msg.toolCallInfo), showToolCallDetails, cardRenderedByTaskCard,
    )
    val toolPayloadVisible = standaloneTool || msg.toolCallInfo?.delegationReceipt != null ||
        !msg.toolCallInfo?.delegationMembers.isNullOrEmpty()
    // v2.6.0: show_card 是内容卡片(非调试信息),不受「显示工具调用详情」开关控制。
    val isShowCardMessage = msg.toolCallInfo?.toolName == SHOW_CARD_TOOL_NAME
    // v2.6.16: 语音消息 — 有语音引用时渲染语音条，纯占位语音消息隐藏正文并用转文字承载；
    // 文本+语音共生的消息保留正文，同时附带语音条。
    val voiceUri = msg.voiceUri?.takeIf { it.isNotBlank() }
    val voicePlaceholder = stringResource(R.string.err_chat_voice_generated)
    val isVoiceOnlyPlaceholder = voiceUri != null && (body.isBlank() || body.trim() == voicePlaceholder.trim())
    val hasAssistantPayload = body.isNotBlank() ||
        (!rendersBody && msg.content.isNotBlank()) ||
        (rendersBody && restartRecoveryNote != null) ||
        // 中断/截断记号在正文里被摘掉后 body 是空的，但界面会把那句话画出来；
        // 不把它们算进"有载重"，整条气泡会被下面的早返回直接吞掉（走查 §十六）。
        wasInterrupted ||
        wasTruncated ||
        msg.imageUrls.isNotEmpty() ||
        msg.imageBase64List.isNotEmpty() ||
        msg.videoFileUri != null ||
        voiceUri != null ||
        isSynthesizingVoice ||
        msg.artifactIds.isNotEmpty() ||
        toolPayloadVisible ||
        isShowCardMessage ||
        hasTrace ||
        (replyTrace == null && chatPrefs.showReasoning && !msg.reasoning.isNullOrBlank() &&
            InternalMarkupSanitizer.stripForDisplay(msg.reasoning.orEmpty()).isNotBlank()) ||
        (chatPrefs.showMoodBlock && msg.mood?.isNotBlank() == true) ||
        (chatPrefs.showReflectionBlock && msg.reflection?.isNotBlank() == true) ||
        msg.ragCitations.isNotEmpty() ||
        taskCard != null ||
        artifacts.isNotEmpty()
    if (!isUser && !hasAssistantPayload) return

    // 历史消息可能只有 content 没有 mood 字段，显示层仍把内嵌 mood/mod 恢复成可折叠块。
    // 流式期间 mood 还没落库时，这里每帧都要对正文与思考各做一次全文 findAll；
    // 结果只由这三个输入决定，按它们缓存。
    val visibleMood = remember(rendersBody, msg.id, msg.mood, msg.content, msg.reasoning) {
        if (!rendersBody || isUser) {
            null
        } else {
            msg.mood?.takeIf { it.isNotBlank() }
                ?: InternalMarkupSanitizer.extractMood(msg.content)
                ?: InternalMarkupSanitizer.extractMood(msg.reasoning.orEmpty())
        }
    }
    // P2-13: 桌面快捷键总开关(Expanded 窗口 + 物理键盘)— 控制右键菜单是否启用
    io.zer0.muse.ui.common.chat.KeepMessagePosition(showActionMenu || showDesktopContextMenu || showReactionSheet)
    val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
    val openMessageMenu: () -> Unit = {
        MuseHaptics.medium(hapticFeedback)
        actionSurface = MessageActionSurface.Extended
    }
    val bubbleClickModifier = if (!selectionMode && messageBubbleNeedsBodyInteraction(rendersBody)) {
        messageMenuAccess(
            onOpenMenu = openMessageMenu,
            onSecondaryClick = if (desktopShortcutsEnabled) ({ showDesktopContextMenu = true }) else null,
            allowLongPress = body.isBlank() && voiceUri == null && msg.reasoning.isNullOrBlank(),
        )
    } else {
        Modifier
    }

    // 按当前布局方向计算绝对对齐,避免 RTL 下用户/助手气泡左右颠倒
    val layoutDirection = LocalLayoutDirection.current
    val isLtr = layoutDirection == LayoutDirection.Ltr
    val horizontalAlignment = if (isUser == isLtr) Alignment.End else Alignment.Start

    // v1.0.74 fix (前端审计 2.5): 仅长按菜单显示时记录位置。
    // 原实现滚动期间每帧 onGloballyPositioned 写 MutableState,气泡(含 MarkdownText)滚动中反复重组。
    // v1.0.90: 菜单改为底部面板后，这里不再需要任何锚点坐标。
    Box(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(),
            horizontalAlignment = horizontalAlignment,
        ) {
            // B7-01: 多选模式指示
            if (selectionMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    horizontalArrangement = if (isUser == isLtr) Arrangement.End else Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.size(22.dp),
                    ) {
                        Icon(
                            imageVector = if (selected) MuseIcons.check else MuseIcons.circle,
                            // C-21: 多选指示器专用语义(此前复用 skill_enabled/skill_disabled,TalkBack 语义错误)
                            contentDescription = stringResource(
                                if (selected) R.string.chat_msg_selected else R.string.chat_msg_not_selected,
                            ),
                            tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(2.dp),
                        )
                    }
                }
            }
            // v0.48: AI 头像 — 消息分组时连续同角色消息压缩头像(showAvatar=false 时跳过)
            if (!isUser && rendersHeader && showAvatar) {
                val identityModifier = Modifier.fillMaxWidth(outerLayout.widthFraction).padding(
                    start = MusePaddings.screen,
                    end = MusePaddings.screen,
                    bottom = MusePaddings.tinyGap,
                )
                val timestamp = if (showTimestamp && chatPrefs.showTimestamp) {
                    formatMessageTime(msg.createdAt, use24Hour = chatPrefs.use24Hour)
                } else {
                    null
                }
                if (msg.role == MessageRole.TOOL) {
                    Column(modifier = identityModifier) {
                        ChatWallpaperLabel(stringResource(R.string.favorites_role_tool), MaterialTheme.typography.labelLarge)
                        if (timestamp != null) ChatWallpaperLabel(timestamp, MaterialTheme.typography.labelSmall)
                    }
                } else {
                    Ui106AssistantMessageIdentity(
                        assistant = assistant,
                        showName = chatPrefs.showAssistantName,
                        timestamp = timestamp,
                        modifier = identityModifier,
                    )
                }
            }
            // v2.7: MOOD 块重写 —— 结构化分段 + 本地化摘要行 + 标题收进卡内。
            // 原先是一个 primary 色调的 Surface + 硬编码 "MOOD" + 纯文本正文，
            // 四段内容挤成一坨、列表缩进全塌；标题还浮在卡片外面，和思考卡形态不一致。
            if (chatPrefs.showMoodBlock) {
                visibleMood?.let { mood ->
                    // v1.45: 优先使用外部受控状态;未控制时用默认值
                    val moodExpanded = isMoodExpanded ?: chatPrefs.moodExpandedByDefault
                    io.zer0.muse.ui.common.chat.MuseMoodCard(
                        mood = mood,
                        expanded = moodExpanded,
                        onToggle = onToggleMoodExpanded,
                        translucentBackground = chatPrefs.translucentMoodBackground,
                        isStreaming = isLastAssistant && isStreaming && body.isBlank(),
                        allowSelection = !selectionMode && !showStreamingCursor,
                        modifier = Modifier
                            .padding(horizontal = MusePaddings.screen)
                            .widthIn(max = 360.dp)
                            .padding(bottom = 6.dp),
                    )
                }
            }

            val reasoningModifier = Modifier
                .padding(start = MusePaddings.screen, end = MusePaddings.screen, bottom = MusePaddings.contentGap)
                .fillMaxWidth()
            val reasoningExpanded = isReasoningExpanded ?: chatPrefs.reasoningExpandedByDefault
            if (hasTrace && traceProjection != null) {
                ToolRunCard(
                    projection = traceProjection,
                    combineThinkingAndOperations = chatPrefs.combineThinkingAndOperations,
                    expanded = reasoningExpanded,
                    onToggle = onToggleReasoningExpanded,
                    translucentBackground = chatPrefs.translucentMoodBackground,
                    modifier = reasoningModifier,
                    onCardAction = onTaskCardCardAction,
                    expansion = processExpansion,
                    onExpansionChange = onProcessExpansionChange,
                    stateKey = msg.id.toString(),
                    showProcessResults = chatPrefs.showProcessResults,
                    nativeDetails = {
                        if (nativeTaskInsideTrace && taskCard != null) {
                            taskCardContent(taskCard.copy(title = stringResource(R.string.ux91_traceui_operation_record)))
                        }
                    },
                )
            } else if (replyTrace == null && chatPrefs.showReasoning) {
                msg.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
                    io.zer0.muse.ui.common.chat.MuseThinkingPanel(
                        reasoning = reasoning,
                        expanded = reasoningExpanded,
                        onToggle = onToggleReasoningExpanded,
                        translucentBackground = chatPrefs.translucentMoodBackground,
                        isThinkingActive = thinkingNow,
                        reasoningStartedAtMs = reasoningStartedAtMs.takeIf { thinkingNow },
                        reasoningDurationMs = msg.reasoningDurationMs ?: liveReasoningDurationMs,
                        cacheKey = msg.id.toString(),
                        modifier = reasoningModifier,
                        expansion = processExpansion,
                        onExpansionChange = onProcessExpansionChange,
                    )
                }
            }

            // v1.64: 反思块(reflection — AI 对自身回答的准确性/完整性/语气自评,可折叠)
            // 与 mood/reasoning 块同构:受 chatPrefs.showReflectionBlock 开关 + 默认展开状态控制
            if (chatPrefs.showReflectionBlock) {
                msg.reflection?.takeIf { it.isNotBlank() }?.let { reflection ->
                    val showReflectionExpanded = isReflectionExpanded
                        ?: ((isLastAssistant && isStreaming) || chatPrefs.reflectionExpandedByDefault)
                    Surface(
                        color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.08f),
                        shape = MuseShapes.medium,
                        tonalElevation = MuseElevation.none,
                        modifier = Modifier
                            .padding(horizontal = MusePaddings.screen)
                            .widthIn(max = 360.dp)
                            .padding(bottom = 6.dp),
                    ) {
                        Column(modifier = Modifier.padding(MusePaddings.bubbleInner)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleReflectionExpanded() }
                                    .padding(vertical = MusePaddings.tinyGap),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // LAYOUT-01: 折叠块标题取剩余宽度（右侧仅一个固定宽箭头图标）
                                Text(
                                    text = stringResource(R.string.chat_reflection_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = if (showReflectionExpanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                                    // L-MB1: contentDescription 更明确
                                    contentDescription = if (showReflectionExpanded) {
                                        stringResource(
                                            R.string.chat_reflection_collapse_cd,
                                        )
                                    } else {
                                        stringResource(R.string.chat_reflection_expand_cd)
                                    },
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                                )
                            }
                            if (showReflectionExpanded) {
                                Spacer(Modifier.height(MusePaddings.tinyGap))
                                Text(
                                    text = reflection,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (isUser) {
                val showUserName = chatPrefs.showUserName && userName.isNotBlank()
                if (showUserAvatar || showUserName) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tinyGap),
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showUserName) {
                            ChatWallpaperLabel(
                                text = userName,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (showUserAvatar) {
                            ChatUserAvatar(userAvatarUri, userAvatarText)
                        }
                    }
                }
                // 用户消息: 浅色圆角气泡 + 右下小尾巴(决策 D1,与群聊一致)
                // F-41: 圆角由 chatPrefs.bubbleRadius 控制(0=方形/8=圆角/20=大圆角/28=胶囊)
                val bubbleRadius = chatPrefs.bubbleRadius.coerceIn(0, 28).toFloat()
                val userColors = rememberBubbleColors(chatPrefs, BubbleRole.USER, resolvedSkin?.style)
                // v2.0: 无皮肤时给用户气泡加主色描边,避免气泡在浅色背景上"看不见"
                val userBorder = if (resolvedSkin == null) {
                    androidx.compose.foundation.BorderStroke(
                        MuseBorderWidth.thin,
                        userColors.customOutline ?: MuseBubbleStyles.userBorderColor(),
                    )
                } else {
                    resolvedSkin.style.bubbleOutline()
                }
                val userShape = resolvedSkin?.style?.bubbleShape(BubbleRole.USER)
                    ?: MuseBubbleStyles.userBubbleShape(bubbleRadius)
                val userContentColor = userColors.content
                // v2.0: 用户消息保持右侧紧凑气泡 —— 通栏开关只作用于助手长文,
                // 用户短句不再被拉满整行贴左侧;按内容自适应宽度,最大不超过屏幕 78%。
                val userWidthFraction = resolvedSkin?.style?.maxWidthFraction ?: outerLayout.widthFraction
                val userMaxWidthDp = with(androidx.compose.ui.platform.LocalConfiguration.current) {
                    (screenWidthDp * userWidthFraction).dp
                }
                val userPadding = resolvedSkin?.style?.bubblePadding() ?: MusePaddings.bubbleInner
                val hiddenUserBubble = stringResource(R.string.assistant_regex_hidden_body)
                val imageLinks = remember(msg.imageUrls, context) {
                    localChatImageSlots(msg.imageUrls, context.filesDir, context.cacheDir)
                }
                val bubbles = remember(
                    imageLinks,
                    msg.content,
                    msg.userBubbles,
                    msg.imageBase64List,
                    msg.attachments,
                    userBubbleDisplayBodies,
                    hiddenUserBubble,
                ) {
                    msg.sentUserBubbles(userBubbleDisplayBodies, hiddenUserBubble, imageLinks)
                        .map { it.copy(images = chatImageModels(it.images)) }
                }
                val userBubbles = bubbles.ifEmpty {
                    val images = remember(msg.imageBase64List, imageLinks) {
                        mergedChatImageModels(msg.imageBase64List, imageLinks)
                    }
                    listOf(SentUserBubble(body, quote, msg.replyToMessageId, images, msg.attachments))
                }
                val userBubbleBody: @Composable (SentUserBubble, Boolean) -> Unit = { bubble, bareGallery ->
                    val hasImages = bubble.images.isNotEmpty()
                    Column(
                        modifier = Modifier
                            // v2.0: 按内容自适应宽度(最多 78% 屏宽),短消息不再被拉成通栏长条
                            .widthIn(max = userMaxWidthDp)
                            .then(if (bareGallery) Modifier else Modifier.padding(userPadding)),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        bubble.quote?.let { excerpt ->
                            Ui106MessageQuote(
                                text = excerpt,
                                contentColor = userColors.content,
                                onOpen = bubble.replyToMessageId?.let { id ->
                                    onOpenQuotedMessage?.let { open -> { open(id) } }
                                },
                            )
                        }
                        // 视频附件:缩略图 + 时长 + 播放图标,点击用 ACTION_VIEW 调起系统播放器
                        // 缩略图缺失时降级为深色占位 + 视频图标,保持高度一致避免布局抖动
                        videoAttachment?.let { va ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .clip(MuseShapes.medium)
                                    .clickable { io.zer0.muse.ui.media.openVideoExternally(context, va.uri) },
                            ) {
                                val thumb = va.thumbnail
                                if (!thumb.isNullOrBlank()) {
                                    SmartImage(
                                        model = "data:image/jpeg;base64,$thumb",
                                        contentDescription = stringResource(R.string.chat_user_video_cd),
                                        modifier = Modifier.fillMaxWidth(),
                                        contentScale = ContentScale.Crop,
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(160.dp)
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = MuseIcons.video,
                                            contentDescription = stringResource(R.string.chat_user_video_cd),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconEmpty),
                                        )
                                    }
                                }
                                // 中央播放图标(scrim 半透明背景提升对比度)
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(56.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = MuseIcons.play,
                                        contentDescription = stringResource(R.string.chat_video_play_cd),
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(MuseIconSizes.iconLarge),
                                    )
                                }
                                // 右下角时长标签(黑底白字,与系统相册风格一致)
                                Surface(
                                    color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f),
                                    shape = MuseShapes.tiny,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(MusePaddings.labelVerticalGap),
                                ) {
                                    Text(
                                        text = MessageBubbleFormatters.formatVideoDuration(va.durationMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(
                                            horizontal = MusePaddings.labelVerticalGap,
                                            vertical = MusePaddings.tinyGap,
                                        ),
                                    )
                                }
                            }
                        }
                        if (hasImages) {
                            // v1.60-B: 用户图片也可点击放大进入全屏媒体查看器
                            val userImageUris = bubble.images
                            if (userImageUris.size > 1) {
                                MessageImageGallery(
                                    images = userImageUris,
                                    outgoing = true,
                                    onOpenImage = { mediaPreview = userImageUris to it },
                                    sendingMessageId = msg.id.toString(),
                                    modifier = Modifier.align(Alignment.End),
                                    enabled = !selectionMode,
                                )
                            } else {
                                val arrival = photoSendArrival(msg.id.toString(), 0, 1, fitsFrame = true)
                                SmartImage(
                                    model = userImageUris.first(),
                                    onImageReady = arrival.onImageReady,
                                    contentDescription = stringResource(R.string.chat_user_image_cd),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                        .then(arrival.modifier)
                                        .clip(MuseShapes.medium)
                                        .clickable(enabled = !selectionMode) { mediaPreview = userImageUris to 0 },
                                )
                            }
                            // v1.138: 视觉辅助标签 — 在图片下方显示"辅助视觉"状态
                            // 分析中:显示进度"辅助视觉 · 分析中 x/y"
                            // 已完成:显示"辅助视觉 · 已分析"(成功)或"辅助视觉 · 失败"
                            val showVisionLabel = visionAssistProgress?.isActive == true || visionAssisted
                            if (showVisionLabel) {
                                val (labelText, labelColor, labelIcon) = when {
                                    visionAssistProgress?.isActive == true -> Triple(
                                        stringResource(
                                            R.string.vision_assist_analyzing,
                                            visionAssistProgress.index,
                                            visionAssistProgress.total,
                                        ),
                                        MaterialTheme.colorScheme.tertiary,
                                        MuseIcons.eye,
                                    )
                                    visionAssisted -> Triple(
                                        stringResource(R.string.vision_assist_done),
                                        MaterialTheme.colorScheme.primary,
                                        MuseIcons.check,
                                    )
                                    else -> Triple(
                                        stringResource(R.string.vision_assist_label),
                                        MaterialTheme.colorScheme.onSurfaceVariant,
                                        MuseIcons.eye,
                                    )
                                }
                                Surface(
                                    color = labelColor.copy(alpha = 0.12f),
                                    shape = MuseShapes.tiny,
                                    modifier = Modifier.padding(top = 2.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                                    ) {
                                        if (visionAssistProgress?.isActive == true) {
                                            MuseSpinner(
                                                size = MusePaddings.itemGap,
                                                strokeWidth = 1.5.dp,
                                                color = labelColor,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = labelIcon,
                                                contentDescription = null,
                                                tint = labelColor,
                                                modifier = Modifier.size(MusePaddings.itemGap),
                                            )
                                        }
                                        Text(
                                            text = labelText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = labelColor,
                                        )
                                    }
                                }
                            }
                        }
                        val userText = bubble.body.ifEmpty { if (hasImages || videoAttachment != null || voiceUri != null) "" else " " }
                        // v2.6.13: 附件芯片放在正文上方。正文里那行「已存入工作区」是给模型看的引用，
                        // 对用户来说它只说明有文件、不说明是哪个、多大、能不能打开。
                        if (bubble.attachments.isNotEmpty()) {
                            MessageAttachmentChips(
                                attachments = bubble.attachments,
                                onOpen = { attachmentPreviewId = it.id },
                            )
                        }
                        if (voiceUri != null) {
                            VoiceMessageBubble(
                                voiceUri = voiceUri,
                                durationMs = msg.voiceDurationMs,
                                isFromUser = true,
                                transcript = userText.takeIf { it.isNotBlank() },
                                showTranscriptToggle = userText.isNotBlank(),
                                onOpenMessageMenu = openMessageMenu.takeUnless { selectionMode },
                                transcriptPreferences = chatPrefs,
                                transcriptCanvas = materialChatMessageSurface(userColors.surface.takeUnless { bareGallery }),
                            )
                        } else if (userText.isNotBlank()) {
                            val userStyle = ChatBodyTypography.style(
                                MaterialTheme.typography.bodyMedium,
                                chatPrefs,
                                resolvedSkin?.style?.fontScale ?: 1f,
                            )
                            SelectableMessageBody(enabled = !selectionMode, onOpenMenu = openMessageMenu) {
                                val paint = chatMessageBodyColors(chatPrefs, BubbleRole.USER, userColors.surface)
                                    ?.paint(userContentColor)
                                Text(
                                    text = userText,
                                    style = userStyle.withChatTextBackdrop(paint),
                                    color = paint?.foreground ?: userContentColor,
                                )
                            }
                        }
                    }
                }
                val visibleReactions = remember(assistantReactions, msg.content) {
                    assistantReactions.visibleAssistantReactions(msg.content)
                }
                AssistantReactionBubbleCorner(
                    reactions = visibleReactions,
                    assistantNames = reactionNames,
                    showNames = false,
                    modifier = Modifier.padding(
                        start = MusePaddings.tinyGap,
                        top = MusePaddings.tinyGap,
                        end = MusePaddings.screen,
                        bottom = MusePaddings.tinyGap,
                    ),
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        userBubbles.forEach { bubble ->
                            val bareGallery = bubble.images.size > 1 && bubble.body.isBlank() && bubble.quote == null &&
                                bubble.attachments.isEmpty() && videoAttachment == null && voiceUri == null
                            if (bareGallery) {
                                Box(bubbleClickModifier) { userBubbleBody(bubble, true) }
                            } else {
                                Surface(
                                    color = userColors.surface,
                                    contentColor = if (userColors.customSurface == null) {
                                        androidx.compose.material3.contentColorFor(userColors.surface)
                                    } else {
                                        userContentColor
                                    },
                                    shape = userShape,
                                    border = userBorder,
                                    modifier = bubbleClickModifier,
                                ) { userBubbleBody(bubble, false) }
                            }
                        }
                    }
                }
                // v0.48: USER 消息气泡下方右对齐显示时间戳(受 showTimestamp && chatPrefs.showTimestamp 控制)
                if (showTimestamp && chatPrefs.showTimestamp) {
                    ChatWallpaperLabel(
                        text = formatMessageTime(msg.createdAt, use24Hour = chatPrefs.use24Hour),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 2.dp, end = MusePaddings.tinyGap),
                    )
                }
                // H11：已有回应挂在气泡下方；点它重开面板可换一个或清除（撤销）。
                msg.reaction?.let { reactionKey ->
                    val reactionText = reactionLabelRes(reactionKey)?.let { stringResource(it) } ?: reactionKey
                    Row(
                        modifier = Modifier
                            .padding(top = 2.dp, end = MusePaddings.tinyGap)
                            .clickable(enabled = onSelectReaction != null) { showReactionSheet = true },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                    ) {
                        reactionIcon(reactionKey)?.let { icon ->
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = reactionText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            } else {
                // An empty assistant body may still own a task, attachment or recovery notice.
                val isToolRoundPlaceholder = !isStreaming && !hasTrace && taskCard == null &&
                    msg.videoFileUri.isNullOrBlank() && artifacts.isEmpty() && msg.ragCitations.isEmpty() &&
                    !wasInterrupted && !wasTruncated &&
                    body.isBlank() &&
                    msg.imageUrls.isEmpty() && msg.imageBase64List.isEmpty() &&
                    msg.artifactIds.isEmpty() &&
                    msg.toolCallInfo == null &&
                    voiceUri == null &&
                    !isSynthesizingVoice &&
                    msg.reasoning.isNullOrBlank() &&
                    msg.mood.isNullOrBlank() &&
                    msg.reflection.isNullOrBlank()
                // v1.0.80: 纯工具消息(content 空 + 有工具/任务卡片)不包气泡底。
                // 用户反馈:流式时工具卡片下方露出一圈偏深的气泡底,像先占位的空 UI。
                // 工具卡片(ToolCallCard/TaskCard)自带 surface + 边框,无需再套一层气泡。
                // v2.0: 补上两大类无正文消息 — ①有 toolCalls(无 toolCallInfo/taskCard)的工具轮;
                // ②只有 reasoning 的“思考”消息。它们原先不命中此条件,思考块又自带近隐形的
                // surfaceVariant 底,气泡底只在左侧露出 48px 宽灰条(实测的“灰色残块”);
                // 与工具轮同理,自带背景块的内容不需要再套气泡。
                val isPureToolBubble =
                    (
                        hasTrace && body.isBlank() && msg.imageUrls.isEmpty() && msg.imageBase64List.isEmpty() &&
                            msg.videoFileUri.isNullOrBlank() && voiceUri == null && artifacts.isEmpty()
                        ) ||
                        isBodylessMessageShell(
                            message = msg,
                            body = body,
                            rendersBody = rendersBody,
                            taskCard = taskCard,
                        )
                val colorRole = if (msg.role == MessageRole.ASSISTANT) BubbleRole.ASSISTANT else BubbleRole.SYSTEM
                val assistantColors = rememberBubbleColors(chatPrefs, colorRole, resolvedSkin?.style)
                val isLongFormBubble = !isPureToolBubble && resolvedSkin == null && assistantColors.customSurface == null &&
                    !hasBackgroundImage && isLongFormContent(body)
                if (!isToolRoundPlaceholder) {
                    Column(
                        // 助手消息:内容层;非纯工具消息套浅色卡片底。
                        modifier = Modifier
                            .fillMaxWidth(
                                when {
                                    bubbleless -> 1f
                                    resolvedSkin != null -> resolvedSkin.style.maxWidthFraction
                                    isLongFormBubble || isPureToolBubble || chatPrefs.bubbleFullWidth -> 1f
                                    else -> outerLayout.widthFraction
                                },
                            )
                            // v2.0.1: 左右呼吸边 — 助手卡与思考块等底色块不再顶满屏幕（用户反馈"太满、挤"）。
                            .padding(horizontal = MusePaddings.screen)
                            .then(bubbleClickModifier),
                    ) {
                        val customSurface = assistantColors.customSurface.takeUnless { bubbleless || isPureToolBubble }
                        val assistantBubbleRadius = chatPrefs.bubbleRadius.coerceIn(0, 28).toFloat()
                        val assistantShape = resolvedSkin?.style?.bubbleShape(BubbleRole.ASSISTANT)
                            ?: MuseBubbleStyles.assistantBubbleShape(assistantBubbleRadius)
                        // v2.x: 长文校准 — 结构型/超长回复"不进卡":外壳容器取消(底色/描边/圆角/70% 宽度上限全去),
                        // 内容直接落在呼吸边上全宽排版(长内容阅读节奏)。皮肤模式下以皮肤为准。
                        // v2.x（用户反馈）: 有背景图时不做长文不进卡 —— 否则正文直接压在图片上，
                        // 深色壁纸下对比度丢失（"没气泡就看不见字"）。仅纯色/渐变背景适用。
                        // v2.x（用户反馈）: 正文直接压在背景上时（长文不进卡 = 无气泡底色）
                        // 自动反色 —— 暗背景用浅字、亮背景用深字，避免"深色壁纸下黑字看不见"。
                        // 有气泡底时不生效（底色由主题保证对比度）。
                        val bodyTextColor = when {
                            bubbleless && hasBackgroundImage -> if (backgroundIsDark) DarkInk else Ink
                            (bubbleless || isLongFormBubble) && backgroundIsDark -> Color.White.copy(alpha = 0.92f)
                            !bubbleless && !isPureToolBubble -> assistantColors.content
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        val assistantBorder = if (resolvedSkin == null) {
                            androidx.compose.foundation.BorderStroke(
                                MuseBorderWidth.hairline,
                                assistantColors.customOutline ?: MuseBubbleStyles.assistantBorderColor(),
                            )
                        } else {
                            resolvedSkin.style.bubbleOutline()
                        }
                        val isCompressed = msg.role == MessageRole.SYSTEM && msg.content.startsWith("[COMPRESSED]")
                        val bubbleText =
                            remember(rendersBody, msg.content, msg.imageUrls, msg.imageBase64List, body, isCompressed) {
                                if (!rendersBody) {
                                    BubbleText("", "")
                                } else {
                                    deriveBubbleText(
                                        content = msg.content,
                                        body = body,
                                        imageUrls = msg.imageUrls,
                                        imageBase64List = msg.imageBase64List,
                                        isCompressed = isCompressed,
                                    )
                                }
                            }
                        val bodyContent = bubbleText.bodyContent
                        val hasInlineEffect = remember(bodyContent) { MoodSkinParser.containsInlineEffect(bodyContent) }
                        val splitParts = rememberAssistantReplyParts(
                            enabled = chatPrefs.showAssistantReplyBubbles && rendersBody &&
                                msg.role == MessageRole.ASSISTANT && !wasInterrupted && !wasTruncated &&
                                !isVoiceOnlyPlaceholder && !hasInlineEffect && !isCompressed && !hiddenByRule &&
                                msg.imageUrls.isEmpty() && msg.imageBase64List.isEmpty() && msg.videoFileUri == null &&
                                !msg.content.contains("![") && !msg.content.contains("/stickers/") &&
                                msg.artifactIds.isEmpty() && msg.toolCallInfo == null && msg.toolCalls.isNullOrEmpty() &&
                                msg.callReceipt == null && taskCard == null && voiceUri == null && !isSynthesizingVoice &&
                                highlightText.isNullOrBlank(),
                            text = bodyContent,
                            streaming = showStreamingCursor,
                            messageKey = msg.id.toString(),
                        )
                        val assistantPadding = resolvedSkin?.style?.bubblePadding() ?: if (chatPrefs.bubbleFullWidth) {
                            PaddingValues(
                                horizontal = MusePaddings.contentGap,
                                vertical = MusePaddings.cardInner.calculateTopPadding(),
                            )
                        } else {
                            MusePaddings.cardInner
                        }
                        val storedInlineImages = remember(msg.imageUrls, msg.imageBase64List, context) {
                            if (msg.imageUrls.none(String::isNotBlank)) msg.imageBase64List
                            else localChatImageSupplements(msg.imageBase64List, context.filesDir, context.cacheDir)
                        }
                        val storedImageModels = remember(msg.imageUrls, storedInlineImages) {
                            mergedChatImageModels(storedInlineImages, msg.imageUrls)
                        }
                        val bareGallery = bodyContent.isBlank() && storedImageModels.size > 1 &&
                            voiceUri == null && !isSynthesizingVoice && taskCard == null && msg.artifactIds.isEmpty()
                        val paintedBubbleSurface = assistantColors.surface.takeUnless {
                            bubbleless || isLongFormBubble || isPureToolBubble || bareGallery || splitParts.isNotEmpty()
                        }
                        Column(
                            modifier = if (splitParts.isNotEmpty()) {
                                if (bubbleless || resolvedSkin != null || chatPrefs.bubbleFullWidth) {
                                    Modifier
                                } else {
                                    Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
                                }
                            } else if (bubbleless) {
                                Modifier.fillMaxWidth()
                            } else if (isPureToolBubble || bareGallery) {
                                Modifier
                            } else if (isLongFormBubble) {
                                // v2.x: 长文“不进卡” — 无底色/无描边/无圆角/无宽度上限,全宽直排。
                                //
                                // 用户反馈（长文右缘溢出/边框消失）:
                                // 旧值 horizontal = 0.dp —— 正文真的贴到屏幕边缘，
                                // 在带背景图的会话里看起来就像“没有气泡、文字飞出屏幕”。
                                // 改为保留一个最小的阅读呼吸边（不等于卡片内边距，只是不让字贴着屏边）。
                                Modifier.padding(
                                    PaddingValues(
                                        horizontal = MusePaddings.tightGap,
                                        vertical = MusePaddings.contentGap,
                                    ),
                                )
                            } else {
                                Modifier.clip(assistantShape)
                                    .background(assistantColors.surface, assistantShape)
                                    .then(assistantBorder?.let { Modifier.border(it, assistantShape) } ?: Modifier)
                                    .then(
                                        if (resolvedSkin != null || chatPrefs.bubbleFullWidth) {
                                            // 由外层决定皮肤或通栏的最大宽度。
                                            Modifier
                                        } else {
                                            Modifier.widthIn(max = MuseBubbleStyles.maxBubbleWidth())
                                        },
                                    )
                                    .padding(assistantPadding)
                            },
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            voiceUri?.let { uri ->
                                VoiceMessageBubble(
                                    voiceUri = uri,
                                    durationMs = msg.voiceDurationMs,
                                    isFromUser = false,
                                    transcript = body.takeIf { !isVoiceOnlyPlaceholder && it.isNotBlank() },
                                    showTranscriptToggle = isVoiceOnlyPlaceholder,
                                    onPlaybackCompleted = onVoiceCompleted,
                                    onOpenMessageMenu = openMessageMenu.takeUnless { selectionMode },
                                    transcriptPreferences = chatPrefs.takeIf { colorRole == BubbleRole.ASSISTANT && !isPureToolBubble },
                                    transcriptCanvas = chatMessageSurface(
                                        paintedBubbleSurface,
                                        LocalChatMessageCanvas.current,
                                    ),
                                )
                            }
                            if (voiceUri == null && isSynthesizingVoice) {
                                VoiceSynthesizingBubble(isFromUser = false)
                            }
                            // Phase 5-G / Phase 8.6: 渲染生成的图片(URL 或 base64 data URI)
                            // v1.95: 同时扫描 content 中的表情包绝对路径(filesDir/stickers/...),由 send_sticker 工具产生
                            val displayImageUris = remember(
                                rendersBody,
                                msg.imageUrls,
                                storedInlineImages,
                                msg.content,
                                isLastAssistant,
                                isStreaming,
                            ) {
                                // v1.100: 流式期间跳过表情包路径扫描(正则开销随 content 增长),
                                // 流式结束后(非 isStreaming)才扫描,与 MarkdownText 降级策略对齐
                                if (!rendersBody || (isLastAssistant && isStreaming)) {
                                    storedImageModels
                                } else {
                                    // Markdown 图片：解析器会把 ![alt](url) 从正文里抹掉，
                                    // 不在这里取出来就整行消失。表情包路径同理。去重防止同一图片双渲染。
                                    val markdownImages = extractMarkdownImageUrls(msg.content)
                                    val stickerUris = extractStickerPaths(msg.content).map { "file://$it" }
                                    if (markdownImages.isEmpty() && stickerUris.isEmpty()) storedImageModels
                                    else mergedChatImageModels(storedInlineImages, msg.imageUrls, markdownImages + stickerUris)
                                }
                            }
                            if (displayImageUris.size > 1) {
                                MessageImageGallery(
                                    images = displayImageUris,
                                    outgoing = false,
                                    onOpenImage = { mediaPreview = displayImageUris to it },
                                    enabled = !selectionMode,
                                    onSaveImage = { index ->
                                        scope.launch {
                                            resultOf {
                                                saveImageToGallery(context, displayImageUris[index])
                                            }.onSuccess { path ->
                                                MuseToast.show(localizedResources.getString(R.string.chat_image_saved_toast, path))
                                            }.onError { msg, _ ->
                                                MuseToast.show(localizedResources.getString(R.string.chat_image_save_failed_toast, msg))
                                            }
                                        }
                                    },
                                )
                            } else {
                                // v2.0.1: 作品卡 — 提示词摘要 + 保存 / 分享（本地资源才给分享）
                                val genPromptSummary = remember(msg.toolCalls, msg.toolCallInfo) {
                                    val genArgs = msg.toolCalls?.firstOrNull { it.name == "generate_image" }?.arguments
                                        ?: msg.toolCallInfo?.takeIf { it.toolName == "generate_image" }?.arguments
                                    genArgs
                                        ?.let { args ->
                                            runCatching { org.json.JSONObject(args).optString("prompt") }.getOrNull()
                                        }
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let { if (it.length > 60) it.take(60) + "…" else it }
                                }
                                displayImageUris.forEachIndexed { index, imageUri ->
                                    GeneratedImageCard(
                                        imageUri = imageUri,
                                        onPreview = { mediaPreview = displayImageUris to index },
                                        onSave = {
                                            scope.launch {
                                                resultOf {
                                                    saveImageToGallery(context, imageUri)
                                                }.onSuccess { path ->
                                                    // M-MB2: 改用 MuseToast 替代原生 Toast,保持主题一致
                                                    MuseToast.show(localizedResources.getString(R.string.chat_image_saved_toast, path))
                                                }.onError { msg, t ->
                                                    MuseToast.show(localizedResources.getString(R.string.chat_image_save_failed_toast, msg))
                                                }
                                            }
                                        },
                                        promptSummary = genPromptSummary ?: imageGenPrompt,
                                        onShare = if (imageUri.startsWith("file") || imageUri.startsWith("content")) {
                                            {
                                                runCatching {
                                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                        type = "image/*"
                                                        putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(imageUri))
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    }
                                                    io.zer0.muse.util.ShareIntentHelper.startChooserSafely(
                                                        context = context,
                                                        shareIntent = shareIntent,
                                                        chooserTitle = localizedResources.getString(R.string.common_share),
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                            // 审计修复 (S-02): 视频生成结果卡片(generate_video 写入的 videoFileUri)
                            // 此前只存在于内存 UIMessage 且无渲染,重启/切页后视频永久丢失;
                            // 现在随消息落库(v88 迁移)并在此渲染,点击调起系统播放器。
                            val generatedVideoUri = msg.videoFileUri
                            if (!generatedVideoUri.isNullOrBlank()) {
                                AssistantVideoCard(videoUri = generatedVideoUri)
                            }
                            // v1.112 (C1): 任务清单与工具调用胶囊拆分布局
                            // 展开态:TaskCard 占满宽度垂直堆叠(步骤列表需要空间),ToolCallCard 在下方
                            val toolInfo = msg.toolCallInfo
                            if (taskCard != null && !nativeTaskInsideTrace) taskCardContent(taskCard)
                            if (taskCard == null && toolInfo?.let { it.delegationReceipt != null || it.delegationMembers.isNotEmpty() } == true) {
                                io.zer0.muse.ui.taskcard.DelegationReceiptsCard(
                                    toolInfo.delegationMembers.ifEmpty { listOfNotNull(toolInfo.delegationReceipt) },
                                )
                            } else if (
                                taskCard == null && toolInfo != null && !hasTrace &&
                                standaloneTool
                            ) {
                                // 孤立工具调用(不在任何任务里)——保持单卡展示
                                // v2.6.0: show_card 卡片即使关闭「显示工具调用详情」也渲染(它是内容)。
                                ToolCallCard(
                                    toolName = toolInfo.toolName,
                                    arguments = toolInfo.arguments,
                                    result = toolInfo.result,
                                    isSuccess = toolInfo.isSuccess,
                                    durationMs = toolInfo.durationMs,
                                    budgetBlocked = toolInfo.budgetBlocked,
                                    onCardAction = onCardAction,
                                    // v2.6.7: 用消息 id 做卡片身份 —— 它天然绑定对话位置、
                                    // 跨重启稳定，比 show_card 执行时生成的一次性 c_xxx 更适合引用。
                                    cardId = msg.id.toString(),
                                    modifier = Modifier.widthIn(max = 360.dp),
                                )
                            } else if (taskCard == null || body.isNotBlank()) {
                                // v5: 已压缩标记 — SYSTEM 消息且内容以 [COMPRESSED] 开头时显示
                                if (isCompressed) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                                        modifier = Modifier.padding(bottom = MusePaddings.tinyGap),
                                    ) {
                                        Icon(
                                            imageVector = MuseIcons.gitMerge,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.msg_compressed),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                // 文本内容(Markdown 渲染);图片消息可能 content 也含 markdown 图片语法,双渲染避免空泡
                                // v1.0.54: send_sticker 的 content 只有贴纸绝对路径(用于渲染图片),渲染文本时剔除,
                                //   避免"莫名其妙的路径"显示成文本。
                                // 这一段曾经每次重组都重跑：表情包路径 findAll、两条整段正则替换（贴纸路径、artifact 标记）、
                                // 流式期间每个 chunk 都会触发重组，长消息的清理代价随正文长度增长。
                                // 仅在正文、图片或压缩状态变化时重新清理。
                                val content = bubbleText.content
                                if (rendersBody && !isVoiceOnlyPlaceholder && content.isNotBlank()) {
                                    val quoteContent: @Composable () -> Unit = {
                                        quote?.let { excerpt ->
                                            Ui106MessageQuote(
                                                text = excerpt,
                                                contentColor = bodyTextColor,
                                                onOpen = msg.replyToMessageId?.let { id ->
                                                    onOpenQuotedMessage?.let { open -> { open(id) } }
                                                },
                                            )
                                        }
                                    }
                                    // v2.0: 正文排版 — 字号缩放与字间距走用户偏好(默认值下与旧版一致)
                                    val bodyStyle = ChatBodyTypography.style(
                                        MaterialTheme.typography.bodyMedium,
                                        chatPrefs,
                                        resolvedSkin?.style?.fontScale ?: 1f,
                                    )
                                    val bodyWithoutInlineEffect = remember(bodyContent, hasInlineEffect) {
                                        if (hasInlineEffect) bodyContent else MoodSkinParser.stripInlineEffects(bodyContent)
                                    }
                                    // v1.79 (H-B3): 防御性处理 citationUrls,MarkdownText 内部应保证 [N] 不越界
                                    val safeCitationUrls = msg.citationUrls
                                    val nativeLinkSource = if (msg.role == io.zer0.ai.core.MessageRole.ASSISTANT) {
                                        NativeChatLinkSource(msg.id.toString(), taskCardSessionId = nativeTaskSessionId)
                                    } else {
                                        null
                                    }
                                    if (splitParts.isNotEmpty()) {
                                        CompositionLocalProvider(LocalNativeChatLinkSource provides nativeLinkSource) {
                                            AssistantReplyBubbles(
                                                parts = splitParts,
                                                streaming = showStreamingCursor,
                                                cardId = msg.id.toString(),
                                                onHtmlPreview = onHtmlPreview,
                                                onCardAction = onCardAction,
                                                reveal = assistantReplyReveal,
                                                bubbleless = bubbleless,
                                                fullWidth = chatPrefs.bubbleFullWidth,
                                                shape = assistantShape,
                                                surface = assistantColors.surface,
                                                color = if (bubbleless) bodyTextColor else assistantColors.content,
                                                chatPreferences = chatPrefs,
                                                role = BubbleRole.ASSISTANT,
                                                backgroundIsDark = backgroundIsDark,
                                                customSurface = customSurface,
                                                border = assistantBorder,
                                                padding = assistantPadding,
                                                style = bodyStyle,
                                                citationUrls = safeCitationUrls,
                                                selectionEnabled = !selectionMode,
                                                onOpenMenu = openMessageMenu,
                                                leading = quoteContent,
                                                onSaveMarkdownTable = onSaveMarkdownTable,
                                            )
                                        }
                                    } else {
                                        quoteContent()
                                        if (quote != null) Spacer(Modifier.height(6.dp))
                                        androidx.compose.runtime.key(msg.id) {
                                            SelectableMessageBody(enabled = !selectionMode, onOpenMenu = openMessageMenu) {
                                                val messageColors = chatMessageBodyColors(
                                                    preferences = chatPrefs,
                                                    role = if (isPureToolBubble) BubbleRole.TOOL else colorRole,
                                                    bubbleSurface = paintedBubbleSurface,
                                                    materialSurface = false,
                                                    backgroundIsDark = backgroundIsDark,
                                                )
                                                if (!highlightText.isNullOrBlank() && bodyContent.contains(highlightText, ignoreCase = true)) {
                                                    val paint = messageColors?.paint(bodyTextColor)
                                                    androidx.compose.material3.Text(
                                                        text = buildHighlightedText(bodyContent, highlightText),
                                                        style = bodyStyle.withChatTextBackdrop(paint),
                                                        color = paint?.foreground ?: bodyTextColor,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                } else if (hasInlineEffect) {
                                                    val paint = messageColors?.paint(bodyTextColor)
                                                    Text(
                                                        text = buildMoodSkinAnnotated(bodyContent) { span ->
                                                            if (messageColors == null || paint == null || span.color == Color.Unspecified) {
                                                                span
                                                            } else {
                                                                span.copy(color = messageColors.readableForeground(span.color, paint))
                                                            }
                                                        },
                                                        style = bodyStyle.withChatTextBackdrop(paint),
                                                        color = paint?.foreground ?: bodyTextColor,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                } else {
                                                    // v2.x: 表情包标记 [[sticker:分类]] → 纯图片卡片;无标记时零开销直通原 MarkdownText
                                                    // ```card 块已在 MarkdownText 内按块级内联渲染，不再吞掉前后正文。
                                                    CompositionLocalProvider(
                                                        LocalNativeChatLinkSource provides nativeLinkSource,
                                                        LocalBubbleSurfaceColor provides customSurface,
                                                        io.zer0.muse.ui.markdown.LocalMarkdownTableExport provides onSaveMarkdownTable,
                                                    ) {
                                                        StickerAwareMarkdownBody(
                                                            text = bodyWithoutInlineEffect,
                                                            stickerSeed = msg.id.hashCode().toLong(),
                                                            style = bodyStyle,
                                                            color = bodyTextColor,
                                                            messageColors = messageColors,
                                                            modifier = Modifier.fillMaxWidth(),
                                                            citationUrls = safeCitationUrls,
                                                            isStreaming = isLastAssistant && isStreaming,
                                                            disableLinks = selectionMode,
                                                            onHtmlPreview = onHtmlPreview,
                                                            onCardAction = onCardAction,
                                                            // v2.6.13: 卡片身份必须直通 —— 正文里的 ```html / ```svg
                                                            // 卡片靠它读自己的绑定数据、回传时带来源。
                                                            cardId = msg.id.toString(),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                // 功能3: 链接预览卡片(仅非流式时,避免流式增量导致重抓)
                                if (rendersBody && !isStreaming) {
                                    val linkPreviews = rememberLinkPreviews(bodyContent)
                                    if (linkPreviews.isNotEmpty()) {
                                        linkPreviews.forEach { preview ->
                                            LinkPreviewCard(preview = preview)
                                        }
                                    }
                                }
                                // 阶段 4: 流式光标(末尾 AI 流式时,在文本下方左对齐显示闪烁竖线)
                                if (showStreamingCursor) {
                                    StreamingCursor(
                                        color = if (customSurface == null) MaterialTheme.colorScheme.primary else bodyTextColor,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                // 功能2: TTS 语音消息播放器(仅非流式 AI 消息,且当 isSpeaking 时显示)
                                if (!isUser && !isStreaming && isSpeaking) {
                                    TtsAudioPlayer(
                                        utteranceId = msg.id.toString(),
                                        modifier = Modifier.padding(top = MusePaddings.contentGap),
                                    )
                                }
                                // v2.3: debug 模式性能摘要(可选)
                                if (!isStreaming && debugInfo != null) {
                                    Text(
                                        text = if (chatPrefs.showModelName) {
                                            debugInfo.format(stringResource(R.string.chat_debug_model_label))
                                        } else {
                                            debugInfo.metrics
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                // 仅展示独立产物（<artifact> 抽取物等）；自动同步进库的 rich_card 已在上方正文渲染，
                                // 长文交付物（doc_ 前缀）同理，不再双渲染
                                val displayArtifacts = remember(artifacts) {
                                    artifacts.filterNot {
                                        it.type.equals("rich_card", ignoreCase = true) ||
                                            it.id.startsWith(io.zer0.muse.ui.artifact.LongFormArtifacts.ID_PREFIX)
                                    }
                                }
                                if (displayArtifacts.isNotEmpty()) {
                                    ArtifactCardList(
                                        artifacts = displayArtifacts,
                                        onArtifactClick = onArtifactClick,
                                        modifier = Modifier.padding(top = MusePaddings.contentGap),
                                    )
                                }
                                if (!isUser && !isStreaming && msg.ragCitations.isNotEmpty()) {
                                    val citations = remember(msg.id, msg.content, msg.ragCitations) {
                                        replyKnowledgeCitations(msg.ragCitations, msg.content, msg.id.toString())
                                    }
                                    if (citations.isNotEmpty()) {
                                        RagCitationChips(
                                            citations = citations,
                                            answer = msg.content,
                                            modifier = Modifier.padding(top = MusePaddings.contentGap),
                                            onOpen = onOpenCitation,
                                            onExpandChanged = onCitationExpandChanged,
                                        )
                                    }
                                }
                            }
                            // v1.55: Agent 工作流计划卡随消息一起滚动,而不是固定在消息列表底部
                            if (
                                agentPlan != null &&
                                taskCard == null &&
                                msg.toolCallInfo == null &&
                                msg.toolCalls.isNullOrEmpty()
                            ) {
                                PlanCard(plan = agentPlan)
                            }
                        } // closes AI bubble Surface Column
                    }
                } // closes AI bubble Surface
            }

            if (!isUser && rendersBody && restartRecoveryNote != null) {
                Text(
                    text = stringResource(restartRecoveryNote),
                    modifier = Modifier.padding(top = MuseSpacing.xs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            MessageBubbleTranslations(
                translations = translations,
                isTranslating = isTranslating,
                isTranslationExpanded = isTranslationExpanded,
                sourceContent = translationSourceContent,
                onToggleTranslationExpanded = onToggleTranslationExpanded,
            )

            val continueReply = onContinue?.takeIf { isLastAssistant && !selectionMode }
            val continuation = continueReply?.let { replyContinuationAction(isStreaming, msg) }
            val regenerateReply = onRegenerate?.takeIf {
                !isStreaming && !selectionMode && MessageMarkers.restartInterruption(msg.reasoningReceiptJson) == null &&
                    (if (isUser) isLastUserMessage && msg.content.isNotBlank() else isLastAssistant && !isMissingReply)
            }
            val copyBody = remember(msg.content, msg.quotedContent, msg.role, msg.toolCallInfo) { messageCopyText(msg) }
            fun copyText(text: String) {
                actionSurface = MessageActionSurface.Hidden
                MuseHaptics.light(hapticFeedback)
                onCopyMessage(text)
            }
            val shareableBody = remember(msg.content, isUser, isStreaming) {
                if (isStreaming) "" else chatShareBody(msg.content, isUser)
            }
            val latestShareableBody by rememberUpdatedState(shareableBody)
            val shareSingleMessage = rememberSingleMessageShare(msg.id.toString(), shareableBody)
            val forwardMessage = onForward?.takeIf { canForwardChatMessage(msg, shareableBody) }
            val messageShareLabel = stringResource(R.string.chat_share_message_text)
            val canSaveChecklist = msg.role == MessageRole.ASSISTANT && onSaveChecklist != null && shareableBody.isNotBlank()
            val editMessage = onEdit?.takeIf {
                !isStreaming && (isUser || canEditAssistantReply(msg))
            }
            val hasReplyChecklist = remember(artifacts, msg.id) {
                artifacts.any { it.type == CHECKLIST_ARTIFACT_TYPE && it.id == replyChecklistId(msg.id.toString()) }
            }
            val checklistLabel = stringResource(
                if (hasReplyChecklist) R.string.artifact_checklist_open else R.string.artifact_checklist_save_reply,
            )
            fun openReplyChecklist() {
                actionSurface = MessageActionSurface.Hidden
                MuseHaptics.light(hapticFeedback)
                onSaveChecklist?.invoke()
            }
            val rowActions = chatPrefs.quickActionsForMessage(
                role = msg.role,
                hasText = msg.content.isNotEmpty(),
                hasReasoning = false,
                canRegenerate = regenerateReply != null,
                canSelect = onEnterMultiSelect != null,
                canSaveChecklist = canSaveChecklist,
            ).mapNotNull { action ->
                when (action) {
                    QuickAction.COPY -> action.takeIf { copyBody.isNotBlank() }
                    QuickAction.SHARE -> action.takeIf { shareableBody.isNotBlank() }
                    QuickAction.FORWARD -> action.takeIf { forwardMessage != null }
                    QuickAction.EDIT -> action.takeIf { editMessage != null }
                    else -> action
                }
            }.distinct()
            val hasCardPayload =
                taskCard != null || msg.toolCallInfo != null ||
                    !msg.toolCalls.isNullOrEmpty() || agentPlan != null
            val isCardOnlyMessage = body.isBlank() && hasCardPayload
            val showQuickActionRow = !isStreaming && !isTranslating && !isCardOnlyMessage
            fun shareMessage() {
                MuseHaptics.light(hapticFeedback)
                shareSingleMessage()
            }
            val showMoreAction = chatPrefs.showMessageQuickActions && (!isUser || chatPrefs.hasCustomQuickActions)
            if (showQuickActionRow && (rowActions.isNotEmpty() || continuation != null)) {
                FlowRow(
                    modifier = Modifier.padding(top = MuseSpacing.xxs),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    rowActions.forEach { action ->
                        QuickActionButton(
                            action = action,
                            msg = msg,
                            isSpeaking = isSpeaking,
                            favorite = msg.favorite,
                            onCopyBody = { copyText(copyBody) },
                            onRegenerate = {
                                MuseHaptics.light(hapticFeedback)
                                regenerateReply?.invoke()
                            },
                            onDelete = { showDeleteConfirm = true },
                            onQuote = onQuote,
                            onAnnotate = { showAnnotateDialog = true },
                            onDelegate = onDelegate,
                            onFork = onFork,
                            onMultiSelect = { onEnterMultiSelect?.invoke() },
                            onInfo = { showInfoSheet = true },
                            onToggleFavorite = {
                                MuseHaptics.light(hapticFeedback)
                                onToggleFavorite()
                            },
                            onToggleTts = onToggleTts,
                            onEdit = {
                                MuseHaptics.light(hapticFeedback)
                                editMessage?.invoke()
                            },
                            onForward = { forwardMessage?.invoke() },
                            onTranslate = {
                                MuseHaptics.light(hapticFeedback)
                                actionSurface = MessageActionSurface.TranslationLanguages
                            },
                            onShare = ::shareMessage,
                            checklistLabel = checklistLabel,
                            onChecklist = ::openReplyChecklist,
                        )
                    }
                    // 恢复是回复本身的状态操作，始终可用，不受快捷按钮配置影响。
                    if (continueReply != null && continuation != null) {
                        val label = when (continuation) {
                            ReplyContinuationAction.COMPLETE_BODY -> R.string.chat_reply_missing_retry
                            ReplyContinuationAction.KEEP_WRITING -> R.string.chat_tool_resume_action
                            ReplyContinuationAction.REWRITE_BODY -> R.string.ux89_reply_rewrite_body
                        }
                        ChatWallpaperTextAction(text = stringResource(label)) {
                            MuseHaptics.light(hapticFeedback)
                            continueReply()
                        }
                    }
                    if (showMoreAction) {
                        MuseTactileButton(
                            icon = MuseIcons.moreVertical,
                            onClick = {
                                MuseHaptics.light(hapticFeedback)
                                actionSurface = MessageActionSurface.Extended
                            },
                            contentDescription = stringResource(R.string.action_more),
                            tint = chatWallpaperActionColor(),
                            size = MuseIconSizes.touchTarget,
                            iconSize = MuseIconSizes.iconSmall,
                        )
                    }
                }
            }
            if (msg.role == MessageRole.ASSISTANT && showQuickActionRow) {
                val reasoningMetadata = io.zer0.muse.ui.common.chat.replyReasoningMetadata(
                    chatReasoningReceipt(msg.reasoningReceiptJson),
                    chatPrefs.showModelName,
                    modelName,
                    showReceipt = chatPrefs.showReasoningReceipt,
                )
                if (!isUser && reasoningMetadata != null) {
                    ChatWallpaperLabel(
                        text = reasoningMetadata,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.End,
                        // 自定义端点常见带分组前缀的长模型名，贴屏右缘会被裁；
                        // 两侧留边距并超长省略，保证标签完整可读。
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xxs),
                    )
                }
                // P1 UI: Token 统计独立一行(快捷按钮下方,不再挤占按钮行)
                if (!isUser && tokenStats != null) {
                    tokenStats()
                }
            }

            // v1.0.92: 消息批注对话框(写入/查看/删除)
            if (showAnnotateDialog) {
                io.zer0.muse.annotation.AnnotationStore.attach(context)
                var annotateInput by remember { mutableStateOf("") }
                io.zer0.muse.ui.common.feedback.MuseDialog(
                    onDismissRequest = { showAnnotateDialog = false },
                    title = stringResource(R.string.message_annotate_title),
                    content = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            val existing = io.zer0.muse.annotation.AnnotationStore.ofMessage(msg.id.toString())
                            existing.forEach { an ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = an.text,
                                        style = MaterialTheme.typography.bodySmall,
                                        // LAYOUT-01: 批注正文已取宽，补 2 行上限：
                                        // 长批注不再把对话框行撑成竖排，同时保留可读内容
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    // LAYOUT-01: 行尾动作标签只限行、不取宽（批注正文已是 weight(1f)）
                                    Text(
                                        text = stringResource(R.string.common_delete),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .clickable { io.zer0.muse.annotation.AnnotationStore.remove(an.id) }
                                            .padding(horizontal = 4.dp),
                                    )
                                }
                            }
                            io.zer0.muse.ui.common.form.MuseTextField(
                                value = annotateInput,
                                onValueChange = { annotateInput = it },
                                label = { Text(stringResource(R.string.message_annotate_hint)) },
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    },
                    confirmText = stringResource(R.string.common_save),
                    onConfirm = {
                        io.zer0.muse.annotation.AnnotationStore.add(msg.id.toString(), "", annotateInput)
                        showAnnotateDialog = false
                    },
                    dismissText = stringResource(R.string.common_cancel),
                    onDismiss = { showAnnotateDialog = false },
                )
            }

            if (showActionMenu) {
                val menuRows = buildList<ChatMoreRow.Action> {
                    fun messageAction(
                        icon: androidx.compose.ui.graphics.vector.ImageVector,
                        text: String,
                        contentDescription: String,
                        tint: Color? = null,
                        destructive: Boolean = false,
                        onClick: () -> Unit,
                    ) {
                        add(
                            ChatMoreRow.Action(
                                key = text,
                                icon = icon,
                                label = text,
                                description = contentDescription,
                                iconTint = tint,
                                destructive = destructive,
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    onClick()
                                },
                            ),
                        )
                    }
                    if (showLanguageSubmenu) {
                        // 翻译语言子菜单(从主菜单"翻译"项触发)
                        messageAction(
                            icon = MuseIcons.arrowLeft,
                            text = stringResource(R.string.action_back),
                            contentDescription = stringResource(R.string.action_back),
                            // 返回是"回到主扩展菜单",不是关掉整个菜单 —— 关闭会让用户
                            // 只能重新长按两轮才能找回刚才的位置。
                            onClick = { actionSurface = MessageActionSurface.Extended },
                        )
                        TranslationLanguages.forEach { lang ->
                            messageAction(
                                icon = MuseIcons.languages,
                                text = lang,
                                contentDescription = stringResource(R.string.chat_translate_to_cd, lang),
                                onClick = {
                                    onTranslate(lang)
                                },
                            )
                        }
                    } else {
                        // M-UI2: 助手消息长按菜单严格精简为 引用/委托/分支,
                        // 用户消息保留原有完整菜单(编辑/翻译/收藏/复制/分享/删除等)。
                        if (onSelectReaction != null) {
                            // H11：长按发一个反应；预设面板里的清除就是撤销。
                            messageAction(
                                icon = MuseIcons.moodSmile,
                                text = stringResource(R.string.chat_reaction_title),
                                contentDescription = stringResource(R.string.chat_reaction_title),
                                onClick = { showReactionSheet = true },
                            )
                        }
                        messageAction(
                            icon = MuseIcons.reply,
                            text = stringResource(R.string.message_action_quote),
                            contentDescription = stringResource(R.string.message_action_quote),
                            onClick = {
                                actionSurface = MessageActionSurface.Hidden
                                onQuote()
                            },
                        )
                        val replySourceId = msg.replyToMessageId
                        val showReplySource = onPreviewQuotedMessage ?: onOpenQuotedMessage
                        if (replySourceId != null && showReplySource != null) {
                            val label = stringResource(R.string.quote_open_source)
                            messageAction(
                                icon = MuseIcons.chevronRight,
                                text = label,
                                contentDescription = label,
                                onClick = { showReplySource(replySourceId) },
                            )
                        }
                        if (onCompareReplyVersions != null) {
                            val label = stringResource(R.string.ui107_chat_compare_versions)
                            messageAction(
                                icon = MuseIcons.stack,
                                text = label,
                                contentDescription = label,
                                onClick = onCompareReplyVersions,
                            )
                        }
                        // v1.0.92: 批注 — 对这条消息写/看本地批注(带已有批注数)
                        if (!isStreaming && nativeTaskSessionId != null && toolPkgMessageIndex != null &&
                            (isUser || msg.role == MessageRole.ASSISTANT) && shareableBody.isNotBlank()
                        ) {
                            io.zer0.muse.ui.plugin.ToolPkgPanels.messagePlugins().forEach { plugin ->
                                messageAction(
                                    icon = MuseIcons.puzzle,
                                    text = plugin.name,
                                    contentDescription = plugin.name,
                                    onClick = {
                                        io.zer0.muse.ui.plugin.ToolPkgPanels.showMessage(
                                            plugin,
                                            nativeTaskSessionId,
                                            msg.id.toString(),
                                            if (isUser) "user" else "ai",
                                            latestShareableBody,
                                            toolPkgMessageIndex,
                                        )
                                    },
                                )
                            }
                        }
                        val annotCount = io.zer0.muse.annotation.AnnotationStore
                            .ofMessage(msg.id.toString()).size
                        messageAction(
                            icon = MuseIcons.edit,
                            text = if (annotCount > 0) {
                                stringResource(R.string.message_action_annotate) + " ($annotCount)"
                            } else {
                                stringResource(R.string.message_action_annotate)
                            },
                            contentDescription = stringResource(R.string.message_action_annotate),
                            onClick = {
                                actionSurface = MessageActionSurface.Hidden
                                showAnnotateDialog = true
                            },
                        )
                        messageAction(
                            // 委托统一用 robot(与加号菜单、进程列表同一口径),users 留给真正的群组/成员。
                            icon = MuseIcons.robot,
                            text = stringResource(R.string.chat_delegate_action),
                            contentDescription = stringResource(R.string.chat_delegate_action),
                            onClick = {
                                actionSurface = MessageActionSurface.Hidden
                                onDelegate()
                            },
                        )
                        messageAction(
                            icon = MuseIcons.gitMerge,
                            text = stringResource(R.string.chat_fork_action),
                            contentDescription = stringResource(R.string.chat_fork_action),
                            onClick = {
                                actionSurface = MessageActionSurface.Hidden
                                onFork()
                            },
                        )
                        if (onEnterMultiSelect != null) {
                            val selectMessagesLabel = stringResource(R.string.chat_select_messages)
                            messageAction(MuseIcons.square, selectMessagesLabel, selectMessagesLabel, onClick = onEnterMultiSelect)
                        }
                        // A5: 消息信息弹层(模型/耗时/Token 用量)
                        messageAction(
                            icon = MuseIcons.info,
                            text = stringResource(R.string.msg_info_title),
                            contentDescription = stringResource(R.string.msg_info_title),
                            onClick = {
                                actionSurface = MessageActionSurface.Hidden
                                showInfoSheet = true
                            },
                        )
                        if (copyBody.isNotBlank()) {
                            val selectLabel = stringResource(R.string.action_select_text)
                            messageAction(MuseIcons.square, selectLabel, selectLabel) {
                                if (pageSelection == null) textSelection = copyBody
                                else pageSelection.open(msg.id.toString(), msg.variantGroupId?.toString().orEmpty(), copyBody, rendersBody)
                            }
                        }
                        if (onFollowupSelection != null && body.isNotBlank()) {
                            // H32：进入原文选择对话框，选一句后单独聊；没选内容不会发起。
                            val followupLabel = stringResource(R.string.audit05_followup_selection)
                            messageAction(MuseIcons.chat, followupLabel, followupLabel) {
                                showFollowupSelection = true
                            }
                        }
                        if (copyBody.isNotBlank()) {
                            messageAction(
                                icon = MuseIcons.copy,
                                text = stringResource(R.string.common_copy),
                                contentDescription = stringResource(R.string.common_copy),
                                onClick = { copyText(copyBody) },
                            )
                        }
                        if (msg.content.isNotBlank()) {
                            messageAction(
                                icon = MuseIcons.languages,
                                text = stringResource(R.string.common_translate),
                                contentDescription = stringResource(R.string.common_translate),
                                onClick = { actionSurface = MessageActionSurface.TranslationLanguages },
                            )
                            if (shareableBody.isNotBlank()) {
                                messageAction(
                                    icon = MuseIcons.share,
                                    text = messageShareLabel,
                                    contentDescription = messageShareLabel,
                                    onClick = {
                                        actionSurface = MessageActionSurface.Hidden
                                        shareMessage()
                                    },
                                )
                            }
                            if (forwardMessage != null) {
                                messageAction(
                                    icon = MuseIcons.swapHorizontal,
                                    text = stringResource(R.string.chat_forward_action),
                                    contentDescription = stringResource(R.string.chat_forward_action),
                                    onClick = {
                                        actionSurface = MessageActionSurface.Hidden
                                        forwardMessage()
                                    },
                                )
                            }
                        }
                        if (onShareConversation != null) {
                            val label = stringResource(R.string.chat_share_whole_conversation)
                            messageAction(
                                icon = MuseIcons.share,
                                text = label,
                                contentDescription = label,
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    onShareConversation()
                                },
                            )
                        }
                        if (msg.content.isNotBlank() || msg.reasoning?.isNotBlank() == true) {
                            messageAction(
                                // §11-8: 图标只有一枚实心 star（MuseIcons 里没有 starOutline，
                                // 本项目不为这个状态新增图标），选中/未选中靠 tint 区分：
                                // 已收藏 = 主题强调色，未收藏 = 中性色。
                                icon = MuseIcons.star,
                                tint = favoriteStarTint(msg.favorite),
                                text = if (msg.favorite) {
                                    stringResource(
                                        R.string.chat_favorite_remove,
                                    )
                                } else {
                                    stringResource(R.string.chat_favorite_add)
                                },
                                contentDescription = if (msg.favorite) {
                                    stringResource(
                                        R.string.chat_favorite_remove,
                                    )
                                } else {
                                    stringResource(R.string.chat_favorite_add)
                                },
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    MuseHaptics.light(hapticFeedback)
                                    onToggleFavorite()
                                },
                            )
                        }
                        onHandOffToAssistant?.takeIf { msg.content.isNotBlank() }?.let { handoff ->
                            val handoffLabel = stringResource(R.string.hana_handoff_plan_action)
                            messageAction(
                                icon = MuseIcons.arrowRight,
                                text = handoffLabel,
                                contentDescription = handoffLabel,
                                onClick = handoff,
                            )
                        }
                        onRequestMessageReview?.takeIf {
                            !isUser && msg.content.isNotBlank() && msg.toolCallInfo == null
                        }?.let { requestReview ->
                            val reviewLabel = stringResource(R.string.message_review_action)
                            messageAction(
                                icon = MuseIcons.shield,
                                text = reviewLabel,
                                contentDescription = reviewLabel,
                                onClick = requestReview,
                            )
                        }
                        if (!isUser && msg.content.isNotBlank()) {
                            val ttsLabel = when {
                                isSpeaking -> stringResource(R.string.chat_tts_stop)
                                voiceUri == null -> stringResource(R.string.chat_voice_convert_action)
                                else -> stringResource(R.string.chat_tts_play)
                            }
                            messageAction(
                                icon = MuseIcons.play,
                                text = ttsLabel,
                                contentDescription = ttsLabel,
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    onToggleTts()
                                },
                            )
                        }
                        if (editMessage != null) {
                            messageAction(
                                icon = MuseIcons.edit,
                                text = stringResource(R.string.common_edit),
                                contentDescription = stringResource(R.string.common_edit),
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    editMessage()
                                },
                            )
                        }
                        if (regenerateReply != null) {
                            val label = stringResource(if (isUser) R.string.common_retry else R.string.chat_regenerate_cd)
                            messageAction(
                                icon = MuseIcons.refresh,
                                text = label,
                                contentDescription = label,
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    regenerateReply()
                                },
                            )
                        }
                        if (canSaveChecklist) {
                            messageAction(
                                icon = MuseIcons.check,
                                text = checklistLabel,
                                contentDescription = checklistLabel,
                                onClick = ::openReplyChecklist,
                            )
                        }
                        if (!isUser && (msg.content.isNotBlank() || !msg.reasoning.isNullOrBlank())) {
                            onSavePresentation?.let { savePresentation ->
                                val hasPresentation = artifacts.any {
                                    it.type == PRESENTATION_ARTIFACT_TYPE && it.id == replyPresentationId(msg.id.toString())
                                }
                                val label = stringResource(
                                    if (hasPresentation) R.string.deck_open_existing else R.string.deck_create_from_reply,
                                )
                                messageAction(
                                    icon = MuseIcons.fileText,
                                    text = label,
                                    contentDescription = label,
                                    onClick = {
                                        actionSurface = MessageActionSurface.Hidden
                                        savePresentation()
                                    },
                                )
                            }
                        }
                        if (!showQuickActionRow || QuickAction.DELETE !in rowActions) {
                            val label = stringResource(R.string.chat_delete_message)
                            messageAction(
                                icon = MuseIcons.trash,
                                destructive = true,
                                text = label,
                                contentDescription = label,
                                onClick = {
                                    actionSurface = MessageActionSurface.Hidden
                                    showDeleteConfirm = true
                                },
                            )
                        }
                    }
                }
                Ui106MessageActionsMenu(
                    rows = menuRows,
                    showLanguages = showLanguageSubmenu,
                    onDismiss = {
                        actionSurface = if (showLanguageSubmenu) MessageActionSurface.Extended else MessageActionSurface.Hidden
                    },
                )
            }
            if (showFollowupSelection) {
                FollowupSelectionDialog(
                    text = body,
                    onDismiss = { showFollowupSelection = false },
                    onConfirm = { start, end ->
                        showFollowupSelection = false
                        onFollowupSelection?.invoke(start, end, body)
                    },
                )
            }
            if (showReactionSheet) {
                MuseReactionSheet(
                    current = msg.reaction,
                    onSelect = { key ->
                        showReactionSheet = false
                        onSelectReaction?.invoke(key)
                    },
                    onDismiss = { showReactionSheet = false },
                )
            }


            // v1.79 (H-B2): 空列表检查移到 LaunchedEffect,避免 composition 期间写状态
            // L-MB2: mediaPreview 为 null 时跳过,避免多余触发
            LaunchedEffect(mediaPreview) {
                if (mediaPreview != null && mediaPreview?.first.isNullOrEmpty()) {
                    mediaPreview = null
                }
            }
            msg.attachments.firstOrNull { it.id == attachmentPreviewId }?.let { attachment ->
                WorkspaceAttachmentPreview(attachment, onDismiss = { attachmentPreviewId = null }, sessionId = nativeTaskSessionId)
            }
            // v1.0.15: 全屏媒体查看器抽取为共享组件(原 v1.60-B 内联实现),供群聊复用
            mediaPreview?.let { (images, initialIndex) ->
                FullScreenMediaViewer(
                    images = images,
                    initialIndex = initialIndex,
                    onDismiss = { mediaPreview = null },
                    onSaveImage = { _, imageUri ->
                        scope.launch {
                            resultOf { saveImageToGallery(context, imageUri) }
                                .onSuccess { path ->
                                    MuseToast.show(
                                        localizedResources.getString(R.string.chat_image_saved_toast, path),
                                    )
                                }
                                .onError { msg, _ ->
                                    MuseToast.show(
                                        localizedResources.getString(R.string.chat_image_save_failed_toast, msg),
                                    )
                                }
                        }
                    },
                )
            }
            // 全屏「选择文本」面板：点菜单里的「选择文本」直接打开，
            // 一屏纯文本、长按即出系统上下文菜单（复制/全选/搜索）。
            textSelection?.let { selectedText ->
                TextSelectionPanel(
                    text = selectedText,
                    onDismiss = { textSelection = null },
                )
            }
            if (showDeleteConfirm) {
                var deleteWithFollowing by remember { mutableStateOf(false) }
                val onlyThis = if (isUser) R.string.chat_delete_scope_only else R.string.chat_delete_scope_only_reply
                MuseDialog(
                    onDismissRequest = { showDeleteConfirm = false },
                    title = stringResource(R.string.chat_delete_message),
                    content = {
                        Column(Modifier.selectableGroup()) {
                            Text(stringResource(R.string.chat_delete_message_confirm))
                            Spacer(Modifier.height(MuseSpacing.sm))
                            for ((includeFollowing, label) in listOf(
                                false to onlyThis,
                                true to R.string.chat_delete_scope_with_following,
                            )) {
                                val selected = includeFollowing == deleteWithFollowing
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .selectable(selected, role = Role.RadioButton) { deleteWithFollowing = includeFollowing }
                                        .padding(vertical = MuseSpacing.sm),
                                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MuseRadioIndicator(selected)
                                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    },
                    confirmText = stringResource(R.string.common_delete),
                    onConfirm = {
                        showDeleteConfirm = false
                        if (deleteWithFollowing) onDeleteWithFollowing() else onDeleteMessage()
                    },
                    destructive = true,
                )
            }
            // A5: 消息信息弹层(模型/时间/耗时/Token 用量)
            if (showInfoSheet) {
                MessageInfoSheet(
                    msg = msg,
                    onDismiss = { showInfoSheet = false },
                )
            }
            // P2-13: 桌面端右键上下文菜单(仅物理键盘 + Expanded 窗口下弹出)
            // 项:复制 / 重新生成(仅末尾 AI 消息)/ 删除 / 分享
            // 与移动端长按菜单(showActionMenu)功能对齐,但采用桌面右键菜单交互范式
            if (showDesktopContextMenu) {
                // 在 @Composable 上下文预提取本地化字符串,remember 块内不能调用 stringResource
                val copyLabel = stringResource(R.string.common_copy)
                val regenerateLabel = stringResource(R.string.chat_regenerate_cd)
                val canShare = shareableBody.isNotBlank()
                val conversationShareLabel = stringResource(R.string.chat_share_whole_conversation)
                val deleteLabel = stringResource(R.string.common_delete)
                // A5: 消息信息弹层入口(桌面右键菜单)
                val infoLabel = stringResource(R.string.msg_info_title)
                val contextMenuItems = remember(
                    msg.id,
                    isUser,
                    isLastAssistant,
                    copyLabel,
                    copyBody,
                    onCopyMessage,
                    regenerateLabel,
                    regenerateReply,
                    canShare,
                    messageShareLabel,
                    onShareConversation,
                    conversationShareLabel,
                    deleteLabel,
                    infoLabel,
                ) {
                    buildList {
                        if (copyBody.isNotBlank()) {
                            add(
                                ContextMenuItem(
                                    label = copyLabel,
                                    icon = MuseIcons.copy,
                                    onClick = { copyText(copyBody) },
                                ),
                            )
                        }
                        // 仅末尾 AI 消息提供"重新生成"
                        if (!isUser && msg.content.isNotEmpty() && regenerateReply != null) {
                            add(
                                ContextMenuItem(
                                    label = regenerateLabel,
                                    icon = MuseIcons.refresh,
                                    onClick = {
                                        MuseHaptics.light(hapticFeedback)
                                        regenerateReply()
                                    },
                                ),
                            )
                        }
                        if (canShare) {
                            add(ContextMenuItem(label = messageShareLabel, icon = MuseIcons.share, onClick = ::shareMessage))
                        }
                        if (onShareConversation != null) {
                            add(ContextMenuItem(label = conversationShareLabel, icon = MuseIcons.share, onClick = onShareConversation))
                        }
                        // A5: 消息信息弹层(模型/耗时/Token 用量)
                        add(
                            ContextMenuItem(
                                label = infoLabel,
                                icon = MuseIcons.info,
                                onClick = {
                                    showDesktopContextMenu = false
                                    showInfoSheet = true
                                },
                            ),
                        )
                        add(
                            ContextMenuItem(
                                label = deleteLabel,
                                icon = MuseIcons.trash,
                                destructive = true,
                                onClick = { showDeleteConfirm = true },
                            ),
                        )
                    }
                }
                DesktopContextMenu(
                    items = contextMenuItems,
                    onDismiss = { showDesktopContextMenu = false },
                )
            }
        } // 闭合 Column

        // v1.0.72: 多选模式全尺寸遮罩 — 选择模式下点击消息任意位置(含文字/图片/代码块/引用块,
        // 这些子组件会消费点击事件)都切换选中。修复"进入选择模式后根本选不了消息"。
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        // A11Y-04: 无名可点击容器补 role=Button 语义
                        role = Role.Button,
                    ) { onToggleSelection?.invoke() },
            )
        }
    } // 闭合 Box
}

/**
 * v1.0.72: 长按操作卡片(Popup 定位,哪里按哪里弹出)。
 *
 * v1.0.72 迭代:
 *  - 整体紧凑:缩小图标底块 / 行高 / 圆角 / 间距。
 *  - scale+fade 进场动画。
 *  - D4 (CHAT-05): 配色跟随主题(colorScheme 语义色),不再写死黑白。
 */
@Composable
internal fun ChatUserAvatar(userAvatarUri: String?, userAvatarText: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(28.dp),
    ) {
        if (!userAvatarUri.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = io.zer0.muse.data.AvatarStorage.imageModel(userAvatarUri),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { UserAvatarInitial(userAvatarText) },
                error = { UserAvatarInitial(userAvatarText) },
            )
        } else {
            UserAvatarInitial(userAvatarText)
        }
    }
}

@Composable
private fun UserAvatarInitial(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text.avatarInitial().ifBlank { "U" },
            style = MaterialTheme.typography.labelLargeStrong,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}
