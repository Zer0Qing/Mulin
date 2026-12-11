package io.zer0.muse.ui.channel

import io.zer0.muse.ui.theme.composer
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.ui.common.surface.MuseDivider
import androidx.compose.ui.unit.dp
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.messageMenuAccess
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelAttachmentSelection
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelContactMetaStore
import io.zer0.muse.channel.ChannelConversationAccess
import io.zer0.muse.channel.canAuthorizeChannelContext
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.channel.ChannelConversationStore
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.channel.ManualMediaAction
import io.zer0.muse.channel.ManualMediaRoute
import io.zer0.muse.channel.ManualMediaStage
import io.zer0.muse.channel.MediaKind
import io.zer0.muse.channel.OutboundMedia
import io.zer0.muse.channel.acceptsManualMedia
import io.zer0.muse.channel.manualMediaLimit
import io.zer0.muse.channel.safeChannelFileName
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelPolicy
import io.zer0.muse.channel.attachmentReferences
import io.zer0.muse.channel.capabilities
import io.zer0.muse.channel.channelAttachmentDisplayName
import io.zer0.muse.channel.replyScope
import io.zer0.muse.channel.channelReplyScope
import io.zer0.muse.channel.requiresDeliveryReview
import io.zer0.muse.channel.supportsWorkflowCommands
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.util.Date
import java.util.UUID

private data class TakeoverMessageListState(
    val listState: LazyListState,
    val turns: List<ChannelConversationStore.Turn>,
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
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())

    val config = channels.firstOrNull { it.id == channelId }
    var pinnedRoute by rememberSaveable(channelId, openedRouteId) { mutableStateOf(openedRouteId) }
    LaunchedEffect(config?.replyRouteId) {
        if (pinnedRoute == null) pinnedRoute = config?.replyRouteId
    }
    val replyRouteId = pinnedRoute
    val replyScope = replyRouteId?.let { channelReplyScope(channelId, it) }.orEmpty()
    val historyOnly = config?.replyRouteId != replyRouteId
    val canSend = !historyOnly && config?.let { channel ->
        channel.enabled && !channel.accountDisconnected && assistants.any { it.enabled && it.id == channel.assistantId }
    } == true
    val platform = config?.platform ?: ChannelPlatform.FEISHU
    val key = ChannelContactMetaStore.key(replyScope, from)
    val conversation = conversations[key]
    val turns = conversation?.turns.orEmpty()
    val attachments = remember(conversation) { conversation?.attachmentReferences().orEmpty() }
    val meta = metas[key]
    val groupLabel = stringResource(R.string.channel_contact_group_label)
    val contactName = remember(metas, replyScope, from, groupLabel) {
        ChannelContactMetaStore.resolvedName(replyScope, from, groupLabel)
    }
    val isGroup = meta?.isGroup == true || from.startsWith("group:")
    val aiPaused = meta?.aiPaused == true
    val blockedItems = remember(inbox, channelId, replyRouteId, from) {
        if (historyOnly) emptyList() else inbox.filter {
            it.sourceChannelId == channelId &&
                it.replyRouteId == replyRouteId &&
                it.from == from &&
                it.dispatchState == ChannelInbox.DispatchState.BLOCKED
        }
    }
    val hasRecentInbound = remember(inbox, channelId, replyRouteId, from) {
        inbox.any { it.sourceChannelId == channelId && it.replyRouteId == replyRouteId && it.from == from }
    }

    var draftText by remember(replyScope, from) { mutableStateOf("") }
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
    var showAttachments by remember(replyScope, from) { mutableStateOf(false) }
    var previewBitmap by remember(replyScope, from) { mutableStateOf<Bitmap?>(null) }
    var selectedAttachment by remember(replyScope, from) { mutableStateOf<ChannelAttachmentSelection?>(null) }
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

    val listState = rememberLazyListState()
    LaunchedEffect(turns.size, blockedItems.size) {
        val total = turns.size + blockedItems.size
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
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
                    historyOnly -> stringResource(R.string.channel_history_read_only)
                    config?.accountDisconnected == true -> stringResource(R.string.channel_account_disconnected)
                    !canSend -> stringResource(R.string.channel_owner_unavailable)
                    config?.autoReply == false -> stringResource(R.string.channel_auto_reply_off)
                    else -> null
                },
                onToggleAiPaused = if (canSend && config?.autoReply == true) {
                    { ChannelContactMetaStore.setAiPaused(replyScope, from, !aiPaused) }
                } else {
                    null
                },
                onOpenSettings = if (canSend) { { showContactSheet = true } } else null,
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
                    listState = listState,
                    turns = turns,
                    blockedItems = blockedItems,
                ),
                modifier = Modifier.weight(1f),
                onPreviewImage = { bmp -> previewBitmap = bmp },
                onOpenAttachment = openAttachment,
            )

            val action = pendingDelivery
            if (canSend && mediaRoute != null && action != null) {
                ManualMediaNotice(
                    action = action,
                    sending = sending,
                    onRetry = {
                        if (!sending) {
                            sending = true
                            scope.launch {
                                try {
                                    val result = manager.sendManualMedia(mediaRoute, action.id)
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
            } else if (canSend && mediaRoute != null) {
                TakeoverInputIsland(
                    aiPaused = aiPaused,
                    requiresInboundHint = platform.capabilities.requiresRecentInbound && !hasRecentInbound,
                    draftText = draftText,
                    onDraftChange = { draftText = it },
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
                    } else null,
                    sending = sending,
                    onSend = {
                        val chosen = pendingAttachment
                        val text = draftText
                        if (!sending && (text.isNotBlank() || chosen != null)) {
                            sending = true
                            scope.launch {
                                try {
                                    val result = if (chosen == null) {
                                        manager.sendManualReply(channelId, from, text, expectedReplyRouteId = mediaRoute.replyRouteId)
                                    } else {
                                        manager.sendManualMedia(mediaRoute, UUID.randomUUID().toString(), text, chosen)
                                    }
                                    if (chosen != null) refreshManualDelivery(mediaRoute)
                                    if (result.ok || pendingDelivery != null) {
                                        chosen?.let { File(it.path).delete() }
                                        pendingAttachment = null
                                        draftText = ""
                                    }
                                    if (!result.ok) MuseToast.show(result.detail)
                                } finally {
                                    sending = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    if (showContactSheet) {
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
            onOpenAttachments = if (attachments.isEmpty()) null else {
                {
                    showContactSheet = false
                    showAttachments = true
                }
            },
        )
    }

    if (showAttachments) {
        ChannelConversationAttachments(
            attachments = attachments,
            onDismiss = { showAttachments = false },
            onOpen = {
                showAttachments = false
                openAttachment(it)
            },
        )
    }

    previewBitmap?.let { bmp ->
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
        selection = selectedAttachment,
        manager = manager,
        channelId = channelId,
        from = from,
        onDismiss = { selectedAttachment = null },
    )
}

@Composable
private fun TakeoverMessageList(
    context: Context,
    state: TakeoverMessageListState,
    modifier: Modifier,
    onPreviewImage: (Bitmap) -> Unit,
    onOpenAttachment: (String) -> Unit,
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
        if (state.turns.isEmpty() && state.blockedItems.isEmpty()) {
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
            key = { index, _ -> "turn_$index" },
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
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText(text, text))
                    MuseToast.show(context.getString(R.string.channel_chat_copy_msg))
                },
            )
        }
        state.blockedItems.forEach { blocked ->
            item(key = "blocked_${blocked.dispatchId}") {
                BlockedDispatchNotice(
                    errorCode = blocked.dispatchErrorCode,
                    requiresDeliveryReview = blocked.requiresDeliveryReview,
                    onRetry = {
                        if (ChannelInbox.retryBlocked(blocked.dispatchId)) {
                            MuseToast.show(context.getString(R.string.channel_retry_enqueued))
                        }
                    },
                    onDismiss = {
                        if (ChannelInbox.dismissBlocked(blocked.dispatchId)) {
                            MuseToast.show(context.getString(R.string.channel_dismiss_done))
                        }
                    },
                )
            }
        }
    }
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
            ChannelContactMetaStore.setAlias(replyScope, state.from, alias)
            MuseToast.show(context.getString(R.string.channel_chat_alias_saved))
        },
        onSetContextAccess = { access ->
            val current = manager.channels.value.firstOrNull { it.id == state.channelId }
            if (current != null && current.replyRouteId == state.config?.replyRouteId &&
                canAuthorizeChannelContext(current, state.from, state.isGroup)
            ) {
                ChannelContactMetaStore.setContextAccess(current.replyScope, state.from, access)
            }
        },
        onAllowContact = {
            val config = state.config ?: return@ContactSettingsSheet
            scope.launch {
                val nextTargets = (config.policyTargets + state.from).distinct()
                val cleanedTargets = if (config.policyMode == ChannelPolicy.MODE_DENYLIST) {
                    config.policyTargets.filterNot { it == state.from }
                } else {
                    nextTargets
                }
                val saved = manager.upsertIfRouteCurrent(config.copy(policyTargets = cleanedTargets))
                MuseToast.show(context.getString(if (saved) R.string.channel_chat_policy_updated else R.string.channel_reply_route_changed))
            }
        },
        onMuteContact = {
            val config = state.config ?: return@ContactSettingsSheet
            scope.launch {
                val updated = if (config.policyMode == ChannelPolicy.MODE_ALLOWLIST) {
                    config.copy(policyTargets = config.policyTargets.filterNot { it == state.from })
                } else {
                    config.copy(
                        policyMode = ChannelPolicy.MODE_DENYLIST,
                        policyTargets = (config.policyTargets + state.from).distinct(),
                    )
                }
                val saved = manager.upsertIfRouteCurrent(updated)
                MuseToast.show(context.getString(if (saved) R.string.channel_chat_policy_updated else R.string.channel_reply_route_changed))
            }
        },
        onResetContext = {
            val replyScope = state.config?.replyScope ?: return@ContactSettingsSheet
            ChannelConversationStore.clear(replyScope, state.from)
            onDismiss()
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
    statusTitle: String?,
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
            if (statusTitle != null) Text(statusTitle, style = MaterialTheme.typography.labelSmall)
            if (onToggleAiPaused != null) Surface(
                modifier = Modifier
                    .clip(MuseShapes.pill)
                    .clickable(onClick = onToggleAiPaused),
                shape = MuseShapes.pill,
                color = if (aiPaused) colors.warningContainer else colors.successContainer,
            ) {
                Row(
                    modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Icon(
                        imageVector = if (aiPaused) MuseIcons.pause else MuseIcons.play,
                        contentDescription = null,
                        tint = if (aiPaused) colors.warning else colors.success,
                        modifier = Modifier.size(MuseIconSizes.iconTiny),
                    )
                    Text(
                        text = stringResource(
                            if (aiPaused) R.string.channel_chat_takeover_paused else R.string.channel_chat_takeover_auto,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (aiPaused) colors.warning else colors.success,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onOpenSettings != null) MuseTactileButton(
                icon = MuseIcons.moreHorizontal,
                contentDescription = stringResource(R.string.channel_chat_contact_settings_cd),
                onClick = onOpenSettings,
            )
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
    onOpenAttachment: (String) -> Unit,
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
                        if (isUser || turn.source == "manual") {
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
            sessionRows = listOf(ChatMoreRow.Action("copy", MuseIcons.copy, stringResource(R.string.common_copy)) {
                showMenu = false
                onCopy(body)
            }),
            toolRows = emptyList(),
            onDismiss = { showMenu = false },
        )
    }
}

@Composable
private fun BlockedDispatchNotice(
    errorCode: String,
    requiresDeliveryReview: Boolean,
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
            if (!requiresDeliveryReview) {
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
    aiPaused: Boolean,
    requiresInboundHint: Boolean,
    draftText: String,
    onDraftChange: (String) -> Unit,
    pendingAttachment: OutboundMedia.LocalFile?,
    onClearPendingAttachment: () -> Unit,
    onPickAttachment: (() -> Unit)?,
    sending: Boolean,
    onSend: () -> Unit,
) {
    val colors = MaterialTheme.statusColors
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
        if (aiPaused) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MuseShapes.medium,
                color = colors.warningContainer,
            ) {
                Row(
                    modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.channel_chat_takeover_banner),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warning,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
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
                if (onPickAttachment != null && !sending) MuseTactileButton(
                    icon = MuseIcons.paperclip,
                    contentDescription = stringResource(R.string.channel_manual_media_pick),
                    onClick = onPickAttachment,
                )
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
                        text = stringResource(R.string.channel_chat_allow_contact),
                        onClick = onAllowContact,
                        variant = IosCapsuleButtonVariant.Secondary,
                        modifier = Modifier.weight(1f),
                        size = MuseButtonSize.Compact,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.channel_chat_mute_contact),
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
        MuseSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ManualMediaNotice(
    action: ManualMediaAction,
    sending: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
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
            action.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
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
                io.zer0.muse.ui.common.form.MuseTextAction(
                    text = stringResource(if (ready) label else R.string.channel_manual_media_wait),
                    enabled = !sending && ready,
                    onClick = onRetry,
                )
            }
            io.zer0.muse.ui.common.form.MuseTextAction(
                text = stringResource(R.string.channel_manual_media_dismiss),
                enabled = !sending,
                onClick = onDismiss,
            )
        }
    }
}

private suspend fun copyPickedAttachment(
    context: Context,
    uri: Uri,
    platform: ChannelPlatform,
): OutboundMedia.LocalFile? = withContext(Dispatchers.IO) {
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
