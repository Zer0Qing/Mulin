package io.zer0.muse.ui.chat

import io.zer0.muse.ui.common.chat.ShowTaskNote

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.zer0.muse.ui.markdown.LocalChatLinkConsent
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.markdown.rememberChatLinkConsent
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.ui.taskcard.ForMessage
import io.zer0.muse.ui.taskcard.MessagePlanCards
import io.zer0.muse.ui.taskcard.rememberDelegationApprovals

import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.chat.ConversationStatusLine
import io.zer0.muse.ui.common.chat.rememberConversationStatus
import io.zer0.muse.ui.common.forReading
import androidx.compose.animation.AnimatedVisibility
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.ui.theme.bodyMediumEmphasis
import io.zer0.muse.ui.theme.conversationGlassBackdrop
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import io.zer0.muse.ui.common.media.fillPageContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.ui.agentbot.MessageHandoffLink
import io.zer0.muse.ui.agentbot.rememberHandoffLinks
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.perf.ChatMessageWindow
import io.zer0.muse.perf.MessagePaginator
import io.zer0.muse.runtime.RuntimeInstallCardStore
import io.zer0.muse.runtime.RuntimeInstallService
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeMissing
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.chat.render.ChatRenderContinuationRow
import io.zer0.muse.ui.chat.render.ChatRenderLogGate
import io.zer0.muse.ui.chat.render.ChatRenderRowIndex
import io.zer0.muse.ui.common.ManualCompressionPhase
import io.zer0.muse.ui.common.RegionErrorBoundary
import io.zer0.muse.ui.common.animation.museSharedElement
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.agentbot.PendingMessageHandoffBus
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.JumpRailAnchor
import io.zer0.muse.ui.common.form.JumpRailAnchors
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.museJumpRail
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.DesktopShortcuts
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.rememberDesktopShortcutsEnabled
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.common.media.PhotoSendHandoffHost
import io.zer0.muse.ui.common.media.rememberPhotoSendHandoff
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.markdown.CardAction
import io.zer0.muse.ui.screen.HtmlPreviewScreen
import io.zer0.muse.ui.onboarding.FirstChatProviderEditor
import io.zer0.muse.ui.onboarding.FirstChatProviderPicker
import io.zer0.muse.ui.onboarding.MissingChatModelNotice
import io.zer0.muse.ui.settings.ProviderEditorSelectionState
import io.zer0.muse.ui.settings.rememberChatBackgroundEditor
import io.zer0.muse.ui.settings.McpContentBrowser
import io.zer0.muse.ui.settings.McpContentBrowserKind
import io.zer0.muse.ui.settings.MoodSkinOverlay
import io.zer0.muse.ui.speech.TtsControllerWidget
import io.zer0.muse.live.LiveCallStrip
import io.zer0.muse.live.LiveCalls
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import io.zer0.muse.ui.speech.VoiceMessageStore
import io.zer0.muse.ui.speech.VoicePlaybackController
import io.zer0.muse.ui.theme.brush
import io.zer0.muse.ui.theme.ChatWallpaperImage
import io.zer0.muse.ui.theme.isDark
import io.zer0.muse.ui.theme.LocalChatWallpaperIsDark
import io.zer0.muse.ui.theme.LocalChatWallpaperLuminance
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.rememberChatWallpaper
import io.zer0.muse.ui.theme.rememberChatWallpaperLuminance
import io.zer0.muse.ui.theme.chatGradientIsDark
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.uuid.Uuid
import org.koin.compose.koinInject

/** P6-B3: 翻译支持的目标语言列表(常用语言,中文名便于 LLM 理解)。 */
internal val TranslationLanguages =
    listOf(
        "Chinese", "English", "Japanese", "Korean", "French", "German", "Spanish", "Russian", "Arabic", "Portuguese",
    )

/** Phase 8.10: 音量键滚动单次位移(px),M21。 */
private const val VOLUME_SCROLL_DISTANCE_PX = 200f

/** v2.x: 贴底滚动步长 — 自动跟随/回到底部时按步进循环滚到列表末端(末端自动截断,永不反向)。 */
private const val SNAP_SCROLL_STEP_PX = 8_000f
private val REGEX_HTML_NEWLINE_ENTITY = Regex("(?i)&(?:#10|#xA);")
private val REGEX_HTML_BR = Regex("(?i)<br\\s*/?>")
private val REGEX_WHITESPACE = Regex("\\s+")

private data class ChatFollowSignal(
    val sessionId: String?,
    val switchingSession: Boolean,
    val autoScroll: Boolean,
    val streaming: Boolean,
    val rowCount: Int,
    val tailId: Uuid?,
    val tailBodyLength: Int?,
    val tailReasoningLength: Int?,
    val tailMoodLength: Int?,
    val bottomPadding: Int,
    val viewportHeight: Int,
    val tailHeight: Int?,
    val idleOverflow: Boolean,
)

private class ChatContentPadding(
    private val top: () -> Dp = { 0.dp },
    private val bottom: () -> Dp = { 0.dp },
) : PaddingValues {
    override fun calculateTopPadding(): Dp = top()
    override fun calculateBottomPadding(): Dp = bottom()
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
}

// 固定顶栏的实际高度含安全区和提示。完整会话在未启用悬浮模糊顶栏时把顶栏移到滚动区域外；
// 启用悬浮渐进毛玻璃顶栏时，消息列表通过 contentPadding 让位首条消息，滚动后顺滑滑入顶栏模糊层后方。
internal class ChatMessageViewport(
    innerPadding: PaddingValues,
    surface: ChatSurface,
    floatingBlurHeader: Boolean = false,
    keepStatusClear: Boolean = false,
) {
    private val fixedHeader = keepStatusClear || (surface == ChatSurface.FULL && !floatingBlurHeader)
    val modifier = if (fixedHeader) {
        Modifier.padding(ChatContentPadding(top = innerPadding::calculateTopPadding)).clipToBounds()
    } else {
        Modifier
    }
    val contentPadding: PaddingValues = run {
        val bottom = {
            innerPadding.calculateBottomPadding() + MusePaddings.inputIslandBottomGap + MusePaddings.inputIslandVertical * 2
        }
        if (fixedHeader) ChatContentPadding(bottom = bottom)
        else ChatContentPadding(top = innerPadding::calculateTopPadding, bottom = bottom)
    }
}

/** Empty rows may carry a stable key for navigation, but never a message gap. */
internal fun Modifier.chatMessageGap(): Modifier = layout { measurable, constraints ->
    val child = measurable.measure(constraints)
    val gap = if (child.height == 0) 0 else MusePaddings.messageGap.roundToPx()
    layout(child.width, constraints.constrainHeight(child.height + gap)) { child.placeRelative(0, 0) }
}

internal suspend fun androidx.compose.foundation.lazy.LazyListState.snapToAbsoluteBottom() {
    val lastIndex = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
    if (lastIndex > 0) {
        scrollToItem(index = lastIndex, scrollOffset = Int.MAX_VALUE / 2)
    }
    var guard = 0
    while (canScrollForward && guard < 8) {
        scrollBy(SNAP_SCROLL_STEP_PX)
        guard++
    }
}

@Composable
private fun ChatInputScope(
    viewModel: ChatViewModel,
    state: ChatUiState,
    branchId: String,
    content: @Composable (currentInput: String) -> Unit,
) {
    val initialInput = remember(viewModel) { viewModel.snapshot.input }
    val currentInput by remember(viewModel) {
        viewModel.state.map { it.input }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialInput)
    key(state.isAgentMode, effectiveChatSessionId(state), state.currentAssistant?.id, state.isSwitchingSession, branchId) {
        content(currentInput)
    }
}

/** v1.79 (M-S12): 消息分组时间间隔(5 分钟),超过此间隔显示头像和时间戳。 */
private const val MESSAGE_GROUP_INTERVAL_MS = 5 * 60 * 1000L

/**
 * 只让真正有内容或有业务载荷的消息进入聊天列表。
 *
 * 流式等待反馈由会话顶部状态显示，空 assistant 占位不能继续作为
 * 普通气泡渲染；否则全局 isStreaming=true 时，历史空壳也会被画成细长白框。
 */
/** v2.5.0: 非正文载荷是否足以渲染（工具/思考/图片/产物/引用等）。 */
private fun UIMessage.hasRenderablePayload(showToolCallDetails: Boolean, preferences: io.zer0.muse.data.ChatPreferences?): Boolean {
    // toolCalls 是发给模型的内部协议，不代表用户可见内容；真正的工具 UI
    // 由 toolCallInfo / taskCard 承载。
    // v2.5.0 fix: toolCallInfo 受「显示工具调用过程」开关门控 —— 此前过滤层
    // 无条件把含 toolCallInfo 的消息算作可渲染，而 MessageBubble 内部却在
    // 开关关闭时提前 return，产生零尺寸 item；连续工具轮每条叠一份
    // messageGap，在思考块之间叠出大段幽灵空白（用户实测截图）。
    // 开关关闭时“仅工具载荷”的消息直接不进渲染列表。
    // v2.6.7 fix（卡片审计）: show_card 的产物是「卡片本身」，不是「工具调用过程」，
    // 因此必须在开关关闭时仍然可见。旧实现的豁免只写在气泡层
    // （MessageBubble.isShowCardMessage），而列表层先把它滤掉了 —— 豁免写在了
    // 到不了的地方，开关一关卡片彻底消失。
    val isShowCardMessage = toolCallInfo?.toolName == SHOW_CARD_TOOL_NAME
    val toolPayloadVisible = (showToolCallDetails && toolCallInfo != null && !isSilentChatTool(toolCallInfo)) ||
        isShowCardMessage || toolCallInfo?.delegationReceipt != null || !toolCallInfo?.delegationMembers.isNullOrEmpty()
    return toolPayloadVisible ||
        (preferences?.showReasoning != false && !reasoning.isNullOrBlank() &&
            InternalMarkupSanitizer.stripForDisplay(reasoning.orEmpty()).isNotBlank()) ||
        !voiceUri.isNullOrBlank() ||
        imageUrls.isNotEmpty() ||
        imageBase64List.isNotEmpty() ||
        !videoFileUri.isNullOrBlank() ||
        artifactIds.isNotEmpty() ||
        (role != MessageRole.ASSISTANT && citationUrls.isNotEmpty()) ||
        ragCitations.isNotEmpty() ||
        attachments.isNotEmpty() ||
        (preferences?.showMoodBlock != false && !mood.isNullOrBlank()) ||
        (preferences?.showReflectionBlock != false && !reflection.isNullOrBlank())
}

private fun UIMessage.hasEssentialToolResult(): Boolean {
    val tool = toolCallInfo
    return tool?.isSuccess == false || tool?.budgetBlocked == true || tool?.processEvidence?.status == "APPROVAL_PENDING" ||
        tool?.delegationReceipt != null || !tool?.delegationMembers.isNullOrEmpty() ||
        tool?.toolName == "show_card" || tool?.toolName == "render_data" || artifactIds.isNotEmpty()
}

internal fun UIMessage.needsToolCard(showProcess: Boolean): Boolean =
    (role == MessageRole.ASSISTANT || !showProcess) && hasEssentialToolResult()

internal fun startsChatMessageGroup(previous: UIMessage?, current: UIMessage): Boolean =
    previous == null || previous.role != current.role ||
        (current.role == MessageRole.USER && current.createdAt - previous.createdAt > MESSAGE_GROUP_INTERVAL_MS)

internal fun isRenderableChatMessage(
    message: UIMessage,
    showToolCallDetails: Boolean = true,
    preferences: io.zer0.muse.data.ChatPreferences? = null,
): Boolean {
    if (message.callReceipt != null) return true
    if (message.role == MessageRole.SYSTEM) return false
    // v2.6.0（用户反馈）: TOOL 结果消息（knowledge_search 检索出的文档全文等）
    // 跟随「显示工具调用过程」开关 —— 关闭时不再以正文气泡出现在前端。
    // 工具结果本来是回填给模型的协议载荷，此前 content 非空恒渲染，
    // 用户关掉工具显示后仍看到大段检索文本，观感割裂。
    if (message.role == MessageRole.TOOL) return showToolCallDetails
    // 中断/截断记号在清洗层被摘掉后正文可能变成空串（只剩「这条被中断过」这一件事），
    // 但界面会按当前语言把那句话画出来——所以"剥完为空"不等于"没有内容"（走查 §十六）。
    val hasVisibleContent = message.content.isNotBlank() &&
        (
            message.role == MessageRole.USER ||
                InternalMarkupSanitizer.displayContent(message.content).isNotBlank() ||
                MessageMarkers.isInterrupted(message.content) ||
                MessageMarkers.isTruncated(message.content, legacyMarker = "")
            )
    return hasVisibleContent || message.hasRenderablePayload(showToolCallDetails, preferences)
}

/** 图片作品条提示词最多展示多少字，超出截断。 */
private const val IMAGE_GEN_PROMPT_CHARS = 60

/** 生成图片的工具名。图片作品条靠它向前找最近一次调用的参数。 */
private const val IMAGE_GEN_TOOL = "generate_image"

/**
 * 每条消息「向前最近一次 generate_image 的提示词」，供图片作品条展示。
 *
 * 旧实现在每个可见 item 里各自向前扫一遍（`take(index + 1).asReversed()`）：
 * 列表合计 O(n²)，而且同一份工具参数在每次刷新里会被重新解析 JSON。
 * 这里正向扫一遍：扫到哪条，就把「截至这条为止最近一次提示词」记给它，
 * 每条消息只解析一次自己带的参数。语义与逐条向前扫完全一致 ——
 * 最近一次调用的提示词为空时结果就是 null，不会继续往前追溯。
 *
 * @param parsePrompt 参数 JSON → 提示词；默认真实解析，调用方可注入计数实现以验证解析次数
 * @return 消息 id（字符串形式，与列表 key 同一空间）→ 提示词（已截断）
 */
internal fun imageGenPromptsByMessage(
    messages: List<UIMessage>,
    parsePrompt: (String) -> String? = ::promptOfImageGenCall,
): Map<String, String?> {
    val prompts = HashMap<String, String?>(messages.size)
    var latest: String? = null
    var sawCall = false
    for (message in messages) {
        val args =
            message.toolCalls?.firstOrNull { it.name == IMAGE_GEN_TOOL }?.arguments
                ?: message.toolCallInfo?.takeIf { it.toolName == IMAGE_GEN_TOOL }?.arguments
        if (args != null) {
            sawCall = true
            latest = parsePrompt(args)?.takeIf { it.isNotBlank() }?.let { prompt ->
                if (prompt.length > IMAGE_GEN_PROMPT_CHARS) prompt.take(IMAGE_GEN_PROMPT_CHARS) + "…" else prompt
            }
        }
        prompts[message.id.toString()] = if (sawCall) latest else null
    }
    return prompts
}

/** 从 generate_image 的参数 JSON 里取 prompt；解析失败当作「没有提示词」。 */
private fun promptOfImageGenCall(args: String): String? = runCatching { org.json.JSONObject(args).optString("prompt") }.getOrNull()

/**
 * Phase 8.10: 拦截音量键上/下键事件,转为滚动操作。
 * - VOLUME_UP → direction = -1(向上滚)
 * - VOLUME_DOWN → direction = +1(向下滚)
 * 返回 true 表示事件已消费,系统不再调音量调节。
 *
 * 通过 [androidx.compose.ui.input.key.KeyEvent.nativeKeyEvent] 拿到底层
 * [android.view.KeyEvent],访问 keyCode/action(Compose 包装层 type/key 属性
 * 在不同版本可用性不一致,nativeKeyEvent 稳定可靠)。
 */
private fun Modifier.onVolumeKeyEvent(onScroll: (Float) -> Unit): Modifier = this.onKeyEvent { event ->
    val native = event.nativeKeyEvent
    if (native.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false
    val direction =
        when (native.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> -1f
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1f
            else -> return@onKeyEvent false
        }
    onScroll(direction)
    true
}

/**
 * 聊天页 — 顶部 Tab 导航化,移除 Drawer 架构。
 *
 * ChatScreen 作为 HomeScreen 的 Tab 1 内容嵌入,不再需要 Drawer。
 * 保留所有核心聊天功能:
 *  - 模型切换、设置入口
 *  - 音量键滚动、MessageBubble、InputBar
 *  - 错误显示、滚动到底按钮、自动滚动
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    onOpenAssistants: () -> Unit = {},
    /**
     * 打开供应商设置页。
     *
     * 不给默认值:空 lambda 会让"漏传"静默通过编译,然后在用户点「去设置」时
     * 毫无反应 —— 这正是首页与 Agent Tab 上曾经的样子。必填参数把这类漏接
     * 提前到编译期。
     */
    onOpenProviderSettings: () -> Unit,
    onOpenMcpSettings: ((String?) -> Unit)? = null,
    onOpenAgentHandoff: ((String) -> Unit)? = null,
    /** v0.27: 从任务列表 push 进入时传入返回回调;为 null 时(Tab 模式)不显示返回按钮。 */
    onBack: (() -> Unit)? = null,
    /**
     * v1.24: Agent Tab 模式 — 隐藏自带 TopAppBar,由 HomeScreen 统一提供三点菜单。
     *
     * v2.6.7（P0-3）: 仅为向后兼容保留。新代码请改用 [surface]，
     * 本参数会在内部转换为 [ChatSurface.AGENT] / [ChatSurface.FULL]。
     */
    isAgentMode: Boolean = false,
    /**
     * v2.6.7（P0-3）: 聊天页形态。
     *
     * 把"页面外壳"抽成单一枚举，取代继续叠加 Boolean 开关的做法：
     * 小手机内嵌形态（[ChatSurface.MINI_PHONE]）使用带头像和名称的专用顶栏，
     * 返回时回到小手机。
     *
     * 不改生成链路、工具装配、权限判定——那些由会话自身属性决定。
     */
    surface: ChatSurface? = null,
    viewModel: ChatViewModel = koinInject(),
    /**
     * HTML/SVG 代码块全屏预览回调。
     * 由 [MessageBubble] 内 HTML/SVG 代码块右上角"预览"按钮触发,
     * 参数为完整 HTML 源码(SVG 已包装为完整 HTML)。
     * MainActivity 的 NavGraph 中注入导航逻辑,跳转到 [HtmlPreviewScreen]。
     */
    onHtmlPreview: (String) -> Unit = {},
    /** 加号菜单 → 技能入口。 */
    onOpenSkills: () -> Unit = {},
    /** 打开工作区到指定相对目录（对话顶栏「更多 → 工作区」用）。 */
    onOpenWorkspace: (String?) -> Unit = {},
    openWorkspaceDirectly: Boolean = false,
    /** B0-07: 打开提示词模板管理页。 */
    onOpenPromptTemplateManager: () -> Unit = {},
    /** M4: 打开统一生图与生视频创作台。 */
    onOpenMediaStudio: (() -> Unit)? = null,
    /** C4: 双栏嵌入模式(宽屏任务 tab 右栏)时传入栏级布局修饰符。 */
    modifier: Modifier = Modifier,
    externalConversationMenu: ChatConversationMenuState? = null,
    approvalSurfaceActive: Boolean = true,
) {
    // v2.6.7（P0-3）: 形态解析。优先用 [surface]；未传时退回旧的 [isAgentMode]。
    // 旧分支（isAgentMode 的十几处读取）统一改读这里的局部变量，
    // 避免"参数 Boolean + 新枚举"两个真相源同时生效。
    val resolvedSurface =
        surface ?: if (isAgentMode) ChatSurface.AGENT else ChatSurface.FULL
    val isAgentMode: Boolean = resolvedSurface == ChatSurface.AGENT
    val isMiniPhoneSurface: Boolean = resolvedSurface.isMiniPhone
    val ordinaryChat = resolvedSurface == ChatSurface.FULL || resolvedSurface == ChatSurface.HOME_DRAWER_TASK
    val showsConversationTopBar = !isMiniPhoneSurface && (!resolvedSurface.hidesOwnTopBar || onBack != null)
    val hasConversationMenu = showsConversationTopBar || externalConversationMenu != null

    val initialState = remember(viewModel) { viewModel.snapshot }
    val state by remember(viewModel) {
        viewModel.state.distinctUntilChanged { old, new -> old.equalsExcludingInput(new) }
    }.collectAsStateWithLifecycle(initialValue = initialState)
    val currentTaskSession = remember(state.currentSessionId, state.sessions, state.archivedSessions) {
        val id = state.currentSessionId
        state.sessions.firstOrNull { it.id == id } ?: state.archivedSessions.firstOrNull { it.id == id }
    }
    val conversationTree by viewModel.conversationTree.collectAsStateWithLifecycle()
    // B2-01: 消息列表独立 collect,输入框等高频 state 变化不再带动整个消息列表重组。
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val favoritesByMessage = remember(state.favoriteMessages) { state.favoriteMessages.associateBy { it.id } }
    val citationPreview by viewModel.citationPreview.collectAsStateWithLifecycle()
    val openCitationDocument = io.zer0.muse.ui.navigation.LocalOpenKnowledgeCitation.current
    citationPreview?.takeIf { it.sessionId == effectiveChatSessionId(state) }?.let { preview ->
        RagCitationSourceDialog(
            preview = preview,
            onDismiss = viewModel::dismissCitationPreview,
            onOpenDocument = openCitationDocument?.let { open -> { viewModel.openCitationDocument(preview) { open(preview.citation) } } },
        )
    }
    val voiceMessageStore: VoiceMessageStore = koinInject()
    val voicePlaybackController: VoicePlaybackController = koinInject()
    // M4a：工具返回 runtime_missing 时在本轮会话里挂出安装卡。卡片按消息 id 落库，
    // 用户选过的「以后再说」要活过进程重启；只扫描最近 30 条，避免远古消息反复触发。
    val runtimeAppContext = LocalContext.current
    val runtimeMessage = remember(messages) {
        messages.takeLast(30).lastOrNull { message ->
            RuntimeMissing.isRuntimeMissingPayload(message.content) ||
                message.toolCallInfo?.let { !it.isSuccess && RuntimeMissing.isRuntimeMissingPayload(it.result) } == true
        }
    }
    val runtimeMissingMessageId = runtimeMessage?.id?.toString()
    val runtimeRequiresPython = remember(runtimeMessage) {
        runtimeMessage?.let { message ->
            RuntimeMissing.isRuntimeMissingPayload(message.content, pythonOnly = true) ||
                message.toolCallInfo?.let { !it.isSuccess && RuntimeMissing.isRuntimeMissingPayload(it.result, pythonOnly = true) } == true
        } == true
    }
    val runtimeMissing = runtimeMissingMessageId != null
    var runtimeBannerDismissed by remember { mutableStateOf(false) }
    val runtimeCardScope = rememberCoroutineScope()

    // M4c：只在本次安装从“进行中”走到“就绪”时自动续跑一次，避免历史上已装好
    // 的设备打开旧会话时又发一条无意义的“请继续”。
    val runtimeState by RuntimeInstallStatus.state.collectAsStateWithLifecycle()
    val runtimeProgress by RuntimeInstallStatus.progress.collectAsStateWithLifecycle()
    val runtimeError by RuntimeInstallStatus.lastError.collectAsStateWithLifecycle()
    val runtimeRevision by RuntimeInstallStatus.revision.collectAsStateWithLifecycle()
    val runtimeSession = effectiveChatSessionId(state)
    val runtimeCompleted by RuntimeInstallStatus.completedRequest.collectAsStateWithLifecycle()
    var runtimeRequest by remember(runtimeSession, runtimeMissingMessageId) { mutableStateOf<String?>(null) }
    LaunchedEffect(runtimeMissingMessageId) {
        runtimeBannerDismissed = runtimeMissingMessageId?.let {
            RuntimeInstallCardStore.isDismissed(runtimeAppContext, it)
        } ?: false
    }
    ChatRuntimeInstallEffects(
        context = runtimeAppContext,
        viewModel = viewModel,
        snapshot = ChatRuntimeInstallSnapshot(
            messageId = runtimeMissingMessageId,
            state = runtimeState,
            progress = runtimeProgress,
            error = runtimeError,
            revision = runtimeRevision,
            sessionId = runtimeSession,
            requestId = runtimeRequest,
            completedRequest = runtimeCompleted,
            requiresPython = runtimeRequiresPython,
        ),
        consumeRequest = { runtimeRequest = null },
    )

    // 底部整块（审批卡 / 待发条 / 待办条 / 过程扁条 / 输入栏）的实际高度。
    // 滚到底部按钮靠它定位：这些条会随运行状态出现或消失，写死偏移必然撞上。
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    val isStreaming = state.isStreaming
    val queueSaving by viewModel.composerQueueSaving.collectAsStateWithLifecycle(initialValue = false)
    val isWaitingFirstToken = state.isWaitingFirstToken
    val changingConversation = state.isSwitchingSession || isAgentMode != state.isAgentMode
    val visionProgress = state.visionProgress
    // P2-13: 桌面端快捷键总开关(Expanded 窗口 + 物理键盘)
    val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
    // P2-1: 大屏(Expanded)下消息列表居中限宽 720dp
    val widthClass = rememberWindowWidthClass()
    val pendingMessageManager: io.zer0.muse.data.schedule.PendingMessageManager = koinInject()
    val pendingMessages by pendingMessageManager.pendingMessagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val pendingScope = rememberCoroutineScope()
    var scheduledDraft by remember { mutableStateOf<ScheduledComposerDraft?>(null) }
    var savingScheduledDraft by remember { mutableStateOf(false) }
    var resetRequest by remember(effectiveChatSessionId(state), state.isSwitchingSession, state.currentAssistant?.id) {
        mutableStateOf<ChatHistoryResetRequest?>(null)
    }
    resetRequest?.let { request ->
        ChatHistoryResetDialog(
            onDismiss = { resetRequest = null },
            onConfirm = {
                resetRequest = null
                viewModel.confirmChatHistoryReset(request)
            },
        )
    }
    LaunchedEffect(pendingMessageManager, viewModel) {
        pendingMessageManager.deliveredMessages.collect { pending ->
            resultOf { viewModel.onScheduledMessageDelivered(pending) }
                .onError { _, cause -> Logger.w("ChatScreen", "Cannot refresh scheduled message", cause) }
        }
    }
    // v1.45: 用 ViewModel 中缓存的滚动位置初始化 LazyListState,切页/后台后恢复位置
    // v2.2.1: Agent 模式用独立缓存恢复用户离开前的位置;普通会话维持原行为
    val agentCachedIndex = state.agentListFirstVisibleItemIndex.takeIf { it >= 0 }
    val listState =
        rememberLazyListState(
            initialFirstVisibleItemIndex =
            if (state.isAgentMode && agentCachedIndex != null) {
                agentCachedIndex
            } else {
                state.listFirstVisibleItemIndex
            },
            initialFirstVisibleItemScrollOffset =
            if (state.isAgentMode && agentCachedIndex != null) {
                state.agentListFirstVisibleItemScrollOffset
            } else {
                state.listFirstVisibleItemScrollOffset
            },
        )
    // v1.45: 滚动位置变化时同步缓存到 ViewModel
    // 滚动中只读列表状态；停止后再持久化一次位置。滚动过程中写全局
    // ChatUiState 会让整个 ChatScreen 重组，并与列表测量形成反馈环。
    LaunchedEffect(listState) {
        settledChatPositions(
            scrolling = { listState.isScrollInProgress },
            position = { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset },
        )
            .collect { (index, offset) ->
                viewModel.onListScrollPositionChanged(index, offset)
            }
    }
    // v2.6.7 fix（卡片审计）: 卡片回传处理器收敛到一处。
    // 旧实现只在 MessageBubble 调用点内联定义，而分组操作卡（ToolRunCard，
    // 连续 >=2 个工具调用时出现）根本没拿到桥 —— 于是同一张 show_card
    // 单独出现能点、被分组后就不能点，且无任何提示。
    val handleCardAction: (String, CardAction) -> Unit =
        remember(viewModel) {
            { messageId: String, action: CardAction ->
                when (action) {
                    is CardAction.Send -> viewModel.sendFromCard(action.text, action.cardId, action.data, action.origin)
                    is CardAction.Save -> viewModel.saveCardAsArtifact(
                        messageId = messageId,
                        language = action.language,
                        content = action.content,
                    )
                    is CardAction.Favorite -> viewModel.favoriteCard(
                        cardId = action.cardId ?: messageId,
                        language = action.language,
                        content = action.content,
                    )
                }
            }
        }
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    // v2.6.2: 预解析常用提示文案 —— 深度嵌套的回调 lambda 里用 context.getString
    // 会触发 lint LocalContextGetResourceValueCall（应在组合期用 stringResource）。
    // Phase 8.5 修复: 用于在 IO 线程读 clipboard(原实现在主线程同步读 primaryClip,
    // 是一次跨进程 IPC,Android 10+ 后台访问受限时可能 ANR)
    val ioScope = rememberCoroutineScope()
    val onCopyMessage: (String) -> Unit = remember(ioScope, context) {
        { text -> ioScope.launch { copyChatText(context, text) } }
    }
    val effectiveSessionId = effectiveChatSessionId(state)
    io.zer0.muse.mcp.McpLoginHost(effectiveSessionId, state.currentAssistant?.id ?: "default")
    io.zer0.muse.ui.plugin.ToolPkgConversation(effectiveSessionId, state.isStreaming, ioScope)
    if (resolvedSurface != ChatSurface.AGENT && resolvedSurface != ChatSurface.MINI_PHONE) {
        io.zer0.muse.ui.plugin.ToolPkgChatSurface(viewModel)
    }
    val activeDrawings by viewModel.activeDrawings.collectAsStateWithLifecycle()
    val drawing = effectiveSessionId?.let { DrawingOwner(it, conversationTree.draftBranchId) in activeDrawings } == true
    val drawingRecipient = viewModel.composerRecipient()
    val drawingBranch = conversationTree.draftBranchId
    val photoHandoff = rememberPhotoSendHandoff(
        conversation = effectiveSessionId?.let { "$it:$drawingBranch" },
        enabled = !changingConversation && !state.isDrawMode && !state.selectionMode,
    )
    val reactionSessionId = effectiveSessionId?.takeUnless { state.isSwitchingSession || state.isAgentMode }
    val assistantReactions = if (reactionSessionId != null) {
        key(viewModel, reactionSessionId) {
            val rows by remember { viewModel.observeAssistantReactions(reactionSessionId) }
                .collectAsStateWithLifecycle(initialValue = emptyList())
            remember(rows) { rows.groupBy { it.targetMessageId } }
        }
    } else {
        emptyMap()
    }
    val reactionNames = remember(state.assistants, state.currentAssistant) {
        (state.assistants + listOfNotNull(state.currentAssistant)).associate { it.id to it.name }
    }
    var jumpRailActive by remember(effectiveSessionId) { mutableStateOf(false) }
    val delegationSourceBot = state.currentAssistant?.id ?: "default"
    val explicitDelegations by remember(viewModel, delegationSourceBot, effectiveSessionId) {
        viewModel.observeExplicitDelegations(delegationSourceBot, effectiveSessionId)
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val delegationApprovals = rememberDelegationApprovals(
        DelegationOrigin.Surface.CHAT, effectiveSessionId.takeUnless { state.isSwitchingSession },
        decisionHandler = viewModel::submitPauseDecision,
    )
    val promptInjectionModeAction = if (effectiveSessionId != null && !state.isAgentMode && !isMiniPhoneSurface) {
        rememberPromptInjectionModeAction(effectiveSessionId, state.currentAssistant, enabled = !isStreaming && !state.isSwitchingSession)
    } else {
        null
    }
    var showInChatSearch by rememberSaveable(effectiveSessionId) { mutableStateOf(false) }
    var inChatQuery by rememberSaveable(effectiveSessionId) { mutableStateOf("") }
    var currentMatchIndex by rememberSaveable(effectiveSessionId) { mutableStateOf(0) }
    var findRetry by remember(effectiveSessionId) { mutableStateOf(0) }
    fun openLiveCall() {
        if (viewModel.state.value.isSwitchingSession) return
        fun openCurrent() {
            val current = viewModel.state.value
            val sessionId = effectiveChatSessionId(current) ?: return
            LiveCalls.open(
                context,
                viewModel,
                VoiceConversationOrigin(sessionId, current.currentAssistant?.id ?: "default", io.zer0.common.ProcessWriteGate.generation),
            )
        }
        if (effectiveChatSessionId(viewModel.state.value) == null) viewModel.createNewSession(onReady = ::openCurrent) else openCurrent()
    }
    // v2.x: 委员会 — 从对话召唤临时群聊讨论(结论经 DeferredResultStore 回灌本条会话)
    var showCommitteeDialog by remember { mutableStateOf(false) }
    val keyword = inChatQuery.trim()
    val findResult by key(effectiveSessionId, keyword, showInChatSearch, findRetry) {
        val canSearch = showInChatSearch && keyword.isNotEmpty() && effectiveSessionId != null
        produceState<ChatFindResult>(if (canSearch) ChatFindResult.Searching else ChatFindResult.Empty) {
            if (!canSearch || effectiveSessionId == null) return@produceState
            delay(225L)
            val ids = resultOf { viewModel.findInChat(effectiveSessionId, keyword) }
                .onError { _, error -> Logger.w("ChatSearch", "Could not search the conversation", error) }.getOrNull()
            value = ids?.let { ChatFindResult.Ready(it) } ?: ChatFindResult.Failed
        }
    }
    val findMatches = (findResult as? ChatFindResult.Ready)?.messageIds.orEmpty()

    // 跳转:复用 v2.x setTargetMessage 管线(滚动定位 + 文本高亮 + 2.5s 窗口);
    // 负索引/越界取模回绕,支持上一条/下一条循环跳转。
    fun jumpToMatch(index: Int) {
        if (findMatches.isEmpty()) return
        val size = findMatches.size
        val safe = ((index % size) + size) % size
        currentMatchIndex = safe
        viewModel.locateChatMessage(findMatches[safe], keyword)
    }
    LaunchedEffect(findResult, keyword) {
        val first = findMatches.firstOrNull() ?: return@LaunchedEffect
        currentMatchIndex = 0
        if (messages.any { it.id.toString() == first }) viewModel.setTargetMessage(first, keyword)
    }
    // 阶段 5: 模型切换底部面板展开状态
    val sheetState = remember { ChatSheetState() }
    // F-2: 跨会话转发目标文本(null=未在转发弹窗状态)
    var forwardDraft by remember { mutableStateOf<ForwardMessageDraft?>(null) }
    val knowledgeDao: KnowledgeDocDao = koinInject()
    val knowledgeDocs by knowledgeDao.observeLibraryDocuments().collectAsStateWithLifecycle(initialValue = emptyList())
    // v1.95: 注入 SettingsRepository 用于读取/保存 ASR 提示状态
    val settings: SettingsRepository = koinInject()
    val modelSetupEditor: ProviderEditorSelectionState = androidx.lifecycle.viewmodel.compose.viewModel(
        key = "first-chat-model-setup-${resolvedSurface.name}",
    )
    var showProviderSetupPicker by rememberSaveable { mutableStateOf(false) }
    modelSetupEditor.config?.let { config ->
        key(config.id) {
            FirstChatProviderEditor(config, settings, isNew = modelSetupEditor.isNew, chooseDefault = false) {
                modelSetupEditor.config = null
            }
        }
        return
    }
    if (showProviderSetupPicker) {
        FirstChatProviderPicker(onDismiss = { showProviderSetupPicker = false }) { provider ->
            modelSetupEditor.isNew = true
            modelSetupEditor.config = provider
            showProviderSetupPicker = false
        }
        return
    }
    val mcpRegistry: McpRegistry = koinInject()
    val mcpAssistantRepository: AssistantRepository = koinInject()
    val handoffSessions: io.zer0.muse.data.session.SessionRepository = koinInject()
    val handoffLinks = rememberHandoffLinks(effectiveSessionId?.takeIf { !state.isAgentMode && !state.isSwitchingSession })
    val messageHandoffStore = remember(handoffSessions, mcpAssistantRepository, viewModel) {
        DefaultChatMessageHandoffStore(handoffSessions, { viewModel.state.value.favoriteStorageIds[it] }, mcpAssistantRepository)
    }
    var pendingMessageHandoff by remember { mutableStateOf<ChatMessageHandoffSelection?>(null) }
    LaunchedEffect(pendingMessageHandoff) {
        val selection = pendingMessageHandoff ?: return@LaunchedEffect
        val currentSessionId = effectiveChatSessionId(viewModel.state.value)
        val currentTree = viewModel.conversationTree.value
        val source = if (currentSessionId == selection.sessionId &&
            currentTree.chatHandoffBranchKey() == selection.branchKey
        ) {
            resolveChatMessageHandoffSource(
                store = messageHandoffStore,
                sessionId = selection.sessionId,
                message = selection.message,
                conversationTree = currentTree,
                visibleMessages = viewModel.messages.value,
            )
        } else {
            null
        }
        if (source == null) {
            MuseToast.show(localizedResources.getString(R.string.hana_handoff_source_unavailable))
        } else {
            sheetState.messageHandoffSource = source
        }
        pendingMessageHandoff = null
    }
    // 请另一位复核：经现有来源校验后，用户显式选择另一位助手，预览最小交接内容再确认发送。
    val messageReviewChatService: io.zer0.ai.ChatService = koinInject()
    val messageReviewStore = remember(context.applicationContext) {
        io.zer0.muse.data.review.MessageReviewStore(
            java.io.File(context.applicationContext.filesDir, "message_reviews.json"),
        )
    }
    val messageReviewSpaceId by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val messageReviewRestoreRevision by io.zer0.common.ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle(
        initialValue = 0L,
    )
    var pendingMessageReview by remember { mutableStateOf<ChatMessageHandoffSelection?>(null) }
    var messageReviewSource by remember { mutableStateOf<ChatMessageHandoffSource?>(null) }
    var messageReviewDraft by remember { mutableStateOf<MessageReviewDraft?>(null) }
    var messageReviewSubmitting by remember { mutableStateOf(false) }
    var messageReviewRefresh by remember { mutableIntStateOf(0) }
    var messageReviewRecords by remember {
        mutableStateOf<List<io.zer0.muse.data.review.MessageReviewRecord>>(emptyList())
    }
    var messageReviewCurrent by remember {
        mutableStateOf<Map<String, io.zer0.muse.data.review.MessageReviewRecord>>(emptyMap())
    }
    val messageReviewScope = rememberCoroutineScope()
    val messageReviewCoordinator = remember(
        viewModel,
        settings,
        mcpAssistantRepository,
        handoffSessions,
        messageReviewChatService,
        messageReviewStore,
        messageHandoffStore,
    ) {
        MessageReviewCoordinator(
            settings = settings,
            assistants = mcpAssistantRepository,
            chatService = messageReviewChatService,
            store = messageReviewStore,
            loadSubject = { expected ->
                val latestState = viewModel.state.value
                val latestTree = viewModel.conversationTree.value
                val latestSessionId = effectiveChatSessionId(latestState)
                if (latestSessionId != expected.sourceSessionId ||
                    latestTree.chatHandoffBranchKey() != expected.sourceBranchKey ||
                    latestState.isSwitchingSession || latestState.isAgentMode || latestState.isStreaming ||
                    io.zer0.common.ProcessWriteGate.restoring
                ) {
                    null
                } else {
                    val resolved = resolveChatMessageHandoffSource(
                        store = messageHandoffStore,
                        sessionId = expected.sourceSessionId,
                        message = expected.sourceMessage,
                        conversationTree = latestTree,
                        visibleMessages = viewModel.messages.value,
                    )
                    if (resolved == null || resolved.sourceMessageId != expected.sourceMessageId ||
                        resolved.sourceVersion != expected.sourceVersion ||
                        resolved.sourceAssistantId != expected.sourceAssistantId ||
                        resolved.generation != expected.generation
                    ) {
                        null
                    } else {
                        MessageReviewSubject(
                            source = resolved,
                            branchMessages = latestTree.displayMessages,
                            persistedTools = retainedReviewToolMessages(handoffSessions, expected.sourceSessionId),
                        )
                    }
                }
            },
        )
    }
    LaunchedEffect(pendingMessageReview) {
        val selection = pendingMessageReview ?: return@LaunchedEffect
        pendingMessageReview = null
        val latestState = viewModel.state.value
        val latestTree = viewModel.conversationTree.value
        val resolved = if (effectiveChatSessionId(latestState) == selection.sessionId &&
            latestTree.chatHandoffBranchKey() == selection.branchKey
        ) {
            resolveChatMessageHandoffSource(
                store = messageHandoffStore,
                sessionId = selection.sessionId,
                message = selection.message,
                conversationTree = latestTree,
                visibleMessages = viewModel.messages.value,
            )
        } else {
            null
        }
        if (resolved == null || resolved.sourceMessage.role != MessageRole.ASSISTANT ||
            resolved.sourceMessage.toolCallInfo != null
        ) {
            MuseToast.show(localizedResources.getString(R.string.message_review_problem_source_changed))
        } else {
            messageReviewSource = resolved
            messageReviewDraft = null
        }
    }
    LaunchedEffect(
        messageReviewSpaceId,
        effectiveSessionId,
        messageReviewRestoreRevision,
        messageReviewRefresh,
    ) {
        val spaceId = messageReviewSpaceId
        val sessionId = effectiveSessionId
        if (spaceId == null || sessionId == null) {
            messageReviewRecords = emptyList()
        } else {
            messageReviewRecords = messageReviewStore.list(spaceId, sessionId)
        }
    }
    LaunchedEffect(
        messageReviewRecords,
        messages,
        conversationTree,
        messageReviewSpaceId,
        effectiveSessionId,
        messageReviewRestoreRevision,
    ) {
        val spaceId = messageReviewSpaceId
        val sessionId = effectiveSessionId
        if (spaceId == null || sessionId == null) {
            messageReviewCurrent = emptyMap()
        } else {
            val relevant = messageReviewRecords.filter { it.spaceId == spaceId && it.sessionId == sessionId }
            val persistedTools = if (relevant.isNotEmpty()) {
                retainedReviewToolMessages(handoffSessions, sessionId)
            } else {
                emptyList()
            }
            val valid = mutableMapOf<String, io.zer0.muse.data.review.MessageReviewRecord>()
            for (record in relevant) {
                val message = messages.firstOrNull { it.id.toString() == record.sourceDisplayId } ?: continue
                val resolved = resolveChatMessageHandoffSource(
                    store = messageHandoffStore,
                    sessionId = sessionId,
                    message = message,
                    conversationTree = conversationTree,
                    visibleMessages = messages,
                ) ?: continue
                if (resolved.sourceMessageId != record.sourceMessageId ||
                    resolved.sourceVersion != record.sourceVersion ||
                    resolved.sourceAssistantId != record.sourceAssistantId
                ) {
                    continue
                }
                val handoff = io.zer0.muse.data.review.MessageReviewExtractor.extract(
                    messages = conversationTree.displayMessages,
                    sourceMessageId = message.id.toString(),
                    persistedToolResults = persistedTools,
                ) ?: continue
                if (io.zer0.muse.data.review.MessageReviewExtractor.digestOf(handoff) == record.handoff.digest) {
                    valid[record.sourceDisplayId] = record
                }
            }
            messageReviewCurrent = valid
        }
    }
    var handoffSubmissionInFlight by remember { mutableStateOf(false) }
    val confirmMessageHandoff: suspend (ChatMessageHandoffSource, AssistantEntity) -> Boolean = { source, assistant ->
        withContext(Dispatchers.Main.immediate) {
            if (handoffSubmissionInFlight) {
                false
            } else {
                handoffSubmissionInFlight = true
                try {
                    val navigateToAgent = onOpenAgentHandoff
                    val currentState = viewModel.state.value
                    val currentSessionId = effectiveChatSessionId(currentState)
                    val currentTree = viewModel.conversationTree.value
                    val currentSource = if (currentSessionId == source.sourceSessionId &&
                        currentTree.chatHandoffBranchKey() == source.sourceBranchKey &&
                        !currentState.isSwitchingSession && !currentState.isAgentMode && !currentState.isStreaming
                    ) {
                        resolveChatMessageHandoffSource(
                            store = messageHandoffStore,
                            sessionId = source.sourceSessionId,
                            message = source.sourceMessage,
                            conversationTree = currentTree,
                            visibleMessages = viewModel.messages.value,
                        )?.takeIf {
                            it.sourceMessageId == source.sourceMessageId && it.sourceVersion == source.sourceVersion &&
                                it.generation == source.generation && it.sourceAssistantId == source.sourceAssistantId
                        }
                    } else {
                        null
                    }
                    if (navigateToAgent == null) {
                        false
                    } else if (currentSource == null) {
                        MuseToast.show(localizedResources.getString(R.string.hana_handoff_source_unavailable))
                        false
                    } else {
                        val target = resolveChatMessageHandoffAssistant(messageHandoffStore, assistant.id)
                        val latestState = viewModel.state.value
                        if (target == null) {
                            MuseToast.show(localizedResources.getString(R.string.hana_handoff_assistant_unavailable))
                            false
                        } else if (effectiveChatSessionId(latestState) != currentSource.sourceSessionId ||
                            latestState.isSwitchingSession || latestState.isAgentMode || latestState.isStreaming ||
                            viewModel.conversationTree.value.chatHandoffBranchKey() != currentSource.sourceBranchKey
                        ) {
                            MuseToast.show(localizedResources.getString(R.string.hana_handoff_source_unavailable))
                            false
                        } else {
                            val published = PendingMessageHandoffBus.publish(
                                targetAssistantId = target.id,
                                sourceSessionId = currentSource.sourceSessionId,
                                sourceMessageId = currentSource.sourceMessageId,
                                sourceBranchKey = currentSource.sourceBranchKey,
                                sourceVariantGroupId = currentSource.sourceVariantGroupId,
                                sourceVariantIndex = currentSource.sourceVariantIndex,
                                sourceVariantCount = currentSource.sourceVariantCount,
                                sourceSeq = currentSource.sourceSeq,
                                version = currentSource.sourceVersion,
                                sourceAssistantId = currentSource.sourceAssistantId,
                                generation = currentSource.generation,
                            )
                            if (!published) {
                                MuseToast.show(localizedResources.getString(R.string.hana_handoff_submit_failed))
                                false
                            } else {
                                sheetState.messageHandoffSource = null
                                navigateToAgent(target.id)
                                true
                            }
                        }
                    }
                } finally {
                    handoffSubmissionInFlight = false
                }
            }
        }
    }
    val mcpServers by mcpRegistry.servers.collectAsStateWithLifecycle()
    val boundMcpIds = remember(state.currentAssistant) {
        state.currentAssistant?.let(mcpAssistantRepository::parseMcpServerIds).orEmpty()
    }
    val boundMcpServers = remember(mcpServers, boundMcpIds) {
        mcpServers.filter { it.enabled && it.id in boundMcpIds }
    }
    var showMcpSources by remember(state.currentSessionId) { mutableStateOf(false) }
    var mcpSource by remember(state.currentSessionId) { mutableStateOf<Pair<McpServerConfig, McpContentBrowserKind>?>(null) }
    if (showMcpSources) {
        MuseDialog(
            title = stringResource(R.string.mcp_chat_sources),
            onDismissRequest = { showMcpSources = false },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    boundMcpServers.forEach { server ->
                        Text(server.name, style = MaterialTheme.typography.titleSmall)
                        MuseActionSheetRow(text = stringResource(R.string.mcp_resource_browser)) {
                            showMcpSources = false
                            mcpSource = server to McpContentBrowserKind.RESOURCES
                        }
                        MuseActionSheetRow(text = stringResource(R.string.mcp_prompt_browser)) {
                            showMcpSources = false
                            mcpSource = server to McpContentBrowserKind.PROMPTS
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { showMcpSources = false },
        )
    }
    mcpSource?.let { (server, kind) ->
        McpContentBrowser(
            server = server,
            kind = kind,
            registry = mcpRegistry,
            onDismiss = { mcpSource = null },
            onDraft = { text ->
                val previousInput = viewModel.state.value.input
                viewModel.updateInput(listOf(previousInput, text).filter(String::isNotBlank).joinToString("\n\n"))
                mcpSource = null
            },
        )
    }
    val accountState by settings.accountStateFlow.collectAsStateWithLifecycle(initialValue = io.zer0.muse.data.AccountState())
    // Phase 4: 当前选中的气泡皮肤;未选中/皮肤非法时为 null,MessageBubble 保持既有外观。
    // 插件皮肤来自已安装 ui-skin 插件(每次读取重新校验),插件禁用/卸载后 store 自动回退内置 default。
    val pluginSkinSource: io.zer0.muse.ui.theme.PluginSkinSource = koinInject()
    val bubbleSkinStore =
        remember(context, pluginSkinSource) {
            io.zer0.muse.ui.theme.BubbleSkinStore(context, pluginSkinSource)
        }
    val bubbleSkin by bubbleSkinStore.selectedSkinFlow.collectAsStateWithLifecycle(initialValue = null)
    val proactiveSessionPreferences: io.zer0.muse.proactive.ProactiveSessionPreferenceRepository = koinInject()
    var proactiveSessionMuted by remember(effectiveSessionId) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(effectiveSessionId, proactiveSessionPreferences) {
        val id = effectiveSessionId ?: return@LaunchedEffect
        resultOf { proactiveSessionPreferences.observeMuted(id).collect { proactiveSessionMuted = it } }
            .onError { _, error -> Logger.w("ChatScreen", "Could not read the conversation's proactive setting", error) }
    }
    val proactiveChange = key(effectiveSessionId) { rememberListAction() }
    val proactiveTogglePresentation = ProactiveSessionMutePresentation.of(
        muted = proactiveSessionMuted != false,
        hasSession = effectiveSessionId != null && proactiveSessionMuted != null,
    )
    // 会话级浏览器注册表：UI 只观察已实际创建的 session manager，避免新会话
    // 在 Compose 期间产生副作用并在标题栏显示“未启动”入口。
    val browserRegistry: io.zer0.muse.tools.BrowserManagerRegistry = koinInject()
    val activeBrowserSessions by browserRegistry.activeSessionIds.collectAsStateWithLifecycle()
    // Agent 使用 agentSessionId，普通聊天使用 currentSessionId，避免会话串页。
    val browserSessionId = if (isAgentMode) state.agentSessionId else state.currentSessionId
    val currentBrowserManager =
        remember(browserSessionId, activeBrowserSessions) {
            browserSessionId?.let(browserRegistry::getIfActive)
        }
    // v1.0.75 fix (用户反馈): Markdown 格式工具条整条移除,不再有富文本开关

    // v1.0.4 (P3-4): 性能模式 — 通过 MessagePaginator 对 messages 做内存级分页,
    // LazyColumn 只渲染最近 N 条,上滑到顶时扩展下一页(纯本地内存分页);
    // 全部展开后再上滑才触发 DB loadMoreHistory。
    // 关闭时 visibleMessages == messages,行为与原有逻辑完全一致。
    val performanceMode = state.chatPreferences.performanceMode
    // 分页和数量提示只统计真正可渲染的消息，空 assistant / 内部协议壳不应占用配额。
    var paginatorPageCount by rememberSaveable { mutableStateOf(1) }
    // B7-03: 会话内未读状态
    // 切换会话 / 关闭性能模式时重置分页计数
    LaunchedEffect(effectiveChatSessionId(state)) {
        paginatorPageCount = 1
    }
    LaunchedEffect(performanceMode) {
        if (!performanceMode) paginatorPageCount = 1
    }
    // v2.x: 上下文分隔线的展开状态（默认收起 —— 压缩后应当看起来像"从新上下文继续"）。
    // 按会话记忆：切换会话后回到默认收起，而不是沿用上一个会话的展开状态。
    var contextDividerExpanded by remember(state.currentSessionId, state.agentSessionId) {
        mutableStateOf(false)
    }
    // v2.x: 流式输出时 messages 一秒会变很多次,同一对 (hidden, total) 重复打了几十行。
    // 这条日志本身有用(诊断「某些消息为什么不显示」),所以只去重、不删。
    val chatRenderLogGate = remember { ChatRenderLogGate() }
    val branchIndex = remember(conversationTree) {
        lazy(LazyThreadSafetyMode.NONE) { conversationTree.buildBranchInfoIndex() }
    }
    val sessionPlans = remember(state.agentPlans, effectiveSessionId) {
        state.agentPlans.values.filter { it.sessionId == effectiveSessionId && it.steps.isNotEmpty() }
    }
    val plansByMessageId = remember(sessionPlans) {
        sessionPlans.groupBy { it.messageId }
    }
    val planMessageIds = plansByMessageId.keys
    val nonNullPlanMessageIds = remember(planMessageIds) { planMessageIds.filterNotNull().toSet() }
    val preferences = state.chatPreferences
    val messagePreferences = remember(preferences) { preferences.forReading() }
    val showToolCallDetails = messagePreferences.showToolCallDetails
    val showReasoning = messagePreferences.showReasoning
    val showTokenStats = preferences.showProcess && state.tokenEstimateEnabled
    val taskCardOwnerIds = state.taskCards.keys
    val traceReceipts = remember(messages, showToolCallDetails, showReasoning, state.selectionMode) {
        if (state.selectionMode || (!showToolCallDetails && !showReasoning)) emptyMap()
        else toolReceiptParents(messages, includeOperations = showToolCallDetails, includeReasoning = showReasoning)
    }
    val traceIndex = remember(traceReceipts, nonNullPlanMessageIds, branchIndex, state.selectionMode, showToolCallDetails) {
        val multiBranchIds = branchIndex.value.entries
            .asSequence()
            .filter { it.value.branchCount > 1 }
            .mapTo(hashSetOf()) { it.key }
        // When operations are hidden, a visible thought cannot take an actionable receipt with it.
        val requiredCards = if (showToolCallDetails) emptySet() else traceReceipts.values.asSequence()
            .flatten().filter { it.hasEssentialToolResult() }.mapTo(hashSetOf()) { it.id.toString() }
        buildChatReplyTraceIndexFromParents(
            receiptsByOwner = traceReceipts,
            pinnedReceiptIds = nonNullPlanMessageIds + multiBranchIds + requiredCards,
        )
    }
    val traceOwnerByHiddenReceipt = traceIndex.ownerByHiddenReceipt
    val recoverySpace by viewModel.restartRecoverySpace.collectAsStateWithLifecycle()
    val noteAssistant = state.currentAssistant?.id ?: "default"
    val taskNotes by key(effectiveSessionId, recoverySpace, noteAssistant, messageReviewRestoreRevision) {
        remember {
            handoffSessions.taskNotes.observe(
                effectiveSessionId.orEmpty(), noteAssistant, recoverySpace.orEmpty(), false, io.zer0.common.ProcessWriteGate.generation,
            )
        }.collectAsStateWithLifecycle(initialValue = emptyMap())
    }
    val interruptedReply = remember(messages, preferences) { restartRecoveryTarget(messages, preferences) }
    val recoveryNote = interruptedReply?.takeUnless { isStreaming || changingConversation }?.let {
        restartRecoveryNote(state, it, it.reply, recoverySpace)
    }
    val recoveryNoteOwner = interruptedReply?.reply?.id.takeIf { recoveryNote != null }
    val chatWindow = remember(
        recoveryNoteOwner,
        nonNullPlanMessageIds,
        messages,
        branchIndex,
        paginatorPageCount,
        performanceMode,
        isAgentMode,
        state.isAgentMode,
        state.isSwitchingSession,
        state.contextCheckpointBoundaryId,
        contextDividerExpanded,
        showToolCallDetails,
        preferences.showProcess,
        messagePreferences,
        traceIndex,
        taskCardOwnerIds,
    ) {
        if (isAgentMode && !state.isAgentMode && !state.isSwitchingSession) {
            io.zer0.muse.perf.ChatMessageWindowResult(
                visible = emptyList(),
                allRenderableCount = 0,
                projectedRenderableCount = 0,
                byId = emptyMap(),
            )
        } else {
            ChatMessageWindow.project(
                messages = messages,
                pageSize =
                if (performanceMode) {
                    MessagePaginator.DEFAULT_PAGE_SIZE * paginatorPageCount
                } else {
                    Int.MAX_VALUE
                },
                isRenderable = { message ->
                    message.id == recoveryNoteOwner || isRenderableChatWindowMessage(
                        message = message,
                        showToolCallDetails = showToolCallDetails,
                        showProcess = preferences.showProcess,
                        planMessageIds = nonNullPlanMessageIds,
                        traceIndex = traceIndex,
                        taskCardOwnerIds = taskCardOwnerIds,
                        hasMultipleBranches = (branchIndex.value[message.id.toString()]?.branchCount ?: 1) > 1,
                        baseRenderable = {
                            isRenderableChatMessage(message, showToolCallDetails || message.needsToolCard(preferences.showProcess), messagePreferences)
                        },
                    )
                },
                boundaryMessageId = state.contextCheckpointBoundaryId,
                includeBeforeBoundary = contextDividerExpanded,
            )
        }
    }
    val visibleMessages = chatWindow.visible
    val latestVisibleMessages by rememberUpdatedState(visibleMessages)
    val streamingTableMessage = visibleMessages.lastOrNull()?.takeIf { isStreaming }
    val canExportConversationTable = !changingConversation && !isAgentMode && !isMiniPhoneSurface && !state.selectionMode
    val saveConversationTable = rememberChatTableExport(effectiveSessionId.takeIf { canExportConversationTable }) { source ->
        canExportConversationTable && canExportChatTable(source, streamingTableMessage) &&
            latestVisibleMessages.any { it.id == source.id && it.content == source.content && it.role == source.role }
    }
    val playNextUnplayedVoice: (String) -> Unit =
        remember(voiceMessageStore, voicePlaybackController) {
            fun advanceFrom(finishedMsgId: String) {
                val currentMsgs = latestVisibleMessages
                val startIdx = currentMsgs.indexOfFirst { it.id.toString() == finishedMsgId }
                if (startIdx < 0) return
                val played = voicePlaybackController.state.playedUris
                currentMsgs
                    .drop(startIdx + 1)
                    .asSequence()
                    .filter { it.role != MessageRole.USER }
                    .mapNotNull { candidate ->
                        val nextUri = candidate.voiceUri?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        if (nextUri in played) return@mapNotNull null
                        val nextFile = voiceMessageStore.resolve(nextUri) ?: return@mapNotNull null
                        Triple(candidate.id.toString(), nextUri, nextFile)
                    }
                    .firstOrNull()
                    ?.let { (nextId, nextUri, nextFile) ->
                        voicePlaybackController.toggle(nextUri, nextFile) {
                            advanceFrom(nextId)
                        }
                    }
            }
            ::advanceFrom
        }
    val renderableMessageCount = chatWindow.allRenderableCount
    val projectedRenderableCount = chatWindow.projectedRenderableCount
    val hiddenShells = messages.size - renderableMessageCount
    if (chatRenderLogGate.shouldLog(hiddenShells, messages.size)) {
        Logger.d(
            "ChatRender",
            "hidden non-renderable messages=$hiddenShells, total=${messages.size}, " +
                "session=${state.currentSessionId ?: state.agentSessionId ?: "none"}",
        )
    }

    // v1.0.74 fix (前端审计 1.1): 消息区在 LazyColumn 的起始全局索引。
    // 消息前后有条件插入的额外 item(agent_mode_hint/load_more/shimmer/subagent_task_list 等),
    // v2.x: 上下文分隔线的锚点消息 id —— 只在收起状态下可见列表的第一条上画线。
    // 展开时老消息全部显示，线就不再需要（用户已经能看到原文）。
    val boundaryIdForRender: String? =
        state.contextCheckpointBoundaryId?.takeIf { !contextDividerExpanded }
    // 所有"消息局部索引 ↔ 全局索引"换算必须加这个偏移,否则 isAtBottom/滚动定位全错位。
    val messageStartIndex =
        run {
            var idx = 0
            val showAgentHint =
                !state.weakToolHint.isNullOrEmpty() || !state.agentModeHint.isNullOrEmpty()
            if (showAgentHint) idx++
            if (state.isLoadingMore || state.hasMoreHistory) idx++
            if (state.pinnedMessageContent != null) idx++
            idx
        }

    val cardRenderedByTaskCard = remember(visibleMessages, state.taskCards) {
        toolMessageIdsCoveredByTaskCards(visibleMessages, state.taskCards.keys) -
            inlineDeliverableMessageIds(visibleMessages)
    }

    // v0.48: 派生状态 — isAtBottom 判断列表是否在底部(用户没往上滚)
    // v1.52: 收紧阈值 — 仅当最后一项的底部在视口内才算"在底部",
    //        避免"部分可见=在底部"导致流式增量把用户拉回底部。
    // v1.0.4 (P3-4): 性能模式下用 visibleMessages(实际渲染列表)判断,而非 messages。
    val latestMessageId = messages.lastOrNull()?.id
    val latestReplyId = remember(messages, preferences) { latestActionableAssistantReply(messages, preferences)?.id }
    val latestUserMessageId = messages.lastOrNull { it.role == MessageRole.USER }?.id
    val blocksLatestReplyAction = state.streamState.toolRecovery.any {
        it.blocksReplyAction(latestMessageId?.toString(), latestUserMessageId?.toString())
    }
    val blocksLatestContinuation = state.streamState.toolRecovery.any {
        it.blocksReplyAction(latestReplyId?.toString(), latestUserMessageId?.toString())
    }
    fun blocksReplyActionNow(assistantId: Uuid?, questionId: Uuid?): Boolean =
        viewModel.snapshot.streamState.toolRecovery.any {
            it.blocksReplyAction(assistantId?.toString(), questionId?.toString())
        }
    val standaloneAssistantIds = remember(conversationTree.standaloneAssistantNodes) {
        conversationTree.standaloneAssistantNodes.mapNotNullTo(HashSet()) { it.currentVariant?.id }
    }
    val regexDisplay = rememberChatRegexDisplay(
        effectiveSessionId.takeUnless { isAgentMode || state.isSwitchingSession },
        state.currentAssistant, visibleMessages, latestMessageId.takeIf { isStreaming },
    )
    val readingCount = remember(effectiveSessionId) { mutableIntStateOf(0) }
    val pageSelection = remember(effectiveSessionId, state.currentAssistant?.id) { ConversationTextSelection() }
    val selectedRow = pageSelection.snapshot
    if (selectedRow != null) {
        val switchedVersion = selectedRow.versionId.isNotEmpty() && visibleMessages.any {
            it.variantGroupId?.toString() == selectedRow.versionId && it.id.toString() != selectedRow.messageId
        }
        if (changingConversation || switchedVersion || state.selectionMode) {
            androidx.compose.runtime.SideEffect { pageSelection.close() }
        } else {
            ConversationSelectionPanel(pageSelection)
        }
    }
    var userScrolledUp by rememberSaveable(effectiveSessionId) { mutableStateOf(false) }
    // While a reader is inside the live tail, keep its one-row identity through publication.
    // Re-evaluate on a new message or conversation, never on each token or selection handle move.
    val keepLiveRow = remember(effectiveSessionId, latestMessageId, isStreaming) {
        latestMessageId?.takeIf { !isStreaming && (userScrolledUp || readingCount.intValue > 0 || pageSelection.active) }
    }
    val renderRows by
        remember(
            visibleMessages,
            keepLiveRow,
            selectedRow,
            isStreaming,
            showToolCallDetails,
            messagePreferences,
            state.taskCards,
            state.selectionMode,
            state.isTranslating,
            state.translatingMessageId,
            showTokenStats,
            state.isSwitchingSession,
            latestMessageId,
            latestReplyId,
            blocksLatestContinuation,
            blocksLatestReplyAction,
            effectiveSessionId,
            state.currentAssistant?.id,
            state.currentAssistant?.regexRulesJson,
            isAgentMode,
            standaloneAssistantIds,
            recoveryNoteOwner,
            branchIndex,
            traceIndex,
        ) {
            derivedStateOf {
                val lastVisibleMessageId = visibleMessages.lastOrNull()?.id
                visibleMessages.flatMapIndexed { messageIndex, message ->
                    val displayBody = regexDisplay.bodyOf(message)
                    val hasRichContent =
                        message.toolCallInfo != null ||
                            !message.toolCalls.isNullOrEmpty() ||
                            state.taskCards[message.id.toString()] != null || message.id.toString() in traceIndex.receiptsByOwner
                    ChatMessageRenderRows.project(
                        message = message,
                        isStreaming = isStreaming,
                        hasRichContent = hasRichContent,
                        messageIndex = messageIndex,
                        isLastMessage = message.id == lastVisibleMessageId,
                        allowSplitting = !state.selectionMode && message.id != keepLiveRow && message.id != recoveryNoteOwner &&
                            !(selectedRow?.keepWhole == true && selectedRow.messageId == message.id.toString()),
                        displayBody = displayBody,
                        hasRenderableFooter =
                        !ChatMessageRenderRows.needsFooterDecision(
                            message = message,
                            isStreaming = isStreaming,
                            hasRichContent = hasRichContent,
                            displayBody = displayBody,
                        ) ||
                            ChatMessageRenderRows.hasRenderableFooter(
                                ChatMessageRenderRows.FooterFacts(
                                    message = message,
                                    isStreaming = isStreaming,
                                    isTranslating =
                                    state.isTranslating &&
                                        state.translatingMessageId == message.id,
                                    isLastAssistant =
                                    message.id == lastVisibleMessageId &&
                                        message.role == MessageRole.ASSISTANT &&
                                        message.id !in standaloneAssistantIds,
                                    chatPreferences = messagePreferences,
                                    showsModelName = messagePreferences.showModelName || messagePreferences.showReasoningReceipt,
                                    showsTokenStats = message.id == lastVisibleMessageId && showTokenStats,
                                    branchCount = branchIndex.value[message.id.toString()]?.branchCount ?: 1,
                                    canContinue = message.id == latestReplyId &&
                                        message.id !in standaloneAssistantIds && !blocksLatestContinuation &&
                                        canContinueGeneration(isStreaming || state.isSwitchingSession, message),
                                ),
                            ),
                    )
                }
            }
        }
    val jumpRailAnchors by remember(renderRows, traceOwnerByHiddenReceipt, messageStartIndex) {
        derivedStateOf {
            JumpRailAnchors(renderRows.mapIndexedNotNull { index, row ->
                val message = row.message ?: return@mapIndexedNotNull null
                if (message.id.toString() in traceOwnerByHiddenReceipt) return@mapIndexedNotNull null
                JumpRailAnchor(
                    index = messageStartIndex + index,
                    key = row.key,
                    replacementKey = message.variantGroupId?.toString() ?: message.id.toString(),
                )
            })
        }
    }
    val latestJumpRailAnchors by rememberUpdatedState { jumpRailAnchors }
    val isAtBottom by remember(
        visibleMessages.size,
        visibleMessages.lastOrNull()?.id,
        messageStartIndex,
        renderRows.size,
    ) {
        derivedStateOf {
            if (visibleMessages.isEmpty()) return@derivedStateOf true
            // v2.4.5 fix: 不能再前滚即视为已在底部。消息区尾部会插入 shimmer(思考/工具
            // 执行)/图片视频占位/子代理任务卡等尾随项,旧判定要求"最后可见项恰好是最后
            // 一条消息",这些项一出现就恒为 false —— 明明已在底部却判定没到底,进而把
            // userScrolledUp 锁死、停止自动跟随(用户反馈:每次回复都要手动滑到底)。
            if (!listState.canScrollForward) return@derivedStateOf true
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf false
            val viewportEnd = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.afterContentPadding
            // 最后可见项到达/越过消息区末条(容纳尾随项),且其底部在视口底部附近。
            // v1.0.74 fix (前端审计 1.1): 原实现 lastVisible.index == visibleMessages.lastIndex
            // 用全局索引比局部索引,agent_hint/load_more 等额外 item 存在时恒 false。
            lastVisible.index >= messageStartIndex + renderRows.lastIndex &&
                (lastVisible.offset + lastVisible.size) <= viewportEnd + 150
        }
    }

    val historyDemand = remember(effectiveSessionId) { ChatHistoryPagingDemand() }
    val ordinaryMessagePanels = !changingConversation && onBack != null && resolvedSurface == ChatSurface.FULL
    val canUseQuickMessageLibrary = ordinaryMessagePanels && effectiveSessionId != null &&
        currentTaskSession?.let { !it.archived && it.deletedAt == null && !it.externalA2aSession && !it.isAgentSession && !it.isMiniPhone } == true
    val messagePanels = remember(effectiveSessionId, ordinaryMessagePanels, state.currentAssistant?.id) {
        ChatMessagePanelsState()
    }
    if (ordinaryMessagePanels && effectiveSessionId != null) {
        ChatMessagePanels(
            panels = messagePanels,
            viewModel = viewModel,
            state = state,
            sessionId = effectiveSessionId,
            conversationTree = conversationTree,
            canUseQuickMessages = canUseQuickMessageLibrary,
            onLocate = historyDemand::navigate,
        )
    }
    var favoriteReturn by remember(effectiveSessionId) { mutableStateOf<FavoriteReturnAnchor?>(null) }
    val earlierRequested by historyDemand.earlierRequested.collectAsStateWithLifecycle()
    val historyScrollConnection = remember(historyDemand, listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    favoriteReturn = null
                    if (available.y > 0f) userScrolledUp = true
                    historyDemand.userScroll(towardsEarlier = available.y > 0f)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    userScrolledUp = readingAfterScroll(userScrolledUp, consumed.y + available.y, listState.canScrollForward)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(
                consumed: androidx.compose.ui.unit.Velocity,
                available: androidx.compose.ui.unit.Velocity,
            ): androidx.compose.ui.unit.Velocity {
                if (consumed.y < 0f && !listState.canScrollForward) userScrolledUp = false
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }
    LaunchedEffect(listState, historyDemand) {
        snapshotFlow { listState.isScrollInProgress }.drop(1).collect { scrolling ->
            if (!scrolling) historyDemand.finishScroll(atEarlierEdge = listState.firstVisibleItemIndex == 0)
        }
    }

    // 以可见消息定位翻页位置。新增历史、顶部卡片和长文拆行都会改变行号。
    fun captureHistoryPosition(): Pair<JumpRailAnchor, Int>? {
        val anchors = latestJumpRailAnchors()
        return listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
            if (item.size <= 0) return@firstNotNullOfOrNull null
            val key = item.key as? String ?: return@firstNotNullOfOrNull null
            anchors.find(key)?.let { it to -item.offset }
        }
    }
    data class HistoryPosition(val anchor: Pair<JumpRailAnchor, Int>?, val revision: Long)
    fun historyPosition() = HistoryPosition(captureHistoryPosition(), historyDemand.capture())

    fun restoreHistoryPosition(position: HistoryPosition?) {
        val saved = position ?: return
        val (anchor, offset) = saved.anchor ?: return
        val live = viewModel.snapshot
        if (!historyDemand.mayRestore(saved.revision) || listState.isScrollInProgress || jumpRailActive ||
            live.isSwitchingSession || live.targetMessageId != null || effectiveChatSessionId(live) != effectiveSessionId
        ) return
        val current = latestJumpRailAnchors().resolve(anchor) ?: return
        listState.requestScrollToItem(current.index, offset)
    }
    var savedHistoryPosition by remember(effectiveSessionId) { mutableStateOf<HistoryPosition?>(null) }
    val loadMoreTrigger by remember(
        effectiveSessionId,
        state.hasMoreHistory,
        state.isLoadingMore,
        state.isStreaming,
        state.isSwitchingSession,
        messages.isNotEmpty(),
        performanceMode,
        visibleMessages.size,
        projectedRenderableCount,
    ) {
        derivedStateOf {
            state.hasMoreHistory &&
                !jumpRailActive &&
                !state.isLoadingMore &&
                !state.isStreaming &&
                !state.isSwitchingSession &&
                messages.isNotEmpty() &&
                listState.firstVisibleItemIndex == 0 &&
                // v1.0.4 (P3-4): 性能模式下仅当 visibleMessages 已覆盖全部 messages 时才触发 DB 加载,
                // 否则由 paginatorLoadMoreTrigger 先扩展内存分页
                (!performanceMode || visibleMessages.size >= projectedRenderableCount)
        }
    }
    LaunchedEffect(effectiveSessionId, loadMoreTrigger, earlierRequested) {
        if (loadMoreTrigger && earlierRequested && historyDemand.claimEarlier()) {
            savedHistoryPosition = historyPosition()
            viewModel.loadMoreHistory(automatic = true)
        }
    }
    // B7-03: 到底自动标记已读
    LaunchedEffect(isAtBottom, messages.lastOrNull()?.id) {
        if (isAtBottom) viewModel.markSessionRead()
    }
    // v1.0.4 (P3-4): 性能模式内存分页触发 — 到达顶部且 messages 还有未渲染的更早消息时,
    // 扩展 paginatorPageCount(纯本地内存分页,不查 DB)。扩展后通过 scrollToItem 保持视觉位置不跳。
    val paginatorLoadMoreTrigger by remember(
        effectiveSessionId,
        performanceMode,
        projectedRenderableCount,
        visibleMessages.size,
        state.isStreaming,
        state.isSwitchingSession,
    ) {
        derivedStateOf {
            performanceMode &&
                projectedRenderableCount > visibleMessages.size &&
                !jumpRailActive &&
                !state.isStreaming &&
                !state.isSwitchingSession &&
                listState.firstVisibleItemIndex == 0
        }
    }
    val latestPaginatorLoadMore by rememberUpdatedState { paginatorLoadMoreTrigger && earlierRequested }
    LaunchedEffect(effectiveSessionId) {
        snapshotFlow { latestPaginatorLoadMore() }.filter { it }.collect {
            if (!historyDemand.claimEarlier()) return@collect
            val position = historyPosition()
            val previousSize = latestVisibleMessages.size
            paginatorPageCount++
            val expanded = withTimeoutOrNull(1000L) {
                snapshotFlow { latestVisibleMessages.size }.first { it > previousSize }
            }
            if (expanded != null) restoreHistoryPosition(position)
        }
    }
    // 数据库分页完成，也要扩大内存窗口才能露出新加载的历史。
    LaunchedEffect(effectiveSessionId, state.lastHistoryLoadCount) {
        if (state.lastHistoryLoadCount > 0) {
            val position = savedHistoryPosition
            if (performanceMode) {
                paginatorPageCount++
                val targetSize = projectedRenderableCount.coerceAtMost(MessagePaginator.DEFAULT_PAGE_SIZE * paginatorPageCount)
                withTimeoutOrNull(1000L) {
                    snapshotFlow { latestVisibleMessages.size }.first { it >= targetSize }
                }
            }
            if (savedHistoryPosition === position) {
                restoreHistoryPosition(position)
                savedHistoryPosition = null
            }
            viewModel.clearHistoryLoadCount()
        }
    }
    // v2.6.7: 去掉“草稿已恢复”toast 与输入栏「草稿」标签。
    // 用户的原话是：不要任何提示，也不要做特意的回复，把内容持久化就行。
    // 输入框里有字就当字摆着 —— 那本来就是用户自己打的，没必要提醒他。

    // v2.2.1: Agent 页面重新进入后,等消息与布局就绪,一次性恢复到离开前的位置。
    // 消息异步加载/列表晚于组合创建时,仅靠 rememberLazyListState 的初始值会落错位置。
    var agentScrollRestored by remember { mutableStateOf(false) }
    var locatedRowKey by remember(effectiveSessionId) { mutableStateOf<String?>(null) }
    val locationCue = rememberChatMessageLocationCue(locatedRowKey?.takeIf { state.highlightedMessageId != null })

    // The message projection and rendered list can update on different frames after a version change.
    val currentLocationMessages by rememberUpdatedState(messages)
    val currentLocationRows by rememberUpdatedState(renderRows)
    val currentTraceOwnerByReceipt by rememberUpdatedState(traceOwnerByHiddenReceipt)
    val currentVisibleLocationMessages by rememberUpdatedState(visibleMessages)
    val currentMessageStartIndex by rememberUpdatedState(messageStartIndex)
    val locationLifecycle = LocalLifecycleOwner.current.lifecycle
    val locationLifecycleState by locationLifecycle.currentStateAsState()
    val locationResumed = locationLifecycleState == Lifecycle.State.RESUMED
    LaunchedEffect(favoriteReturn, locationResumed) {
        val anchor = favoriteReturn ?: return@LaunchedEffect
        if (!locationResumed) return@LaunchedEffect
        fun current() = favoriteReturn === anchor && historyDemand.mayRestore(anchor.revision) &&
            locationLifecycle.currentState == Lifecycle.State.RESUMED && !jumpRailActive &&
            viewModel.isMessageLocationCurrent(anchor.request) && viewModel.messageLocation.value == null &&
            viewModel.snapshot.targetMessageId == null &&
            viewModel.snapshot.favoriteStorageIds[anchor.request.displayId] == anchor.request.favoriteAddress
        try {
            if (anchor.load(viewModel, ::current) && current()) {
                if (performanceMode) {
                    val pageSize = MessagePaginator.DEFAULT_PAGE_SIZE
                    paginatorPageCount = maxOf(paginatorPageCount, (viewModel.messages.value.size + pageSize - 1) / pageSize)
                }
                // 只接受真实渲染行，不把折叠的回执改投父项，也不经搜索定位的上下文兜底。
                val row = withTimeoutOrNull(5000L) {
                    snapshotFlow {
                        anchor.row(currentLocationRows, currentMessageStartIndex, currentTraceOwnerByReceipt.keys)
                            ?.takeIf { listState.layoutInfo.totalItemsCount > it.index }
                    }.first { it != null }
                }
                if (row != null && current() && !listState.isScrollInProgress &&
                    row == anchor.row(currentLocationRows, currentMessageStartIndex, currentTraceOwnerByReceipt.keys)
                ) {
                    listState.scrollToItem(row.index)
                    if (current() && listState.layoutInfo.visibleItemsInfo.any { it.key == row.key && it.size > 0 }) {
                        userScrolledUp = listState.canScrollForward
                    }
                }
            }
        } finally {
            // 暂停期间保留尚未落位的请求，手势取消滚动时则恢复正常跟随判断。
            if (favoriteReturn === anchor && locationLifecycle.currentState == Lifecycle.State.RESUMED) favoriteReturn = null
        }
    }
    LaunchedEffect(state.targetMessageId, state.searchHighlightQuery, effectiveSessionId, locationResumed) {
        val targetId = state.targetMessageId ?: return@LaunchedEffect
        if (!locationResumed || targetId.isBlank()) return@LaunchedEffect
        historyDemand.navigate()

        val targetIndex =
            withTimeoutOrNull(5000L) {
                if (performanceMode) {
                    val loaded = snapshotFlow { currentLocationMessages }.first { list -> list.any { it.id.toString() == targetId } }
                    val pageSize = MessagePaginator.DEFAULT_PAGE_SIZE
                    val requiredPages = (loaded.size + pageSize - 1) / pageSize
                    paginatorPageCount = maxOf(paginatorPageCount, requiredPages)
                }
                snapshotFlow {
                    val effectiveTargetId = currentTraceOwnerByReceipt[targetId] ?: targetId
                    currentVisibleLocationMessages.indexOfFirst { it.id.toString() == effectiveTargetId }
                }
                    .first { it >= 0 }
            }
        if (targetIndex == null || targetIndex < 0) {
            if (viewModel.snapshot.targetMessageId == targetId && effectiveChatSessionId(viewModel.snapshot) == effectiveSessionId) {
                viewModel.cancelMessageLocation()
                viewModel.locateChatMessage(targetId, state.searchHighlightQuery, showContext = true)
            }
            return@LaunchedEffect
        }
        // 瞬时滚动到目标消息(长会话用动画会卡顿,且跳转场景需即时定位)
        // v1.0.74 fix (前端审计 1.1): 加消息区起始偏移
        val ownerId = currentTraceOwnerByReceipt[targetId]
        val ownerIndex = currentVisibleLocationMessages.indexOfFirst { ownerId != null && it.id.toString() == ownerId }
        val messageIndex = if (ownerIndex >= 0) ownerIndex else targetIndex
        val rows = currentLocationRows
        val firstRow = ChatRenderRowIndex.firstRowForMessage(rows, messageIndex)
        val query = state.searchHighlightQuery
        val targetRowIndex = if (!query.isNullOrBlank()) {
            rows.indexOfFirst { it.messageIndex == messageIndex && it.chunk?.text?.contains(query, ignoreCase = true) == true }
                .takeIf { it >= 0 } ?: firstRow
        } else {
            firstRow
        }
        val rowKey = rows.getOrNull(targetRowIndex)?.key ?: return@LaunchedEffect
        listState.scrollToItem(currentMessageStartIndex + targetRowIndex)
        val live = viewModel.snapshot
        if (live.targetMessageId != targetId || live.searchHighlightQuery != query ||
            live.isSwitchingSession || effectiveChatSessionId(live) != effectiveSessionId ||
            locationLifecycle.currentState != Lifecycle.State.RESUMED
        ) return@LaunchedEffect
        userScrolledUp = listState.canScrollForward
        agentScrollRestored = true
        locatedRowKey = rowKey
        viewModel.consumeTargetMessage()
    }
    // v2.0: 自动跟随改用"最后一条用户消息 id 变化"判定 —— 旧实现要求采样瞬间最后一条是 USER,
    // 用户消息与助手占位在两个采样点之间先后落地时会漏判,表现为发完消息列表停在上一条位置。
    var lastSeenUserMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    // v2.0: 会话切换时重置跟踪基线,避免把新会话直接拽到底部。
    var trackedSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    // 审计修复 (8.5): 多选删除确认对话框
    var selectedForDeletion by remember(effectiveSessionId) { mutableStateOf<Set<String>?>(null) }
    var firstCompositionDone by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.isAgentMode, state.isSwitchingSession, visibleMessages.size) {
        if (!state.isAgentMode || agentScrollRestored || state.isSwitchingSession || viewModel.snapshot.targetMessageId != null) {
            return@LaunchedEffect
        }
        val target = state.agentListFirstVisibleItemIndex
        if (target < 0 || visibleMessages.isEmpty()) return@LaunchedEffect
        val total =
            withTimeoutOrNull(2_000L) {
                snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > 0 }
            } ?: return@LaunchedEffect
        agentScrollRestored = true
        val targetRow =
            renderRows.getOrNull(target)?.messageIndex?.let { messageIndex ->
                ChatRenderRowIndex.firstRowForMessage(renderRows, messageIndex)
            } ?: target
        listState.scrollToItem(targetRow.coerceIn(0, total - 1), state.agentListFirstVisibleItemScrollOffset)
        // 不在底部时视为"用户停留处",避免新消息/流式增量又把列表拽回底部
        userScrolledUp = listState.canScrollForward
    }

    val latestAtBottom by rememberUpdatedState(isAtBottom)
    // Follow a moving keyboard or resized attachment tray from measured insets, without a second tween.
    LaunchedEffect(listState, effectiveSessionId, favoriteReturn, pageSelection) {
        if (favoriteReturn != null) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            info.viewportSize.height to info.afterContentPadding
        }.drop(1).collect {
            if (userScrolledUp || pageSelection.active || readingCount.intValue > 0 || listState.isScrollInProgress || jumpRailActive ||
                state.selectionMode || state.isSwitchingSession || !state.chatPreferences.autoScrollToBottom ||
                viewModel.snapshot.targetMessageId != null || viewModel.citationPreview.value != null ||
                !firstCompositionDone || trackedSessionId != effectiveSessionId
            ) return@collect
            val layout = listState.layoutInfo
            if (layout.totalItemsCount > 0 && listState.canScrollForward) {
                listState.requestScrollToItem(layout.totalItemsCount - 1, Int.MAX_VALUE / 2)
            }
        }
    }
    val runningToolReplies by viewModel.runningToolReplies.collectAsStateWithLifecycle(initialValue = emptyMap())
    val runningToolReply = effectiveSessionId?.let(runningToolReplies::get)?.takeIf { (generationId, requestId) ->
        val visibleProcessGeneration = state.streamState.replyProcessGenerationId.takeIf {
            messages.any { message -> message.id == state.streamState.replyProcessOwnerId }
        }
        !isAgentMode && isStreaming && !changingConversation && !state.selectionMode &&
            !io.zer0.common.ProcessWriteGate.restoring && (visibleProcessGeneration == null || visibleProcessGeneration == generationId) &&
            requestId == messages.lastOrNull { it.role == MessageRole.USER }?.id?.toString() &&
            state.pendingToolApprovals.none { approval -> approval.sessionId == effectiveSessionId }
    }?.second
    val latestRenderRowCount by rememberUpdatedState(renderRows.size + if (runningToolReply != null) 1 else 0)
    LaunchedEffect(listState, favoriteReturn, effectiveSessionId, pageSelection) {
        if (favoriteReturn != null) return@LaunchedEffect
        snapshotFlow {
            val last = latestVisibleMessages.lastOrNull()
            ChatFollowSignal(
                sessionId = effectiveChatSessionId(state),
                switchingSession = state.isSwitchingSession,
                autoScroll = state.chatPreferences.autoScrollToBottom,
                streaming = state.isStreaming,
                rowCount = latestRenderRowCount,
                tailId = last?.id,
                tailBodyLength = last?.content?.length,
                tailReasoningLength = last?.reasoning?.length,
                tailMoodLength = last?.mood?.length,
                bottomPadding = listState.layoutInfo.afterContentPadding,
                viewportHeight = listState.layoutInfo.viewportSize.height,
                idleOverflow = listState.canScrollForward && !listState.isScrollInProgress,
                tailHeight = listState.layoutInfo.visibleItemsInfo.lastOrNull()
                    ?.takeIf { it.index == listState.layoutInfo.totalItemsCount - 1 }?.size,
            )
        }
            .sample(300L)
            .collect { signal ->
                if (state.isSwitchingSession || signal.switchingSession) return@collect
                val sessionId = signal.sessionId
                if (sessionId != effectiveChatSessionId(state)) return@collect
                val msgs = latestVisibleMessages
                val currentLastUserId = msgs.lastOrNull { it.role == MessageRole.USER }?.id?.toString()
                // Opening history establishes the baseline for subsequent sends and preserves the restored position.
                if (!firstCompositionDone || sessionId != trackedSessionId) {
                    firstCompositionDone = true
                    trackedSessionId = sessionId
                    lastSeenUserMessageId = currentLastUserId
                    return@collect
                }
                val isUserSend = currentLastUserId != null && currentLastUserId != lastSeenUserMessageId
                lastSeenUserMessageId = currentLastUserId
                if (msgs.isEmpty() || !signal.autoScroll || !state.chatPreferences.autoScrollToBottom) return@collect
                if (viewModel.citationPreview.value?.sessionId == sessionId && sessionId != null) {
                    userScrolledUp = true
                    return@collect
                }
                if (jumpRailActive || listState.isScrollInProgress || viewModel.snapshot.targetMessageId != null) return@collect
                if (userScrolledUp || pageSelection.active || state.selectionMode || readingCount.intValue > 0) return@collect

                // A user gesture may cancel a scroll mutation. Keep collecting later reply updates.
                launch {
                    if (userScrolledUp || pageSelection.active || readingCount.intValue > 0 || listState.isScrollInProgress) return@launch
                    val info = listState.layoutInfo
                    val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@launch
                    val lastRow = currentMessageStartIndex + latestRenderRowCount - 1
                    if (isUserSend || lastVisible.index < lastRow) {
                        // A new reply or the rows created at finalization may start below the viewport.
                        listState.snapToAbsoluteBottom()
                    } else if (listState.canScrollForward) {
                        val distance = chatTailOverflow(
                            lastVisible.offset, lastVisible.size, info.viewportEndOffset, info.afterContentPadding,
                        )
                        if (distance > 0) listState.animateScrollBy(distance.toFloat())
                    }
                }.join()
            }
    }

    val projectedReply = messages.lastOrNull { it.role == MessageRole.ASSISTANT && it.toolCallInfo == null && it.callReceipt == null }
    val assistantReplyReveal = rememberAssistantReplyReveal(
        conversation = effectiveSessionId,
        enabled = state.chatPreferences.showAssistantReplyBubbles && !state.isSwitchingSession,
        running = isStreaming,
        latestReplyId = projectedReply?.id?.toString(),
        hasStreamingBody = state.chatPreferences.showAssistantReplyBubbles && isStreaming &&
            visibleMessages.lastOrNull()?.let { tail ->
                tail.id == projectedReply?.id && remember(tail.content) { tail.content.hasDisplayableReplyBody() }
            } == true,
        streamedId = visibleMessages.lastOrNull()?.takeIf { isStreaming && it.id == projectedReply?.id }?.id?.toString(),
        canPublish = !isStreaming && state.streamState.phase == ChatStreamPhase.FINISHED,
        cancelled = state.streamState.phase == ChatStreamPhase.INTERRUPTED || state.streamState.phase == ChatStreamPhase.FAILED,
    )
    LaunchedEffect(effectiveSessionId, state.streamState.phase, projectedReply?.id, projectedReply?.content?.length) {
        if (state.streamState.phase != ChatStreamPhase.FINISHED || projectedReply == null) return@LaunchedEffect
        val id = projectedReply.id
        val bodyKeys = renderRows.filter { it.message?.id == id && it.rendersMessageBody }.mapTo(HashSet()) { it.key }
        val layout = listState.layoutInfo
        val bodyInViewport = layout.visibleItemsInfo.any {
            it.key in bodyKeys && it.offset < layout.viewportEndOffset && it.offset + it.size > layout.viewportStartOffset
        }
        Logger.d(
            "ChatRender",
            "reply projected: msg=${id.toString().take(8)} len=${projectedReply.content.length} " +
                "window=${visibleMessages.any { it.id == id }} grouped=${id.toString() in traceOwnerByHiddenReceipt} " +
                "bodyRows=${bodyKeys.size} intersectsViewport=$bodyInViewport " +
                "follow=${state.chatPreferences.autoScrollToBottom && !userScrolledUp && !jumpRailActive} " +
                "tail=${visibleMessages.lastOrNull()?.id == id} atBottom=$latestAtBottom",
        )
    }

    val replyModelNames = remember(state.providers) {
        state.providers.flatMap { it.models }.groupBy { it.id }.mapValues { (_, models) ->
            // 历史消息只记录模型 ID。同 ID 有多个名字时显示原 ID，避免猜测当时的供应商。
            models.map { it.name.trim().ifEmpty { it.id } }.distinct().singleOrNull()
        }
    }
    val replyAssistantName = state.currentAssistant?.takeIf { it.useAssistantName }?.name?.takeIf(String::isNotBlank)

    // v0.51: 观察一次性 toast(模型切换提示等),非空时弹 Toast 并立即清空,避免重组重复弹
    LaunchedEffect(state.toast) {
        state.toast?.let { msg ->
            // M-S7: toast 用 runCatching 包裹,避免弹 toast 异常导致 LaunchedEffect 中断
            runCatching { MuseToast.show(msg) }
            viewModel.clearToast()
        }
    }

    var confirmSystemSpeech by remember(effectiveSessionId, isAgentMode) { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(effectiveSessionId, isAgentMode) { sheetState.asrTipDialogShown = false }
    val composerVoice = key(effectiveSessionId, isAgentMode) {
        rememberComposerVoiceInput(
            config = state.asrConfig,
            currentRecipient = { if (approvalSurfaceActive) viewModel.composerRecipient() else null },
            submit = viewModel::sendComposerSpeech,
            requestSystemSpeech = { launch ->
                val target = viewModel.composerRecipient()
                ioScope.launch {
                    val shown = settings.asrTipShownFlow.first()
                    if (target != null && target == viewModel.composerRecipient()) {
                        if (shown) {
                            launch()
                        } else {
                            confirmSystemSpeech = launch
                            sheetState.asrTipDialogShown = true
                            settings.saveAsrTipShown(true)
                        }
                    }
                }
            },
        )
    }

    // v2.6.7: 模型请求读用户文件 —— 工具侧挂起，这里弹系统选择器把结果交回。
    // 模型不能自己指定路径（SAF 要求用户亲自点选），所以只能走这条请求-响应链路。
    val fileAccessRequest by
        io.zer0.muse.tools.FileAccessRequestBridge.pending.collectAsStateWithLifecycle()
    val fileAccessLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            val request = fileAccessRequest
            if (request != null) {
                if (uri == null) {
                    io.zer0.muse.tools.FileAccessRequestBridge.deliverNoPick(request.id)
                } else {
                    // v2.6.7 fix (AUDIT F11): 读取放到 IO 线程。
                    // 原实现在 ActivityResult 回调里同步读完最多 20 万字符；
                    // ContentResolver 指向云盘 URI 时等于在主线程等网络，可能 ANR。
                    ioScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val result = io.zer0.muse.tools.FileAccessRequestBridge.readPickedFile(context, uri)
                        io.zer0.muse.tools.FileAccessRequestBridge.deliver(request.id, result)
                    }
                }
            }
        }
    LaunchedEffect(fileAccessRequest?.id) {
        val request = fileAccessRequest ?: return@LaunchedEffect
        val types = request.mimeTypes.toTypedArray().ifEmpty { arrayOf("*/*") }
        fileAccessLauncher.launchSafely(types, context)
    }

    // v1.0.30: 发送后自动收起键盘
    val focusManager = LocalFocusManager.current
    // 插件斜杠命令：候选列表 + 执行。结果写回输入框，不写聊天历史。
    val pluginCommandHost = io.zer0.muse.ui.plugin.rememberPluginCommandHost(setInput = viewModel::updateInput)
    val pluginCommandScope = rememberCoroutineScope()

    val pickVisualMedia = rememberVisualAttachmentPicker(
        currentRecipient = viewModel::visualAttachmentRecipient,
        onSelected = { request, uris -> viewModel.pickVisualAttachments(request, uris, context) },
    )

    val pickDocument = rememberDocumentAttachmentPicker(viewModel::visualAttachmentRecipient, viewModel::pickDocument)
    val capturePhoto = rememberCameraAttachmentCapture(
        currentRecipient = viewModel::visualAttachmentRecipient,
        onSelected = { request, uri -> viewModel.pickVisualAttachments(request, listOf(uri), context) },
    )

    // v2.6.6: 通用文件附件 —— 支持音频、PDF 等 PickVisualMedia 选不到的类型。
    // v1.0.74: 聊天背景(聊天/Agent 共用) — 设置页可自定义,背景图铺在消息层下面
    // v2.6.2（用户反馈）: 三层回落 — 会话级 > 助手级 > 全局默认。
    val settingsRepo = org.koin.compose.koinInject<io.zer0.muse.data.SettingsRepository>()
    val scheduleEnabled by settingsRepo.scheduleWorkEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val scheduledSessionId = effectiveChatSessionId(state)?.takeUnless { state.isSwitchingSession }
    val visibleScheduledMessages = remember(pendingMessages, scheduledSessionId) {
        pendingMessages.filter { it.sessionId == scheduledSessionId }.sortedBy { it.sendAtMillis }
    }
    LaunchedEffect(scheduledSessionId) {
        if (scheduledDraft?.sessionId != scheduledSessionId) scheduledDraft = null
    }
    scheduledDraft?.takeIf { it.sessionId == scheduledSessionId }?.let { draft ->
        ScheduledMessageEditorDialog(
            text = draft.text,
            scheduleEnabled = scheduleEnabled,
            saving = savingScheduledDraft,
            onDismiss = { scheduledDraft = null },
            onSchedule = { time ->
                if (!savingScheduledDraft) {
                    savingScheduledDraft = true
                    pendingScope.launch {
                        try {
                            val saved = resultOf { viewModel.scheduleComposerDraft(pendingMessageManager, draft, time) }
                                .onError { _, cause -> Logger.w("ChatScreen", "Cannot save scheduled message", cause) }
                                .getOrNull() == true
                            if (saved) {
                                scheduledDraft = null
                            } else {
                                MuseToast.show(localizedResources.getString(R.string.chat_schedule_message_save_failed))
                            }
                        } finally {
                            savingScheduledDraft = false
                        }
                    }
                }
            },
        )
    }
    val globalChatBackground by settingsRepo.chatBackgroundFlow.collectAsStateWithLifecycle(initialValue = null)
    // v2.6.2（用户反馈）: 深色模式专用背景（可选）
    val darkChatBackground by settingsRepo.chatBackgroundDarkFlow.collectAsStateWithLifecycle(initialValue = null)
    val isDarkTheme = io.zer0.muse.ui.theme.LocalIsDarkTheme.current
    val assistantBackgrounds by settingsRepo.assistantChatBackgroundFlow.collectAsStateWithLifecycle(
        initialValue = emptyMap<String, String>(),
    )
    val sessionBackgrounds by settingsRepo.sessionChatBackgroundFlow.collectAsStateWithLifecycle(initialValue = emptyMap<String, String>())
    // 当前生效会话 id(Agent 模式用 agentSessionId)
    val effectiveSessionIdForBg = if (isAgentMode) state.agentSessionId else state.currentSessionId
    val effectiveAssistantIdForBg = state.currentAssistant?.id ?: "default"
    // 全局默认在深色模式下可被“深色专用背景”覆盖（未设置则继续用主背景）
    val effectiveGlobalBackground = if (isDarkTheme && !darkChatBackground.isNullOrBlank()) {
        darkChatBackground
    } else {
        globalChatBackground
    }
    // 三层回落：会话级 → 助手级 → 全局默认
    val chatBackground: String? =
        io.zer0.muse.data.resolveChatBackground(
            sessionId = effectiveSessionIdForBg,
            assistantId = effectiveAssistantIdForBg,
            sessionBackgrounds = sessionBackgrounds,
            assistantBackgrounds = assistantBackgrounds,
            globalBackground = effectiveGlobalBackground,
        )

    val backgroundEditor = rememberChatBackgroundEditor(settingsRepo, key = "chat")
    val backgroundTarget = effectiveSessionIdForBg?.takeIf(String::isNotBlank)?.let { ChatBackgroundTarget.Conversation(it) }
    val conversationBackground = effectiveSessionIdForBg?.let(sessionBackgrounds::get)
    // E3: 动态渐变背景 — 仅在未设置背景图时生效(背景图优先)
    val chatGradient by org.koin.compose.koinInject<io.zer0.muse.data.SettingsRepository>()
        .chatGradientFlow
        .collectAsStateWithLifecycle(initialValue = null)

    val glassConfig = io.zer0.muse.ui.theme.LocalLiquidGlass.current
    val glassActive = glassConfig.enabled
    val pageLayerBackdrop = rememberGlassBackdrop(glassConfig)
        ?: if (!isMiniPhoneSurface) io.zer0.muse.ui.theme.rememberProgressiveHeaderBackdrop() else null
    val messageBackdrop = if (isMiniPhoneSurface) {
        null
    } else {
        rememberGlassBackdrop(glassConfig) ?: io.zer0.muse.ui.theme.rememberProgressiveHeaderBackdrop()
    }
    val chromeBackdrop = conversationGlassBackdrop(pageLayerBackdrop, messageBackdrop)
    val switchConversationLabel = stringResource(
        if (state.isAgentMode) R.string.agent_chat_history_title else R.string.chat_switch_session_title,
    )
    val canSwitchAssistant = effectiveSessionId != null && !isStreaming && !state.isSwitchingSession
    val conversationMenu = externalConversationMenu ?: remember(effectiveSessionId) { ChatConversationMenuState() }
    val subagentActivity = remember(effectiveSessionId, changingConversation, messages, state.activeSubagentThreads, state.pendingSubagentTasks) {
        SubagentActivity.scoped(
            effectiveSessionId?.takeUnless { changingConversation },
            state.activeSubagentThreads,
            state.pendingSubagentTasks,
            messages.mapTo(hashSetOf()) { it.id.toString() },
        )
    }
    var showProcessSheet by rememberSaveable(effectiveSessionId) { mutableStateOf(false) }
    val currentRequest = state.streamState.replyProcessGenerationId?.takeIf { isStreaming && it.isNotBlank() }
        ?: messages.lastOrNull { it.role == MessageRole.USER }?.id?.toString()
    val browserEvent = if (ordinaryChat && !changingConversation && currentBrowserManager != null) {
        key(currentBrowserManager) { chatBrowserStatus(currentBrowserManager) }
    } else null
    val scrollToBottomScope = key(effectiveSessionId, changingConversation) { rememberCoroutineScope() }
    val jumpToBottom: () -> Unit = {
        if (latestVisibleMessages.isNotEmpty()) {
            historyDemand.navigate()
            favoriteReturn = null
            userScrolledUp = false
            scrollToBottomScope.launch {
                if (!userScrolledUp && latestVisibleMessages.isNotEmpty()) listState.snapToAbsoluteBottom()
            }
        }
    }
    val conversationStatus = rememberConversationStatus(
        conversationId = effectiveSessionId.orEmpty(),
        events = buildList {
            if (!changingConversation) {
                state.pendingToolApprovals.filter { it.sessionId == effectiveSessionId }.distinctBy { it.requestId }.forEach { approval ->
                    add(ConversationStatusEvent("approval:${approval.requestId}", ConversationStatusKind.ACTION,
                        stringResource(R.string.chat_status_action)))
                }
                if (isStreaming && (state.streamState.isThinkingActive || isWaitingFirstToken)) {
                    add(ConversationStatusEvent("thinking:$currentRequest", ConversationStatusKind.THINKING,
                        stringResource(R.string.chat_status_thinking), stringResource(R.string.chat_status_stop_reply), viewModel::stop))
                }
                if (!subagentActivity.isEmpty || (isStreaming && !state.toolProgressMessage.isNullOrBlank())) {
                    add(ConversationStatusEvent("activity:$currentRequest", ConversationStatusKind.COLLABORATION,
                        stringResource(R.string.chat_status_collaboration),
                        stringResource(R.string.chat_status_open_activity), { showProcessSheet = true }))
                }
                if (browserEvent != null) add(browserEvent)
            }
        },
        hiddenKinds = state.chatPreferences.hiddenConversationStatusKinds,
        settings = settings,
    )
    var showTopMenu by conversationMenu.visible
    val museClassic = showsConversationTopBar && resolvedSurface != ChatSurface.HOME_DRAWER_TASK &&
        useMuseClassicHeader(settings)
    val titleAssistant = state.currentAssistant?.takeIf {
        !state.isSwitchingSession && (isAgentMode || currentTaskSession == null || currentTaskSession.assistantId == it.id)
    }
    val acquaintance = if (museClassic && titleAssistant != null) {
        classicAcquaintanceHeader(
            io.zer0.muse.data.AcquaintanceOwner(io.zer0.muse.data.AcquaintanceOwner.Kind.ASSISTANT, titleAssistant.id),
            titleAssistant.createdAt,
        )
    } else null
    if (hasConversationMenu) {
        var showWorkspacePick by remember(effectiveSessionId) { mutableStateOf(false) }
        // 「更多 → 工作区」的下钻选择器；Dialog 是独立窗口，就近声明处渲染即可。
        if (showWorkspacePick) {
            WorkspaceQuickPickDialog(
                onOpen = { path ->
                    showWorkspacePick = false
                    onOpenWorkspace(path)
                },
                onDismiss = { showWorkspacePick = false },
                sessionId = effectiveSessionId,
            )
        }
        if (showTopMenu) {
            val taskSession = currentTaskSession.takeUnless { isAgentMode || isMiniPhoneSurface }
            val activeSession = if (isAgentMode) state.sessions.firstOrNull { it.id == effectiveSessionId } else taskSession
            ChatMoreActionSheet(
                quickActions = listOf(
                    ChatQuickAction(
                        key = "provider",
                        icon = MuseIcons.memoryChip,
                        label = stringResource(R.string.chat_more_pick_model),
                        enabled = !isStreaming,
                        onClick = {
                            showTopMenu = false
                            sheetState.showModelSheet = true
                        },
                    ),
                    ChatQuickAction(
                        key = "find",
                        icon = MuseIcons.search,
                        label = stringResource(R.string.chat_more_find),
                        enabled = messages.isNotEmpty(),
                        onClick = {
                            showTopMenu = false
                            showInChatSearch = true
                        },
                    ),
                    ChatQuickAction(
                        key = "share_conversation",
                        icon = MuseIcons.share,
                        label = stringResource(R.string.chat_export_format_confirm),
                        enabled = effectiveSessionId != null && messages.isNotEmpty() && !isStreaming,
                        onClick = {
                            showTopMenu = false
                            sheetState.sessionExport = viewModel.captureSessionExport()
                        },
                    ),
                    ChatQuickAction(
                        key = "pin",
                        icon = MuseIcons.pin,
                        label = stringResource(if (taskSession?.pinned == true) R.string.chat_list_unpin else R.string.chat_list_pin),
                        enabled = taskSession != null && !changingConversation && !taskSession.archived,
                        onClick = {
                            if (taskSession != null) {
                                showTopMenu = false
                                pendingScope.launch {
                                    val pinned = viewModel.conversationListActions.setPinned(taskSession.id, !taskSession.pinned)
                                    if (!pinned) MuseToast.show(localizedResources.getString(R.string.chat_list_session_action_failed))
                                }
                            }
                        },
                    ),
                ),
                sessionRows = listOfNotNull(
                    acquaintance?.editAction,
                    activeSession?.let { session ->
                        ChatMoreRow.Toggle(
                            key = "memory",
                            icon = MuseIcons.brain,
                            label = stringResource(R.string.chat_more_use_memory),
                            checked = !session.ignoreMemory,
                            enabled = !changingConversation,
                            onToggle = { useMemory ->
                                viewModel.setSessionIgnoreMemory(!useMemory, expectedSessionId = session.id)
                            },
                        )
                    },
                    ChatMoreRow.Toggle(
                        key = "web_search",
                        icon = MuseIcons.globe,
                        label = stringResource(R.string.settings141_chat_global_search),
                        checked = state.webSearchEnabled,
                        onToggle = viewModel::setWebSearchEnabled,
                    ),
                    ChatMoreRow.Action(
                        key = "assistant",
                        icon = MuseIcons.robot,
                        label = stringResource(R.string.chat_switch_assistant),
                        enabled = canSwitchAssistant,
                        onClick = {
                            viewModel.captureAssistantSwitch()?.let { origin ->
                                sheetState.assistantSwitchOrigin = origin
                                showTopMenu = false
                            }
                        },
                    ),
                    if (!showsConversationTopBar && !isAgentMode && !isMiniPhoneSurface) {
                        ChatMoreRow.Action(
                            key = "live_call",
                            icon = MuseIcons.phone,
                            label = stringResource(R.string.live_call_open),
                            enabled = !state.isSwitchingSession,
                            onClick = {
                                showTopMenu = false
                                openLiveCall()
                            },
                        )
                    } else null,
                    ChatMoreRow.Action(
                        key = "conversation",
                        icon = MuseIcons.chat,
                        label = switchConversationLabel,
                        enabled = !state.isSwitchingSession,
                        onClick = {
                            showTopMenu = false
                            sheetState.showSessionSheet = true
                        },
                    ),
                    ChatMoreRow.Toggle(
                        key = "proactive_toggle",
                        icon = MuseIcons.sparkle,
                        label = stringResource(R.string.chat_proactive_toggle),
                        checked = proactiveTogglePresentation.checked && proactiveSessionMuted != null,
                        enabled = proactiveTogglePresentation.enabled && !state.isSwitchingSession &&
                            !proactiveChange.pending && (state.isAgentMode || currentTaskSession?.archived != true),
                        onToggle = { enabled ->
                            val target = effectiveSessionId ?: return@Toggle
                            val muted = !enabled
                            if (effectiveChatSessionId(viewModel.state.value) != target) return@Toggle
                            val generation = io.zer0.common.ProcessWriteGate.generation
                            proactiveChange.submit({ showTopMenu = false }) {
                                val saved = resultOf { proactiveSessionPreferences.setMuted(target, muted, generation) }
                                    .onError { _, error -> Logger.w("ChatScreen", "Could not save the conversation's proactive setting", error) }
                                    .getOrNull() == true
                                if (saved) proactiveSessionMuted = muted
                                MuseToast.show(
                                    localizedResources.getString(
                                        when {
                                            !saved -> R.string.common_save_failed
                                            muted -> R.string.chat_proactive_muted
                                            else -> R.string.chat_proactive_unmuted
                                        },
                                    ),
                                )
                                saved
                            }
                        },
                    ),
                    ChatMoreRow.Action(
                        key = "compress",
                        icon = MuseIcons.gitMerge,
                        label = stringResource(R.string.chat_update_compress),
                        enabled = !isStreaming && !state.isCompressing && messages.size >= 2,
                        onClick = {
                            showTopMenu = false
                            viewModel.manualCompress(updateMemoryFirst = true)
                        },
                    ),
                ),
                toolRows = listOfNotNull(
                    if (canUseQuickMessageLibrary) {
                        ChatMoreRow.Action(
                            key = "quick_message_library",
                            icon = MuseIcons.chat,
                            label = stringResource(R.string.quick_msg_screen_title),
                            onClick = {
                                val recipient = viewModel.composerRecipient()
                                if (recipient != null) {
                                    messagePanels.quickMessageRecipient = recipient
                                    showTopMenu = false
                                } else {
                                    MuseToast.show(localizedResources.getString(R.string.common_load_failed))
                                }
                            },
                        )
                    } else null,
                    ChatMoreRow.Action(
                        key = "conversation_status",
                        icon = MuseIcons.activity,
                        label = stringResource(R.string.chat_status_title),
                        onClick = { showTopMenu = false; conversationStatus.open() },
                    ),
                    taskSession?.let { session ->
                        ChatMoreRow.Action(
                            key = "archive",
                            icon = MuseIcons.archive,
                            label = stringResource(if (session.archived) R.string.chat_list_unarchive else R.string.chat_list_archive),
                            enabled = !isStreaming && !changingConversation,
                            onClick = {
                                showTopMenu = false
                                viewModel.setSessionArchived(session.id, !session.archived) { applied ->
                                    val message = when {
                                        !applied -> R.string.chat_list_session_action_failed
                                        !session.archived -> R.string.chat_list_archived_toast
                                        else -> R.string.chat_more_unarchived
                                    }
                                    MuseToast.show(localizedResources.getString(message))
                                }
                            },
                        )
                    },
                    ChatMoreRow.Action(
                        key = "clear_history",
                        icon = MuseIcons.trash,
                        label = stringResource(R.string.chat_more_clear_history),
                        enabled = effectiveSessionId != null && messages.isNotEmpty() && !isStreaming && !changingConversation,
                        destructive = true,
                        onClick = {
                            viewModel.captureChatHistoryReset()?.let { request ->
                                showTopMenu = false
                                resetRequest = request
                            }
                        },
                    ),
                    ChatMoreRow.Action(
                        key = "workspace",
                        icon = MuseIcons.folderOpen,
                        label = stringResource(R.string.workspace_title),
                        onClick = {
                            showTopMenu = false
                            if (openWorkspaceDirectly) onOpenWorkspace(null) else showWorkspacePick = true
                        },
                    ),
                    ChatMoreRow.Toggle(
                        key = "show_process",
                        icon = MuseIcons.eye,
                        label = stringResource(R.string.settings141_chat_global_process),
                        checked = preferences.showProcess,
                        onToggle = { visible ->
                            pendingScope.launch { settings.updateChatPreferences { it.copy(showProcess = visible) } }
                        },
                    ),
                    ChatMoreRow.Action(
                        key = "tool_history",
                        icon = MuseIcons.wrench,
                        label = stringResource(R.string.chat_tool_calls_title),
                        enabled = messages.isNotEmpty(),
                        onClick = {
                            showTopMenu = false
                            sheetState.showToolCallSheet = true
                        },
                    ),
                    if (boundMcpServers.isNotEmpty()) {
                        ChatMoreRow.Action(
                            key = "mcp_sources",
                            icon = MuseIcons.plug,
                            label = stringResource(R.string.mcp_chat_sources),
                            onClick = {
                                showTopMenu = false
                                showMcpSources = true
                            },
                        )
                    } else {
                        null
                    },
                    ChatMoreRow.Action(
                        key = "committee",
                        icon = MuseIcons.users,
                        label = stringResource(R.string.chat_committee),
                        enabled = !isStreaming,
                        onClick = {
                            showTopMenu = false
                            showCommitteeDialog = true
                        },
                    ),
                    if (backgroundTarget != null) {
                        ChatMoreRow.Action(
                            key = "session_background",
                            icon = MuseIcons.image,
                            label = stringResource(
                                if (conversationBackground.isNullOrBlank()) R.string.chat_set_background
                                else R.string.chat_replace_background,
                            ),
                            enabled = !backgroundEditor.busy,
                            onClick = {
                                showTopMenu = false
                                backgroundEditor.choose(backgroundTarget, conversationBackground)
                            },
                        )
                    } else {
                        null
                    },
                    if (backgroundTarget != null && !conversationBackground.isNullOrBlank()) {
                        ChatMoreRow.Action(
                            key = "session_background_clear",
                            icon = MuseIcons.trash,
                            label = stringResource(R.string.chat_clear_background),
                            enabled = !backgroundEditor.busy,
                            destructive = true,
                            onClick = {
                                showTopMenu = false
                                backgroundEditor.clear(backgroundTarget, conversationBackground)
                            },
                        )
                    } else {
                        null
                    },
                ) + io.zer0.muse.ui.plugin.ToolPkgPanels.chatPlugins().map { plugin ->
                    ChatMoreRow.Action(
                        key = "toolpkg_" + plugin.id,
                        icon = MuseIcons.puzzle,
                        label = plugin.name,
                        enabled = !state.isSwitchingSession,
                        onClick = {
                            showTopMenu = false
                            io.zer0.muse.ui.plugin.ToolPkgPanels.launch =
                                io.zer0.muse.ui.plugin.ToolPkgLaunch(plugin)
                        },
                    )
                },
                onDismiss = { showTopMenu = false },
            )
        }
        // v2.x: 委员会对话框 — 选成员 + 议题,启动临时群聊讨论
        if (showCommitteeDialog) {
            CommitteeDialog(
                assistants = state.assistants,
                onDismiss = { showCommitteeDialog = false },
                onConfirm = { memberIds, topic ->
                    showCommitteeDialog = false
                    viewModel.launchCommittee(memberIds, topic)
                },
            )
        }
    }

    val wallpaper = rememberChatWallpaper(chatBackground)
    PhotoSendHandoffHost(photoHandoff, modifier.fillMaxSize()) {
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .recordGlassBackdrop(pageLayerBackdrop)
                .background(MaterialTheme.colorScheme.background),
        ) {
            if (wallpaper != null) {
                ChatWallpaperImage(
                    wallpaper = wallpaper,
                    contentDescription = stringResource(R.string.chat_background_cd),
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                chatGradient?.let { gradient -> Box(Modifier.fillMaxSize().background(gradient.brush())) }
            }
        }
        ConversationWallpaperContrast(
            wallpaper, chatGradient, effectiveSessionIdForBg, effectiveAssistantIdForBg, changingConversation,
            io.zer0.muse.ui.markdown.LocalCardSourceSession provides effectiveSessionId,
            LocalChatLinkConsent provides rememberChatLinkConsent(effectiveSessionId.takeUnless { state.isSwitchingSession }),
            LocalConversationSelection provides pageSelection,
            io.zer0.muse.ui.common.chat.LocalChatThinkingInHeader provides ordinaryChat,
            io.zer0.muse.ui.common.chat.LocalReadingCount provides readingCount,
            io.zer0.muse.ui.common.chat.LocalMessageMultiSelect provides state.selectionMode,
            LocalChatMessageCanvas provides MaterialTheme.colorScheme.background.takeIf {
                chatBackground.isNullOrBlank() && chatGradient == null
            },
            io.zer0.muse.ui.common.chat.LocalMoodCardHasCustomBackdrop provides
                (!chatBackground.isNullOrBlank() || chatGradient != null),
            io.zer0.muse.ui.theme.LocalLayerBackdrop provides
                (chromeBackdrop ?: io.zer0.muse.ui.theme.LocalLayerBackdrop.current),
        ) { backgroundIsDark ->
            MusePageScaffold(
                contentBackdrop = messageBackdrop,
                chromeBackdrop = chromeBackdrop,
                // v1.0.72 fix: 内容区 inset 由页面顶栏和输入栏分别负责，避免嵌套在 HomeScreen 时重复避让。
                topBar = {
                    // Include notices in the measured top bar. A floating prompt used to
                    // intercept taps on the first message, especially at larger font sizes.
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned {
                                val h = it.size.height
                                if (topBarHeightPx != h) topBarHeightPx = h
                            },
                    ) {
                        // 小手机顶栏提供返回入口、头像和会话名称。
                        if (isMiniPhoneSurface) {
                            MiniPhoneChatTopBar(
                                title = state.currentAssistant?.name
                                    ?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.assistant_repo_default_name),
                                subtitle = currentTaskSession?.title
                                    ?.takeIf { it.isNotBlank() },
                                avatarUrl = state.currentAssistant?.avatarImageUrl,
                                onBack = onBack,
                            )
                        } else if (showsConversationTopBar) {
                            val currentSession = currentTaskSession.takeUnless { isAgentMode }
                            val newSessionFallback = stringResource(R.string.chat_new_session)
                            val appName = stringResource(R.string.app_name)
                            val sessionTitle =
                                if (isAgentMode) {
                                    stringResource(R.string.home_tab_agent)
                                } else {
                                    remember(currentSession?.id, currentSession?.title, newSessionFallback, appName) {
                                        currentSession?.let { session ->
                                            io.zer0.muse.data.session.displaySessionTitle(
                                                session.title
                                                    ?.replace(REGEX_HTML_NEWLINE_ENTITY, " ")
                                                    ?.replace(REGEX_HTML_BR, " ")
                                                    ?.replace(REGEX_WHITESPACE, " ")
                                                    ?.trim(),
                                                newSessionFallback,
                                            )
                                        } ?: appName
                                    }
                                }
                            val assistantTitle =
                                state.currentAssistant?.name?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.assistant_repo_default_name)
                            val sessionCd = stringResource(R.string.chat_session_cd, "$assistantTitle · $sessionTitle")
                            val switchAssistantLabel = stringResource(R.string.chat_switch_assistant_title)

                            Column {
                                ConversationTitleBar(
                                    onBack = onBack,
                                    menuOpen = showTopMenu,
                                    onOpenMenu = { showTopMenu = true },
                                    museClassic = museClassic,
                                    titleModifier = Modifier.combinedClickable(
                                        onClickLabel = switchConversationLabel,
                                        onClick = { sheetState.showSessionSheet = true },
                                        onLongClickLabel = switchAssistantLabel,
                                        onLongClick = if (canSwitchAssistant) {
                                            { sheetState.assistantSwitchOrigin = viewModel.captureAssistantSwitch() }
                                        } else null,
                                    ).semantics { contentDescription = sessionCd },
                                ) {
                                    val sessionTitleModifier = if (currentSession == null) Modifier else Modifier.museSharedElement(
                                        key = "session-title-${currentSession.id}",
                                    )
                                    if (museClassic) {
                                        MuseClassicConversationTitle(
                                            title = assistantTitle,
                                            duration = acquaintance?.duration,
                                            subtitle = sessionTitle.takeIf { currentSession != null }, // essential: 区分同一助手的不同会话
                                            subtitleModifier = sessionTitleModifier,
                                        )
                                    } else {
                                        ChatWallpaperConversationTitle(
                                            title = if (currentSession == null) assistantTitle else sessionTitle,
                                            modifier = sessionTitleModifier,
                                        )
                                    }
                                }
                            }
                        }
                        if (ordinaryChat) {
                            ChatStatusAnchor(
                                sessionId = effectiveSessionId,
                                switching = changingConversation || state.selectionMode,
                                presentation = conversationStatus,
                            )
                        } else if (!isMiniPhoneSurface) {
                            val inset = if (showsConversationTopBar) MuseIconSizes.touchTarget + MuseSpacing.sm else 0.dp
                            ConversationStatusLine(conversationStatus, Modifier.padding(horizontal = MusePaddings.screen + inset))
                        }
                        // Keep search in the measured header so model and task notices
                        // cannot intercept a tap intended for the query field.
                        if (showInChatSearch) {
                            InChatFindBar(
                                query = inChatQuery,
                                onQueryChange = {
                                    if (inChatQuery.trim() != it.trim()) viewModel.cancelMessageLocation()
                                    inChatQuery = it
                                    currentMatchIndex = 0
                                },
                                result = findResult,
                                currentIndex = if (findMatches.isEmpty()) 0 else currentMatchIndex + 1,
                                onPrev = { jumpToMatch(currentMatchIndex - 1) },
                                onNext = { jumpToMatch(currentMatchIndex + 1) },
                                onOpenMatch = { jumpToMatch(currentMatchIndex) },
                                onClose = {
                                    showInChatSearch = false
                                    inChatQuery = ""
                                    currentMatchIndex = 0
                                    viewModel.cancelMessageLocation()
                                },
                                onRetry = { findRetry++ },
                                modifier = Modifier.fillMaxWidth().padding(
                                    start = MusePaddings.screen,
                                    end = MusePaddings.screen,
                                    bottom = MuseSpacing.xs,
                                ),
                            )
                        }
                        // v2.6.7: 工具执行被全局暂停时的可见提示。
                        // 此前只在设置页有开关，聊天里只能看到每个工具都「已暂停、0ms」，
                        // 极易误判成“联网/工具坏了”。这里把事情说清，并给一键恢复。
                        if (state.chatPreferences.pauseToolExecution) {
                            ToolPausedBanner(onResume = { viewModel.resumeToolExecution() })
                        }
                        Box(Modifier.fillMaxWidth()) {
                            val modelSetup = if (isStreaming || state.isDrawMode || state.isSwitchingSession) null
                            else viewModel.missingFirstChatModelSetup(state)
                            val openModelProviders: () -> Unit = {
                                viewModel.cancelUnsubmittedModelSetupSend()
                                onOpenProviderSettings()
                            }
                            val addSetupProvider: () -> Unit = {
                                viewModel.cancelUnsubmittedModelSetupSend()
                                showProviderSetupPicker = true
                            }
                            val chooseSetupModel: ((String) -> Unit)? = if (effectiveSessionId == null) null
                            else { providerId ->
                                viewModel.cancelUnsubmittedModelSetupSend()
                                sheetState.firstModelSetupProviderId = providerId
                                sheetState.showModelSheet = true
                            }
                            val topBanner = resolveChatTopBanner(
                                isCompressing = state.isCompressing,
                                showPendingResume = false,
                                hasErrors = state.errors.isNotEmpty(),
                                isConfigured = modelSetup == null,
                            )

                            // v1.0.4 (P2): 压缩会话历史 Banner — /compact 期间持续显示,
                            // (原仅顶部 IconButton 替换为转圈,对话区无反馈,用户不知道压缩是否在运行)
                            androidx.compose.animation.AnimatedVisibility(
                                visible = topBanner == ChatTopBanner.COMPRESSION,
                                enter = MuseMotion.expandFadeEnter(),
                                exit = androidx.compose.animation.ExitTransition.None,
                                modifier = Modifier.align(Alignment.TopCenter),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = MuseShapes.medium,
                                    tonalElevation = 3.dp,
                                    modifier = Modifier.padding(MusePaddings.itemGap),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(MusePaddings.itemGap),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                                    ) {
                                        MuseSpinner(
                                            size = MuseIconSizes.iconSmall,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        )
                                        Text(
                                            text = stringResource(
                                                if (state.compressionPhase == ManualCompressionPhase.UPDATING_MEMORY) {
                                                    R.string.chat_updating_memory_banner
                                                } else {
                                                    R.string.chat_compressing_banner
                                                },
                                            ),
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                            style = MaterialTheme.typography.bodyMediumEmphasis,
                                        )
                                    }
                                }
                            }

                            // v2.6.4: 子代理悬浮小窗已移除 —— 全部并入消息流内的 SubagentTaskListCard。
                            // 原浮动小窗与任务卡数据同源，两处同时出现属于重复表达；统一到任务卡一处。
                            // v2.6.4: 顶部委派 Banner 已移除 —— 子任务进度统一由消息流内的
                            // SubagentTaskListCard 表达（该卡的标题行已含“N 个任务”的数量）。
                            // v0.49: 多错误列表展示(每条带重试/关闭按钮,AnimatedVisibility 过渡)
                            // v1.131: 红色网络离线 banner 从底部移到顶部,避免遮挡输入栏
                            androidx.compose.animation.AnimatedVisibility(
                                visible = topBanner == ChatTopBanner.NOT_CONFIGURED,
                                enter = MuseMotion.expandFadeEnter(),
                                exit = androidx.compose.animation.ExitTransition.None,
                                modifier = Modifier.align(Alignment.TopCenter),
                            ) {
                                modelSetup?.let { setup ->
                                    MissingChatModelNotice(
                                        setup = setup,
                                        onOpenProviders = openModelProviders,
                                        onAddProvider = addSetupProvider,
                                        onEditProvider = { provider ->
                                            viewModel.cancelUnsubmittedModelSetupSend()
                                            modelSetupEditor.isNew = false
                                            modelSetupEditor.config = provider
                                        },
                                        onPickModel = chooseSetupModel,
                                        modifier = Modifier.padding(MusePaddings.itemGap),
                                    )
                                }
                            }

                            androidx.compose.animation.AnimatedVisibility(
                                visible = topBanner == ChatTopBanner.ERROR,
                                enter = MuseMotion.expandFadeEnter(),
                                exit = androidx.compose.animation.ExitTransition.None,
                                modifier = Modifier.align(Alignment.TopCenter),
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.padding(MusePaddings.itemGap),
                                    ) {
                                        modelSetup?.let { setup ->
                                            MissingChatModelNotice(
                                                setup = setup,
                                                onOpenProviders = openModelProviders,
                                                onAddProvider = addSetupProvider,
                                                onEditProvider = { provider ->
                                                    viewModel.cancelUnsubmittedModelSetupSend()
                                                    modelSetupEditor.isNew = false
                                                    modelSetupEditor.config = provider
                                                },
                                                onPickModel = chooseSetupModel,
                                            )
                                        }
                                        state.errors.forEach { err ->
                                            // L-S4: forEach 内加 key,提供稳定标识
                                            key(err.id) {
                                                val retry = err.availableBannerRetry(state, latestUserMessageId)
                                                var reviewing by remember(retry) { mutableStateOf(false) }
                                                if (reviewing && retry?.pendingSendId != null) {
                                                    PendingSendReview(
                                                        retry = retry,
                                                        sessions = handoffSessions,
                                                        onCopy = onCopyMessage,
                                                        onDismiss = { reviewing = false },
                                                        onResend = {
                                                            reviewing = false
                                                            if (!blocksReplyActionNow(retry.failedReplyId, retry.questionId)) {
                                                                viewModel.retryChatError(err.id)
                                                            }
                                                        },
                                                        outboxCopy = viewModel.outboxCopyEntry,
                                                    )
                                                }
                                                ChatFailureBanner(
                                                    error = err,
                                                    onRetry = retry?.let { target ->
                                                        {
                                                            if (!blocksReplyActionNow(target.failedReplyId, target.questionId)) {
                                                                if (target.pendingSendId != null) reviewing = true
                                                                else viewModel.retryChatError(err.id)
                                                            }
                                                        }
                                                    },
                                                    onOpenMcpSettings = onOpenMcpSettings,
                                                    onOpenProviderSettings = onOpenProviderSettings.takeIf { modelSetup == null },
                                                    onCopyDiagnostics = onCopyMessage,
                                                    onClose = { viewModel.dismissError(err.id) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                bottomBar = bottomBar@{
                    if (changingConversation) return@bottomBar
                    val approvalSessionId = effectiveSessionId
                    if (approvalSurfaceActive && approvalSessionId != null) {
                        androidx.lifecycle.compose.LifecycleResumeEffect(approvalSessionId, viewModel) {
                            val placement = chatApprovalVisibility.enter(approvalSessionId)
                            onPauseOrDispose { placement.close() }
                        }
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned {
                                val h = it.size.height
                                if (bottomBarHeightPx != h) bottomBarHeightPx = h
                            },
                        // 多条扁条依次往上排，间距统一由这里给，不靠每条自己撑。
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        LiveCallStrip(viewModel, effectiveSessionId)
                        // 工具审批卡：固定显示在输入栏上方（紧跟用户操作位置，不随消息流滚动）
                        // CHAT-08: 多张审批卡折叠为「N 项待审批」;折叠(阅读)期间暂停倒计时,
                        // 避免审批在用户阅读时被 30s 自动拒绝。
                        val approvals = state.pendingToolApprovals.filter { it.sessionId == effectiveSessionId }
                        var approvalsExpanded by rememberSaveable(effectiveSessionId) { mutableStateOf(false) }
                        val focusedCall = approvals.firstOrNull { it.focusFromNotification }?.requestId
                        LaunchedEffect(focusedCall) {
                            if (focusedCall != null) approvalsExpanded = true
                        }
                        // v2.6.10: 过程扁条的步骤明细弹窗开关
                        // 折叠期间暂停 VM 侧审批超时;无审批/单张/展开时恢复,避免暂停状态残留。
                        LaunchedEffect(approvals.size, approvalsExpanded) {
                            viewModel.setApprovalTimeoutPaused(approvals.size > 1 && !approvalsExpanded)
                        }
                        // v2.6.0 (AUD-UI-F12): 离开组合(Tab 切走/整页退出)时复位暂停状态。
                        // LaunchedEffect 只在 key 变化时重跑:离开时 pause=true,
                        // 返回时若 key 恰好恢复成同一组合,它不会重新执行,
                        // VM 的 approvalTimeoutPaused 就残留 true —— 新会话的审批
                        // 会被错误地“永久暂停”而不触发 30s 超时。
                        DisposableEffect(Unit) {
                            onDispose { viewModel.setApprovalTimeoutPaused(false) }
                        }
                        // Measure the composer and IME first. Long requests scroll inside the space left above them.
                        if (approvals.isNotEmpty() || state.resolvedToolApprovals.isNotEmpty()) {
                            key(effectiveSessionId, approvals.firstOrNull()?.requestId) {
                                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                                    if (approvals.size == 1) {
                                        approvals.forEach { approval ->
                                            androidx.compose.runtime.key(approval.requestId) {
                                                ToolApprovalCard(
                                                    toolName = approval.toolName,
                                                    secondsLeft = approval.secondsLeft,
                                                    argumentsPreview = approval.argumentsPreview,
                                                    argumentsFull = approval.argumentsFull,
                                                    pluginInstallPreview = approval.pluginInstallPreview,
                                                    delegation = approval.delegation,
                                                    requestKey = approval.requestId,
                                                    targetAssistant = state.currentAssistant?.name.orEmpty(),
                                                    taskLabel = state.sessions.firstOrNull { it.id == effectiveSessionId }?.title.orEmpty(),
                                                    onApprove = { viewModel.approveToolCall(approval.requestId) },
                                                    onDeny = { reason -> viewModel.denyToolCall(approval.requestId, reason) },
                                                    onPersistPolicy = { policy ->
                                                        viewModel.persistToolPolicy(approval.requestId, policy)
                                                    },
                                                    onAllowThisSession = {
                                                        viewModel.allowToolForSession(approval.requestId)
                                                    },
                                                    referenceImageOverride = approval.referenceImageOverride,
                                                    onReferenceImageChange = { dataUri ->
                                                        viewModel.setToolApprovalReferenceImage(approval.requestId, dataUri)
                                                    },
                                                )
                                            }
                                        }
                                    } else if (approvals.size > 1) {
                                        PendingApprovalsSummary(
                                            approvals = approvals,
                                            expanded = approvalsExpanded,
                                            onToggleExpanded = { approvalsExpanded = !approvalsExpanded },
                                            onApprove = { approval -> viewModel.approveToolCall(approval.requestId) },
                                            onDeny = { approval, reason -> viewModel.denyToolCall(approval.requestId, reason) },
                                            onPersistPolicy = { approval, policy ->
                                                viewModel.persistToolPolicy(approval.requestId, policy)
                                            },
                                            onAllowThisSession = { approval ->
                                                viewModel.allowToolForSession(approval.requestId)
                                            },
                                            onReferenceImageChange = { approval, dataUri ->
                                                viewModel.setToolApprovalReferenceImage(approval.requestId, dataUri)
                                            },
                                            countdownPaused = !approvalsExpanded,
                                            targetAssistant = state.currentAssistant?.name.orEmpty(),
                                            taskLabel = state.sessions.firstOrNull { it.id == effectiveSessionId }?.title.orEmpty(),
                                        )
                                    }
                                    if (approvals.isEmpty() && effectiveSessionId != null) {
                                        val assistantId = state.currentAssistant?.id ?: "default"
                                        val resolved = state.resolvedToolApprovals.lastOrNull {
                                            it.sessionId == effectiveSessionId && (it.assistantId == null || it.assistantId == assistantId)
                                        }
                                        if (resolved != null) {
                                            val accessibility = androidx.compose.ui.platform.LocalAccessibilityManager.current
                                            LaunchedEffect(resolved.requestId, resolved.state) {
                                                val delayMs = if (resolved.state == ToolApprovalCardState.APPROVED) 1_500L else 4_000L
                                                val timeout = accessibility?.calculateRecommendedTimeoutMillis(
                                                    delayMs,
                                                    containsText = true,
                                                    containsControls = true,
                                                )
                                                kotlinx.coroutines.delay(timeout ?: delayMs)
                                                viewModel.dismissResolvedToolApproval(effectiveSessionId, resolved.requestId)
                                            }
                                            ToolApprovalCard(
                                                toolName = resolved.toolName,
                                                argumentsPreview = "",
                                                requestKey = resolved.requestId,
                                                decisionState = resolved.state,
                                                onApprove = {},
                                                onDeny = {},
                                                onDismiss = { viewModel.dismissResolvedToolApproval(effectiveSessionId, resolved.requestId) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val settling by viewModel.interjectionRecipient.collectAsStateWithLifecycle()
                        val interjecting = settling != null && settling == viewModel.composerRecipient()
                        if (interjecting) {
                            Text(
                                stringResource(R.string.chat_motion_interject_wait),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = MusePaddings.screen),
                            )
                        }
                        if (!state.isSwitchingSession && currentTaskSession?.parentSessionId != null &&
                            currentTaskSession.id == effectiveSessionId
                        ) {
                            FollowupReturnActions(currentTaskSession.id, currentTaskSession.parentSessionId, viewModel)
                        }
                        val failedCalls by viewModel.failedCallReceipts.pending.collectAsStateWithLifecycle()
                        failedCalls.firstOrNull { io.zer0.muse.ui.speech.voiceConversationMatches(state, it.origin) }?.let { item ->
                            io.zer0.muse.ui.common.surface.MuseListItem(
                                headlineContent = { Text(stringResource(R.string.audio_receipt_failed)) },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = stringResource(R.string.common_retry),
                                            modifier = Modifier.weight(1f, fill = false),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        IconButton(onClick = { viewModel.dismissFailedCallReceipt(item) }) {
                                            Icon(
                                                imageVector = MuseIcons.x,
                                                contentDescription = stringResource(R.string.common_close),
                                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                                            )
                                        }
                                    }
                                },
                                onClick = { viewModel.retryLiveReceipt(item) },
                            )
                        }
                        if (runtimeMissing && runtimeState !is RuntimeState.Ready && (!runtimeBannerDismissed || runtimeRequest != null)) {
                            RuntimeInstallBanner(
                                onInstall = {
                                    RuntimeInstallService.startForChat(context)?.let { runtimeRequest = it }
                                },
                                onDismiss = {
                                    val messageId = runtimeMissingMessageId
                                    runtimeBannerDismissed = true
                                    if (messageId != null) {
                                        // 「以后再说」必须落库：否则重启后同一条缺失消息又把卡片推回眼前。
                                        runtimeCardScope.launch {
                                            RuntimeInstallCardStore.markDismissed(runtimeAppContext, messageId)
                                        }
                                    }
                                },
                                collapsed = state.isStreaming,
                            )
                        }
                        // v1.97: 计算工具/任务进度 — 优先用活跃 agentPlan,否则用 toolCallHistory
                        val latestPlan = state.agentPlans.values.maxByOrNull { it.createdAt }
                        val activePlan = latestPlan?.takeIf { it.steps.isNotEmpty() && !it.isAllSettled }
                        val toolCallTotal = activePlan?.totalSteps ?: state.toolCallHistory.size
                        val toolCallCompleted =
                            activePlan?.completedSteps
                                ?: state.toolCallHistory.count { it.isSuccess }
                        key(scheduledSessionId) {
                            ScheduledMessageBanner(
                                pendingMessages = visibleScheduledMessages,
                                scheduleEnabled = scheduleEnabled,
                                onReschedule = { pending, time -> viewModel.rescheduleMessage(pendingMessageManager, pending, time) },
                                onCancel = { pending ->
                                    pendingScope.launch {
                                        val removed = resultOf { viewModel.cancelScheduledMessage(pendingMessageManager, pending) }
                                            .onError { _, cause -> Logger.w("ChatScreen", "Cannot cancel scheduled message", cause) }
                                            .getOrNull()
                                        when (removed) {
                                            true -> Unit
                                            false -> MuseToast.show(localizedResources.getString(R.string.chat_schedule_message_already_handled))
                                            null -> MuseToast.show(localizedResources.getString(R.string.chat_schedule_message_cancel_failed))
                                        }
                                    }
                                },
                            )
                        }
                        // v1.0.92: 会话待办条 — AI 通过 todo_write 维护的任务分解进度,有内容时显示
                        SessionTodoBar(
                            sessionId = effectiveChatSessionId(state).orEmpty(),
                            showSettled = preferences.showProcess,
                        )
                        // v2.6.10: 过程扁条 —— 运行中才出现，只回答「此刻在干什么」。
                        // 有它之后，消息流里的过程卡就不必再抢大块空间。
                        // 子任务会跨轮次持续存在，所以它自己就是一个显示理由，不必等流式。
                        if (showProcessSheet) {
                            io.zer0.muse.ui.chat.ActiveProcessSheet(
                                records = state.toolCallHistory,
                                subagent = subagentActivity,
                                onCancelSubagent = viewModel::cancelSubagentTask,
                                onCloseThread = viewModel::closeSubagentThread,
                                onDismiss = { showProcessSheet = false },
                            )
                        }
                        // 只让输入岛占用底部系统安全区,避免整块 bottomBar 被 inset 撑成白色遮罩。
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .museBottomBarInsets(),
                        ) {
                            // I3: 输入区独立错误边界,输入渲染数据构建失败只降级输入条
                            RegionErrorBoundary(
                                regionName = "input",
                                data = remember(
                                    viewModel, state.providers, state.activeProviderId, state.selectedModelId,
                                    state.currentAssistant, state.defaultChatBinding, state.chatPreferences,
                                    state.reasoningSelections, state.deepThinkingEnabled, state.deepThinkingLevel,
                                    effectiveChatSessionId(state),
                                ) {
                                    { viewModel.previewConversationReasoning(state) }
                                },
                            ) { reasoningDecision ->
                                ChatInputScope(viewModel, state, conversationTree.draftBranchId) { currentInput ->
                                    Column {
                                        if (state.tokenEstimateEnabled && !state.isSwitchingSession && !state.isDrawMode) {
                                            key(effectiveChatSessionId(state), state.activeProviderId, state.selectedModelId, state.currentAssistant?.id) {
                                                ContextUsageControl(
                                                    calculate = viewModel::estimateContextUsage,
                                                    modifier = Modifier.align(Alignment.End).padding(end = MusePaddings.screen),
                                                )
                                            }
                                        }
                                        if (!isStreaming && !state.isDrawMode && !queueSaving) {
                                            io.zer0.muse.ui.plugin.PluginCommandSuggestionStrip(
                                                host = pluginCommandHost,
                                                text = currentInput,
                                                onPick = { entry -> viewModel.updateInput("/" + entry.name + " ") },
                                            )
                                        }
                                        val visibleQueue = state.visiblePendingMessages()
                                        if (visibleQueue.isNotEmpty()) {
                                            val queueSessionId = effectiveChatSessionId(state)
                                            val busySessions by viewModel.busyOutboxSessions.collectAsStateWithLifecycle(initialValue = null)
                                            key(queueSessionId) {
                                                PendingQueueBar(
                                                    queue = visibleQueue,
                                                    canSend = !interjecting && !isStreaming && !drawing && !state.isDrawMode &&
                                                        queueSessionId != null && busySessions?.contains(queueSessionId) == false,
                                                    canEdit = !state.isDrawMode,
                                                    saving = queueSaving,
                                                    onSend = viewModel::sendPendingSend,
                                                    onSendGroup = viewModel::sendPendingGroup,
                                                    onEdit = viewModel::editPendingSend,
                                                    onRemove = viewModel::removePendingSend,
                                                    onClear = { viewModel.clearPendingQueue(queueSessionId) },
                                                )
                                            }
                                        }
                                        val draftFiles = rememberDraftFileStates(effectiveSessionId, state.pendingDocuments)
                                        val imageInputSupported = remember(reasoningDecision.model) {
                                            reasoningDecision.model?.let(viewModel::acceptsImagesDirectly)
                                        }
                                        val helperEnabled by settings.visionEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
                                        val blockHelper = if (isAgentMode) {
                                            state.sessions.firstOrNull { it.id == effectiveSessionId }?.ignoreMemory == true
                                        } else currentTaskSession?.ignoreMemory == true
                                        RichInputBar(
                                            sendDisclosure = { width ->
                                                if (!state.isDrawMode && !state.isSwitchingSession) ComposerNextSendDisclosure(
                                                    modifier = width,
                                                    mainSupportsVision = imageInputSupported == true,
                                                    visionEnabled = helperEnabled,
                                                    privateSession = blockHelper,
                                                    workspaceRevoked = draftFiles.values.any {
                                                        it.action == DraftAttachmentRecoveryAction.REGRANT_ACCESS ||
                                                            it.action == DraftAttachmentRecoveryAction.RESTORE_WORKSPACE_SCOPE
                                                    },
                                                    viewModel = viewModel,
                                                    state = state,
                                                    messages = messages,
                                                    onOpenModelPicker = { sheetState.showModelSheet = true },
                                                    onOpenProviderSettings = onOpenProviderSettings,
                                                    onOpenWorkspace = { onOpenWorkspace(null) },
                                                    showDisclosure = state.chatPreferences.showComposerSendDisclosure,
                                                )
                                            },
                                            // v1.0.20 (Task 3): input/isStreaming 读派生值,避免其他字段变化触发 bottomBar 重组
                                            text = currentInput,
                                            assistantName = state.currentAssistant?.name?.takeIf { it.isNotBlank() } ?: BUILT_IN_ASSISTANT_NAME,
                                            isStreaming = isStreaming || drawing,
                                            isQueueSaving = queueSaving,
                                            sendEnabled = !interjecting,
                                            isDrawMode = state.isDrawMode,
                                            isWebSearchEnabled = state.webSearchEnabled,
                                            allowReasoningSelection = effectiveSessionId != null || !isAgentMode,
                                            isDeepThinkingEnabled = state.deepThinkingEnabled,
                                            // v1.0.47 P5-6: 深度思考级别胶囊(激活时显示,点击循环)
                                            deepThinkingLevel = state.deepThinkingLevel,
                                            reasoningDecision = reasoningDecision,
                                            reasoningSessionId = effectiveSessionId,
                                            onSelectReasoning = { viewModel.setConversationReasoning(it, effectiveSessionId) },
                                            imageGenParams = state.imageGenParams,
                                            onImageGenParamsChange = { params ->
                                                if (drawingRecipient != null && drawingRecipient == viewModel.composerRecipient() &&
                                                    drawingBranch == viewModel.conversationTree.value.draftBranchId &&
                                                    viewModel.snapshot.isDrawMode && viewModel.snapshot.imageGenParams.model == params.model
                                                ) viewModel.updateImageGenParams(params)
                                            },
                                            // v1.0.75 fix: 格式工具条已移除,不再传 formatEnabled
                                            showExpandButton = state.chatPreferences.showExpandButton,
                                            glassActive = glassActive,
                                            glassConfig = glassConfig,
                                            onOpenMediaStudio = onOpenMediaStudio,
                                            onTextChanged = { text ->
                                                if (drawingRecipient != null && drawingRecipient == viewModel.composerRecipient() &&
                                                    viewModel.ownsComposerDraft(state, conversationTree.draftBranchId)
                                                ) viewModel.updateInput(text)
                                            },
                                            // v1.0.47 P5: 硬件键盘上/下箭头遍历输入历史
                                            onNavigateInputHistory = viewModel::navigateInputHistory,
                                            // v1.97: 斜杠命令拦截 — / 开头的输入走 executeSlashCommand,不发送给 LLM
                                            onSend = sendMessage@{
                                                if (viewModel.isInterjectionSettling() ||
                                                    !viewModel.ownsComposerDraft(state, conversationTree.draftBranchId)
                                                ) return@sendMessage
                                                // 从 ViewModel 读取点击瞬间的值,不依赖 Composable 闭包可能捕获的旧快照。
                                                val text = viewModel.state.value.input
                                                if (viewModel.executeSlashCommand(text) { resetRequest = it }) return@sendMessage
                                                val recipient = viewModel.composerRecipient() ?: return@sendMessage
                                                fun isCurrent() = !viewModel.isInterjectionSettling() && viewModel.composerRecipient() == recipient &&
                                                    viewModel.snapshot.input == text
                                                pluginCommandScope.launch {
                                                    if (pluginCommandHost.handle(text, recipient, ::isCurrent) || !isCurrent()) return@launch
                                                    val photos = viewModel.snapshot.pendingImages
                                                    val photoAdmission = photoHandoff?.capture(photos)
                                                    if (photoAdmission == null) {
                                                        viewModel.send()
                                                    } else {
                                                        viewModel.sendWithPhotoHandoff(photoAdmission)
                                                    }
                                                    focusManager.clearFocus()
                                                }
                                            },
                                            onStop = viewModel::stop,
                                            onInterject = {
                                                if (viewModel.snapshot.currentComposerSnapshot() == state.currentComposerSnapshot() &&
                                                    viewModel.ownsComposerDraft(state, conversationTree.draftBranchId)
                                                ) viewModel.interject()
                                            },
                                            draftActions = effectiveSessionId?.takeUnless { state.isSwitchingSession }?.let {
                                                ComposerDraftActions(
                                                    store = viewModel::enqueuePendingSend,
                                                    prepareSplit = viewModel::prepareDraftSplit,
                                                    saveSplit = viewModel::saveDraftSplit,
                                                )
                                            },
                                            onScheduleMessage = if (
                                                scheduledSessionId != null && !state.isAgentMode && !state.isDrawMode &&
                                                !isStreaming && currentInput.isNotBlank()
                                            ) {
                                                { scheduledDraft = viewModel.prepareScheduledComposerDraft() }
                                            } else {
                                                null
                                            },
                                            replyingTo = state.replyingTo,
                                            onClearReply = { viewModel.setReplyingTo(null) },
                                            onOpenReplySource = { viewModel.snapshot.replyingTo?.id?.let { viewModel.openReplySource(it.toString()) } },
                                            replyQuoteOverride = state.replyQuoteOverride,
                                            onEditReply = { viewModel.setReplyQuoteOverride(it) },
                                            onPickDocument = pickDocument,
                                            onToggleDrawMode = viewModel::toggleDrawMode,
                                            onToggleWebSearch = viewModel::toggleWebSearch,
                                            onToggleDeepThinking = viewModel::toggleDeepThinking,
                                            // v1.24: Agent 模式在加号工具栏显示"重启上下文",普通会话不显示
                                            showRestartContext = isAgentMode,
                                            onRestartContext = viewModel::restartContext,
                                            // v1.25: 委托给助手入口
                                            assistants = state.assistants,
                                            onDelegateToAssistant = { sheetState.showDelegateSheet = DelegateSheetMode.Input },
                                            // v0.29 P1-6: 知识库 @mention 文档选择 sheet
                                            onPickKnowledge = { sheetState.showKnowledgeSheet = true },
                                            onOpenModelSelection = { sheetState.showModelSheet = true },
                                            onOpenPromptTemplates = { sheetState.showPromptTemplateSheet = true },
                                            promptInjectionModeAction = promptInjectionModeAction,
                                            // 加号菜单 → 技能入口
                                            onOpenSkills = onOpenSkills,
                                            // v0.31: 回车键发送开关传给 InputBar
                                            enterToSend = state.chatPreferences.enterToSend,
                                            // Phase 8.5:快捷消息
                                            quickMessages = state.quickMessages,
                                            // Phase 8.6: 多模态图片输入
                                            pendingImages = state.pendingImages,
                                            imageInputSupported = imageInputSupported,
                                            draftFiles = draftFiles,
                                            visionHelperEnabled = helperEnabled && !blockHelper && imageInputSupported == false,
                                            onPickImage = { asOcr -> pickVisualMedia(asOcr, true) },
                                            onPickGalleryImages = { uris ->
                                                viewModel.visualAttachmentRecipient()?.let { recipient ->
                                                    viewModel.pickVisualAttachments(
                                                        VisualAttachmentRequest(recipient),
                                                        uris,
                                                        context,
                                                    )
                                                }
                                            },
                                            onCapturePhoto = capturePhoto,
                                            onRemovePendingImage = viewModel::removePendingImage,
                                            onMovePendingImage = viewModel::movePendingImage,
                                            beginImageAnnotation = viewModel::beginImageAnnotation,
                                            // v1.136 T10: 待发送文档芯片
                                            pendingDocuments = state.pendingDocuments,
                                            onRemovePendingDocument = viewModel::removePendingDocument,
                                            onInsertQuickMessage = insertQuickMessage@{ qm ->
                                                val recipient = viewModel.composerRecipient() ?: return@insertQuickMessage
                                                ioScope.launch {
                                                    val filled = resultOf {
                                                        viewModel.insertCurrentQuickMessage(qm, recipient) { readQuickMessageClipboard(context) }
                                                    }
                                                        .onError { _, cause -> Logger.w("ChatScreen", "Could not fill the quick message", cause) }
                                                        .getOrNull() == true
                                                    if (!filled && recipient == viewModel.composerRecipient()) {
                                                        MuseToast.show(localizedResources.getString(R.string.ui107_chat_quick_fill_failed))
                                                    }
                                                }
                                            },
                                            isRecording = composerVoice.recording,
                                            asrStatus = composerVoice.status,
                                            asrErrorMessage = composerVoice.error,
                                            recordingAmplitudes = composerVoice.amplitudes,
                                            onStartRecording = composerVoice.start,
                                            onStopRecording = composerVoice.stop,
                                            onCancelRecording = composerVoice.cancel,
                                            // v1.97: 工具/任务进度 pill(优先用 plan 进度,否则用 toolCallHistory)
                                            toolCallCompleted = toolCallCompleted,
                                            toolCallTotal = toolCallTotal,
                                            onShowToolCalls = { sheetState.showToolCallSheet = true },
                                            // v2.6.7: 不再向输入栏传草稿标记（UI 不留痕迹）
                                            // Entering a conversation must not open the keyboard.
                                            // The input still focuses normally when the user taps it.
                                            autoFocus = false,
                                            // v1.0.47 P5-2: 长文本粘贴转文件(默认开启,粘贴超阈值文本时提示转为附件)
                                            pasteAsFileEnabled = state.pasteAsFileEnabled,
                                            pasteAsFileThreshold = state.pasteAsFileThreshold,
                                            onAddPastedTextAsDocument = viewModel::addPastedTextAsDocument,
                                        )
                                    }
                                }
                            } // I3: 输入区错误边界收尾
                        }
                    }
                },
                // 背景图/渐变都由外层 Box 绘制; Scaffold 必须透明,否则默认 background 会把渐变盖住。
                containerColor =
                if (chatBackground.isNullOrBlank() && chatGradient == null) {
                    MaterialTheme.colorScheme.background
                } else {
                    androidx.compose.ui.graphics.Color.Transparent
                },
            ) { innerPadding ->
                // P2-13: 桌面端快捷键拦截 — Ctrl+Shift+C 复制最后一条 AI 回复
                // Enter/Shift+Enter 由 InputBar 自身处理(已在 v0.31 实现 enterToSend 逻辑),
                // 此处不重复拦截,避免破坏既有用户设置("回车发送" / "Shift+回车发送")。
                val copyLastReply: () -> Unit = {
                    messages.asReversed().firstNotNullOfOrNull { message ->
                        if (message.role == MessageRole.ASSISTANT) messageCopyText(message).takeIf(String::isNotBlank) else null
                    }?.let(onCopyMessage)
                }
                // Scaffold updates the padding during layout as the IME and composer resize.
                val topPadding = remember(innerPadding) { ChatContentPadding(top = innerPadding::calculateTopPadding) }
                val welcomePadding = remember(innerPadding) {
                    ChatContentPadding(
                        top = innerPadding::calculateTopPadding,
                        bottom = {
                            innerPadding.calculateBottomPadding() + MusePaddings.inputIslandBottomGap + MusePaddings.listBottomClearance
                        },
                    )
                }
                val floatingBlurHeader = showsConversationTopBar && !museClassic && !isMiniPhoneSurface
                val drawerChat = resolvedSurface == ChatSurface.HOME_DRAWER_TASK && !showsConversationTopBar
                val messageViewport = remember(innerPadding, resolvedSurface, floatingBlurHeader, ordinaryChat, drawerChat) {
                    ChatMessageViewport(
                        innerPadding, resolvedSurface, floatingBlurHeader,
                        keepStatusClear = ordinaryChat && !drawerChat,
                    )
                }
                val processPadding = remember(innerPadding) {
                    ChatContentPadding(bottom = { innerPadding.calculateBottomPadding() + MusePaddings.messageGap })
                }

                val processIndicatorText = if (state.isOcrProcessing) stringResource(R.string.ocr_processing_hint) else null
                Box(
                    modifier =
                    Modifier
                        .fillMaxSize()
                        // v1.0.72 fix: 去掉 top/bottom 外层 padding — 悬浮控件延伸到系统栏边界。
                        // 消息列表自身在 contentPadding 中避让输入栏。
                        // P2-13: 桌面端快捷键 — Ctrl+Shift+C 复制最后一条 AI 回复
                        // 仅在物理键盘 + Expanded 窗口下生效,避免与软键盘 IME Action 冲突
                        .onKeyEvent { event ->
                            if (!desktopShortcutsEnabled) return@onKeyEvent false
                            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                            if (event.key == DesktopShortcuts.COPY_LAST_REPLY &&
                                event.isCtrlPressed && event.isShiftPressed
                            ) {
                                copyLastReply()
                                true
                            } else {
                                false
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    // B7-01: 多选操作条
                    if (state.selectionMode) {
                        val userLabel = stringResource(R.string.favorites_role_user)
                        val assistantLabel = stringResource(R.string.channel_conversation_role_assistant)
                        val systemLabel = stringResource(R.string.favorites_role_system)
                        val toolLabel = stringResource(R.string.favorites_role_tool)
                        val selectedText = remember(messages, state.selectedMessageIds, userLabel, assistantLabel, systemLabel, toolLabel) {
                            selectedMessageCopyText(messages, state.selectedMessageIds) { role ->
                                when (role) {
                                    MessageRole.USER -> userLabel
                                    MessageRole.ASSISTANT -> assistantLabel
                                    MessageRole.SYSTEM -> systemLabel
                                    MessageRole.TOOL -> toolLabel
                                }
                            }
                        }
                        val selectionShareLabel = stringResource(R.string.chat_share_selection_text)
                        ChatSelectionBar(
                            count = state.selectedMessageIds.size,
                            onSelectAll = { viewModel.selectAllMessages(visibleMessages.map { it.id.toString() }) },
                            onCopy = { onCopyMessage(selectedText) },
                            canCopyText = selectedText.isNotBlank(),
                            // 审计修复 (8.5): 删除前弹确认 — 原实现直删,误触即丢整段对话不可恢复
                            onDelete = { selectedForDeletion = state.selectedMessageIds.takeIf { it.isNotEmpty() }?.toSet() },
                            onExport = {
                                if (selectedText.isNotBlank()) {
                                    ioScope.launch { shareChatMessageText(context, selectedText, selectionShareLabel) }
                                }
                            },
                            onExit = { viewModel.setSelectionMode(false) },
                            // v2.6.9（用户反馈）: 多选批量收藏
                            onFavorite = { viewModel.favoriteSelectedMessages() },
                            modifier =
                            Modifier
                                .align(Alignment.TopCenter)
                                // v1.0.72: 让位悬浮三岛(不遮挡)
                                .padding(topPadding)
                                .fillMaxWidth()
                                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap)
                                .zIndex(10f),
                        )
                        // 审计修复 (8.5): 多选删除确认对话框
                        selectedForDeletion?.let { selectedIds ->
                            MuseDialog(
                                onDismissRequest = { selectedForDeletion = null },
                                title = stringResource(R.string.chat_delete_selected_title),
                                content = {
                                    Text(stringResource(R.string.chat_delete_selected_message, selectedIds.size))
                                },
                                confirmText = stringResource(R.string.common_delete),
                                destructive = true,
                                onConfirm = {
                                    selectedForDeletion = null
                                    viewModel.deleteSelectedMessages(selectedIds, effectiveSessionId)
                                },
                            )
                        }
                    }
                    // 空状态与消息列表 Crossfade 过渡,避免硬切换
                    // v1.0.4 (P3-4): 用 visibleMessages 判空,性能模式下 visibleMessages 反映实际渲染状态
                    // v1.0.48: 修复 Agent Tab 进入时闪烁空状态 — HorizontalPager 动画期间目标页已 compose
                    //   但 setAgentMode 尚未执行(settledPage 触发),此时 visibleMessages=emptyList() 会闪现
                    //   "今天想聊点什么"引导。新增 loading 中间态:isAgentMode && !state.isAgentMode 期间
                    //   显示 loading 而非空状态,等 ViewModel 切换完成后再渲染消息或真正的空状态。
                    val chatScreenState =
                        when {
                            changingConversation -> 2
                            visibleMessages.isEmpty() -> 1 // 真正空会话
                            else -> 0 // 有消息
                        }
                    Crossfade(
                        targetState = chatScreenState,
                        animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS),
                        label = "chatState",
                        modifier = Modifier.fillMaxSize(),
                    ) { screenState ->
                        // v1.0.72: 当前会话"不参考记忆"标志(空白引导页开关用)
                        val currentSessionIgnoreMemory = if (state.isAgentMode) {
                            state.sessions.firstOrNull { it.id == state.agentSessionId }?.ignoreMemory ?: false
                        } else {
                            currentTaskSession?.ignoreMemory ?: false
                        }
                        if (screenState == 2 || changingConversation) {
                            // Agent Tab 加载中 — 显示 loading,不闪空状态引导
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                MuseLoadingState()
                            }
                        } else if (screenState == 1) {
                            // Read both bars in layout so a reversing IME never outruns the guide.
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(welcomePadding)
                                    .clipToBounds(),
                                contentAlignment = Alignment.Center,
                            ) {
                                EmptyChatGuide(
                                    showConfiguredOpening = onBack != null && resolvedSurface == ChatSurface.FULL,
                                    assistant = state.currentAssistant,
                                    onOpenAssistants = onOpenAssistants,
                                    // v1.0.72: 此条对话不参考记忆
                                    ignoreMemory = currentSessionIgnoreMemory,
                                    onToggleIgnoreMemory = { ignore ->
                                        viewModel.setSessionIgnoreMemory(ignore)
                                    },
                                    modifier = Modifier.padding(horizontal = MusePaddings.largeGap),
                                )
                            }
                        } else {
                            // Phase 8.10: 音量键滚动
                            // 拦截 VOLUME_UP/DOWN → listState.scrollBy,长聊天阅读体验提升
                            val volumeScrollScope = rememberCoroutineScope()
                            // v1.0.92: 最后一条用户消息 id 预计算(供 item 内 O(1) 判断)
                            val lastUserId = visibleMessages.lastOrNull { it.role == MessageRole.USER }?.id
                            val lastAssistantId = visibleMessages.lastOrNull { it.role == MessageRole.ASSISTANT && it.callReceipt == null }?.id
                            val legacyPlan = plansByMessageId[null]?.maxByOrNull { it.createdAt }
                            // v2.x 性能: 图片作品条的提示词在列表外一次算完。
                            // 旧实现是每个可见 item 各自向前扫一遍，流式期间合计 O(n²)，
                            // 且同一份工具参数每帧重新解析 JSON。key 仍然依赖 visibleMessages，
                            // 但那只是每轮一次 O(n)。
                            val imagePromptIndex = remember(messages) {
                                lazy(LazyThreadSafetyMode.NONE) { imageGenPromptsByMessage(messages) }
                            }
                            val messagesById = chatWindow.byId
                            val visibleMessagesKey =
                                remember(visibleMessages) {
                                    visibleMessages.joinToString("\u001f") { it.id.toString() }
                                }
                            val artifactsByMessage by produceState(
                                initialValue = emptyMap<String, List<ArtifactEntity>>(),
                                visibleMessagesKey,
                            ) {
                                if (visibleMessages.isEmpty()) {
                                    value = emptyMap<String, List<ArtifactEntity>>()
                                } else {
                                    viewModel.observeArtifactsByMessages(visibleMessages.map { it.id.toString() })
                                        .collect { artifacts: List<ArtifactEntity> ->
                                            value = artifacts.groupBy { it.messageId }
                                        }
                                }
                            }
                            // I3: 聊天区独立错误边界,消息列表渲染数据构建失败只降级该区域
                            RegionErrorBoundary(
                                regionName = "chat",
                                data = remember(branchIndex, imagePromptIndex) {
                                    { branchIndex.value to imagePromptIndex.value }
                                },
                            ) { (branchInfoByMessageId, imageGenPrompts) ->
                                // P2-1: Box 包裹消息列表,Expanded 模式下居中限宽 720dp
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    // B6-02: 全屏情绪皮肤(在消息列表背后)
                                    MoodSkinOverlay(visibleMessages.lastOrNull { it.role == MessageRole.ASSISTANT }?.moodSkin)
                                    // 插件槽位（ui.slot）：放在消息列表**上方**，不参与消息滚动。
                                    // 只渲染拿到 ui.slot 授权的插件；没有内容时这个调用不占任何空间。
                                    io.zer0.muse.ui.plugin.PluginSlotHost(slot = io.zer0.muse.data.plugin.PluginSlot.Id.CHAT_TOP)

                                    LazyColumn(
                                        state = listState,
                                        modifier =
                                        Modifier
                                            .fillPageContent(widthClass == WindowWidthClass.Expanded)
                                            .then(messageViewport.modifier)
                                            .drawerConversationFade(
                                                enabled = drawerChat,
                                                statusVisible = conversationStatus.visible.isNotEmpty(),
                                                top = innerPadding,
                                            )
                                            .nestedScroll(historyScrollConnection)
                                            .museJumpRail(
                                                listState = listState,
                                                sessionId = effectiveSessionId.takeUnless {
                                                    state.isLoadingMore || state.selectionMode || visibleMessages.isEmpty()
                                                },
                                                contentPadding = messageViewport.contentPadding,
                                                edgeWidth = MuseSpacing.sm,
                                                anchors = { jumpRailAnchors },
                                                isCurrentSession = {
                                                    val current = viewModel.snapshot
                                                    effectiveChatSessionId(current) == effectiveSessionId &&
                                                        !current.isSwitchingSession && !current.selectionMode && !current.isLoadingMore
                                                },
                                                onNavigationChanged = { active ->
                                                    jumpRailActive = active
                                                    if (active) historyDemand.navigate()
                                                    if (effectiveChatSessionId(viewModel.snapshot) == effectiveSessionId) {
                                                        userScrolledUp = active || listState.canScrollForward
                                                    }
                                                },
                                            )
                                            // v0.31: 音量键滚动受 chatPrefs.volumeKeyScroll 开关控制
                                            .then(
                                                if (state.chatPreferences.volumeKeyScroll) {
                                                    Modifier.onVolumeKeyEvent { direction ->
                                                        if (direction < 0) userScrolledUp = true
                                                        historyDemand.userScroll(towardsEarlier = direction < 0)
                                                        volumeScrollScope.launch {
                                                            listState.scrollBy(direction * VOLUME_SCROLL_DISTANCE_PX)
                                                            if (direction > 0 && !listState.canScrollForward) userScrolledUp = false
                                                        }
                                                    }
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                        // v1.0.92: 消息间距不再用 spacedBy —— 它按 item 数量计间距,而操作组卡
                                        // 会把组内其余消息渲染为空 item(保持消息索引不变),每个空 item 仍贡献
                                        // 一份 messageGap,工具调用一多就叠出大段幽灵空白(用户实测:22 个操作
                                        // 叠出大半屏空白)。改为普通 item 自身用底部 padding 承担 messageGap:
                                        // 空 item 零尺寸零间距,视觉间距与原版一致(列表最后一项底部会多一份
                                        // messageGap 的空隙,属可接受差异)。
                                        contentPadding = messageViewport.contentPadding,
                                    ) {
                                        // v1.0.47 P6: Agent Mode 提示卡片 — 会话锁定/弱工具降级/Agent Mode 提示。
                                        // v1.0.54: 去掉"Agent 模式已锁定会话"提示(用户反馈不需要),仅保留降级/提示。
                                        val showAgentHint =
                                            !state.weakToolHint.isNullOrEmpty() ||
                                                !state.agentModeHint.isNullOrEmpty()
                                        if (showAgentHint) {
                                            item(key = "agent_mode_hint") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    AgentModeHintCard(
                                                        isSessionLocked = false,
                                                        weakToolHint = state.weakToolHint,
                                                        agentModeHint = state.agentModeHint,
                                                        onDismissWeakToolHint = viewModel::dismissWeakToolHint,
                                                        onDismissAgentModeHint = viewModel::dismissAgentModeHint,
                                                    )
                                                }
                                            }
                                        }
                                        // v2.6.9（用户反馈）: 历史加载入口的可发现性修复。
                                        //
                                        // 旧实现只在 isLoadingMore=true 时显示 shimmer 占位，
                                        // 也就是说用户只有“已经能触发加载”的那一刻才看得到东西；
                                        // 看完这段历史后，顶部什么也没有，用户不知道还能不能往上翻。
                                        // 反馈原话：“翻页的小标志有的有有的没有，想看之前的消息看不了”。
                                        //
                                        // 现在拆成三种状态：
                                        //   正在加载 → shimmer 占位
                                        //   还有更早历史 → 可点击的“加载更早消息”入口
                                        //   已到底 / 无需加载 → 不显示
                                        if (state.isLoadingMore) {
                                            item(key = "load_more") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    HistoryLoadMorePlaceholder()
                                                }
                                            }
                                        } else if (state.hasMoreHistory) {
                                            item(key = "load_more_entry") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    HistoryLoadMoreEntry(
                                                        onClick = {
                                                            historyDemand.navigate()
                                                            savedHistoryPosition = historyPosition()
                                                            viewModel.loadMoreHistory()
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                        // F-4: /pin 置顶消息横幅(内存态,切换会话后由 switchSession 清空)
                                        state.pinnedMessageContent?.let { pinned ->
                                            item(key = "pinned_message_top") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    PinnedMessageBanner(
                                                        content = pinned,
                                                        onDismiss = viewModel::clearPinnedMessage,
                                                    )
                                                }
                                            }
                                        }
                                        itemsIndexed(
                                            // v1.0.4 (P3-4): 性能模式下渲染 visibleMessages(最近 N 条);
                                            // 非性能模式下 visibleMessages == messages,行为不变。
                                            renderRows,
                                            key = { _, row -> row.key },
                                            // v1.100: contentType 让 LazyColumn 复用同类型 item 的 measure cache。
                                            // 投影后 Header/Body/Footer 是不同 composable，必须分开复用桶；
                                            // 只有真正相同的行种类才共享测量缓存。
                                            contentType = { _, row ->
                                                when (row.kind) {
                                                    ChatMessageRenderRowKind.Header ->
                                                        "header:${row.message?.role?.name.orEmpty()}"
                                                    ChatMessageRenderRowKind.Body -> "body"
                                                    ChatMessageRenderRowKind.Footer ->
                                                        "footer:${row.message?.role?.name.orEmpty()}"
                                                    ChatMessageRenderRowKind.Complete ->
                                                        "complete:${row.message?.role?.name.orEmpty()}"
                                                }
                                            },
                                        ) { rowIndex, row ->
                                            val rowMessage = row.message ?: return@itemsIndexed
                                            val favorite = favoritesByMessage[rowMessage.id]
                                            val msg = if (!state.isFavoritesLoading && state.favoritesError == null &&
                                                (rowMessage.favorite != (favorite != null) || rowMessage.favoriteTag != favorite?.favoriteTag)
                                            ) rowMessage.copy(favorite = favorite != null, favoriteTag = favorite?.favoriteTag) else rowMessage
                                            val locationOutline = if (row.key == locatedRowKey) locationCue else Modifier
                                            val tableExport = if (canExportConversationTable && effectiveSessionId != null &&
                                                canExportChatTable(msg, streamingTableMessage)
                                            ) {
                                                { table: io.zer0.muse.ui.markdown.MarkdownTableCsv -> saveConversationTable(msg, table) }
                                            } else null
                                            if (row.kind == ChatMessageRenderRowKind.Body) {
                                                ChatRenderContinuationRow(
                                                    row = row,
                                                    modifier = locationOutline,
                                                    onSaveMarkdownTable = tableExport,
                                                    chatPreferences = messagePreferences,
                                                    highlightText =
                                                    if (msg.id.toString() == state.highlightedMessageId) {
                                                        state.searchHighlightQuery
                                                    } else {
                                                        null
                                                    },
                                                    onHtmlPreview = onHtmlPreview,
                                                    onCardAction = remember(msg.id, handleCardAction) {
                                                        { action: CardAction ->
                                                            handleCardAction(msg.id.toString(), action)
                                                        }
                                                    },
                                                )
                                                return@itemsIndexed
                                            }
                                            if (row.kind == ChatMessageRenderRowKind.Header) {
                                                val index = row.messageIndex
                                                val prevMsg = visibleMessages.getOrNull(index - 1)
                                                val showDateSeparator =
                                                    prevMsg != null &&
                                                        !isSameDay(prevMsg.createdAt, msg.createdAt)
                                                val showContextDivider =
                                                    boundaryIdForRender != null &&
                                                        msg.id.toString() == boundaryIdForRender
                                                val showAvatar = startsChatMessageGroup(prevMsg, msg)
                                                MessageBubbleHeader(
                                                    message = msg,
                                                    showAvatar = showAvatar,
                                                    showTimestamp = showAvatar,
                                                    chatPreferences = messagePreferences,
                                                    assistant = state.currentAssistant,
                                                    showDateSeparator = showDateSeparator,
                                                    showContextDivider = showContextDivider,
                                                    contextCheckpointTotalCovered = state.contextCheckpointTotalCovered,
                                                    contextDividerExpanded = contextDividerExpanded,
                                                    onToggleContextDivider = remember {
                                                        { contextDividerExpanded = !contextDividerExpanded }
                                                    },
                                                    modifier = locationOutline,
                                                )
                                                return@itemsIndexed
                                            }
                                            val index = row.messageIndex
                                            val branchInfo = branchInfoByMessageId[msg.id.toString()]?.takeIf {
                                                row.ownsInteraction && it.branchCount > 1 && msg.callReceipt == null
                                            }
                                            val stepVersion = remember(effectiveSessionId, msg.id, viewModel) {
                                                { direction: Int ->
                                                    historyDemand.navigate()
                                                    effectiveSessionId?.let { viewModel.stepMessageVersion(it, msg.id, direction) }
                                                    Unit
                                                }
                                            }
                                            val canSwitchVersions = !isStreaming && !state.isSwitchingSession && !state.selectionMode
                                            val compareVersions: (() -> Unit)? = if (branchInfo != null && ordinaryMessagePanels &&
                                                msg.role == MessageRole.ASSISTANT && msg.toolCallInfo == null
                                            ) {
                                                { messagePanels.replyVersionAnchor = msg.id }
                                            } else {
                                                null
                                            }
                                            val anchoredPlans = if (row.ownsInteraction) {
                                                plansByMessageId[msg.id.toString()].orEmpty() +
                                                    listOfNotNull(legacyPlan?.takeIf { msg.id == lastAssistantId })
                                            } else {
                                                emptyList()
                                            }
                                            if (msg.id.toString() in traceOwnerByHiddenReceipt) {
                                                MessagePlanCards(
                                                    anchoredPlans,
                                                    modifier = Modifier.padding(
                                                        start = MusePaddings.screen,
                                                        end = MusePaddings.screen,
                                                        bottom = MusePaddings.messageGap,
                                                    ),
                                                )
                                                if (branchInfo != null) {
                                                    MessageVersionSelector(branchInfo, msg.role, canSwitchVersions, stepVersion, compareVersions)
                                                }
                                                return@itemsIndexed
                                            }
                                            val prevMsg = visibleMessages.subList(0, index).asReversed().firstOrNull {
                                                it.id.toString() !in traceOwnerByHiddenReceipt
                                            }
                                            val showDateSeparator =
                                                prevMsg != null &&
                                                    !isSameDay(prevMsg.createdAt, msg.createdAt)
                                            // v2.x: 上下文分隔线 —— 画在"已压缩边界"那条消息之前。
                                            // 只用界面锚点渲染，不改动 messages，也就不可能被误落库。
                                            val showContextDivider =
                                                boundaryIdForRender != null && msg.id.toString() == boundaryIdForRender
                                            // 消息项动画、最后一条 assistant 工具与 debug 状态共用可见列表末项判断。
                                            val isLast = msg.id == visibleMessages.lastOrNull()?.id
                                            val isActiveProcessOwner = isStreaming && msg.toolCallInfo == null &&
                                                (state.streamState.replyProcessOwnerId?.let { it == msg.id } ?: isLast)
                                            // 最后一条用户提问：控制 user 消息底部的重roll按钮。
                                            // 即使 AI 报错生成了失败的 assistant 消息，只要这条 user 仍是最后提问，
                                            // 重roll就可用，用户不用删掉重发。
                                            // v1.0.92 性能: lastUserId 预计算,避免 item 内 O(n) 尾扫。
                                            val isLastUserMessage = msg.role == MessageRole.USER && lastUserId == msg.id
                                            // 工具执行与展开操作会更新 ChatUiState 的 Map。这里直接读取当前快照；
                                            // 不能用 remember(msg.id) 捕获初始 state,否则新建的任务卡/展开状态
                                            // 不会传进已存在的 LazyColumn item,页面看起来像“工具没有调用”。
                                            val expandedState = state.messageExpandedStates[msg.id.toString()]
                                            val showToolDetailsForMessage = showToolCallDetails ||
                                                msg.needsToolCard(preferences.showProcess)
                                            val taskCard = state.taskCards[msg.id.toString()].takeIf { showToolDetailsForMessage }
                                            // v1.100: isTranslating/isSpeaking 精确到 msg.id,用 derivedStateOf 收窄
                                            val isTranslating = state.isTranslating && state.translatingMessageId == msg.id
                                            val isSpeaking = state.isSpeaking && state.speakingMessageId == msg.id
                                            val artifacts = artifactsByMessage[msg.id.toString()].orEmpty()
                                            // 独立工具结果不能沿用助手署名，下一条助手回复也需要恢复自己的署名。
                                            val showAvatar = startsChatMessageGroup(prevMsg, msg)
                                            val showTimestamp = showAvatar // 头像和时间戳同步显示
                                            val currentMessage by rememberUpdatedState(msg)
                                            // v0.36 性能优化:缓存 item 级 lambda,避免父重组导致整个 MessageBubble 失效。
                                            val onEdit =
                                                remember(msg.id, viewModel, sheetState) {
                                                    {
                                                        if (currentMessage.role == MessageRole.USER) {
                                                            sheetState.editingUserMessage = viewModel.openUserMessageEdit(currentMessage)
                                                        } else if (currentMessage.role == MessageRole.ASSISTANT) {
                                                            sheetState.editingAssistantMessage = viewModel.openAssistantMessageEdit(currentMessage)
                                                        }
                                                    }
                                                }
                                            val onQuote = remember(msg.id, viewModel) { { viewModel.setReplyingTo(currentMessage) } }
                                            val onTranslate =
                                                remember(msg.id) { { lang: String -> viewModel.translateMessage(msg.id, lang) } }
                                            val onToggleFavorite = remember(msg.id, msg.favorite, viewModel) {
                                                { viewModel.setMessageFavorite(msg.id, !msg.favorite) }
                                            }
                                            val onToggleTts =
                                                remember(msg.id, viewModel) {
                                                    // v2.6.8: 朗读走导出出口，不能把卡片状态 JSON 念出来。
                                                    speechAction({ currentMessage }, viewModel::toggleTts)
                                                }
                                            val onToggleTaskCardExpand =
                                                remember(msg.id) { { viewModel.toggleTaskCardExpand(msg.id.toString()) } }
                                            val onToggleTaskCardPause =
                                                remember(msg.id) { { viewModel.toggleTaskCardPause(msg.id.toString()) } }
                                            val onToggleTaskStepPause =
                                                remember(msg.id) {
                                                    {
                                                            stepId: String ->
                                                        viewModel.toggleTaskStepPause(msg.id.toString(), stepId)
                                                    }
                                                }
                                            val onCancelTask = remember(msg.id) { { viewModel.stopTaskCard(msg.id.toString()) } }
                                            val onRetryTaskCardStep =
                                                remember(msg.id) {
                                                    {
                                                            stepId: String ->
                                                        viewModel.retryFailedStep(msg.id.toString(), stepId)
                                                    }
                                                }
                                            val onForward =
                                                remember(msg.id, viewModel) {
                                                    { forwardDraft = viewModel.prepareForwardMessage(currentMessage) }
                                                }
                                            // v1.58: 从此消息分叉对话
                                            val onFork = remember(msg.id) { { viewModel.forkSessionFromMessage(msg.id) } }
                                            // v2.x 性能: 同一个 msg.id 的回调实例必须跨重组复用。
                                            // 下游有几处把这个 lambda 当 remember 的 key（卡片桥 → 整段卡片 HTML），
                                            // 每帧换新对象就会把缓存全部打穿。key 只放不可变的 msg.id，
                                            // 可变对象（sheetState、branchInfo 等）不进 key。
                                            val onToggleTranslationExpanded =
                                                remember(msg.id) {
                                                    { viewModel.toggleMessageTranslationExpanded(msg.id.toString()) }
                                                }
                                            val onToggleSelection =
                                                remember(msg.id) { { viewModel.toggleMessageSelection(msg.id) } }
                                            val onEnterMultiSelect = remember { { viewModel.setSelectionMode(true) } }
                                            val onToggleMoodExpanded =
                                                remember(msg.id) { { viewModel.toggleMessageMoodExpanded(msg.id.toString()) } }
                                            val onToggleReasoningExpanded =
                                                remember(msg.id) {
                                                    { viewModel.toggleMessageReasoningExpanded(msg.id.toString()) }
                                                }
                                            val onProcessExpansionChange =
                                                remember(msg.id) {
                                                    { expansion: io.zer0.muse.ui.common.chat.ReplyProcessExpansion ->
                                                        viewModel.setMessageProcessExpansion(msg.id.toString(), expansion)
                                                    }
                                                }
                                            val reflectionDefault = (isLast && isStreaming) || state.chatPreferences.reflectionExpandedByDefault
                                            val onToggleReflectionExpanded =
                                                remember(msg.id, reflectionDefault) {
                                                    { viewModel.toggleMessageReflectionExpanded(msg.id.toString(), reflectionDefault) }
                                                }
                                            val onDeleteMessage = remember(msg.id, effectiveSessionId) {
                                                { viewModel.deleteMessage(msg.id, effectiveSessionId) }
                                            }
                                            val onDeleteWithFollowing =
                                                remember(msg.id, effectiveSessionId) {
                                                    { viewModel.deleteMessageWithFollowing(msg.id, effectiveSessionId) }
                                                }
                                            // v1.0.92: 卡片回传 — 脚本消息发送 / 保存为工件
                                            // v2.6.7: 与分组卡共用同一处理器，避免两套实现漂移
                                            val onCardAction =
                                                remember(msg.id) {
                                                    { action: CardAction -> handleCardAction(msg.id.toString(), action) }
                                                }
                                            val onDelegate =
                                                remember(msg, sheetState) {
                                                    { sheetState.showDelegateSheet = DelegateSheetMode.Message(msg) }
                                                }
                                            val onHandOffToAssistant = effectiveSessionId
                                                ?.takeIf {
                                                    FeatureFlags.AGENT_BOT &&
                                                        !state.isAgentMode &&
                                                        !isMiniPhoneSurface &&
                                                        !state.isSwitchingSession &&
                                                        !isStreaming &&
                                                        onOpenAgentHandoff != null
                                                }
                                                ?.let { sessionId ->
                                                    {
                                                        pendingMessageHandoff = ChatMessageHandoffSelection(
                                                            sessionId = sessionId,
                                                            message = msg,
                                                            branchKey = conversationTree.chatHandoffBranchKey(),
                                                        )
                                                    }
                                                }
                                            val onRequestMessageReview = effectiveSessionId
                                                ?.takeIf {
                                                    !state.isAgentMode &&
                                                        !isMiniPhoneSurface &&
                                                        !state.isSwitchingSession &&
                                                        !isStreaming &&
                                                        !state.selectionMode &&
                                                        msg.role == MessageRole.ASSISTANT &&
                                                        msg.content.isNotBlank() &&
                                                        msg.toolCallInfo == null
                                                }
                                                ?.let { sessionId ->
                                                    {
                                                        pendingMessageReview = ChatMessageHandoffSelection(
                                                            sessionId = sessionId,
                                                            message = msg,
                                                            branchKey = conversationTree.chatHandoffBranchKey(),
                                                        )
                                                    }
                                                }
                                            // 消息列表直接由 LazyColumn 管理位置。放置动画会在
                                            // 长对话滚动时持续参与布局，主对话帧率优先。
                                            Column(
                                                modifier = Modifier.chatMessageGap().then(locationOutline),
                                            ) {
                                                if (row.kind == ChatMessageRenderRowKind.Complete) {
                                                    // 日期分隔线渲染在消息上方
                                                    if (showDateSeparator) {
                                                        DateSeparator(timestamp = msg.createdAt)
                                                    }
                                                    // v2.x: 上下文分隔线画在"已压缩边界"那条消息之前 ——
                                                    // 它同时是这条消息的"以下是模型仍能看到的内容"的起点。
                                                    if (showContextDivider) {
                                                        ChatContextDivider(
                                                            totalCovered = state.contextCheckpointTotalCovered,
                                                            expanded = contextDividerExpanded,
                                                            onToggle = remember { { contextDividerExpanded = !contextDividerExpanded } },
                                                            // 分隔线自带水平内边距，抵消外层消息的底部间距造成的过宽留白
                                                            modifier = Modifier.padding(bottom = 0.dp),
                                                        )
                                                    }
                                                }
                                                msg.callReceipt?.let { receipt ->
                                                    val origin = remember(effectiveSessionId, state.currentAssistant?.id) {
                                                        effectiveSessionId?.let { sessionId ->
                                                            VoiceConversationOrigin(
                                                                sessionId, state.currentAssistant?.id ?: "default",
                                                                io.zer0.common.ProcessWriteGate.generation,
                                                            )
                                                        }
                                                    }
                                                    ChatCallReceiptCard(
                                                        receipt = receipt,
                                                        verbatimApproved = !state.isSwitchingSession && origin != null &&
                                                            io.zer0.muse.ui.speech.voiceConversationMatches(state, origin),
                                                        selecting = state.selectionMode,
                                                        selected = msg.id.toString() in state.selectedMessageIds,
                                                        onSelect = onToggleSelection,
                                                        onKeep = origin?.let { target ->
                                                            { text -> viewModel.keepLiveCallInDraft(target, msg.id, text) }
                                                        },
                                                        onRemoveTranscript = origin
                                                            ?.takeIf {
                                                                !state.isSwitchingSession &&
                                                                    io.zer0.muse.ui.speech.voiceConversationMatches(state, it)
                                                            }
                                                            ?.let { target ->
                                                                {
                                                                    if (io.zer0.muse.ui.speech.voiceConversationMatches(viewModel.state.value, target)) {
                                                                        ioScope.launch {
                                                                            val removed = viewModel.removeLiveCallTranscript(target, msg.id)
                                                                            MuseToast.show(
                                                                                localizedResources.getString(
                                                                                    if (removed) R.string.audit06_call_transcript_removed
                                                                                    else R.string.audit06_call_transcript_remove_failed,
                                                                                ),
                                                                            )
                                                                        }
                                                                    } else {
                                                                        MuseToast.show(localizedResources.getString(R.string.audit06_call_transcript_remove_failed))
                                                                    }
                                                                }
                                                            },
                                                        onSaveCard = origin?.let { target ->
                                                            { output -> viewModel.saveLiveCallOutputCard(target, msg.id, output) }
                                                        },
                                                        onDelete = origin?.let { target ->
                                                            {
                                                                if (io.zer0.muse.ui.speech.voiceConversationMatches(viewModel.state.value, target)) {
                                                                    viewModel.deleteMessage(msg.id, target.sessionId)
                                                                }
                                                            }
                                                        },
                                                    )
                                                    return@Column
                                                }
                                                // v2.x: 左滑引用已移除(用户反馈误触率高) — 引用改由长按菜单进入。
                                                if (!changingConversation && msg.role == MessageRole.USER && row.rendersMessageBody) {
                                                    taskNotes[msg.id.toString()]?.ShowTaskNote(active = false)
                                                }
                                                MessageBubble(
                                                    msg = msg,
                                                    assistantReplyReveal = assistantReplyReveal?.takeIf { it.messageId == msg.id.toString() },
                                                    assistantReactions = assistantReactions[msg.id.toString()].orEmpty(),
                                                    reactionNames = reactionNames,
                                                    onSelectReaction = { reaction -> viewModel.setReaction(msg.id, reaction) },
                                                    onFollowupSelection = { start, end, text ->
                                                        viewModel.forkSelectionFollowup(msg.id, start, end, text)
                                                    },
                                                    displayBody = regexDisplay.bodyOf(msg),
                                                    userBubbleDisplayBodies = regexDisplay.userBubbleBodiesOf(msg),
                                                    nativeTaskSessionId = effectiveSessionId,
                                                    onSaveMarkdownTable = tableExport,
                                                    toolPkgMessageIndex = index.takeUnless { state.isSwitchingSession },
                                                    rendersBody = row.rendersMessageBody,
                                                    rendersHeader = row.kind != ChatMessageRenderRowKind.Footer,
                                                    // v1.0.20 (Task 3): isStreaming 读派生值,避免每条消息因 input 按键重组
                                                    isStreaming = isStreaming,
                                                    isLastAssistant = isLast && msg.role == MessageRole.ASSISTANT,
                                                    isThinkingActive = isActiveProcessOwner &&
                                                        msg.role == MessageRole.ASSISTANT &&
                                                        state.streamState.isThinkingActive,
                                                    reasoningStartedAtMs = if (isActiveProcessOwner && msg.role == MessageRole.ASSISTANT) {
                                                        state.streamState.reasoningStartedAtMs
                                                    } else {
                                                        null
                                                    },
                                                    liveReasoningDurationMs = if (isActiveProcessOwner && msg.role == MessageRole.ASSISTANT) {
                                                        state.streamState.reasoningDurationMs
                                                    } else {
                                                        null
                                                    },
                                                    // v2.x: 从搜索结果跳转时,state.highlightedMessageId 命中本消息 →
                                                    // 传 searchHighlightQuery 让 MessageBubble 高亮匹配文本;否则 null
                                                    highlightText =
                                                    if (msg.id.toString() == state.highlightedMessageId) {
                                                        state.searchHighlightQuery
                                                    } else {
                                                        null
                                                    },
                                                    isTranslating = isTranslating,
                                                    // H11: 译文消息携带源消息内容(原文对照折叠),源消息缺失时不传
                                                    translationSourceContent =
                                                    msg.translationSourceId?.let { srcId ->
                                                        messagesById[srcId]
                                                            ?.let(::buildTranslationSourceText)
                                                    },
                                                    // v2.4.6: 消息自带译文(语言→译文)— 可展开块
                                                    translations = msg.translations,
                                                    isTranslationExpanded = expandedState?.isTranslationExpanded,
                                                    onToggleTranslationExpanded = onToggleTranslationExpanded,
                                                    // v2.3: debug 模式性能摘要(仅最后一条 assistant 消息)
                                                    debugInfo = if (isLast && msg.role == MessageRole.ASSISTANT) state.debugInfo else null,
                                                    onEdit = onEdit.takeUnless {
                                                        isStreaming || state.isSwitchingSession || msg.id in standaloneAssistantIds
                                                    },
                                                    onQuote = onQuote,
                                                    onOpenQuotedMessage = viewModel::openReplySource,
                                                    onPreviewQuotedMessage = if (ordinaryMessagePanels) {
                                                        { id -> messagePanels.replySourceId = id }
                                                    } else {
                                                        null
                                                    },
                                                    onCompareReplyVersions = compareVersions,
                                                    onRegenerate = effectiveSessionId?.takeUnless {
                                                        blocksLatestReplyAction || msg.id in standaloneAssistantIds ||
                                                            MessageMarkers.isMissingVisibleReply(msg.content)
                                                    }?.let { sessionId ->
                                                        {
                                                            if (!blocksReplyActionNow(latestMessageId, latestUserMessageId)) {
                                                                viewModel.regenerateLastAssistant(sessionId, msg.id)
                                                            }
                                                        }
                                                    },
                                                    restartRecoveryNote = recoveryNote.takeIf { msg.id == recoveryNoteOwner },
                                                    onContinue = effectiveSessionId?.takeIf {
                                                        msg.id == latestReplyId && msg.id !in standaloneAssistantIds &&
                                                            !blocksLatestContinuation &&
                                                            canContinueGeneration(isStreaming || state.isSwitchingSession, msg)
                                                    }?.let { sessionId ->
                                                        {
                                                            if (!blocksReplyActionNow(msg.id, latestUserMessageId)) {
                                                                viewModel.continueGeneration(sessionId, msg.id)
                                                            }
                                                        }
                                                    },
                                                    selectionMode = state.selectionMode,
                                                    selected = msg.id.toString() in state.selectedMessageIds,
                                                    onToggleSelection = onToggleSelection,
                                                    onEnterMultiSelect = onEnterMultiSelect,
                                                    onTranslate = onTranslate,
                                                    onToggleFavorite = onToggleFavorite,
                                                    // 阶段 J: 复制消息内容到剪贴板(长按 → 复制)
                                                    // M-S8: clipboard 写切到 IO 线程,避免主线程 IPC
                                                    onCopyMessage = onCopyMessage,
                                                    // Phase 8.7: TTS 朗读(仅 AI 消息)
                                                    isSpeaking = isSpeaking,
                                                    onToggleTts = onToggleTts,
                                                    isSynthesizingVoice = msg.id in state.synthesizingVoiceMessageIds,
                                                    onVoiceCompleted = remember<() -> Unit>(msg.id, playNextUnplayedVoice) {
                                                        { playNextUnplayedVoice(msg.id.toString()) }
                                                    },
                                                    // Phase 8.8: 任务卡
                                                    taskCard = taskCard,
                                                    replyTrace = if (msg.role == MessageRole.ASSISTANT && row.rendersMessageBody) {
                                                        val aggregated = traceIndex.receiptsByOwner[msg.id.toString()].orEmpty()
                                                        val ownReceipt = listOf(msg).filter {
                                                            showToolCallDetails && isReplyTraceOnlyReceipt(it)
                                                        }
                                                        val active = isActiveProcessOwner
                                                        ChatReplyTrace(
                                                            receipts = aggregated + ownReceipt,
                                                            active = active,
                                                            toolRoundActive = active && state.streamState.phase == ChatStreamPhase.TOOLING,
                                                            elapsedOriginMs = state.streamState.replyElapsedOriginMs.takeIf { active },
                                                            generationId = state.streamState.replyProcessGenerationId.takeIf { active },
                                                            showOperations = showToolCallDetails,
                                                        )
                                                    } else null,
                                                    // v2.4.5 fix: 工具调用过程显示开关(设置 → 聊天)
                                                    showToolCallDetails = showToolDetailsForMessage,
                                                    // 产物已由父消息任务卡渲染时,这里不再重复画同一张卡
                                                    cardRenderedByTaskCard =
                                                    cardRenderedByTaskCard.contains(msg.id.toString()),
                                                    // v2.x（用户反馈）: 有背景图时长文保留气泡底（保证对比度）
                                                    hasBackgroundImage = !chatBackground.isNullOrBlank(),
                                                    backgroundIsDark = backgroundIsDark,
                                                    // Phase 10.1: 任务卡交互回调
                                                    onToggleTaskCardExpand = onToggleTaskCardExpand,
                                                    onRetryTaskCardStep = onRetryTaskCardStep,
                                                    onToggleTaskCardPause = onToggleTaskCardPause,
                                                    onToggleTaskStepPause = onToggleTaskStepPause,
                                                    // R-UI-09: 任务卡取消按钮 -> 停止当前生成
                                                    onCancelTask = onCancelTask,
                                                    // v1.25: 长按菜单「委托给助手」
                                                    onDelegate = onDelegate,
                                                    onHandOffToAssistant = onHandOffToAssistant,
                                                    onRequestMessageReview = onRequestMessageReview,
                                                    // v0.29 P0-3: 分享整段对话(导出 Markdown → 系统 share sheet)
                                                    // F-2: 跨会话转发
                                                    onForward = onForward.takeUnless { state.isSwitchingSession },
                                                    onShareConversation = ({
                                                        sheetState.sessionExport = viewModel.captureSessionExport()
                                                    }).takeIf { !showsConversationTopBar && effectiveSessionId != null && !isStreaming },
                                                    onSaveChecklist = if (!isStreaming && msg.role == MessageRole.ASSISTANT &&
                                                        msg.content.isNotBlank()
                                                    ) {
                                                        { viewModel.prepareReplyChecklist(msg.id.toString()) }
                                                    } else {
                                                        null
                                                    },
                                                    onSavePresentation = if (!isStreaming && msg.role == MessageRole.ASSISTANT &&
                                                        msg.content.isNotBlank()
                                                    ) {
                                                        { viewModel.prepareReplyPresentation(msg.id.toString()) }
                                                    } else {
                                                        null
                                                    },
                                                    onFork = onFork,
                                                    // v1.48: 长按菜单"删除消息"
                                                    onDeleteMessage = onDeleteMessage,
                                                    onDeleteWithFollowing = onDeleteWithFollowing,
                                                    modelName = replyAssistantName ?: msg.modelId?.takeIf(String::isNotBlank)?.let { id ->
                                                        replyModelNames[id] ?: id
                                                    },
                                                    // v0.31: 聊天行为偏好传给 MessageBubble
                                                    chatPrefs = messagePreferences,
                                                    // Phase 4: 宿主气泡皮肤(null = 既有外观,解析与回退在 MessageBubble 内)
                                                    bubbleSkin = bubbleSkin,
                                                    // v0.48: 消息分组参数 + AI 头像来源
                                                    showAvatar = showAvatar,
                                                    showUserAvatar = !isAgentMode && state.chatPreferences.showUserAvatar,
                                                    userAvatarText = accountState.userName.ifBlank { "U" },
                                                    userAvatarUri = accountState.avatarUri,
                                                    userName = accountState.userName,
                                                    showTimestamp = showTimestamp,
                                                    assistant = state.currentAssistant,
                                                    // v1.43: 产物卡片列表与点击查看
                                                    artifacts = artifacts,
                                                    onArtifactClick = viewModel::selectArtifact,
                                                    // R11: 引用定位；展开引用即暂停自动跟随，回到底部才恢复
                                                    onOpenCitation = viewModel::openCitation,
                                                    onCitationExpandChanged = { expanded ->
                                                        if (expanded) {
                                                            userScrolledUp = true
                                                        } else if (isAtBottom) {
                                                            userScrolledUp = false
                                                        }
                                                    },
                                                    // v2.0.1: 图片作品条提示词（向前找最近一次 generate_image 调用；
                                                    // toolCalls 不持久化，重启后走 toolCallInfo 持久化路径）
                                                    // v2.x 性能: 向前扫已提到列表外一次算完，这里只查表。
                                                    imageGenPrompt = imageGenPrompts[msg.id.toString()],
                                                    // v1.45: mood/reasoning 展开状态由 ViewModel 集中管理
                                                    isMoodExpanded = expandedState?.isMoodExpanded,
                                                    isReasoningExpanded = expandedState?.isReasoningExpanded,
                                                    isReflectionExpanded = expandedState?.isReflectionExpanded,
                                                    processExpansion = expandedState?.processExpansion,
                                                    onToggleMoodExpanded = onToggleMoodExpanded,
                                                    onToggleReasoningExpanded = onToggleReasoningExpanded,
                                                    onToggleReflectionExpanded = onToggleReflectionExpanded,
                                                    onProcessExpansionChange = onProcessExpansionChange,
                                                    // HTML/SVG 代码块全屏预览
                                                    onHtmlPreview = onHtmlPreview,
                                                    // v1.0.92: 卡片回传 — 脚本消息发送 / 保存为工件
                                                    // v2.6.7: 与分组卡共用同一处理器，避免两套实现漂移
                                                    onCardAction = onCardAction,
                                                    // v2.6.8: 任务卡步骤里产物卡的回传桥 —— 同一个处理器。
                                                    // 旧实现任务卡路径根本没有桥，卡片能看不能点。
                                                    onTaskCardCardAction = handleCardAction,
                                                    // v1.138: 视觉辅助 UI — 分析中进度 + 已完成标签
                                                    // v1.0.16: 进度只在正在分析的那条消息上显示(messageId 匹配),避免所有 USER 消息同时显示"分析中"
                                                    // v1.0.20 (Task 3): visionProgress 读派生值,避免每条消息因 input 按键重组
                                                    visionAssistProgress =
                                                    if (
                                                        msg.role == MessageRole.USER &&
                                                        visionProgress?.messageId == msg.id.toString()
                                                    ) {
                                                        visionProgress
                                                    } else {
                                                        null
                                                    },
                                                    visionAssisted =
                                                    if (msg.role == MessageRole.USER) {
                                                        msg.id.toString() in state.visionAssistedMessageIds
                                                    } else {
                                                        false
                                                    },
                                                    isLastUserMessage = isLastUserMessage,
                                                    tokenStats =
                                                    if (isLast && msg.role == MessageRole.ASSISTANT && showTokenStats) {
                                                        {
                                                            TokenStatsBar(
                                                                message = msg,
                                                                streaming = isStreaming,
                                                                modifier =
                                                                Modifier
                                                                    .fillMaxWidth()
                                                                    .padding(top = MusePaddings.tightGap),
                                                            )
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                )
                                                if (branchInfo != null) {
                                                    MessageVersionSelector(branchInfo, msg.role, canSwitchVersions, stepVersion, compareVersions)
                                                }
                                                if (row.ownsInteraction && onOpenAgentHandoff != null) {
                                                    MessageHandoffLink(handoffLinks[msg.id.toString()].orEmpty()) { link ->
                                                        val current = viewModel.state.value
                                                        if (!current.isSwitchingSession && !current.isAgentMode &&
                                                            effectiveChatSessionId(current) == link.origin.sourceSessionId &&
                                                            viewModel.conversationTree.value.displayMessages.any { it.id == msg.id } &&
                                                            PendingMessageHandoffBus.publish(
                                                                link.origin.targetAssistantId,
                                                                link.origin.sourceSessionId,
                                                                link.origin.sourceMessageId,
                                                                destination = link,
                                                            )
                                                        ) {
                                                            onOpenAgentHandoff(link.origin.targetAssistantId)
                                                        }
                                                    }
                                                }
                                                if (row.ownsInteraction && effectiveSessionId != null) {
                                                    messageReviewCurrent[msg.id.toString()]?.let { record ->
                                                        MessageReviewResultCard(
                                                            record = record,
                                                            modifier = Modifier.padding(
                                                                start = MusePaddings.screen,
                                                                end = MusePaddings.screen,
                                                                bottom = MusePaddings.messageGap,
                                                            ),
                                                        )
                                                    }
                                                }
                                                MessagePlanCards(
                                                    anchoredPlans,
                                                    modifier = Modifier.padding(
                                                        start = MusePaddings.screen,
                                                        end = MusePaddings.screen,
                                                        top = MusePaddings.contentGap,
                                                    ),
                                                )
                                                if (row.ownsInteraction && !state.selectionMode) {
                                                    delegationApprovals.ForMessage(msg.id.toString())
                                                }
                                                if (msg.role == MessageRole.USER && row.ownsInteraction && !state.selectionMode) {
                                                    val task = explicitDelegations[msg.id.toString()]?.takeIf {
                                                        it.originSessionId == effectiveSessionId && it.botId == delegationSourceBot
                                                    }
                                                    if (task != null) {
                                                        Text(
                                                            text = io.zer0.muse.ui.agentbot.agentStatusLabel(task.status),
                                                            modifier = Modifier.padding(
                                                                horizontal = MusePaddings.screen,
                                                                vertical = MusePaddings.tightGap,
                                                            ),
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                        io.zer0.muse.ui.agentbot.TeamMemberReceiptsForTask(
                                                            task.taskId,
                                                            task.originSessionId,
                                                            Modifier.padding(horizontal = MusePaddings.screen),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (runningToolReply != null) {
                                            item(key = "running-tool-reply:$runningToolReply") {
                                                io.zer0.muse.ui.common.chat.RunningToolReplyBody(messagePreferences)
                                            }
                                        }
                                        // P5-G: 图片生成中占位卡片(比纯文字 LoadingDots 更有反馈感)
                                        if (state.isGeneratingImage || drawing) {
                                            // H-S5: 显式提供稳定 key
                                            item(key = "image_placeholder") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    ImageGenerationPlaceholder()
                                                }
                                            }
                                        }
                                        // v1.0.4 (P1): 视频生成中占位卡片(与图片生成对称)
                                        if (state.isGeneratingVideo) {
                                            item(key = "video_placeholder") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    VideoGenerationPlaceholder()
                                                }
                                            }
                                        }
                                        if (state.isGeneratingVoice && state.synthesizingVoiceMessageIds.isEmpty()) {
                                            item(key = "voice_placeholder") {
                                                Box(
                                                    Modifier
                                                        .padding(horizontal = MusePaddings.screen)
                                                        .padding(bottom = MusePaddings.messageGap),
                                                ) {
                                                    VoiceSynthesizingBubble(isFromUser = false)
                                                }
                                            }
                                        }
                                        // 工具审批卡片:待审批的工具调用显示审批/拒绝按钮
                                        // v2.6.4: 子助手任务卡改为唯一出口（合并了原浮动小窗与顶部委派 Banner）。
                                        // 不再受「工具调用详情」开关控制 —— 后台子任务是独立事件，
                                        // 用户关掉工具详情也应该能看到并管理它。
                                        if (!subagentActivity.isEmpty) {
                                            item(key = "subagent_task_list") {
                                                Box(Modifier.padding(bottom = MusePaddings.messageGap)) {
                                                    io.zer0.muse.ui.taskcard.SubagentTaskListCard(
                                                        activeThreads = subagentActivity.threads,
                                                        pendingTasks = subagentActivity.pending,
                                                        onCancel = { taskId -> viewModel.cancelSubagentTask(taskId) },
                                                        onCloseThread = { tid -> viewModel.closeSubagentThread(tid) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } // I3: 聊天区错误边界收尾
                    }

                    // v1.0.29: 滚动到底部按钮 — 改为 GPT 风格小圆形透明按钮,
                    // 仅在用户主动上滑(userScrolledUp)后显示,位于输入栏上方。
                    AnimatedVisibility(
                        visible = (!ordinaryChat || !state.selectionMode) && (userScrolledUp || !state.chatPreferences.autoScrollToBottom) &&
                            listState.canScrollForward && visibleMessages.isNotEmpty(),
                        enter = MuseMotion.verticalSlideFadeEnter(),
                        exit = MuseMotion.verticalSlideFadeExit(),
                        modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .offset { IntOffset(0, -bottomBarHeightPx) }
                            .padding(bottom = MusePaddings.screen),
                    ) {
                        ChatJumpToBottom(onClick = jumpToBottom)
                    }

                    // v1.4: TTS 悬浮控制器(底部右下角,InputBar 上方)
                    // 仅当 TTS 正在播放/暂停时显示(Idle 时由 AnimatedVisibility 自动隐藏)
                    TtsControllerWidget(
                        modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .offset { IntOffset(0, -bottomBarHeightPx) }
                            .padding(end = MusePaddings.screen, bottom = MusePaddings.screen),
                    )
                } // Box

                forwardDraft?.let { draft ->
                    if (viewModel.isForwardContextCurrent(draft)) {
                        key(draft) {
                            ForwardMessageDialog(
                                draft = draft,
                                sessions = state.sessions,
                                folders = state.folders,
                                onDismiss = { if (forwardDraft === draft) forwardDraft = null },
                                onForward = { targetId -> viewModel.forwardMessageToSession(targetId, draft) },
                            )
                        }
                    } else {
                        LaunchedEffect(draft) { if (forwardDraft === draft) forwardDraft = null }
                    }
                }

                if (processIndicatorText != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(processPadding),
                    ) {
                        ProcessCard(progressText = processIndicatorText)
                    }
                }

                ChatSheetHost(
                    sheetState = sheetState,
                    viewModel = viewModel,
                    knowledgeDocs = knowledgeDocs,
                    onLaunchSystemSpeech = {
                        val launch = confirmSystemSpeech
                        confirmSystemSpeech = null
                        launch?.invoke()
                    },
                    ioScope = ioScope,
                    onOpenPromptTemplateManager = onOpenPromptTemplateManager,
                    onConfirmMessageHandoff = confirmMessageHandoff,
                )
                messageReviewSource?.takeIf { messageReviewDraft == null }?.let { source ->
                    ChatAssistantPicker(
                        assistants = state.assistants.filter { it.enabled && it.id != source.sourceAssistantId },
                        currentId = null,
                        originChanged = false,
                        onDismiss = { messageReviewSource = null },
                        onPick = { assistant ->
                            when (val prepared = messageReviewCoordinator.prepare(source, assistant.id)) {
                                is MessageReviewPrepare.Ready -> {
                                    messageReviewDraft = prepared.draft
                                    messageReviewSource = null
                                    true
                                }
                                is MessageReviewPrepare.Unavailable -> {
                                    messageReviewSource = null
                                    MuseToast.show(
                                        localizedResources.getString(messageReviewProblemRes(prepared.problem)),
                                    )
                                    true
                                }
                            }
                        },
                        title = stringResource(R.string.message_review_picker_title),
                        emptyText = stringResource(R.string.message_review_no_assistants),
                        showFailure = false,
                    )
                }
                messageReviewDraft?.let { draft ->
                    key(draft) {
                        MessageReviewPreviewDialog(
                            draft = draft,
                            submitting = messageReviewSubmitting,
                            onDismiss = { if (!messageReviewSubmitting) messageReviewDraft = null },
                            onConfirm = { crossAcknowledged ->
                                if (!messageReviewSubmitting) {
                                    messageReviewSubmitting = true
                                    val targetDraft = draft
                                    messageReviewScope.launch {
                                        try {
                                            when (
                                                val submitted = messageReviewCoordinator.submit(
                                                    targetDraft,
                                                    crossAcknowledged,
                                                )
                                            ) {
                                                is MessageReviewSubmit.Completed -> {
                                                    messageReviewDraft = null
                                                    MuseToast.show(
                                                        localizedResources.getString(R.string.message_review_done),
                                                    )
                                                }
                                                is MessageReviewSubmit.Failed -> {
                                                    if (submitted.problem == MessageReviewProblem.SOURCE_CHANGED ||
                                                        submitted.problem == MessageReviewProblem.SPACE_CHANGED ||
                                                        submitted.problem == MessageReviewProblem.TARGET_UNAVAILABLE
                                                    ) {
                                                        messageReviewDraft = null
                                                    }
                                                    MuseToast.show(
                                                        localizedResources.getString(
                                                            messageReviewProblemRes(submitted.problem),
                                                        ),
                                                    )
                                                }
                                            }
                                            messageReviewRefresh += 1
                                        } finally {
                                            messageReviewSubmitting = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
                val location by viewModel.messageLocation.collectAsStateWithLifecycle()
                location?.let { request ->
                    if (viewModel.isMessageLocationCurrent(request)) {
                        val hasOtherMatches = showInChatSearch && request.query == keyword && findMatches.size > 1
                        ChatMessageContextDialog(
                            location = request,
                            onDismiss = {
                                if (request.favoriteAddress != null && viewModel.messageLocation.value === request &&
                                    viewModel.isMessageLocationCurrent(request)
                                ) {
                                    historyDemand.navigate()
                                    favoriteReturn = FavoriteReturnAnchor(request, historyDemand.capture())
                                }
                                viewModel.dismissMessageLocation(request)
                            },
                            onPreviousMatch = if (hasOtherMatches) ({ jumpToMatch(currentMatchIndex - 1) }) else null,
                            onNextMatch = if (hasOtherMatches) ({ jumpToMatch(currentMatchIndex + 1) }) else null,
                        )
                    } else {
                        LaunchedEffect(request) { viewModel.dismissMessageLocation(request) }
                    }
                }
            } // Scaffold

            // 非普通会话保留原来的浏览器浮层。
            //
            // 此前它画在 topBar 内部，而顶栏外岛是一整条玻璃 —— 胶囊位于玻璃之下，
            // 背景模糊会把它的颜色透上来，表现为「玻璃里透出一块绿色」。
            // 移到 content 层后就不再处于玻璃岛范围内。
            if (!ordinaryChat && currentBrowserManager != null) {
                val measuredTopBarDp = with(androidx.compose.ui.platform.LocalDensity.current) { topBarHeightPx.toDp() }.coerceAtLeast(topBarVisualHeight)
                androidx.compose.runtime.key(currentBrowserManager) {
                    BrowserStatusCapsule(
                        manager = currentBrowserManager,
                        modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = measuredTopBarDp)
                            .zIndex(10f),
                    )
                }
            }

        } // ConversationWallpaperContrast
    } // 背景 Box(v1.0.74 自定义聊天背景)
} // ChatScreen

// Sampling changes the foreground contrast. Keep those state reads out of the image loader's composition.
@Composable
private fun ConversationWallpaperContrast(
    wallpaper: io.zer0.muse.ui.theme.ChatWallpaper?,
    chatGradient: io.zer0.muse.data.ChatGradient?,
    conversationId: String?,
    assistantId: String,
    changingConversation: Boolean,
    vararg locals: androidx.compose.runtime.ProvidedValue<*>,
    content: @Composable (Boolean) -> Unit,
) {
    val wallpaperLuminance = rememberChatWallpaperLuminance(
        wallpaper = wallpaper,
        conversationId = conversationId,
        assistantId = assistantId,
        switching = changingConversation,
    )
    val baseColor = MaterialTheme.colorScheme.background
    val visibleGradient = chatGradient.takeIf { wallpaper == null }
    val wallpaperIsDark = wallpaperLuminance?.darkness() ?: if (wallpaper == null && !changingConversation) {
        remember(visibleGradient, baseColor) { chatGradientIsDark(visibleGradient, baseColor) }
    } else null
    val backgroundIsDark = wallpaperLuminance?.darkness() ?: (visibleGradient?.isDark() ?: (baseColor.luminance() < 0.5f))
    androidx.compose.runtime.CompositionLocalProvider(
        *locals,
        LocalChatWallpaperIsDark provides wallpaperIsDark,
        LocalChatWallpaperLuminance provides wallpaperLuminance,
    ) { content(backgroundIsDark) }
}

/**
 * F-4: 置顶消息横幅 — 显示 /pin 置顶的最后一条用户消息正文,右上角取消置顶。
 * @param content 置顶的消息文本
 * @param onDismiss 点击取消置顶回调
 */
private val topBarVisualHeight = 56.dp

@Composable
internal fun ChatHistoryResetDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    MuseDialog(
        title = stringResource(R.string.slash_command_reset_confirm_title),
        content = { Text(stringResource(R.string.slash_command_reset_confirm_body)) },
        confirmText = stringResource(R.string.common_clear),
        destructive = true,
        onDismissRequest = onDismiss,
        onConfirm = onConfirm,
    )
}

internal fun speechAction(current: () -> UIMessage, toggle: (Uuid, String) -> Unit): () -> Unit = {
    val message = current()
    toggle(message.id, InternalMarkupSanitizer.exportContent(message.content))
}

/** 只读取仍未删除、未被替代的工具结果消息，供可追溯交接提取。 */
private suspend fun retainedReviewToolMessages(
    sessions: io.zer0.muse.data.session.SessionRepository,
    sessionId: String,
): List<UIMessage> {
    val tools = sessions.getToolCallMessages(sessionId)
    if (tools.isEmpty()) return emptyList()
    val rawIds = tools.mapTo(mutableSetOf()) { it.storedKey?.id ?: it.id.toString() }
    val visible = sessions.getVisibleMessageIds(sessionId, rawIds)
    return tools.filter { (it.storedKey?.id ?: it.id.toString()) in visible }
}
