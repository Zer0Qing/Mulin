@file:OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, kotlinx.coroutines.FlowPreview::class)

package io.zer0.muse.ui.groupchat

import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.layout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.ui.common.forReading
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.roleVoiceSettings
import io.zer0.muse.data.groupchat.GroupParticipation
import io.zer0.muse.schedule.Ui107GroupScheduledTask
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.decodeGroupAttachments
import io.zer0.muse.data.groupchat.groupMemberLabel
import io.zer0.muse.data.groupchat.groupMention
import io.zer0.muse.data.groupchat.isMissingReply
import io.zer0.muse.schedule.GROUP_TEAM_OUTCOME_SUFFIX
import io.zer0.muse.schedule.GroupWhisperIssue
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.ui.agentbot.ActiveTeamMemberReceipts
import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatSelectionBar
import io.zer0.muse.ui.chat.DateSeparator
import io.zer0.muse.ui.chat.MuseExpandedInputEditor
import io.zer0.muse.ui.chat.ConversationTextSelection
import io.zer0.muse.ui.chat.ConversationSelectionPanel
import io.zer0.muse.ui.chat.copyChatText
import io.zer0.muse.ui.chat.isSameDay
import io.zer0.muse.ui.chat.rememberCameraAttachmentCapture
import io.zer0.muse.ui.chat.rememberChatMessageLocationCue
import io.zer0.muse.ui.chat.rememberDocumentAttachmentPicker
import io.zer0.muse.ui.chat.rememberSingleMessageShare
import io.zer0.muse.ui.chat.rememberVisualAttachmentPicker
import io.zer0.muse.ui.chat.shareChatMessageText
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.media.PhotoSendHandoffHost
import io.zer0.muse.ui.common.media.rememberPhotoSendHandoff
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.markdown.LocalCardSourceSession
import io.zer0.muse.ui.markdown.LocalChatLinkConsent
import io.zer0.muse.ui.markdown.rememberChatLinkConsent
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.taskcard.ForMessage
import io.zer0.muse.ui.taskcard.rememberDelegationApprovals
import io.zer0.muse.ui.theme.ChatWallpaperImage
import io.zer0.muse.ui.theme.LocalChatWallpaperIsDark
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.brush
import io.zer0.muse.ui.theme.conversationGlassBackdrop
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberChatWallpaper
import io.zer0.muse.ui.theme.rememberChatWallpaperIsDark
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.util.UUID

/** Group mood and reasoning are independent. Model names and receipts use the shared reading preferences. */
internal fun ChatPreferences.forGroupReading(): ChatPreferences = forReading().copy(
    showMoodBlock = groupShowMoodBlock,
    showReasoning = groupShowReasoning,
    showToolCallDetails = groupShowReasoning && showToolCallDetails,
)

private data class GroupReadAloudRequest(val messageId: String, val utteranceId: String)
private data class GroupReplySourcePreview(val source: GroupChatMessageEntity, val replyingSender: String?)

/**
 * 群聊详情页 — 消息流 + 输入栏 + Agent 轮转回复。
 *
 * 设计(warm-paper 风格):
 *  - Scaffold:TopAppBar(群聊名 + 返回 + 成员列表按钮)+ 底部 InputBar
 *  - 中间:LazyColumn 消息流,区分 user / assistant 消息
 *  - assistant 消息:左侧 + 头像 + senderName
 *  - user 消息:右侧
 *  - Agent 回复期间显示"正在思考..."等待状态
 *  - 消息流自动滚动到底部
 *
 * @param chatId 群聊 id
 * @param onBack 返回回调
 * @param viewModel 群聊 ViewModel
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GroupChatDetailScreen(
    chatId: String,
    onBack: () -> Unit,
    /** HTML/SVG 代码块全屏预览回调(参数为完整 HTML 源码)。 */
    onHtmlPreview: (String) -> Unit = {},
    /** B0-07: 打开提示词模板管理页。 */
    onOpenPromptTemplateManager: () -> Unit = {},
    /** v1.0.72: 编辑助手供应商(跳模型与服务设置页)。 */
    onEditAssistantProvider: (String) -> Unit = {},
    viewModel: GroupChatViewModel = koinViewModel(),
    ttsManager: TtsManager = koinInject(),
    onOpenKnowledgeDocument: (String) -> Unit = {},
    onOpenKnowledgeLibrary: () -> Unit = {},
    onOpenSkills: (() -> Unit)? = null,
    initialMessageId: String? = null,
    initialSearchQuery: String? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val chatPreferences = state.chatPreferences
    val displayPreferences = remember(chatPreferences) {
        chatPreferences.forGroupReading()
    }
    val messageActions = key(chatId) { rememberGroupMessageActions(chatId) }
    var exportWhispers by remember(chatId, state.selectedMessageIds) { mutableStateOf(false) }
    val delegationApprovals = rememberDelegationApprovals(DelegationOrigin.Surface.GROUP, chatId)
    val listState = key(chatId) { rememberLazyListState() }
    var positioned by remember(chatId) { mutableStateOf(false) }
    var followLatest by remember(chatId) { mutableStateOf(true) }
    var olderAnchor by remember(chatId) { mutableStateOf<GroupReadingPosition?>(null) }
    val messageJump by viewModel.messageJump.collectAsStateWithLifecycle()
    var highlightedJumpMessage by remember(chatId) { mutableStateOf<String?>(null) }
    val jumpCue = rememberChatMessageLocationCue(highlightedJumpMessage)
    LaunchedEffect(highlightedJumpMessage) {
        if (highlightedJumpMessage != null) {
            kotlinx.coroutines.delay(2500L)
            highlightedJumpMessage = null
        }
    }
    var showMembersDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    var showGroupTasks by rememberSaveable(chatId) { mutableStateOf(false) }
    var changingMute by remember(chatId) { mutableStateOf(false) }
    var handledInitialMessage by rememberSaveable(chatId, initialMessageId, initialSearchQuery) { mutableStateOf(false) }
    var showToolSheet by rememberSaveable(chatId) { mutableStateOf(false) }
    var showExpandedInput by rememberSaveable(chatId) { mutableStateOf(false) }
    // v1.97: 群聊编辑对话框
    var showEditDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    var showSearchDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(chatId) { mutableStateOf("") }
    var searchContextId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var openingSearchResult by remember(chatId) { mutableStateOf(false) }
    val searchScroll = key(chatId, searchQuery.trim()) { rememberScrollState() }
    LaunchedEffect(showSearchDialog, chatId, state.currentChat?.id) {
        if (showSearchDialog && state.currentChat?.id == chatId) viewModel.searchMessages(searchQuery)
    }
    var showProviderDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    // v1.77: 消息长按菜单 + 删除确认
    var messageMenuTarget by remember(chatId) { mutableStateOf<GroupChatMessageEntity?>(null) }
    val textSelection = remember(chatId) { ConversationTextSelection() }
    var pendingDeletion by rememberSaveable(chatId) { mutableStateOf(emptyList<String>()) }
    // v1.x: 多选批量删除确认
    // v2.x: 引用回复 / 悄悄话 / 表决 / 总结 对话框状态
    var replyToId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var replyMessageId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var replyText by rememberSaveable(chatId) { mutableStateOf("") }
    var replySubmitting by remember(chatId) { mutableStateOf(false) }
    var replyError by remember(chatId) { mutableStateOf<Int?>(null) }
    var replySourcePreview by remember(chatId) { mutableStateOf<GroupReplySourcePreview?>(null) }
    var replyLookup by remember(chatId) { mutableStateOf<Job?>(null) }
    var replyContextId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var showMoreMeetingSheet by rememberSaveable(chatId) { mutableStateOf(false) }
    var whisperDraft by rememberGroupWhisperDraft(chatId)
    var showWhisperPicker by key(chatId) { rememberSaveable { mutableStateOf(false) } }
    var showVoteDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    var showSummaryDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    var showMentionDialog by rememberSaveable(chatId) { mutableStateOf(false) }
    // v2.x: 群聊上下文管理 sheet(群共享文档 + AI 专属上下文)
    var showContextSheet by rememberSaveable(chatId) { mutableStateOf(false) }
    var expandedMessageIds by rememberSaveable(chatId) { mutableStateOf(arrayListOf<String>()) }
    val roundFolds = remember(state.currentMessages, expandedMessageIds) {
        groupRoundFolds(state.currentMessages, expandedMessageIds.toSet())
    }
    val visibleMessages = remember(chatId, state.currentMessages, roundFolds) {
        state.currentMessages.withIndex().filter { (index, message) ->
            index !in roundFolds.byHiddenIndex && message.chatId == chatId
        }
    }
    val hasOlderRow = state.hasMoreHistory || state.isLoadingMore ||
        (state.historyLoadFailed && visibleMessages.isNotEmpty())
    val messageRowIndex = remember(visibleMessages, hasOlderRow) {
        val offset = if (hasOlderRow) 1 else 0
        visibleMessages.mapIndexed { index, row -> row.value.id to index + offset }.toMap()
    }
    val latestRowIndex by rememberUpdatedState(messageRowIndex)
    val liveReply = state.copy(chatPreferences = displayPreferences).liveReplyFor(chatId)
    val tailIndex = visibleMessages.size + (if (hasOlderRow) 1 else 0) + (if (liveReply != null) 1 else 0)
    val latestTailIndex by rememberUpdatedState(tailIndex)
    val ownsHistory = state.historyChatId == chatId
    val assistantReplyReveal = io.zer0.muse.ui.chat.rememberAssistantReplyReveal(
        conversation = chatId.takeIf { ownsHistory },
        enabled = state.chatPreferences.showAssistantReplyBubbles,
        running = liveReply != null,
        hasStreamingBody = liveReply?.content != null,
        turnKey = liveReply?.let { "${it.turnStartedAt}:${it.speakerId}" },
        latestReplyId = visibleMessages.lastOrNull {
            it.value.senderType == "assistant" && it.value.messageType == "normal"
        }?.value?.id,
        cancelled = state.stoppingGeneration,
    )
    val groupMessagesById = remember(chatId, state.currentMessages) {
        state.currentMessages.filter { it.chatId == chatId }.associateBy(GroupChatMessageEntity::id)
    }
    val teamOutcomesBySource = remember(groupMessagesById) {
        groupMessagesById.values.filter { it.isTeamOutcome() }.groupBy { it.replyToId }
    }
    val activeTeamRuns by viewModel.activeTeamRuns.collectAsStateWithLifecycle()
    val activeTeamsBySource = remember(chatId, activeTeamRuns, groupMessagesById) {
        activeTeamRuns.entries.filter { (runId, request) ->
            request.chatId == chatId && "$runId$GROUP_TEAM_OUTCOME_SUFFIX" !in groupMessagesById
        }.groupBy({ it.value.inputMessageId }, { it.key })
    }
    fun expandRoundContaining(messageId: String) {
        val index = state.currentMessages.indexOfFirst { it.id == messageId }
        val fold = roundFolds.byHiddenIndex[index] ?: return
        expandedMessageIds = ArrayList(expandedMessageIds + fold.messageIds)
    }
    LaunchedEffect(chatId, ownsHistory, state.historyReady, visibleMessages.isNotEmpty()) {
        if (positioned || !ownsHistory || !state.historyReady || visibleMessages.isEmpty()) return@LaunchedEffect
        val anchor = viewModel.readingPosition(chatId)?.takeIf { it.messageId in groupMessagesById }
        followLatest = anchor == null
        if (anchor == null) {
            listState.requestScrollToItem(tailIndex)
        } else {
            expandRoundContaining(anchor.messageId)
            val row = snapshotFlow { latestRowIndex[anchor.messageId] }.filterNotNull().first()
            listState.requestScrollToItem(row, anchor.offset)
        }
        positioned = true
    }
    LaunchedEffect(chatId, positioned) {
        if (!positioned) return@LaunchedEffect
        snapshotFlow {
            if (followLatest && (state.chatPreferences.autoScrollToBottom || !listState.canScrollForward)) {
                null
            } else {
                listState.groupReadingAnchor(latestRowIndex)
            }
        }.collect { viewModel.rememberReadingPosition(chatId, it) }
    }
    LaunchedEffect(chatId, positioned, messageJump) {
        val jump = messageJump ?: return@LaunchedEffect
        highlightedJumpMessage = null
        val targetId = jump.messageId
        if (!positioned || viewModel.messageJump.value != jump) return@LaunchedEffect
        if (targetId !in groupMessagesById) return@LaunchedEffect
        olderAnchor = null
        followLatest = false
        expandRoundContaining(targetId)
        val row = snapshotFlow { latestRowIndex[targetId] }.filterNotNull().first()
        if (viewModel.messageJump.value != jump) return@LaunchedEffect
        listState.scrollToItem(row)
        if (viewModel.messageJump.value == jump) {
            highlightedJumpMessage = targetId
            viewModel.cancelMessageJump(chatId)
        }
    }
    val selectionMode = state.selectedMessageIds.isNotEmpty()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var reading by remember(chatId, ttsManager) { mutableStateOf<GroupReadAloudRequest?>(null) }
    val playingUtterance by remember(ttsManager) {
        ttsManager.playbackState.map { playback ->
            playback.utteranceId.takeIf { playback.isActive }
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    val readingMessageId = reading?.takeIf { it.utteranceId == playingUtterance }?.messageId
    fun stopGroupReading() {
        reading?.let { ttsManager.stopUtterance(it.utteranceId) }
        reading = null
    }
    DisposableEffect(chatId, ttsManager) {
        onDispose { stopGroupReading() }
    }
    fun toggleGroupReading(message: GroupChatMessageEntity, text: String) {
        if (readingMessageId == message.id) {
            stopGroupReading()
            return
        }
        val request = GroupReadAloudRequest(message.id, UUID.randomUUID().toString())
        val voice = state.assistants.firstOrNull { message.senderType == "assistant" && it.id == message.senderId }
            ?.roleVoiceSettings()?.speech?.takeIf { it.valid }
        val previous = reading?.takeIf { it.messageId == message.id }
        val resumed = previous != null && ttsManager.retryReading(
            previous.utteranceId, text, request.utteranceId, voice?.voiceId, voice?.engine,
        )
        val started = resumed || if (voice == null) {
            ttsManager.speak(text, request.utteranceId)
        } else {
            ttsManager.speakWithClonedVoice(text, request.utteranceId, voice.voiceId, voice.engine)
        }
        if (started) {
            reading = request
        } else {
            val feedback = when {
                voice != null -> R.string.chat_voice_synth_failed_toast
                ttsManager.initFailedState.value -> R.string.speech_tts_init_failed
                else -> R.string.tts_not_ready
            }
            MuseToast.show(context.getString(feedback))
        }
    }
    val archiveActions = rememberGroupArchiveActions(viewModel::setArchived)
    val shareSelectionLabel = stringResource(R.string.chat_share_selection_text)
    fun copyText(text: String) {
        scope.launch { copyChatText(context, text) }
    }
    fun shareText(text: String, label: String) {
        scope.launch { shareChatMessageText(context, text, label) }
    }
    fun openReplySource(sourceId: String, replyingSender: String?) {
        replyLookup?.cancel()
        replyLookup = scope.launch {
            val source = viewModel.readGroupReplySource(chatId, sourceId)
            if (!isActive) return@launch
            if (source == null) {
                MuseToast.show(localizedResources.getString(R.string.quote_source_unavailable))
            } else {
                replySourcePreview = GroupReplySourcePreview(source, replyingSender)
            }
        }
    }
    fun closeReply() {
        replyToId = null
        replyMessageId = null
        replyText = ""
        replyError = null
    }
    val haptic = LocalHapticFeedback.current
    // Phase 4: 群聊气泡共用同一份宿主皮肤;null = 既有群聊外观(解析与回退在气泡组件内)。
    // 插件皮肤与单聊同源:读取时重新校验,插件禁用/卸载后回退内置 default。
    val pluginSkinSource: io.zer0.muse.ui.theme.PluginSkinSource =
        org.koin.compose.koinInject()
    val bubbleSkinStore = remember(context, pluginSkinSource) {
        io.zer0.muse.ui.theme.BubbleSkinStore(context, pluginSkinSource)
    }
    val bubbleSkin by bubbleSkinStore.selectedSkinFlow.collectAsStateWithLifecycle(initialValue = null)

    val currentVisualRecipient = { viewModel.visualAttachmentRecipient(chatId) }
    val pickVisualMedia = rememberVisualAttachmentPicker(
        currentRecipient = currentVisualRecipient,
        onSelected = { request, uris -> viewModel.addSelectedMedia(request.recipient, uris) },
    )
    val pickDocument = rememberDocumentAttachmentPicker(
        currentRecipient = currentVisualRecipient,
        onSelected = { request, uri -> viewModel.addSelectedFile(request.recipient, uri) },
    )
    val capturePhoto = rememberCameraAttachmentCapture(
        currentRecipient = currentVisualRecipient,
        onSelected = { request, uri -> viewModel.addSelectedMedia(request.recipient, listOf(uri)) },
    )

    var attachmentMessageId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var attachmentIndex by rememberSaveable(chatId) { mutableStateOf(0) }
    var attachmentGeneration by rememberSaveable(chatId) { mutableStateOf(0L) }

    // v1.112 (C2): Prompt 模板选择 sheet 状态
    var showKnowledgePicker by rememberSaveable(chatId) { mutableStateOf(false) }
    var showPromptTemplateSheet by rememberSaveable(chatId) { mutableStateOf(false) }
    var selectedTemplateId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    val settings: io.zer0.muse.data.SettingsRepository = org.koin.compose.koinInject()
    val composerAsrConfig by remember(viewModel) { viewModel.observeComposerAsrConfig() }
        .collectAsStateWithLifecycle(initialValue = io.zer0.muse.asr.AsrConfig())
    val account by settings.accountStateFlow.collectAsStateWithLifecycle(initialValue = io.zer0.muse.data.AccountState())
    val promptTemplates by settings.promptTemplatesFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    // 进入页面时选中该群聊(加载消息流)
    LaunchedEffect(chatId) {
        viewModel.selectChat(chatId)
    }

    // M7: 群聊被删除时自动返回列表页
    LaunchedEffect(state.chatDeleted) {
        if (state.chatDeleted) onBack()
    }

    // v1.126: 错误提示自动清除(显示 3 秒后重置)
    LaunchedEffect(state.errorMessage) {
        if (state.errorMessage != null) {
            kotlinx.coroutines.delay(3000)
            viewModel.clearError()
        }
    }

    val requestOlder: () -> Unit = {
        if (positioned && ownsHistory && state.hasMoreHistory && !state.isLoadingMore) {
            followLatest = false
            olderAnchor = listState.groupReadingAnchor(messageRowIndex)
            viewModel.loadMoreHistory()
        }
    }
    val onUserReachedTop by rememberUpdatedState {
        if (!state.historyLoadFailed) requestOlder()
    }
    val canFollowOnUserScroll by rememberUpdatedState(!state.isLoadingMore && olderAnchor == null && messageJump == null)
    val userScroll = remember(chatId, listState) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    val delta = consumed.y + available.y
                    if (delta > 0f) {
                        followLatest = false
                        if (!listState.canScrollBackward) onUserReachedTop()
                    } else if (delta < 0f && !listState.canScrollForward && canFollowOnUserScroll) {
                        followLatest = true
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (consumed.y < 0f && !listState.canScrollForward && canFollowOnUserScroll) followLatest = true
                return Velocity.Zero
            }
        }
    }
    val readingCount = remember(chatId) { androidx.compose.runtime.mutableIntStateOf(0) }
    val autoScroll = state.chatPreferences.autoScrollToBottom
    val canFollow by rememberUpdatedState(
        positioned && ownsHistory && followLatest && autoScroll && messageJump == null && !selectionMode &&
            olderAnchor == null && readingCount.intValue == 0 && messageMenuTarget == null && !textSelection.active,
    )
    LaunchedEffect(chatId, canFollow, visibleMessages.lastOrNull()?.value?.id, tailIndex, liveReply?.phase) {
        if (canFollow && !listState.isScrollInProgress) listState.requestScrollToItem(tailIndex)
    }
    LaunchedEffect(chatId, canFollow) {
        if (!canFollow) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()
            Triple(last?.index, last?.size, listState.canScrollForward && !listState.isScrollInProgress)
        }.sample(200L).collect { (_, _, overflow) ->
            if (overflow && followLatest && canFollow && !textSelection.active && !listState.isScrollInProgress &&
                listState.canScrollForward && state.historyChatId == chatId && state.chatPreferences.autoScrollToBottom
            ) {
                listState.requestScrollToItem(latestTailIndex, Int.MAX_VALUE / 2)
            }
        }
    }
    LaunchedEffect(chatId, listState) {
        snapshotFlow {
            val layout = listState.layoutInfo
            layout.viewportSize.height to layout.afterContentPadding
        }.drop(1).collect {
            if (canFollow && followLatest && !listState.isScrollInProgress) listState.requestScrollToItem(latestTailIndex)
        }
    }
    LaunchedEffect(chatId, state.isLoadingMore, state.lastHistoryLoadCount) {
        if (!ownsHistory || state.isLoadingMore) return@LaunchedEffect
        val anchor = olderAnchor
        if (state.lastHistoryLoadCount > 0) {
            // 加载更早消息可能改变轮次边界，先展开原本在视口中的那条消息。
            if (anchor != null && anchor.messageId in groupMessagesById && listState.firstVisibleItemIndex == 0) {
                expandRoundContaining(anchor.messageId)
                val row = snapshotFlow { latestRowIndex[anchor.messageId] }.filterNotNull().first()
                if (olderAnchor == anchor && !followLatest) listState.requestScrollToItem(row, anchor.offset)
            }
            viewModel.clearHistoryLoadCount()
        }
        olderAnchor = null
    }

    val currentGroup = state.currentChat?.takeIf { it.id == chatId }
    val participationFlow = remember(currentGroup?.id, currentGroup?.createdAt, viewModel) {
        val policy: kotlinx.coroutines.flow.Flow<GroupParticipation?> =
            currentGroup?.let(viewModel::observeParticipation) ?: kotlinx.coroutines.flow.flowOf(null)
        policy.catch { error ->
            io.zer0.common.Logger.w("GroupChatDetail", "Could not load group participation", error)
            emit(null)
        }
    }
    val groupParticipation by participationFlow.collectAsStateWithLifecycle(initialValue = null)
    val participation = groupParticipation ?: GroupParticipation()
    suspend fun openPublicMessage(messageId: String) {
        val source = viewModel.readGroupReplySource(chatId, messageId)
        when {
            source == null -> MuseToast.show(localizedResources.getString(R.string.quote_source_unavailable))
            source.id in groupMessagesById -> viewModel.jumpToMessage(source.id)
            else -> replyContextId = source.id
        }
    }
    LaunchedEffect(chatId, initialMessageId, initialSearchQuery, positioned, state.historyReady, currentGroup?.id, visibleMessages.isEmpty()) {
        if (handledInitialMessage || (!positioned && visibleMessages.isNotEmpty()) ||
            !ownsHistory || !state.historyReady || currentGroup == null
        ) return@LaunchedEffect
        val messageId = initialMessageId ?: return@LaunchedEffect
        openPublicMessage(messageId)
        handledInitialMessage = true
    }
    val museClassic = io.zer0.muse.ui.chat.useMuseClassicHeader(settings)
    val acquaintance = if (museClassic && currentGroup != null) {
        io.zer0.muse.ui.chat.classicAcquaintanceHeader(
            io.zer0.muse.data.AcquaintanceOwner(io.zer0.muse.data.AcquaintanceOwner.Kind.GROUP, currentGroup.id),
            currentGroup.createdAt,
        )
    } else {
        null
    }
    val assistantReactions = if (currentGroup != null) {
        key(viewModel, chatId) {
            val rows by remember { viewModel.observeAssistantReactions(chatId) }
                .collectAsStateWithLifecycle(initialValue = emptyList())
            remember(rows) { rows.groupBy { it.targetMessageId } }
        }
    } else {
        emptyMap()
    }
    val canEditGroupDraft = ownsHistory && state.composerReady && !state.isAgentResponding
    val canWriteWhileWaiting = ownsHistory && state.composerReady && currentGroup != null &&
        state.meetingAction == null && !state.isWhispering &&
        state.teams.none { it.id == currentGroup.teamId && it.workflow != null }
    val pendingFileCount = state.pendingFileAttachments.groupFileExcerptCount()
    val canSendGroupDraft = canEditGroupDraft && !state.sendingMessage && !state.readingAttachment &&
        pendingFileCount <= GROUP_FILE_EXCERPT_LIMIT &&
        (state.inputText.isNotBlank() || state.pendingImages.isNotEmpty() || state.pendingFileAttachments.isNotEmpty())
    val photoHandoff = rememberPhotoSendHandoff(chatId, enabled = ownsHistory)
    val sendGroupDraft: () -> Unit = {
        val photos = viewModel.state.value.pendingImages
        val photoAdmission = photoHandoff?.capture(photos)
        val queued = if (photoAdmission == null) {
            viewModel.sendMessage(chatId)
        } else {
            viewModel.sendWithPhotoHandoff(chatId) { id, sentPhotos ->
                if (photos === sentPhotos) photoAdmission(id, null) else photoHandoff.cancel()
            }
        }
        if (queued) keyboard?.hide() else photoHandoff?.cancel()
    }
    val chatName = currentGroup?.name ?: stringResource(R.string.groupchat_default_name)
    val memberIds = remember(currentGroup?.memberIdsJson) {
        currentGroup?.let(viewModel::parseMemberIds).orEmpty()
    }
    val membersById = remember(state.assistants) { state.assistants.associateBy { it.id } }
    val reactionNames = remember(membersById) { membersById.mapValues { (_, assistant) -> assistant.name } }
    val meetingMembers = remember(memberIds, membersById) {
        memberIds.distinct().mapNotNull(membersById::get).filter { it.enabled && it.allowGroupChat }
    }
    val observerIds = remember(currentGroup?.observerIdsJson) {
        currentGroup?.let(viewModel::parseObserverIds).orEmpty().toSet()
    }
    val publicSpeakers = remember(meetingMembers, observerIds) {
        meetingMembers.filterNot { it.id in observerIds }
    }
    val mentionableMembers = remember(publicSpeakers) { publicSpeakers.mapTo(mutableSetOf()) { it.id } }
    fun mentionMember(member: AssistantEntity) {
        val current = state.inputText
        val separator = if (current.isEmpty() || current.last().isWhitespace()) "" else " "
        viewModel.updateInput(chatId, "$current$separator${groupMention(member, publicSpeakers)} ")
    }
    val teamId = currentGroup?.teamId
    val usesTeamWorkflow = teamId != null && state.teams.any { it.id == teamId && it.workflow != null }
    val discussionModeLabel = currentGroup?.discussionMode?.takeIf { teamId == null || (state.teamsLoaded && !usesTeamWorkflow) }
    val noPublicSpeakers = currentGroup != null && state.assistantsLoaded && publicSpeakers.isEmpty() &&
        (teamId == null || (state.teamsLoaded && !usesTeamWorkflow))

    val backgroundSettings = org.koin.compose.koinInject<io.zer0.muse.data.SettingsRepository>()
    val defaultBackground by backgroundSettings.chatBackgroundFlow.collectAsStateWithLifecycle(initialValue = null)
    val darkBackground by backgroundSettings.chatBackgroundDarkFlow.collectAsStateWithLifecycle(initialValue = null)
    val chatGradient by backgroundSettings.chatGradientFlow.collectAsStateWithLifecycle(initialValue = null)
    val chatBackground = if (io.zer0.muse.ui.theme.LocalIsDarkTheme.current && !darkBackground.isNullOrBlank()) {
        darkBackground
    } else {
        defaultBackground
    }
    val wallpaper = rememberChatWallpaper(chatBackground)
    val wallpaperIsDark = rememberChatWallpaperIsDark(wallpaper, chatGradient, chatId)

    PhotoSendHandoffHost(photoHandoff, Modifier.fillMaxSize()) {
        // v2.6: 页面级玻璃背景层 —— 与单聊同构。
        // 关键:backdrop 层只包背景本身,内容作兄弟节点,避免
        // “玻璃取 backdrop → backdrop 含玻璃”的渲染递归(会导致 RenderThread 栈溢出)。
        val glassConfig = io.zer0.muse.ui.theme.LocalLiquidGlass.current
        val pageLayerBackdrop = rememberGlassBackdrop(glassConfig)
        val messageBackdrop = rememberGlassBackdrop(glassConfig)
        val chromeBackdrop = conversationGlassBackdrop(pageLayerBackdrop, messageBackdrop)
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
                    contentDescription = stringResource(R.string.groupchat_bg_cd), // 前端修复 (i18n-1)
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                chatGradient?.let { gradient -> Box(Modifier.fillMaxSize().background(gradient.brush())) }
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            LocalCardSourceSession provides chatId,
            LocalChatWallpaperIsDark provides wallpaperIsDark,
            LocalChatLinkConsent provides rememberChatLinkConsent(chatId),
            io.zer0.muse.ui.common.chat.LocalReadingCount provides readingCount,
            io.zer0.muse.ui.common.chat.LocalMessageMultiSelect provides selectionMode,
            LocalChatMessageCanvas provides MaterialTheme.colorScheme.background.takeIf {
                chatBackground.isNullOrBlank() && chatGradient == null
            },
            io.zer0.muse.ui.common.chat.LocalMoodCardHasCustomBackdrop provides
                (!chatBackground.isNullOrBlank() || chatGradient != null),
            io.zer0.muse.ui.theme.LocalLayerBackdrop provides
                (chromeBackdrop ?: io.zer0.muse.ui.theme.LocalLayerBackdrop.current),
        ) {
            MusePageScaffold(
                contentBackdrop = messageBackdrop,
                chromeBackdrop = chromeBackdrop,
                snackbarHost = { SnackbarHost(archiveActions.snackbarHost) },
                floatingActionButton = {
                    if (positioned && !selectionMode && !textSelection.active && listState.canScrollForward &&
                        !listState.isScrollInProgress && (!followLatest || !autoScroll || liveReply == null)
                    ) {
                        MuseTopBarIconButton(
                            icon = MuseIcons.arrowDown,
                            contentDescription = stringResource(R.string.groupchat_go_to_latest),
                            onClick = {
                                viewModel.cancelMessageJump(chatId)
                                olderAnchor = null
                                followLatest = true
                                listState.requestScrollToItem(tailIndex)
                            },
                        )
                    }
                },
                topBar = {
                    var showTopMenu by rememberSaveable(chatId) { mutableStateOf(false) }
                    Column {
                        GroupChatTitleBar(
                            name = chatName,
                            memberCount = memberIds.size.takeIf { currentGroup != null },
                            onBack = onBack,
                            onShowMembers = { showMembersDialog = true },
                            menuOpen = showTopMenu,
                            onOpenMenu = { showTopMenu = true },
                            onStopReading = if (readingMessageId != null) ::stopGroupReading else null,
                            museClassic = museClassic,
                            duration = acquaintance?.duration,
                            discussionMode = discussionModeLabel,
                        )
                        if (ownsHistory) {
                            val errors = listOfNotNull(state.errorMessage) + state.activities
                                .filter { it.status == AgentActivityStatus.ERROR }
                                .map { stringResource(R.string.groupchat_speaker_reply_failed, it.assistantName) }
                            GroupErrorNotice(chatId, errors)
                        }
                    }
                    if (showTopMenu) {
                        ChatMoreActionSheet(
                            quickActions = emptyList(),
                            sessionTitle = stringResource(R.string.home_tab_group_chat),
                            toolTitle = stringResource(R.string.groupchat_tools),
                            sessionRows = listOfNotNull(
                                ChatMoreRow.Action(
                                    key = "search",
                                    icon = MuseIcons.search,
                                    label = stringResource(R.string.groupchat_search),
                                    enabled = currentGroup != null,
                                    onClick = {
                                        showTopMenu = false
                                        showSearchDialog = true
                                    },
                                ),
                                ChatMoreRow.Action(
                                    key = "context",
                                    icon = MuseIcons.folder,
                                    label = stringResource(R.string.groupchat_tool_context),
                                    enabled = currentGroup != null,
                                    onClick = {
                                        showTopMenu = false
                                        showContextSheet = true
                                    },
                                ),
                                ChatMoreRow.Action(
                                    key = "members",
                                    icon = MuseIcons.users,
                                    label = stringResource(R.string.groupchat_tool_members),
                                    enabled = currentGroup != null,
                                    onClick = {
                                        showTopMenu = false
                                        showMembersDialog = true
                                    },
                                ),
                                ChatMoreRow.Toggle(
                                    key = "mute",
                                    icon = MuseIcons.bell,
                                    label = stringResource(R.string.ui107_group_mute),
                                    checked = participation.muted,
                                    enabled = currentGroup != null && groupParticipation != null && !changingMute,
                                    onToggle = { muted ->
                                        if (!changingMute) {
                                            changingMute = true
                                            scope.launch {
                                                try {
                                                    if (!viewModel.setMessageMute(chatId, muted)) {
                                                        MuseToast.show(localizedResources.getString(R.string.common_save_failed))
                                                    }
                                                } catch (error: Exception) {
                                                    if (error is kotlinx.coroutines.CancellationException) throw error
                                                    io.zer0.common.Logger.w("GroupChatDetail", "Could not save group mute", error)
                                                    MuseToast.show(localizedResources.getString(R.string.common_save_failed))
                                                } finally {
                                                    changingMute = false
                                                }
                                            }
                                        }
                                    },
                                ),
                                ChatMoreRow.Action(
                                    key = "schedule",
                                    icon = MuseIcons.clock,
                                    label = stringResource(R.string.ui107_group_tasks),
                                    enabled = currentGroup != null,
                                    onClick = {
                                        showTopMenu = false
                                        showGroupTasks = true
                                    },
                                ),
                                ChatMoreRow.Action(
                                    key = "edit",
                                    icon = MuseIcons.edit,
                                    label = stringResource(R.string.groupchat_edit_cd),
                                    enabled = currentGroup != null,
                                    onClick = {
                                        showTopMenu = false
                                        showEditDialog = true
                                    },
                                ),
                                acquaintance?.editAction,
                                ChatMoreRow.Action(
                                    key = "archive",
                                    icon = if (currentGroup?.isArchived == true) MuseIcons.reply else MuseIcons.archive,
                                    enabled = currentGroup != null && !archiveActions.isUpdating(chatId),
                                    label = if (currentGroup?.isArchived == true) {
                                        stringResource(
                                            R.string.groupchat_unarchive,
                                        )
                                    } else {
                                        stringResource(R.string.groupchat_archive)
                                    },
                                    onClick = {
                                        showTopMenu = false
                                        val chat = currentGroup ?: return@Action
                                        archiveActions.change(chat.id, chat.name, !chat.isArchived)
                                    },
                                ),
                            ),
                            toolRows = listOf(
                                ChatMoreRow.Action(
                                    key = "meeting",
                                    icon = MuseIcons.chat,
                                    label = stringResource(R.string.groupchat_meeting),
                                    enabled = currentGroup != null && !state.isAgentResponding && !state.sendingMessage,
                                    onClick = {
                                        showTopMenu = false
                                        showMoreMeetingSheet = true
                                    },
                                ),
                                ChatMoreRow.Action(
                                    key = "provider",
                                    icon = MuseIcons.memoryChip,
                                    label = stringResource(R.string.settings141_chat_member_models),
                                    enabled = currentGroup != null,
                                    onClick = {
                                        showTopMenu = false
                                        showProviderDialog = true
                                    },
                                ),
                            ),
                            onDismiss = { showTopMenu = false },
                        )
                    }
                },
                containerColor = if (chatBackground.isNullOrBlank() && chatGradient == null) {
                    MaterialTheme.colorScheme.background
                } else {
                    androidx.compose.ui.graphics.Color.Transparent
                },
                bottomBar = {
                    Column(
                        modifier = Modifier.museBottomBarInsets(),
                    ) {
                        // A4: 多选批量操作栏 — 与单聊共用 ChatSelectionBar 统一组件
                        if (selectionMode) {
                            val whisper = stringResource(R.string.groupchat_whisper)
                            val selected = state.currentMessages.filter { it.id in state.selectedMessageIds }
                            val selectedText = remember(selected, whisper) {
                                selectedGroupMessageText(selected, state.selectedMessageIds, whisper)
                            }
                            val containsWhispers = selected.any { it.whisperTargetId != null }
                            if (exportWhispers) {
                                MuseDialog(
                                    title = stringResource(R.string.groupchat_share_whisper_title),
                                    content = { Text(stringResource(R.string.groupchat_share_whisper_body)) },
                                    confirmText = stringResource(R.string.common_share),
                                    dismissText = stringResource(R.string.common_cancel),
                                    onDismissRequest = { exportWhispers = false },
                                    onDismiss = { exportWhispers = false },
                                    onConfirm = {
                                        exportWhispers = false
                                        if (selectedText.isNotBlank()) shareText(selectedText, shareSelectionLabel)
                                    },
                                )
                            }
                            ChatSelectionBar(
                                count = state.selectedMessageIds.size,
                                onSelectAll = {
                                    viewModel.selectVisibleMessages(visibleMessages.map { it.value.id })
                                },
                                onCopy = { copyText(selectedText) },
                                canCopyText = selectedText.isNotBlank(),
                                onDelete = { pendingDeletion = state.selectedMessageIds.toList() },
                                onExport = {
                                    if (containsWhispers) exportWhispers = true else shareText(selectedText, shareSelectionLabel)
                                },
                                onFavorite = { messageActions.favorite(selected) },
                                onExit = { viewModel.clearSelection() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap),
                            )
                        }
                        val roundId = state.roundId
                        val roundPhase = state.roundPhase
                        if (ownsHistory && roundId != null && roundPhase != null) {
                            GroupRoundControls(
                                phase = roundPhase,
                                upcomingSpeakers = state.upcomingSpeakers,
                                onPause = { viewModel.pauseRound(chatId, roundId) },
                                onResume = { viewModel.resumeRound(chatId, roundId) },
                                onSkip = { viewModel.skipRoundRemaining(chatId, roundId) },
                            )
                        }
                        val draftPhotosPublished = state.pendingImageMessageId?.let(groupMessagesById::containsKey) == true
                        if (ownsHistory && state.pendingImages.isNotEmpty() && !draftPhotosPublished) {
                            key(chatId) {
                                PendingImagesRow(
                                    images = state.pendingImages,
                                    onRemove = if (state.sendingMessage) null else { image -> viewModel.removePendingImage(chatId, image) },
                                    onMove = if (canEditGroupDraft && !state.sendingMessage) {
                                        { expected, from, to ->
                                            viewModel.movePendingImage(chatId, expected, from, to)
                                        }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
                                )
                            }
                        }
                        if (ownsHistory && state.readingAttachment) {
                            Text(
                                stringResource(R.string.groupchat_reading_attachment),
                                modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (ownsHistory && state.pendingFileAttachments.isNotEmpty()) {
                            PendingAttachmentsRow(
                                attachments = state.pendingFileAttachments,
                                onRemove = if (state.sendingMessage) {
                                    null
                                } else {
                                    { index ->
                                        viewModel.removePendingFileAttachment(
                                            chatId,
                                            index,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
                            )
                        }
                        if (ownsHistory && state.historyReady && noPublicSpeakers) {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                            ) {
                                Text(
                                    text = stringResource(R.string.groupchat_no_public_speakers),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                MuseCapsuleButton(
                                    text = stringResource(R.string.groupchat_edit_members),
                                    onClick = { showEditDialog = true },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                )
                            }
                        }
                        val workflowAttachments = teamId != null && state.teams.any { it.id == teamId && it.workflow != null } &&
                            (state.pendingImages.isNotEmpty() || state.pendingFileAttachments.isNotEmpty())
                        if (ownsHistory && (state.sendFailed || workflowAttachments)) {
                            Text(
                                text = stringResource(
                                    if (workflowAttachments) R.string.groupchat_workflow_text_only else R.string.groupchat_send_failed,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tinyGap)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        if (ownsHistory && state.composerReady) {
                            key(chatId) {
                                io.zer0.muse.ui.chat.SavedTextQueue(
                                    io.zer0.muse.ui.chat.SavedTextQueueControls(
                                        sessionId = chatId,
                                        items = state.savedText,
                                        canSend = !state.isAgentResponding && !state.stoppingGeneration && !state.readingAttachment,
                                        saving = state.sendingMessage,
                                        onSend = { viewModel.sendGroupTextDrafts(chatId, it) },
                                        onEdit = { id, text -> viewModel.editGroupTextDrafts(chatId, listOf(id), text) },
                                        onRemove = { id -> scope.launch { viewModel.editGroupTextDrafts(chatId, listOf(id)) } },
                                        onClear = { scope.launch { viewModel.editGroupTextDrafts(chatId, state.savedText.map { it.id }) } },
                                    ),
                                )
                            }
                        }
                        val voice = key(chatId) {
                            io.zer0.muse.ui.chat.rememberComposerVoiceInput(
                                config = composerAsrConfig,
                                currentRecipient = { viewModel.composerSpeechRecipient(chatId) },
                                submit = { recipient, transcript -> viewModel.sendComposerSpeech(chatId, recipient, transcript) },
                            )
                        }
                        GroupChatInputBar(
                            chatId = chatId,
                            text = if (ownsHistory) state.inputText else "",
                            enabled = canEditGroupDraft || canWriteWhileWaiting,
                            sending = ownsHistory && state.sendingMessage,
                            generating = ownsHistory && state.isAgentResponding,
                            stopping = ownsHistory && state.stoppingGeneration,
                            canSend = canSendGroupDraft,
                            voice = voice,
                            enterToSend = state.chatPreferences.enterToSend,
                            hasAttachments = ownsHistory &&
                                (state.pendingImages.isNotEmpty() || state.pendingFileAttachments.isNotEmpty()),
                            canOpenTools = currentGroup != null && canEditGroupDraft,
                            meetingAvailable = currentGroup != null && !state.isAgentResponding,
                            members = publicSpeakers,
                            onTextChange = { viewModel.updateInput(chatId, it) },
                            onSend = sendGroupDraft,
                            onStop = { viewModel.stopGeneration(chatId, state.activeGenerationIds) },
                            onOpenTools = { showToolSheet = true },
                            draftActions = if (canEditGroupDraft || canWriteWhileWaiting) viewModel.groupDraftActions(chatId) else null,
                            meetingSheet = { dismiss ->
                                GroupChatMeetingSheet(
                                    onOpenMembers = { showMembersDialog = true },
                                    onLaunchVote = { showVoteDialog = true },
                                    onLaunchSummary = { showSummaryDialog = true },
                                    onOpenContext = { showContextSheet = true },
                                    onMentionMember = { showMentionDialog = true },
                                    onWhisper = { showWhisperPicker = true },
                                    onEditGroup = { showEditDialog = true },
                                    onDismiss = dismiss,
                                )
                            },
                        )
                    }
                },
            ) { innerPadding ->
                // v1.77: 空消息引导状态(新群聊进入后不显示空白)
                if (!ownsHistory || (visibleMessages.isEmpty() && liveReply == null)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            !ownsHistory || !state.historyReady -> MuseSpinner()
                            state.historyLoadFailed -> GroupHistoryPageControl(
                                isLoading = false,
                                failed = true,
                                onClick = viewModel::retryInitialHistory,
                            )
                            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    painter = androidx.compose.ui.res.painterResource(R.drawable.ic_muse_logo),
                                    contentDescription = null,
                                    modifier = Modifier.size(72.dp),
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = stringResource(R.string.groupchat_empty_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(userScroll)
                            .layout { measurable, constraints ->
                                val list = measurable.measure(constraints)
                                layout(list.width, list.height) {
                                    if (positioned || visibleMessages.isEmpty()) list.placeRelative(0, 0)
                                }
                            },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            start = MusePaddings.screen,
                            end = MusePaddings.screen,
                            // 顶部与底部均由 contentPadding 让位，消息流可自然穿过顶底悬浮岛。
                            top = innerPadding.calculateTopPadding(),
                            bottom = innerPadding.calculateBottomPadding() + MusePaddings.itemGap,
                        ),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                    ) {
                        if (hasOlderRow) {
                            item(key = "group_chat_history_boundary") {
                                GroupHistoryPageControl(
                                    isLoading = state.isLoadingMore,
                                    failed = state.historyLoadFailed,
                                    onClick = if (state.hasMoreHistory) requestOlder else viewModel::retryInitialHistory,
                                )
                            }
                        }
                        itemsIndexed(
                            items = visibleMessages,
                            key = { _, row -> row.value.id },
                        ) { visibleIndex, row ->
                            val (index, message) = row
                            val prevMessage = visibleMessages.getOrNull(visibleIndex - 1)?.value
                            if (prevMessage == null || !isSameDay(prevMessage.timestamp, message.timestamp)) {
                                DateSeparator(timestamp = message.timestamp)
                            }
                            roundFolds.byAnchor[index]?.let { fold ->
                                GroupRoundFoldBar(fold) {
                                    val ids = fold.messageIds.toSet()
                                    expandedMessageIds = if (fold.expanded) {
                                        ArrayList(expandedMessageIds.filterNot(ids::contains))
                                    } else {
                                        ArrayList(expandedMessageIds + fold.messageIds)
                                    }
                                }
                            }
                            val expandedState = state.messageExpandedStates[message.id]
                            val selected = message.id in state.selectedMessageIds
                            // v2.x: 总结消息专属卡片 — 复制/分享/存为共享文档(讨论结晶)
                            if (message.isMissingReply()) {
                                val process = remember(message, displayPreferences) {
                                    groupReplyProcess(
                                        data = GroupReplyProcessMetadata.decode(message.reasoningReceiptJson).process,
                                        reasoning = message.reasoning.takeIf { displayPreferences.showReasoning },
                                        showOperations = displayPreferences.showToolCallDetails,
                                        reasoningDurationMs = message.reasoningDurationMs,
                                    )
                                }
                                io.zer0.muse.ui.common.chat.ConversationReplyProcess(
                                    process = process,
                                    combineThinkingAndOperations = state.chatPreferences.combineThinkingAndOperations,
                                    expanded = expandedState?.isReasoningExpanded ?: state.chatPreferences.reasoningExpandedByDefault,
                                    onToggle = { viewModel.toggleMessageReasoningExpanded(message.id) },
                                    translucentBackground = state.chatPreferences.translucentMoodBackground,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = MusePaddings.tightGap),
                                )
                                GroupMissingReplyCard(
                                    memberName = message.senderName,
                                    whisper = message.whisperTargetId != null,
                                    recoverable = message.body.isNotBlank(),
                                    onRetry = {
                                        viewModel.retryMissingReply(chatId, message.id, message.whisperTargetId != null) { scope.isActive }
                                    },
                                    canRetry = !state.isAgentResponding && !state.sendingMessage && !selectionMode,
                                    modifier = groupCardSelection(selectionMode, selected) { viewModel.toggleMessageSelection(message.id) },
                                )
                            } else if (message.messageType == "summary" && message.whisperTargetId == null) {
                                val body = remember(message) { groupMessageText(message) }
                                val shareMessage = rememberSingleMessageShare(message.id, if (selectionMode) "" else body)
                                GroupSummaryCard(
                                    message = message,
                                    body = body,
                                    onCopy = { copyText(body) },
                                    onShare = shareMessage,
                                    onSaveAsSharedDoc = {
                                        scope.launch {
                                            val saved = viewModel.saveSummaryAsSharedDoc(chatId, message.id)
                                            val status = if (saved) R.string.groupchat_summary_doc_saved else R.string.common_save_failed
                                            MuseToast.show(localizedResources.getString(status))
                                        }
                                    },
                                    onContinue = {
                                        // v2.x: 继续落实 — 总结带回输入框,可补充指令或 @成员后继续推进
                                        val excerpt = if (body.length > 500) body.take(500) + "…" else body
                                        val prefix = if (state.inputText.isBlank()) "" else state.inputText + "\n\n"
                                        val marker = localizedResources.getString(R.string.groupchat_continue_summary_prefix)
                                        viewModel.updateInput(chatId, prefix + marker + excerpt)
                                    },
                                    modifier = groupCardSelection(selectionMode, selected) { viewModel.toggleMessageSelection(message.id) },
                                    showActions = !selectionMode,
                                )
                            } else if (message.messageType == "vote" && message.whisperTargetId == null) {
                                GroupVoteCard(
                                    message = message,
                                    modifier = groupCardSelection(selectionMode, selected) { viewModel.toggleMessageSelection(message.id) },
                                )
                            } else {
                                val replySource = message.replyToId?.let(groupMessagesById::get)
                                    ?.takeIf { it.whisperTargetId == null }
                                val excerpt = remember(replySource) {
                                    replySource?.let { groupMessageText(it).take(120) }
                                }
                                val sourceSender = replySource?.let { ui106GroupSender(it) }
                                val replyingSender = ui106GroupSender(message)
                                GroupChatMessageBubble(
                                    message = message,
                                    assistantReplyReveal = assistantReplyReveal?.takeIf { it.messageId == message.id },
                                    onAssistantBubbleRevealed = {
                                        if (canFollow && followLatest && !listState.isScrollInProgress) {
                                            listState.requestScrollToItem(latestTailIndex, Int.MAX_VALUE / 2)
                                        }
                                    },
                                    assistantReactions = assistantReactions[message.id].orEmpty(),
                                    reactionNames = reactionNames,
                                    assistants = state.assistants,
                                    whisperMembers = meetingMembers,
                                    chatPrefs = displayPreferences,
                                    userAvatarUri = account.avatarUri,
                                    userInitial = account.userName.ifBlank { "U" },
                                    bubbleSkin = bubbleSkin,
                                    replyExcerpt = excerpt,
                                    replySender = sourceSender,
                                    onOpenReplySource = message.replyToId?.takeUnless { selectionMode }?.let { sourceId ->
                                        { openReplySource(sourceId, replyingSender) }
                                    },
                                    onOpenAttachment = { index ->
                                        val documentId = decodeGroupAttachments(
                                            message.fileAttachmentsJson,
                                        ).getOrNull(index)?.knowledgeDocumentId
                                        if (documentId == null) {
                                            attachmentMessageId = message.id
                                            attachmentIndex = index
                                            attachmentGeneration = ProcessWriteGate.generation
                                        } else {
                                            scope.launch {
                                                if (viewModel.canOpenKnowledgeDocument(chatId, documentId)) {
                                                    onOpenKnowledgeDocument(documentId)
                                                } else {
                                                    MuseToast.show(
                                                        localizedResources.getString(R.string.groupchat_knowledge_reference_failed),
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    locationCue = if (message.id == highlightedJumpMessage) jumpCue else Modifier,
                                    isMoodExpanded = expandedState?.isMoodExpanded,
                                    isReasoningExpanded = expandedState?.isReasoningExpanded,
                                    onToggleMoodExpanded = { viewModel.toggleMessageMoodExpanded(message.id) },
                                    onToggleReasoningExpanded = { viewModel.toggleMessageReasoningExpanded(message.id) },
                                    onOpenMenu = {
                                        MuseHaptics.medium(haptic)
                                        messageMenuTarget = message
                                    },
                                    // v1.x: 多选模式
                                    selectionMode = selectionMode,
                                    selected = selected,
                                    onSelectToggle = { viewModel.toggleMessageSelection(message.id) },
                                    onHtmlPreview = onHtmlPreview,
                                    onCardAction = { action ->
                                        when (action) {
                                            is io.zer0.muse.ui.markdown.CardAction.Send -> {
                                                // 拒绝原因由 ViewModel 统一提示，这里不叠一条笼统的发送失败。
                                                viewModel.sendCardAnswer(chatId, action)
                                            }
                                            is io.zer0.muse.ui.markdown.CardAction.Favorite -> messageActions.favoriteCard(
                                                message.id,
                                                action,
                                            )
                                            is io.zer0.muse.ui.markdown.CardAction.Save -> messageActions.saveCard(action)
                                        }
                                    },
                                )
                            }
                            if (!selectionMode && message.senderType == "user") {
                                delegationApprovals.ForMessage(message.id)
                            }
                            if (!selectionMode) {
                                activeTeamsBySource[message.id].orEmpty().forEach { runId ->
                                    ActiveTeamMemberReceipts(runId, Modifier.padding(top = MusePaddings.contentGap))
                                }
                                teamOutcomesBySource[message.id].orEmpty().forEach { outcome ->
                                    GroupTeamOutcomeReceipts(outcome, Modifier.padding(top = MusePaddings.contentGap))
                                }
                                if (message.isTeamOutcome() && message.replyToId !in messageRowIndex) {
                                    GroupTeamOutcomeReceipts(message, Modifier.padding(top = MusePaddings.contentGap))
                                }
                            }
                        }
                        if (liveReply != null) {
                            item(key = "group_chat_live_reply") {
                                key(liveReply.speakerId, liveReply.turnStartedAt) {
                                    val processReplyId = liveReply.process?.replyId
                                    GroupChatLiveReply(
                                        reply = liveReply,
                                        chatPrefs = displayPreferences,
                                        isProcessExpanded = processReplyId?.let { state.messageExpandedStates[it]?.isReasoningExpanded }
                                            ?: state.chatPreferences.reasoningExpandedByDefault.takeIf { processReplyId != null },
                                        onToggleProcessExpanded = processReplyId?.let { id ->
                                            { viewModel.toggleMessageReasoningExpanded(id) }
                                        },
                                    )
                                }
                            }
                        }
                        item(key = GROUP_CHAT_TAIL) {
                            Spacer(Modifier.height(MusePaddings.tinyGap))
                        }
                    }
                }
            }

            // 成员列表对话框
            if (showMembersDialog && currentGroup != null) {
                val recentByMember = remember(memberIds, groupMessagesById) {
                    val roster = memberIds.toSet()
                    groupMessagesById.values.asSequence()
                        .filter {
                            it.senderType == "assistant" && it.senderId in roster &&
                                it.messageType == "normal" && it.whisperTargetId == null && groupMessageText(it).isNotBlank()
                        }
                        .sortedBy { it.timestamp }
                        .associateBy { it.senderId }
                }
                MembersDialog(
                    memberIds = memberIds,
                    assistantsById = membersById,
                    observerIds = observerIds,
                    hostId = currentGroup.hostId.takeIf { currentGroup.discussionMode == "host" },
                    chatName = chatName,
                    discussionMode = discussionModeLabel,
                    recentByMember = recentByMember,
                    mentionableMembers = mentionableMembers,
                    participation = participation,
                    onSaveParticipation = if (currentGroup.isArchived || groupParticipation == null) null else { member, assignment, paused ->
                        viewModel.setMemberParticipation(chatId, member, assignment, paused)
                    },
                    onMention = if ((canEditGroupDraft || canWriteWhileWaiting) && !state.sendingMessage) {
                        { member ->
                            mentionMember(member)
                            showMembersDialog = false
                        }
                    } else {
                        null
                    },
                    onOpenRecent = { messageId ->
                        showMembersDialog = false
                        viewModel.jumpToMessage(messageId)
                    },
                    onDismiss = { showMembersDialog = false },
                    onEdit = {
                        showMembersDialog = false
                        showEditDialog = true
                    },
                )
            }

            if (showGroupTasks && currentGroup != null) {
                Ui107GroupTasks(
                    chat = currentGroup,
                    members = meetingMembers,
                    onOpenResult = { executionId ->
                        showGroupTasks = false
                        scope.launch { openPublicMessage(Ui107GroupScheduledTask.resultMessageId(executionId)) }
                    },
                    onDismiss = { showGroupTasks = false },
                )
            }

            if (showMoreMeetingSheet && currentGroup != null) {
                GroupChatMeetingSheet(
                    onOpenMembers = { showMembersDialog = true },
                    onLaunchVote = { showVoteDialog = true },
                    onLaunchSummary = { showSummaryDialog = true },
                    onOpenContext = { showContextSheet = true },
                    onMentionMember = { showMentionDialog = true },
                    onWhisper = { showWhisperPicker = true },
                    onEditGroup = { showEditDialog = true },
                    onDismiss = { showMoreMeetingSheet = false },
                )
            }

            if (showToolSheet && currentGroup != null && canEditGroupDraft && !state.sendingMessage) {
                GroupChatComposerToolSheet(
                    fileCount = pendingFileCount,
                    canEditMemberModels = meetingMembers.isNotEmpty(),
                    onPickMedia = { pickVisualMedia(false, true) },
                    onPickGalleryImages = { uris ->
                        currentVisualRecipient()?.let { recipient ->
                            viewModel.addSelectedMedia(recipient, uris)
                        }
                    },
                    onCapturePhoto = capturePhoto,
                    onPickDocument = pickDocument,
                    onPickKnowledge = { showKnowledgePicker = true },
                    onPickPromptTemplate = { showPromptTemplateSheet = true },
                    onExpandInput = {
                        focusManager.clearFocus()
                        showExpandedInput = true
                    },
                    onEditMemberModels = { showProviderDialog = true },
                    onOpenSkills = onOpenSkills,
                    onDismiss = { showToolSheet = false },
                )
            }

            if (showKnowledgePicker) {
                GroupChatKnowledgePicker(
                    chatId = chatId,
                    initialIds = state.pendingFileAttachments.mapNotNull { it.knowledgeDocumentId },
                    onSelect = { ids, removed -> viewModel.applyKnowledgeDocuments(chatId, ids, removed) },
                    onOpenLibrary = {
                        showKnowledgePicker = false
                        onOpenKnowledgeLibrary()
                    },
                    onDismiss = { showKnowledgePicker = false },
                )
            }

            // v1.112 (C2): Prompt 模板选择 sheet
            if (showPromptTemplateSheet) {
                MuseBottomSheet(onDismissRequest = { showPromptTemplateSheet = false }) {
                    Text(
                        text = stringResource(R.string.chat_prompt_templates_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (promptTemplates.isEmpty()) {
                        Text(
                            text = stringResource(R.string.groupchat_prompt_templates_empty),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        // v1.114: 加 key(it.id),列表变化时 Compose 可按 key 复用 item 组合,
                        // 避免新增/删除模板时整列重组(PromptTemplate.id 唯一)。
                        items(items = promptTemplates, key = { it.id }) { template ->
                            Surface(
                                onClick = {
                                    selectedTemplateId = template.id
                                    showPromptTemplateSheet = false
                                },
                                color = MaterialTheme.colorScheme.surface,
                                shape = MuseShapes.semiLarge,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(MusePaddings.itemGap)) {
                                    Text(
                                        text = template.name,
                                        style = MaterialTheme.typography.bodyLargeStrong,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (template.category.isNotBlank()) {
                                        Text(
                                            text = template.category,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    MuseCapsuleButton(
                        text = stringResource(R.string.prompt_template_manage_entry),
                        onClick = {
                            showPromptTemplateSheet = false
                            onOpenPromptTemplateManager()
                        },
                        variant = IosCapsuleButtonVariant.Text,
                    )
                }
            }

            promptTemplates.firstOrNull { it.id == selectedTemplateId }?.let { template ->
                io.zer0.muse.ui.chat.PromptTemplateDraftDialog(
                    template = template,
                    currentInput = state.inputText,
                    onApply = { content, replaceInput ->
                        if (viewModel.applyPromptTemplateDraft(chatId, content, replaceInput)) {
                            selectedTemplateId = null
                        } else {
                            io.zer0.muse.ui.common.feedback.MuseToast.show(
                                localizedResources.getString(R.string.prompt_template_draft_changed),
                            )
                        }
                    },
                    onDismiss = { selectedTemplateId = null },
                )
            }

            // v1.97: 编辑群聊对话框(改名 / 改成员)
            val editableChat = currentGroup
            if (showEditDialog && editableChat != null) {
                val chat = editableChat
                val initialMemberIds = remember(chat) { viewModel.parseMemberIds(chat) }
                EditGroupChatDialog(
                    dialogKey = chatId,
                    initialName = chat.name,
                    assistants = state.assistants,
                    initialMemberIds = initialMemberIds,
                    initialDiscussionMode = chat.discussionMode,
                    initialAutoMaxRounds = chat.autoMaxRounds,
                    initialHostId = chat.hostId,
                    initialReplyLengthMode = chat.replyLengthMode,
                    initialObserverIds = viewModel.parseObserverIds(chat),
                    notedMembers = viewModel.parseMemberPrivateContext(chat).keys,
                    onDismiss = { showEditDialog = false },
                    onConfirm = { newName, newMemberIds, newMode, newMaxRounds, newHostId, newReplyLengthMode, newObserverIds ->
                        viewModel.updateChat(
                            chatId = chatId,
                            name = newName,
                            memberIds = newMemberIds,
                            discussionMode = newMode,
                            autoMaxRounds = newMaxRounds,
                            hostId = newHostId,
                            replyLengthMode = newReplyLengthMode,
                            observerIds = newObserverIds,
                        )
                    },
                )
            }

            if (showSearchDialog) {
                val contextId = searchContextId
                if (contextId != null) {
                    GroupChatSearchContextDialog(chatId, contextId, viewModel) { searchContextId = null }
                } else {
                    GroupChatSearchDialog(
                        query = searchQuery,
                        onQueryChange = {
                            searchQuery = it
                            viewModel.searchMessages(it)
                        },
                        results = state.searchResults,
                        searching = state.isSearching,
                        failed = state.searchFailed,
                        openingResult = openingSearchResult,
                        scrollState = searchScroll,
                        onRetry = { viewModel.searchMessages(searchQuery) },
                        onOpen = { result ->
                            if (result.chatId == chatId && !openingSearchResult) {
                                if (result.id !in groupMessagesById) {
                                    searchContextId = result.id
                                } else {
                                    val query = searchQuery
                                    openingSearchResult = true
                                    scope.launch {
                                        try {
                                            val exists = viewModel.searchResultExists(chatId, result.id)
                                            if (showSearchDialog && searchQuery == query) {
                                                if (exists) {
                                                    showSearchDialog = false
                                                    viewModel.clearSearch()
                                                    viewModel.jumpToMessage(result.id)
                                                } else {
                                                    MuseToast.show(localizedResources.getString(R.string.quote_source_unavailable))
                                                    viewModel.searchMessages(query)
                                                }
                                            }
                                        } finally {
                                            openingSearchResult = false
                                        }
                                    }
                                }
                            }
                        },
                        onDismiss = {
                            showSearchDialog = false
                            viewModel.clearSearch()
                        },
                    )
                }
            }

            if (showProviderDialog && currentGroup != null) {
                val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
                val selectedModelId by settings.selectedModelIdFlow.collectAsStateWithLifecycle(initialValue = null)
                val strictDefault by remember(settings) {
                    settings.defaultChatBindingFlow.map { it != null }
                }.collectAsStateWithLifecycle(initialValue = true)
                GroupMemberModelsDialog(
                    strictDefault = strictDefault,
                    chatId = chatId,
                    members = meetingMembers,
                    providers = providers,
                    activeProviderId = activeProviderId,
                    selectedModelId = selectedModelId,
                    onSave = { assistantId, route -> viewModel.updateAssistantModel(chatId, assistantId, route) },
                    onDismiss = { showProviderDialog = false },
                )
            }

            messageMenuTarget?.let { msg ->
                val replyAuthor = ui106GroupSender(msg)
                val copyBody = remember(msg) { groupMessageText(msg) }
                val common = buildList {
                    if (copyBody.isNotBlank()) {
                        add(
                            ChatMoreRow.Action("copy", MuseIcons.copy, stringResource(R.string.common_copy)) {
                                messageMenuTarget = null
                                copyText(copyBody)
                            },
                        )
                        add(
                            ChatMoreRow.Action("select_text", MuseIcons.square, stringResource(R.string.action_select_text)) {
                                followLatest = false
                                textSelection.open(msg.id, msg.timestamp.toString(), copyBody)
                                messageMenuTarget = null
                            },
                        )
                    }
                    if (msg.whisperTargetId == null) {
                        add(
                            ChatMoreRow.Action("reply", MuseIcons.reply, stringResource(R.string.groupchat_reply)) {
                                messageMenuTarget = null
                                replyError = null
                                replyToId = msg.id
                            },
                        )
                    }
                    msg.replyToId?.let { sourceId ->
                        add(ChatMoreRow.Action("reply_source", MuseIcons.search, stringResource(R.string.quote_open_source)) {
                            messageMenuTarget = null
                            openReplySource(sourceId, replyAuthor)
                        })
                    }
                    add(
                        ChatMoreRow.Action("select_messages", MuseIcons.square, stringResource(R.string.groupchat_select)) {
                            messageMenuTarget = null
                            viewModel.startSelection(msg.id)
                        },
                    )
                }
                val content = buildList {
                    if (TtsManager.stripMarkdown(copyBody).isNotBlank()) {
                        val reading = readingMessageId == msg.id
                        add(
                            ChatMoreRow.Action(
                                "read",
                                if (reading) MuseIcons.stop else MuseIcons.volume,
                                stringResource(if (reading) R.string.chat_tts_stop else R.string.chat_tts_play),
                            ) {
                                messageMenuTarget = null
                                toggleGroupReading(msg, copyBody)
                            },
                        )
                    }
                    if (msg.senderType == "assistant" && meetingMembers.any { it.id == msg.senderId }) {
                        if (msg.messageType == "normal" && msg.whisperTargetId == null && copyBody.isNotBlank()) {
                            add(
                                ChatMoreRow.Action("retry", MuseIcons.refresh, stringResource(R.string.groupchat_regenerate)) {
                                    messageMenuTarget = null
                                    viewModel.reviseReply(chatId, msg.id)
                                },
                            )
                        }
                        add(
                            ChatMoreRow.Action("whisper", MuseIcons.chat, stringResource(R.string.groupchat_whisper)) {
                                messageMenuTarget = null
                                whisperDraft = GroupWhisperDraft(chatId, msg.senderId)
                            },
                        )
                    }
                    add(
                        ChatMoreRow.Action("delete", MuseIcons.trash, stringResource(R.string.common_delete), destructive = true) {
                            messageMenuTarget = null
                            pendingDeletion = listOf(msg.id)
                        },
                    )
                }
                ChatMoreActionSheet(
                    quickActions = emptyList(),
                    sessionRows = common,
                    toolRows = content,
                    sessionTitle = stringResource(R.string.chat_message_menu_actions),
                    toolTitle = stringResource(R.string.chat_message_menu_content),
                    dangerTitle = stringResource(R.string.chat_message_menu_danger),
                    onDismiss = { messageMenuTarget = null },
                )
            }

            if (textSelection.active && (selectionMode || !ownsHistory)) {
                androidx.compose.runtime.SideEffect { textSelection.close() }
            } else {
                ConversationSelectionPanel(textSelection)
            }

            attachmentMessageId?.let { messageId ->
                GroupAttachmentDialog(
                    key = GroupAttachmentKey(chatId, messageId, attachmentIndex, attachmentGeneration),
                    viewModel = viewModel,
                    onDismiss = { attachmentMessageId = null },
                )
            }

            if (pendingDeletion.isNotEmpty() && currentGroup != null) {
                val ids = pendingDeletion.toSet()
                val singleMessage = ids.size == 1
                GroupChatRemovalDialog(
                    title = if (singleMessage) {
                        stringResource(R.string.groupchat_delete_message_title)
                    } else {
                        stringResource(R.string.groupchat_delete_selected_title, ids.size)
                    },
                    body = stringResource(
                        if (singleMessage) R.string.groupchat_delete_message_confirm else R.string.groupchat_delete_selected_confirm,
                    ),
                    onDismiss = { pendingDeletion = emptyList() },
                    onRemove = {
                        viewModel.deleteMessages(chatId, ids).also { removed ->
                            if (removed && reading?.messageId in ids) stopGroupReading()
                        }
                    },
                )
            }

            replyToId?.let { sourceId ->
                val source by produceState(groupMessagesById[sourceId], chatId, sourceId, state.currentChat?.id) {
                    value = viewModel.readGroupReplySource(chatId, sourceId)
                }
                val sourceMessage = source
                MuseDialog(
                    onDismissRequest = { if (!replySubmitting) closeReply() },
                    title = stringResource(R.string.groupchat_reply),
                    content = {
                        Column {
                            if (sourceMessage != null) {
                                Ui106GroupQuote(
                                    excerpt = groupMessageText(sourceMessage).take(180),
                                    sender = ui106GroupSender(sourceMessage),
                                    onOpenSource = null,
                                )
                            }
                            MuseTextField(
                                value = replyText,
                                onValueChange = { if (!replySubmitting) replyText = it },
                                label = { Text(stringResource(R.string.groupchat_reply_hint)) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            replyError?.let { error ->
                                Text(
                                    text = stringResource(error),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                    confirmText = stringResource(R.string.groupchat_send),
                    confirmEnabled = !replySubmitting && replyText.isNotBlank(),
                    onConfirm = {
                        if (!replySubmitting && replyText.isNotBlank()) {
                            val text = replyText.trim()
                            val messageId = replyMessageId ?: java.util.UUID.randomUUID().toString().also { replyMessageId = it }
                            replySubmitting = true
                            replyError = null
                            scope.launch {
                                try {
                                    when (viewModel.sendQuotedReply(chatId, sourceId, text, messageId)) {
                                        GroupReplySubmission.SENT -> closeReply()
                                        GroupReplySubmission.UNAVAILABLE -> replyError = R.string.quote_source_unavailable
                                        GroupReplySubmission.FAILED -> replyError = R.string.quote_send_failed
                                    }
                                } finally {
                                    replySubmitting = false
                                }
                            }
                        }
                    },
                    dismissText = if (replySubmitting) null else stringResource(R.string.common_cancel),
                    onDismiss = { if (!replySubmitting) closeReply() },
                )
            }

            replySourcePreview?.let { preview ->
                Ui106GroupQuoteDialog(
                    source = preview.source,
                    replyingSender = preview.replyingSender,
                    onLocate = {
                        replySourcePreview = null
                        scope.launch {
                            val source = viewModel.readGroupReplySource(chatId, preview.source.id)
                            when {
                                source == null -> MuseToast.show(localizedResources.getString(R.string.quote_source_unavailable))
                                source.id in groupMessagesById -> viewModel.jumpToMessage(source.id)
                                else -> replyContextId = source.id
                            }
                        }
                    },
                    onDismiss = { replySourcePreview = null },
                )
            }
            replyContextId?.let { messageId ->
                GroupChatSearchContextDialog(
                    chatId = chatId,
                    messageId = messageId,
                    viewModel = viewModel,
                    onDismiss = { replyContextId = null },
                    publicOnly = true,
                )
            }

            if (showWhisperPicker && currentGroup != null) {
                GroupMemberPickerDialog(
                    title = R.string.groupchat_whisper,
                    members = meetingMembers,
                    onDismiss = { showWhisperPicker = false },
                    showMentionAvatars = true,
                    onPick = { whisperDraft = GroupWhisperDraft(chatId, it.id) },
                )
            }

            whisperDraft?.takeIf { it.chatId == currentGroup?.id }?.let { draft ->
                val recipientId = draft.recipientId
                val recipientAvailable = meetingMembers.any { it.id == recipientId }
                key(draft.chatId, recipientId) {
                    GroupWhisperDialog(
                        draft = draft,
                        recipientName = membersById[recipientId]?.let { groupMemberLabel(it, meetingMembers) }
                            ?: stringResource(R.string.groupchat_member_missing),
                        recipientAvailable = recipientAvailable,
                        onDismiss = {
                            if (whisperDraft?.recipientId == recipientId) whisperDraft = null
                        },
                        onTextChange = { text ->
                            whisperDraft?.takeIf { it.recipientId == recipientId }?.let {
                                whisperDraft = it.edit(text)
                            }
                        },
                        onSend = send@{
                            val pending = whisperDraft?.takeIf { it.recipientId == recipientId && recipientAvailable }
                                ?: return@send GroupWhisperIssue.RECIPIENT_UNAVAILABLE
                            if (!pending.canSend(recipientAvailable)) return@send GroupWhisperIssue.SEND_FAILED
                            val messageId = pending.messageIdForSend()
                            whisperDraft = pending.copy(messageId = messageId)
                            viewModel.sendWhisper(pending.chatId, pending.recipientId, pending.text.trim(), messageId)
                        },
                    )
                }
            }

            if (showVoteDialog && currentGroup != null) {
                GroupVoteDialog(
                    chatId = chatId,
                    hasParticipants = meetingMembers.isNotEmpty(),
                    onDismiss = { showVoteDialog = false },
                    onStart = { topic -> viewModel.launchVote(chatId, topic) },
                )
            }

            if (showSummaryDialog && currentGroup != null) {
                GroupSummaryDialog(
                    chatId = chatId,
                    candidates = meetingMembers,
                    onDismiss = { showSummaryDialog = false },
                    onStart = { assistantId -> viewModel.launchSummary(chatId, assistantId) },
                )
            }

            if (showMentionDialog && currentGroup != null) {
                GroupMemberPickerDialog(
                    title = R.string.groupchat_tool_mention,
                    members = publicSpeakers,
                    onDismiss = { showMentionDialog = false },
                    showMentionAvatars = true,
                    onPick = ::mentionMember,
                )
            }

            if (showContextSheet && currentGroup != null) {
                GroupChatContextSheet(
                    chat = currentGroup,
                    members = memberIds.mapNotNull(membersById::get),
                    knownMembers = membersById,
                    viewModel = viewModel,
                    onDismiss = { showContextSheet = false },
                )
            }
            if (showExpandedInput && currentGroup != null) {
                MuseExpandedInputEditor(
                    text = state.inputText,
                    placeholderText = stringResource(R.string.chat_placeholder_simple),
                    canSend = canSendGroupDraft,
                    readOnly = !canEditGroupDraft || state.sendingMessage,
                    onTextChanged = { viewModel.updateInput(chatId, it) },
                    onSend = sendGroupDraft,
                    onClose = { showExpandedInput = false },
                )
            }
        } // CompositionLocalProvider(页面级玻璃源)
    } // 背景 Box(v1.0.74 自定义聊天背景)
}

@Composable
private fun groupCardSelection(selectionMode: Boolean, selected: Boolean, onSelect: () -> Unit): Modifier {
    if (!selectionMode) return Modifier
    val shape = MuseShapes.medium
    val selectionBorder = if (selected) {
        Modifier.border(MuseBorderWidth.thin, MaterialTheme.colorScheme.primary, shape)
    } else {
        Modifier
    }
    return Modifier.clip(shape).then(selectionBorder).selectable(selected = selected, onClick = onSelect)
}

private const val GROUP_CHAT_TAIL = "group_chat_timeline_tail"

private fun LazyListState.groupReadingAnchor(indices: Map<String, Int>): GroupReadingPosition? {
    return layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
        val id = item.key as? String ?: return@firstNotNullOfOrNull null
        if (id in indices && item.index >= firstVisibleItemIndex) {
            val offset = if (item.index == firstVisibleItemIndex) firstVisibleItemScrollOffset else -item.offset
            GroupReadingPosition(id, offset)
        } else {
            null
        }
    }
}

@Composable
private fun GroupHistoryPageControl(isLoading: Boolean, failed: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.contentGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (isLoading) {
            MuseSpinner(size = MuseIconSizes.iconSmall)
            Text(
                text = stringResource(R.string.chat_loading_more_history),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            if (failed) {
                Text(
                    text = stringResource(R.string.groupchat_history_load_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            MuseCapsuleButton(
                text = stringResource(if (failed) R.string.common_retry else R.string.groupchat_load_older),
                onClick = onClick,
                variant = IosCapsuleButtonVariant.Text,
            )
        }
    }
}

@Composable
private fun GroupErrorNotice(chatId: String, errors: List<String>) {
    var details by remember(chatId) { mutableStateOf<List<String>?>(null) }
    if (errors.isNotEmpty()) {
        Surface(
            onClick = { details = errors },
            shape = RoundedCornerShape(MuseCornerRadius.BUTTON.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
        ) {
            Text(
                text = if (errors.size == 1) {
                    errors.first()
                } else {
                    stringResource(R.string.chat_motion_group_errors, errors.size, errors.first())
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.itemGap)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    details?.let { messages ->
        MuseDialog(
            onDismissRequest = { details = null },
            title = stringResource(R.string.home_tab_group_chat),
            content = { Text(messages.joinToString("\n")) },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { details = null },
        )
    }
}
