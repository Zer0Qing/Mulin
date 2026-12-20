package io.zer0.muse.ui.channel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelAttachmentSelection
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelContactMetaStore
import io.zer0.muse.channel.ChannelConversationAccess
import io.zer0.muse.channel.ChannelConversationStore
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.channel.ChannelOutboundConfirmationGuard
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelPolicy
import io.zer0.muse.channel.ManualMediaAction
import io.zer0.muse.channel.ManualMediaRoute
import io.zer0.muse.channel.ManualMediaStage
import io.zer0.muse.channel.MediaKind
import io.zer0.muse.channel.OutboundAttachmentPreview
import io.zer0.muse.channel.OutboundConfirmationVerdict
import io.zer0.muse.channel.OutboundMedia
import io.zer0.muse.channel.OutboundSendConfirmation
import io.zer0.muse.channel.OutboundSenderRole
import io.zer0.muse.channel.WeClawContextCache
import io.zer0.muse.channel.acceptsManualMedia
import io.zer0.muse.channel.attachmentReferences
import io.zer0.muse.channel.canAuthorizeChannelContext
import io.zer0.muse.channel.channelAttachmentDisplayName
import io.zer0.muse.channel.channelReplyScope
import io.zer0.muse.channel.conversationRouteOwner
import io.zer0.muse.channel.hasActiveBinding
import io.zer0.muse.channel.manualMediaLimit
import io.zer0.muse.channel.replyScope
import io.zer0.muse.channel.requiresDeliveryReview
import io.zer0.muse.channel.safeChannelFileName
import io.zer0.muse.channel.supportsWorkflowCommands
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.messageMenuAccess
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.composer
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.ui.theme.titleSmallStrong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.util.Date
import java.util.UUID

/** A measurement marker, independent of the stable lazy item key. */
private class TakeoverTailVersion

private data class TakeoverMessageListState(
    val listState: LazyListState,
    val turns: List<ChannelConversationStore.Turn>,
    val turnKeys: List<String>,
    val tailVersion: TakeoverTailVersion,
    val compactedSummary: String,
    val blockedItems: List<ChannelInbox.Inbound>,
)

private data class TakeoverContactSheetState(
    val channelId: String,
    val from: String,
    val config: ChannelConfig?,
    val initialAlias: String,
    val summary: String,
    val isGroup: Boolean,
    val contextAccess: ChannelConversationAccess,
)

/** 待确认的手动发送（确认单关掉前不真正发出）。 */
private data class PendingManualSend(
    val text: String,
    val attachment: OutboundMedia.LocalFile?,
    val submittedRevision: Long,
)
private const val BUBBLE_WIDTH_FRACTION = 0.84f
private const val TIME_GAP_MS = 10 * 60 * 1000L

/**
 * 渠道会话与人工接管台：
 *  - 顶栏联系人头像 + 备注名 + 「AI 托管 ↔ 人工接管」切换胶囊 + 联系人策略抽屉；
 *  - Markdown 助手气泡、图片缩略图/原图预览、失败入站一键重试；
 *  - 底部悬浮接管输入岛，支持发文本与选图并同步入对话上下文。
 */
@Composable
fun ChannelTakeoverChatScreen(
    channelId: String,
    from: String,
    onBack: () -> Unit,
    openedRouteId: String? = null,
    manager: ChannelManager = koinInject(),
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val assistantRepository: AssistantRepository = koinInject()

    LaunchedEffect(Unit) {
        manager.refresh()
        ChannelInbox.attach(context)
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
    }

    val channels by manager.channels.collectAsStateWithLifecycle(initialValue = emptyList())
    val conversations by ChannelConversationStore.conversations.collectAsStateWithLifecycle()
    val inbox by ChannelInbox.messages.collectAsStateWithLifecycle()
    val metas by ChannelContactMetaStore.metas.collectAsStateWithLifecycle()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)

    val config = channels.firstOrNull { it.id == channelId }
    var pinnedRoute by rememberSaveable(channelId, openedRouteId) { mutableStateOf(openedRouteId) }
    LaunchedEffect(config?.replyRouteId) {
        if (pinnedRoute == null) pinnedRoute = config?.replyRouteId
    }
    val replyRouteId = pinnedRoute
    val replyScope = replyRouteId?.let { channelReplyScope(channelId, it) }.orEmpty()
    val historyOnly = config != null && replyRouteId != null && config.replyRouteId != replyRouteId
    val routeOwner = replyRouteId?.let { config?.conversationRouteOwner(it) }
    val owner = assistants.orEmpty().firstOrNull { it.enabled && it.id == routeOwner }
    val canView = routeOwner != null && (owner != null || (!historyOnly && routeOwner.isBlank()))
    val canSend = canView && !historyOnly && config?.hasActiveBinding == true && owner != null
    val targetAllowed = config != null && ChannelPolicy.allows(config, from)
    val platform = config?.platform ?: ChannelPlatform.FEISHU
    val key = ChannelContactMetaStore.key(replyScope, from)
    val conversation = conversations[key].takeIf { canView }
    val turns = conversation?.turns.orEmpty()
    val compactedSummary = if (turns.isEmpty()) conversation?.summary.orEmpty() else ""
    val attachments = remember(conversation) { conversation?.attachmentReferences().orEmpty() }
    val meta = metas[key].takeIf { canView }
    val groupLabel = stringResource(R.string.channel_contact_group_label)
    val contactName = if (canView) {
        remember(metas, replyScope, from, groupLabel) { ChannelContactMetaStore.resolvedName(replyScope, from, groupLabel) }
    } else {
        stringResource(R.string.channel_conversations_title)
    }
    val isGroup = meta?.isGroup == true || from.startsWith("group:")
    val aiPaused = meta?.aiPaused == true
    var requestedTakeover by remember(replyScope, from) { mutableStateOf<Boolean?>(null) }
    var changingResponder by remember(replyScope, from) { mutableStateOf(false) }
    val canChangeResponder = canSend && targetAllowed && config?.autoReply == true
    fun changeResponder(paused: Boolean) {
        val assistantId = owner?.id ?: return
        val routeId = replyRouteId ?: return
        if (!canChangeResponder || changingResponder) return
        changingResponder = true
        scope.launch {
            try {
                val result = manager.setConversationTakeover(ManualMediaRoute(channelId, routeId, from), assistantId, paused)
                if (!result.ok) MuseToast.show(result.errorDetail)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ChannelTakeover", "Could not change the responder (${error.javaClass.simpleName})")
                MuseToast.show(localizedResources.getString(R.string.channel_binding_save_failed))
            } finally {
                changingResponder = false
            }
        }
    }

    val destinationPaused = requestedTakeover
    if (destinationPaused != null && canChangeResponder && destinationPaused != aiPaused) {
        val action = stringResource(
            if (destinationPaused) R.string.ui106_channels_take_over else R.string.ui106_channels_return_to_assistant,
        )
        MuseDialog(
            title = action,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Ui106ChannelsHeading(contactName)
                    Text(
                        stringResource(
                            if (destinationPaused) R.string.ui106_channels_takeover_consequence
                            else R.string.ui107_channels_hand_back_detail,
                        ),
                    )
                }
            },
            confirmText = action,
            onConfirm = {
                requestedTakeover = null
                changeResponder(paused = destinationPaused)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { requestedTakeover = null },
            onDismiss = { requestedTakeover = null },
        )
    }
    LaunchedEffect(canChangeResponder, aiPaused) {
        if (!canChangeResponder || requestedTakeover == aiPaused) requestedTakeover = null
    }
    val blockedItems = remember(inbox, channelId, replyRouteId, from, canSend, targetAllowed) {
        if (!canSend || !targetAllowed) {
            emptyList()
        } else {
            inbox.filter {
                it.sourceChannelId == channelId &&
                    it.replyRouteId == replyRouteId &&
                    it.from == from &&
                    it.dispatchState == ChannelInbox.DispatchState.BLOCKED
            }
        }
    }
    val hasRecentInbound = remember(inbox, channelId, replyRouteId, from) {
        inbox.any { it.sourceChannelId == channelId && it.replyRouteId == replyRouteId && it.from == from }
    }

    var draftText by remember(replyScope, from) { mutableStateOf("") }
    var draftRevision by remember(replyScope, from) { mutableStateOf(0L) }
    val mediaRoute = replyRouteId?.let { ManualMediaRoute(channelId, it, from) }
    var pendingAttachment by remember(replyScope, from) { mutableStateOf<OutboundMedia.LocalFile?>(null) }
    var pendingDelivery by remember(replyScope, from) { mutableStateOf<ManualMediaAction?>(null) }
    var deliveryLoaded by remember(replyScope, from) { mutableStateOf(false) }
    suspend fun refreshManualDelivery(route: ManualMediaRoute) {
        try {
            pendingDelivery = manager.manualMediaStatus(route)
            deliveryLoaded = true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("ChannelTakeover", "Manual outbox could not be read (${error.javaClass.simpleName})")
            deliveryLoaded = false
            MuseToast.show(localizedResources.getString(R.string.channel_manual_media_storage))
        }
    }
    LaunchedEffect(mediaRoute, canSend) {
        if (canSend && mediaRoute != null) refreshManualDelivery(mediaRoute)
    }
    var sending by remember(replyScope, from) { mutableStateOf(false) }
    var showContactSheet by remember(replyScope, from) { mutableStateOf(false) }
    var showAttachments by remember(replyScope, from, routeOwner, canSend) { mutableStateOf(false) }
    var previewBitmap by remember(replyScope, from, routeOwner, canView) { mutableStateOf<Bitmap?>(null) }
    var selectedAttachment by remember(replyScope, from, routeOwner, canSend) { mutableStateOf<ChannelAttachmentSelection?>(null) }
    val openAttachment: (String) -> Unit = { path ->
        selectedAttachment = ChannelAttachmentSelection(channelId, replyScope, from, path, ProcessWriteGate.generation)
    }
    var attachmentPickerRoute by remember { mutableStateOf<ManualMediaRoute?>(null) }

    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val expected = attachmentPickerRoute
        attachmentPickerRoute = null
        if (uri == null || expected == null || mediaRoute != expected) return@rememberLauncherForActivityResult
        scope.launch {
            val copied = copyPickedAttachment(context, uri, platform)
            if (copied == null) {
                MuseToast.show(localizedResources.getString(R.string.channel_manual_media_pick_failed))
            } else if (manager.channels.value.any { it.id == channelId && it.replyRouteId == expected.replyRouteId }) {
                pendingAttachment?.let { File(it.path).delete() }
                pendingAttachment = copied
            } else {
                File(copied.path).delete()
            }
        }
    }

    val listState = key(channelId, replyScope, from) { rememberLazyListState() }
    var jumpRequest by remember(listState) { mutableIntStateOf(0) }
    var follow by rememberSaveable(channelId, replyScope, from) {
        mutableStateOf(listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0)
    }
    val turnKeys = remember(turns) {
        val occurrences = mutableMapOf<String, Int>()
        turns.map { turn ->
            val id = "turn_${turn.at}_${turn.role}_${turn.dispatchId}_${turn.sourceMessageId}"
            val ordinal = occurrences.getOrDefault(id, 0)
            occurrences[id] = ordinal + 1
            "$id:$ordinal"
        }
    }
    val tailKey = turnKeys.lastOrNull() ?: "compacted_summary".takeIf { compactedSummary.isNotBlank() }
    val total = turns.size + blockedItems.size + if (compactedSummary.isBlank()) 0 else 1
    val tailIndex = if (turns.isEmpty()) 0 else turns.lastIndex
    val lastTurn = turns.lastOrNull()
    val tailVersion = remember(listState, tailKey, lastTurn, compactedSummary) { TakeoverTailVersion() }
    val atTail by remember(listState, tailVersion) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val tail = layout.visibleItemsInfo.firstOrNull { it.key == tailKey }
            tail != null && tail.contentType === tailVersion && takeoverTailVisible(
                tail.offset, tail.size, layout.viewportStartOffset, layout.viewportEndOffset,
                following = true, moving = false,
            )
        }
    }
    val input = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) follow = false
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(listState, tailVersion) {
        snapshotFlow { listState.isScrollInProgress }.drop(1).collect { scrolling ->
            if (!scrolling && !follow && atTail) follow = true
        }
    }
    val outboundGuard = remember(channelId, replyScope, from) { ChannelOutboundConfirmationGuard() }
    var pendingManualSend by remember(replyScope, from) { mutableStateOf<PendingManualSend?>(null) }
    fun submitManualSend(pending: PendingManualSend) {
        val chosen = pending.attachment
        val route = mediaRoute ?: return
        if (sending || changingResponder) return
        sending = true
        scope.launch {
            try {
                val result = if (chosen == null) {
                    manager.sendManualReply(
                        channelId, from, pending.text,
                        expectedReplyRouteId = route.replyRouteId,
                        requireTakeover = true,
                    )
                } else {
                    manager.sendManualMedia(
                        route, UUID.randomUUID().toString(), pending.text, chosen,
                        requireTakeover = true,
                    )
                }
                if (chosen != null) refreshManualDelivery(route)
                if (result.ok || (chosen != null && pendingDelivery != null)) {
                    chosen?.let { File(it.path).delete() }
                    if (pendingAttachment == chosen) pendingAttachment = null
                    draftText = remainingChannelDraft(draftText, draftRevision, pending.submittedRevision)
                }
                if (!result.ok) MuseToast.show(result.detail)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ChannelTakeover", "Cannot update manual delivery (${error.javaClass.simpleName})")
                MuseToast.show(localizedResources.getString(R.string.channel_manual_media_storage))
            } finally {
                sending = false
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val readPosition = conversation?.readLedger?.unreadPosition()
    var readSaveFailed by remember(replyScope, from, readPosition) { mutableStateOf(false) }
    var readAttempt by remember(replyScope, from) { mutableStateOf(0) }
    val window = LocalWindowInfo.current
    val obscured = requestedTakeover != null || showContactSheet || showAttachments || previewBitmap != null ||
        selectedAttachment != null || pendingManualSend != null
    LaunchedEffect(lifecycle, listState, replyRouteId, from, owner?.id, readPosition, tailVersion, readAttempt, obscured) {
        if (obscured) return@LaunchedEffect
        val assistantId = owner?.id ?: return@LaunchedEffect
        val routeId = replyRouteId ?: return@LaunchedEffect
        val position = readPosition ?: return@LaunchedEffect
        if (tailKey == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 先等新内容布局。有效的阅读边界是本次会话末轮，不包含附加处理卡。
            withFrameNanos { }
            snapshotFlow {
                window.isWindowFocused && follow && !listState.isScrollInProgress && atTail
            }.first { it }
            val current = ChannelConversationStore.conversations.value[key]
            if (current == null || current.readLedger.unreadPosition() != position ||
                current.turns.lastOrNull() != lastTurn ||
                (turns.isEmpty() && current.summary != compactedSummary) ||
                manager.channels.value.none { it.id == channelId && it.conversationRouteOwner(routeId) == assistantId }
            ) return@repeatOnLifecycle
            readSaveFailed = try {
                !manager.acknowledgeConversation(channelId, routeId, assistantId, from, position)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ChannelTakeover", "Could not record the read position (${error.javaClass.simpleName})")
                true
            }
        }
    }
    val readAt = conversation?.readLedger?.takeIf { it.unreadCount == 0L }?.readAt ?: 0L
    val receiptTime = remember(readAt) {
        if (readAt > 0L) MuseDateFormats.dateTimeShort().format(Date(readAt)) else ""
    }
    val reduced = MuseMotion.isReducedMotion()
    var lastJump by remember(listState) { mutableIntStateOf(0) }
    var previousTail by remember(listState) { mutableStateOf<String?>(null) }
    LaunchedEffect(listState, tailVersion, tailIndex, jumpRequest) {
        val updatedInPlace = previousTail == tailKey
        previousTail = tailKey
        val explicit = jumpRequest != lastJump
        lastJump = jumpRequest
        if (tailKey == null || !follow || listState.isScrollInProgress) return@LaunchedEffect
        if (updatedInPlace && !explicit) {
            // 等本次重排完成。描述回填没有把末边挤出视口时，不移动阅读位置。
            snapshotFlow {
                val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == tailKey }
                !follow || listState.isScrollInProgress || item == null || item.contentType === tailVersion
            }.first { it }
            if (!follow || listState.isScrollInProgress || atTail) return@LaunchedEffect
        }
        val completed = listState.alignTakeoverTail(tailIndex, tailKey, animate = explicit && !reduced) { follow }
        if (!completed) follow = false
    }

    MusePageScaffold(
        topBar = {
            TakeoverChatTopBar(
                displayName = contactName,
                platform = platform,
                isGroup = isGroup,
                aiPaused = aiPaused,
                onBack = onBack,
                statusTitle = when {
                    !canView -> stringResource(R.string.ui106_channels_unavailable)
                    historyOnly -> stringResource(R.string.channel_history_read_only)
                    config?.accountDisconnected == true -> stringResource(R.string.channel_account_disconnected)
                    !canSend -> stringResource(R.string.channel_owner_unavailable)
                    !targetAllowed -> stringResource(R.string.ui107_channels_contact_blocked)
                    config?.autoReply == false -> stringResource(R.string.channel_auto_reply_off)
                    aiPaused -> stringResource(R.string.channel_chat_takeover_banner)
                    owner != null -> stringResource(R.string.ui107_channels_assistant_receiving, owner.name)
                    else -> stringResource(R.string.channel_owner_unavailable)
                },
                readReceipt = if (receiptTime.isNotEmpty()) {
                    stringResource(R.string.ui107_channels_local_read, receiptTime)
                } else {
                    null
                },
                readSaveFailed = readSaveFailed,
                onRetryRead = { readAttempt++ },
                onToggleAiPaused = if (canChangeResponder && !changingResponder && !sending && pendingDelivery == null) {
                    { requestedTakeover = !aiPaused }
                } else {
                    null
                },
                onOpenSettings = if (canSend) {
                    { showContactSheet = true }
                } else {
                    null
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
        ) {
            if (canSend && config != null && config.autoReply && config.platform.supportsWorkflowCommands() &&
                ChannelPolicy.allows(config, from)
            ) {
                ChannelWorkflowRequests(config, from, contactName)
            }
            TakeoverMessageList(
                context = context,
                state = TakeoverMessageListState(
                    // 首次权限或归属回读期间不用空行覆盖已恢复的阅读锚点。
                    listState = if (total > 0) listState else rememberLazyListState(),
                    turns = turns,
                    turnKeys = turnKeys,
                    tailVersion = tailVersion,
                    compactedSummary = compactedSummary,
                    blockedItems = blockedItems,
                ),
                modifier = Modifier.weight(1f).nestedScroll(input),
                onPreviewImage = { bmp -> if (canView) previewBitmap = bmp },
                onOpenAttachment = if (canSend) openAttachment else null,
            )

            if (tailKey != null && !atTail && !listState.isScrollInProgress) {
                MuseTextAction(
                    text = stringResource(
                        if (readPosition != null) R.string.agent_chat_history_newer else R.string.agent_hub_scroll_bottom_cd,
                    ),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    onClick = {
                        follow = true
                        jumpRequest++
                    },
                )
            }

            val action = pendingDelivery
            if (canSend && targetAllowed && mediaRoute != null && action != null) {
                ManualMediaNotice(
                    action = action,
                    sending = sending,
                    onRetry = {
                        if (!sending) {
                            sending = true
                            scope.launch {
                                try {
                                    val result = manager.sendManualMedia(mediaRoute, action.id, requireTakeover = true)
                                    if (!result.ok) MuseToast.show(result.detail)
                                    refreshManualDelivery(mediaRoute)
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    },
                    onDismiss = {
                        scope.launch {
                            try {
                                manager.dismissManualMedia(mediaRoute, action.id)
                                refreshManualDelivery(mediaRoute)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Logger.w("ChannelTakeover", "Manual outbox could not be dismissed (${error.javaClass.simpleName})")
                                MuseToast.show(localizedResources.getString(R.string.channel_manual_media_storage))
                            }
                        }
                    },
                )
            } else if (canSend && targetAllowed && mediaRoute != null && (aiPaused || config?.autoReply == false)) {
                TakeoverInputIsland(
                    requiresInboundHint = platform == ChannelPlatform.WECLAW &&
                        WeClawContextCache.get(replyScope, from).isNullOrBlank(),
                    draftText = draftText,
                    onDraftChange = {
                        draftText = it
                        draftRevision++
                    },
                    pendingAttachment = pendingAttachment,
                    onClearPendingAttachment = {
                        pendingAttachment?.let { File(it.path).delete() }
                        pendingAttachment = null
                    },
                    onPickAttachment = if (deliveryLoaded && hasRecentInbound && platform.manualMediaLimit(MediaKind.DOCUMENT) > 0) {
                        {
                            attachmentPickerRoute = mediaRoute
                            attachmentPicker.launch(arrayOf("*/*"))
                        }
                    } else {
                        null
                    },
                    sending = sending,
                    onSend = {
                        val chosen = pendingAttachment
                        val text = draftText
                        val submittedRevision = draftRevision
                        if (!sending && !changingResponder && (text.isNotBlank() || chosen != null)) {
                            // H78: 每次对外发送先弹确认单（平台/账号/收件人/附件/人工接管状态），确认后才真发。
                            pendingManualSend = PendingManualSend(text, chosen, submittedRevision)
                        }
                    },
                )
            }
        }
    }

    LaunchedEffect(canSend) {
        if (!canSend) {
            showContactSheet = false
            showAttachments = false
            selectedAttachment = null
            pendingManualSend = null
        }
    }
    val pendingSend = pendingManualSend
    if (pendingSend != null && canSend && targetAllowed && config != null && mediaRoute != null) {
        val attachmentPreview = pendingSend.attachment?.let { picked ->
            val file = File(picked.path)
            OutboundAttachmentPreview(name = file.name, sizeBytes = file.length().coerceAtLeast(0L))
        }
        val confirmation = OutboundSendConfirmation(
            deliveryId = UUID.randomUUID().toString(),
            platform = config.platform,
            channelId = channelId,
            accountId = config.name.ifBlank { channelId },
            recipientId = from,
            recipientDisplayName = contactName,
            isGroup = isGroup,
            attachments = listOfNotNull(attachmentPreview),
            humanTakeoverActive = aiPaused,
            senderRole = OutboundSenderRole.HUMAN_OPERATOR,
        )
        val verdict = outboundGuard.review(confirmation)
        val confirmKey = (verdict as? OutboundConfirmationVerdict.Confirmed)?.confirmationKey
        val attachmentText = attachmentPreview?.let {
            "${it.name}（${Formatter.formatShortFileSize(context, it.sizeBytes)}）"
        } ?: stringResource(R.string.audit12_channel_send_no_attachment)
        val blockedAmbiguousText = stringResource(R.string.audit12_channel_send_blocked_recipient)
        val blockedChangedText = stringResource(R.string.audit12_channel_send_blocked_changed)
        val blockedDuplicateText = stringResource(R.string.audit12_channel_send_blocked_duplicate)
        val blockedTakeoverText = stringResource(R.string.audit12_channel_send_blocked_takeover)
        MuseDialog(
            title = stringResource(R.string.audit12_channel_send_confirm_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Text(stringResource(R.string.audit12_channel_send_platform, config.platform.name))
                    Text(stringResource(R.string.audit12_channel_send_account, config.name.ifBlank { channelId }))
                    Text(stringResource(R.string.audit12_channel_send_recipient, contactName, from))
                    Text(stringResource(R.string.audit12_channel_send_attachments, attachmentText))
                    Text(
                        stringResource(
                            if (aiPaused) R.string.audit12_channel_send_takeover_human
                            else R.string.audit12_channel_send_takeover_assistant,
                        ),
                    )
                }
            },
            confirmText = stringResource(R.string.audit12_channel_send_confirm_action),
            onConfirm = {
                pendingManualSend = null
                val prepared = confirmation.copy(confirmedKey = confirmKey)
                val attachmentPart = pendingSend.attachment?.let { File(it.path).name }.orEmpty()
                val digest = "${pendingSend.text}|$attachmentPart"
                when (outboundGuard.authorize(prepared, digest)) {
                    is OutboundConfirmationVerdict.Confirmed -> submitManualSend(pendingSend)
                    OutboundConfirmationVerdict.BlockedHumanTakeover -> MuseToast.show(blockedTakeoverText)
                    is OutboundConfirmationVerdict.BlockedAmbiguousRecipient -> MuseToast.show(blockedAmbiguousText)
                    is OutboundConfirmationVerdict.BlockedConversationChanged -> MuseToast.show(blockedChangedText)
                    is OutboundConfirmationVerdict.BlockedDuplicateDelivery -> MuseToast.show(blockedDuplicateText)
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { pendingManualSend = null },
            onDismiss = { pendingManualSend = null },
        )
    }
    if (showContactSheet && canSend) {
        TakeoverContactSheet(
            context = context,
            scope = scope,
            manager = manager,
            state = TakeoverContactSheetState(
                channelId = channelId,
                from = from,
                config = config,
                initialAlias = meta?.alias.orEmpty(),
                summary = conversation?.summary.orEmpty(),
                isGroup = isGroup,
                contextAccess = meta?.contextAccess ?: ChannelConversationAccess(),
            ),
            onDismiss = { showContactSheet = false },
            onOpenAttachments = if (attachments.isEmpty()) {
                null
            } else {
                {
                    showContactSheet = false
                    showAttachments = true
                }
            },
        )
    }

    if (showAttachments && canSend) {
        ChannelConversationAttachments(
            attachments = attachments,
            onDismiss = { showAttachments = false },
            onOpen = {
                showAttachments = false
                openAttachment(it)
            },
        )
    }

    previewBitmap.takeIf { canView }?.let { bmp ->
        MuseDialog(
            onDismissRequest = { previewBitmap = null },
            title = stringResource(R.string.channel_chat_preview_image_cd),
            content = {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.channel_chat_preview_image_cd),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = MusePaddings.dialogContentMaxHeight),
                )
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { previewBitmap = null },
            dismissText = null,
            onDismiss = { previewBitmap = null },
        )
    }
    ChannelAttachmentActions(
        selection = selectedAttachment.takeIf { canSend },
        manager = manager,
        channelId = channelId,
        from = from,
        onDismiss = { selectedAttachment = null },
    )
}

/** 只按当前消息布局补齐余程。用户接管后不再启动下一次滚动。 */
private suspend fun LazyListState.alignTakeoverTail(
    index: Int,
    expected: String,
    animate: Boolean,
    following: () -> Boolean,
): Boolean {
    withFrameNanos { }
    if (!following() || isScrollInProgress) return false
    if (layoutInfo.visibleItemsInfo.none { it.key == expected }) {
        if (animate) animateScrollToItem(index) else scrollToItem(index)
    }
    if (!following() || isScrollInProgress) return false
    val layout = layoutInfo
    val item = layout.visibleItemsInfo.firstOrNull { it.key == expected } ?: return false
    val remaining = takeoverTailDistance(item.offset, item.size, layout.viewportEndOffset - layout.afterContentPadding)
    if (remaining != 0f) {
        if (animate) animateScrollBy(remaining) else scrollBy(remaining)
    }
    return following()
}

internal fun takeoverTailDistance(offset: Int, size: Int, end: Int): Float = (offset + size - end).toFloat()

internal fun takeoverTailVisible(
    offset: Int,
    size: Int,
    start: Int,
    end: Int,
    following: Boolean,
    moving: Boolean,
): Boolean = following && !moving && size > 0 && offset + size > start && offset + size <= end

@Composable
private fun TakeoverMessageList(
    context: Context,
    state: TakeoverMessageListState,
    modifier: Modifier,
    onPreviewImage: (Bitmap) -> Unit,
    onOpenAttachment: ((String) -> Unit)?,
) {
    LazyColumn(
        state = state.listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            horizontal = MusePaddings.pageMargin,
            vertical = MusePaddings.contentGap,
        ),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
    ) {
        if (state.compactedSummary.isNotBlank()) {
            item(key = "compacted_summary", contentType = state.tailVersion) {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Ui106ChannelsHeading(stringResource(R.string.channel_chat_summary_section))
                    Text(
                        text = state.compactedSummary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        } else if (state.turns.isEmpty() && state.blockedItems.isEmpty()) {
            item(key = "empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = MusePaddings.emptyStateGap),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.channel_chat_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        itemsIndexed(
            items = state.turns,
            key = { index, _ -> state.turnKeys[index] },
            contentType = { index, _ -> state.tailVersion.takeIf { index == state.turns.lastIndex } },
        ) { index, turn ->
            val previous = state.turns.getOrNull(index - 1)
            if (previous == null || turn.at - previous.at > TIME_GAP_MS) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = MuseDateFormats.dateTimeShort().format(Date(turn.at)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TakeoverChatBubble(
                turn = turn,
                onPreviewImage = onPreviewImage,
                onOpenAttachment = onOpenAttachment,
                onCopy = { text ->
                    copyChannelText(context, text, context.getString(R.string.channel_chat_copy_msg))
                },
            )
        }
        state.blockedItems.forEach { blocked ->
            item(key = "blocked_${blocked.dispatchId}") {
                BlockedDispatchNotice(
                    errorCode = blocked.dispatchErrorCode,
                    requiresDeliveryReview = blocked.requiresDeliveryReview,
                    canRetry = blocked.retryAvailable(),
                    onRetry = {
                        updateBlockedMessage(context.resources, blocked.dispatchId, retry = true)
                    },
                    onDismiss = {
                        updateBlockedMessage(context.resources, blocked.dispatchId, retry = false)
                    },
                )
            }
        }
    }
}

internal suspend fun saveContactPolicy(
    context: Context,
    manager: ChannelManager,
    config: ChannelConfig,
    from: String,
    allow: Boolean,
) {
    val saved = manager.upsertIfRouteCurrent(ChannelPolicy.updateContact(config, from, allow))
    currentCoroutineContext().ensureActive()
    MuseToast.show(context.getString(if (saved) R.string.channel_chat_policy_updated else R.string.channel_binding_save_failed))
}

@Composable
private fun TakeoverContactSheet(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    manager: ChannelManager,
    state: TakeoverContactSheetState,
    onDismiss: () -> Unit,
    onOpenAttachments: (() -> Unit)?,
) {
    ContactSettingsSheet(
        channelId = state.channelId,
        from = state.from,
        config = state.config,
        initialAlias = state.initialAlias,
        summary = state.summary,
        isGroup = state.isGroup,
        contextAccess = state.contextAccess,
        onDismiss = onDismiss,
        onOpenAttachments = onOpenAttachments,
        onSaveAlias = { alias ->
            val replyScope = state.config?.replyScope ?: return@ContactSettingsSheet
            if (manager.channels.value.none { it.id == state.channelId && it.replyScope == replyScope }) {
                MuseToast.show(context.getString(R.string.channel_reply_route_changed))
                return@ContactSettingsSheet
            }
            val saved = ChannelContactMetaStore.setAlias(replyScope, state.from, alias)
            MuseToast.show(context.getString(if (saved) R.string.channel_chat_alias_saved else R.string.channel_binding_save_failed))
        },
        onSetContextAccess = { access ->
            val current = manager.channels.value.firstOrNull { it.id == state.channelId }
            if (current != null && current.replyRouteId == state.config?.replyRouteId &&
                canAuthorizeChannelContext(current, state.from, state.isGroup)
            ) {
                if (!ChannelContactMetaStore.setContextAccess(current.replyScope, state.from, access)) {
                    MuseToast.show(context.getString(R.string.channel_binding_save_failed))
                }
            }
        },
        onAllowContact = {
            val config = state.config ?: return@ContactSettingsSheet
            scope.launch { saveContactPolicy(context, manager, config, state.from, allow = true) }
        },
        onMuteContact = {
            val config = state.config ?: return@ContactSettingsSheet
            scope.launch { saveContactPolicy(context, manager, config, state.from, allow = false) }
        },
        onResetContext = {
            val replyScope = state.config?.replyScope ?: return@ContactSettingsSheet
            if (manager.channels.value.none { it.id == state.channelId && it.replyScope == replyScope }) {
                MuseToast.show(context.getString(R.string.channel_reply_route_changed))
                return@ContactSettingsSheet
            }
            if (ChannelConversationStore.clear(replyScope, state.from)) {
                onDismiss()
            } else {
                MuseToast.show(context.getString(R.string.channel_reset_failed))
            }
        },
    )
}

@Composable
private fun TakeoverChatTopBar(
    displayName: String,
    platform: ChannelPlatform,
    isGroup: Boolean,
    aiPaused: Boolean,
    onBack: () -> Unit,
    statusTitle: String,
    readReceipt: String?,
    readSaveFailed: Boolean,
    onRetryRead: () -> Unit,
    onToggleAiPaused: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
) {
    val colors = MaterialTheme.statusColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.chipInnerTight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            MuseTactileButton(
                icon = MuseIcons.arrowLeft,
                contentDescription = stringResource(R.string.action_back),
                onClick = onBack,
            )
            ContactAvatarWithPlatform(
                displayName = displayName,
                platform = platform,
                isGroup = isGroup,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = MuseSpacing.xs),
            ) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmallStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(channelPlatformNameRes(platform)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onOpenSettings != null) {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    contentDescription = stringResource(R.string.channel_chat_contact_settings_cd),
                    onClick = onOpenSettings,
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.pageMargin),
            shape = MuseShapes.medium,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Text(
                    text = statusTitle,
                    color = if (aiPaused) colors.warning else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (readReceipt != null) {
                    Text(
                        text = readReceipt,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (readSaveFailed) {
                    Text(
                        text = stringResource(R.string.ui107_channels_read_save_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Ui106ChannelsAction(text = stringResource(R.string.common_retry), onClick = onRetryRead)
                }
                if (onToggleAiPaused != null) {
                    Ui106ChannelsAction(
                        text = stringResource(
                            if (aiPaused) R.string.ui106_channels_return_to_assistant else R.string.ui106_channels_take_over,
                        ),
                        onClick = onToggleAiPaused,
                    )
                }
            }
        }
        MuseDivider(
            startIndent = 0.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
        )
    }
}

@Composable
private fun TakeoverChatBubble(
    turn: ChannelConversationStore.Turn,
    onPreviewImage: (Bitmap) -> Unit,
    onOpenAttachment: ((String) -> Unit)?,
    onCopy: (String) -> Unit,
) {
    val isUser = turn.role == "user"
    val body = remember(turn) {
        when {
            turn.text.isNotBlank() -> turn.text
            turn.mediaDescription.isNotBlank() -> turn.mediaDescription
            else -> ""
        }
    }
    var showMenu by remember(turn) { mutableStateOf(false) }
    val openMenu = { showMenu = true }

    val decodedBitmap by produceState<Bitmap?>(initialValue = null, turn.mediaBase64, turn.mediaPath) {
        value = withContext(Dispatchers.IO) {
            when {
                turn.mediaBase64.isNotBlank() -> runCatching {
                    val bytes = Base64.getDecoder().decode(turn.mediaBase64)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull()
                turn.mediaPath.isNotBlank() && turn.mediaKind == "image" -> runCatching {
                    BitmapFactory.decodeFile(turn.mediaPath)
                }.getOrNull()
                else -> null
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.Start else Arrangement.End,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(BUBBLE_WIDTH_FRACTION),
            horizontalAlignment = if (isUser) Alignment.Start else Alignment.End,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            if (!isUser) {
                val sourceRes = when (turn.source) {
                    "manual" -> R.string.channel_chat_source_manual
                    "command" -> R.string.channel_chat_source_command
                    else -> R.string.channel_chat_source_auto
                }
                Text(
                    text = stringResource(sourceRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = MuseShapes.large,
                color = if (isUser) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surface
                },
                contentColor = if (isUser) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                border = if (isUser) {
                    null
                } else {
                    BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant)
                },
                modifier = if (body.isNotBlank()) messageMenuAccess(openMenu, onSecondaryClick = openMenu) else Modifier,
            ) {
                Column(
                    modifier = Modifier.padding(MusePaddings.bubbleInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    decodedBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.channel_chat_preview_image_cd),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = MusePaddings.dialogContentMaxHeight)
                                .clip(MuseShapes.medium)
                                .clickable { onPreviewImage(bmp) },
                        )
                    }
                    if (decodedBitmap == null && turn.mediaPath.isNotBlank()) {
                        if (onOpenAttachment != null && (isUser || turn.source == "manual")) {
                            val name = channelAttachmentDisplayName(turn.mediaPath)
                                .ifBlank { stringResource(R.string.channel_attachment_title) }
                            MuseCapsuleButton(
                                text = name,
                                onClick = { onOpenAttachment(turn.mediaPath) },
                                variant = IosCapsuleButtonVariant.Text,
                                size = MuseButtonSize.Compact,
                                fillWidth = false,
                                leadingIcon = MuseIcons.paperclip,
                            )
                        } else {
                            ChannelTagPill(
                                text = File(turn.mediaPath).name,
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    val textColor = if (isUser) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    }
                    if (body.isNotBlank()) {
                        SelectableMessageBody(onOpenMenu = openMenu) {
                            if (isUser) {
                                Text(body, style = MaterialTheme.typography.bodyMedium, color = textColor)
                            } else {
                                MarkdownText(body, style = MaterialTheme.typography.bodyMedium, color = textColor)
                            }
                        }
                    } else if (decodedBitmap == null && turn.mediaPath.isBlank()) {
                        Text(
                            text = stringResource(R.string.channel_conversation_empty_placeholder),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    if (showMenu) {
        ChatMoreActionSheet(
            quickActions = emptyList(),
            sessionTitle = stringResource(R.string.chat_message_menu_actions),
            sessionRows = listOf(
                ChatMoreRow.Action("copy", MuseIcons.copy, stringResource(R.string.common_copy)) {
                    showMenu = false
                    onCopy(body)
                },
            ),
            toolRows = emptyList(),
            onDismiss = { showMenu = false },
        )
    }
}

@Composable
private fun BlockedDispatchNotice(
    errorCode: String,
    requiresDeliveryReview: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.statusColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = colors.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Icon(
                imageVector = MuseIcons.alertCircle,
                contentDescription = null,
                tint = colors.error,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Text(
                text = if (requiresDeliveryReview) {
                    stringResource(R.string.channel_reply_delivery_unknown)
                } else {
                    errorCode.ifBlank { stringResource(R.string.channel_badge_blocked) }
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (canRetry) {
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_card_retry_now),
                    onClick = onRetry,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
            MuseCapsuleButton(
                text = stringResource(R.string.channel_card_ignore),
                onClick = onDismiss,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
    }
}

@Composable
private fun TakeoverInputIsland(
    requiresInboundHint: Boolean,
    draftText: String,
    onDraftChange: (String) -> Unit,
    pendingAttachment: OutboundMedia.LocalFile?,
    onClearPendingAttachment: () -> Unit,
    onPickAttachment: (() -> Unit)?,
    sending: Boolean,
    onSend: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                horizontal = MusePaddings.inputIslandHorizontal,
                vertical = MusePaddings.contentGap,
            ),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (requiresInboundHint) {
            Text(
                text = stringResource(R.string.channel_chat_weclaw_inbound_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (pendingAttachment != null) {
            val thumbnail by produceState<Bitmap?>(initialValue = null, pendingAttachment) {
                value = if (pendingAttachment.kind == MediaKind.IMAGE) {
                    withContext(Dispatchers.IO) { BitmapFactory.decodeFile(pendingAttachment.path) }
                } else {
                    null
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                thumbnail?.let { image ->
                    Image(
                        bitmap = image.asImageBitmap(),
                        contentDescription = stringResource(R.string.channel_chat_preview_image_cd),
                        modifier = Modifier.size(MusePaddings.previewThumb).clip(MuseShapes.medium),
                        contentScale = ContentScale.Crop,
                    )
                }
                Text(
                    text = pendingAttachment.fileName,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    contentDescription = stringResource(R.string.channel_manual_media_remove),
                    onClick = onClearPendingAttachment,
                    compact = true,
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = io.zer0.muse.ui.theme.MuseShapes.composer,
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = io.zer0.muse.ui.theme.MuseElevation.medium,
            border = BorderStroke(
                MuseBorderWidth.hairline,
                MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusePaddings.inputIslandInnerHorizontal),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (onPickAttachment != null && !sending) {
                    MuseTactileButton(
                        icon = MuseIcons.paperclip,
                        contentDescription = stringResource(R.string.channel_manual_media_pick),
                        onClick = onPickAttachment,
                    )
                }
                MuseTextField(
                    value = draftText,
                    onValueChange = onDraftChange,
                    placeholder = { Text(stringResource(R.string.channel_chat_input_placeholder)) },
                    containerColor = Color.Transparent,
                    maxLines = 4,
                    modifier = Modifier.weight(1f),
                )
                if (sending) {
                    Box(
                        modifier = Modifier.size(MuseIconSizes.touchTarget),
                        contentAlignment = Alignment.Center,
                    ) {
                        MuseSpinner(size = MuseIconSizes.iconSmall)
                    }
                } else {
                    MuseTactileButton(
                        icon = MuseIcons.send,
                        contentDescription = stringResource(R.string.channel_chat_send_cd),
                        enabled = draftText.isNotBlank() || pendingAttachment != null,
                        onClick = onSend,
                        tint = if (draftText.isNotBlank() || pendingAttachment != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactSettingsSheet(
    channelId: String,
    from: String,
    config: ChannelConfig?,
    initialAlias: String,
    summary: String,
    isGroup: Boolean,
    contextAccess: ChannelConversationAccess,
    onDismiss: () -> Unit,
    onSaveAlias: (String) -> Unit,
    onSetContextAccess: (ChannelConversationAccess) -> Unit,
    onAllowContact: () -> Unit,
    onMuteContact: () -> Unit,
    onResetContext: () -> Unit,
    onOpenAttachments: (() -> Unit)?,
) {
    var aliasInput by remember(initialAlias) { mutableStateOf(initialAlias) }
    var confirmReset by remember { mutableStateOf(false) }

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.85f,
        headerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.channel_chat_contact_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    contentDescription = stringResource(R.string.common_close),
                    onClick = onDismiss,
                    compact = true,
                )
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        ) {
            if (onOpenAttachments != null) {
                MuseActionSheetRow(
                    text = stringResource(R.string.channel_attachment_browse),
                    icon = MuseIcons.paperclip,
                    onClick = onOpenAttachments,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                MuseTextField(
                    value = aliasInput,
                    onValueChange = { aliasInput = it },
                    label = { Text(stringResource(R.string.channel_chat_alias_label)) },
                    placeholder = { Text(stringResource(R.string.channel_chat_alias_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_chat_save_alias),
                    onClick = { onSaveAlias(aliasInput) },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }

            if (config != null && canAuthorizeChannelContext(config, from, isGroup)) {
                val assistantId = config.assistantId
                val access = contextAccess.takeIf { it.assistantId == assistantId } ?: ChannelConversationAccess(assistantId)
                ChannelContextSwitch(stringResource(R.string.channel_allow_bound_knowledge), access.knowledge) {
                    onSetContextAccess(access.copy(knowledge = it))
                }
                ChannelContextSwitch(stringResource(R.string.channel_allow_older_summary), access.memory) {
                    onSetContextAccess(access.copy(memory = it))
                }
            }

            if (config != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(
                            if (config.policyMode == ChannelPolicy.MODE_ALLOWLIST) R.string.channel_allow_add else R.string.channel_allow_only,
                        ),
                        onClick = onAllowContact,
                        variant = IosCapsuleButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                        size = MuseButtonSize.Compact,
                    )
                    MuseCapsuleButton(
                        text = stringResource(
                            if (config.policyMode == ChannelPolicy.MODE_ALLOWLIST && "#topic:" in from &&
                                from.substringBefore("#topic:") in config.policyTargets
                            ) {
                                R.string.channel_remove_group_access
                            } else {
                                R.string.channel_chat_mute_contact
                            },
                        ),
                        onClick = onMuteContact,
                        variant = IosCapsuleButtonVariant.Text,
                        modifier = Modifier.weight(1f),
                        size = MuseButtonSize.Compact,
                    )
                }
            }

            if (summary.isNotBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.mutedSurface),
                ) {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.channel_chat_summary_section),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            MuseCapsuleButton(
                text = stringResource(R.string.channel_conversation_reset),
                onClick = { confirmReset = true },
                destructive = true,
            )
        }
    }

    if (confirmReset) {
        MuseDialog(
            onDismissRequest = { confirmReset = false },
            title = stringResource(R.string.channel_conversation_reset_confirm_title),
            content = { Text(stringResource(R.string.channel_conversation_reset_confirm_text)) },
            confirmText = stringResource(R.string.channel_conversation_reset),
            onConfirm = {
                confirmReset = false
                onResetContext()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirmReset = false },
            destructive = true,
        )
    }
}

@Composable
private fun ChannelContextSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        MuseSwitch(contentDescription = label, checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ManualMediaNotice(action: ManualMediaAction, sending: Boolean, onRetry: () -> Unit, onDismiss: () -> Unit) {
    var ready by remember(action.id, action.retryAfter) { mutableStateOf(System.currentTimeMillis() >= action.retryAfter) }
    LaunchedEffect(action.id, action.retryAfter) {
        delay((action.retryAfter - System.currentTimeMillis()).coerceAtLeast(0L))
        ready = true
    }
    val message = when {
        action.awaitingReceipt && action.attachmentAccepted -> R.string.channel_manual_media_text_unknown
        action.awaitingReceipt -> R.string.channel_manual_media_unknown
        action.stage == ManualMediaStage.BLOCKED && action.attachmentAccepted -> R.string.channel_manual_media_text_blocked
        action.stage == ManualMediaStage.BLOCKED -> R.string.channel_manual_media_blocked
        action.attachmentAccepted -> R.string.channel_manual_media_partial
        else -> R.string.channel_manual_media_attachment_failed
    }
    Column(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(MusePaddings.contentGap),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            action.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
        )
        Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            if (!action.awaitingReceipt && action.stage != ManualMediaStage.BLOCKED) {
                val label = if (action.attachmentAccepted) {
                    R.string.channel_manual_media_retry_text
                } else {
                    R.string.channel_manual_media_retry_attachment
                }
                Ui106ChannelsAction(
                    text = stringResource(if (ready) label else R.string.channel_manual_media_wait),
                    enabled = !sending && ready,
                    onClick = onRetry,
                )
            }
            Ui106ChannelsAction(
                text = stringResource(R.string.channel_manual_media_dismiss),
                enabled = !sending,
                onClick = onDismiss,
            )
        }
    }
}

private suspend fun copyPickedAttachment(context: Context, uri: Uri, platform: ChannelPlatform): OutboundMedia.LocalFile? =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var staged: File? = null
        try {
            val rawType = resolver.getType(uri).orEmpty()
            val mime = rawType.ifBlank { "application/octet-stream" }
            val kind = when {
                mime.startsWith("image/") -> MediaKind.IMAGE
                mime.startsWith("audio/") -> MediaKind.AUDIO
                mime.startsWith("video/") -> MediaKind.VIDEO
                else -> MediaKind.DOCUMENT
            }
            if (!platform.acceptsManualMedia(kind, mime)) return@withContext null
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }.orEmpty().let(::safeChannelFileName).ifBlank { "attachment" }
            val limit = platform.manualMediaLimit(kind)
            val dir = File(context.cacheDir, "channel_manual_media").apply { mkdirs() }
            val file = File(dir, UUID.randomUUID().toString())
            staged = file
            val input = resolver.openInputStream(uri) ?: return@withContext null
            input.use { stream ->
                FileOutputStream(file).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= limit)
                        output.write(buffer, 0, count)
                    }
                    require(total > 0)
                }
            }
            staged = null
            OutboundMedia.LocalFile(kind, file.absolutePath, name, mime)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("ChannelTakeover", "Attachment could not be staged (${error.javaClass.simpleName})")
            null
        } finally {
            staged?.delete()
        }
    }

internal fun remainingChannelDraft(text: String, revision: Long, submittedRevision: Long): String =
    if (revision == submittedRevision) "" else text
