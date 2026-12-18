package io.zer0.muse.miniphone.ui.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import io.zer0.common.preferGallery
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.call.MpCallKind
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.launchGuarded
import io.zer0.muse.miniphone.ui.shell.Ui106MiniChevron
import io.zer0.muse.miniphone.ui.shell.Ui106MiniEmpty
import io.zer0.muse.miniphone.ui.shell.Ui106MiniIconButton
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import io.zer0.muse.miniphone.ui.theme.miniPhoneFeedbackProgress
import io.zer0.muse.miniphone.ui.theme.miniPhoneMotionEnabled
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

/**
 * 聊天页入口:取会话自己的 ViewModel，并负责拉起系统图片选择器。
 *
 * 会话 id 是本页唯一的构造参数,VM 以它为键存在 ViewModelStore 里 —— 退出再进同一个会话
 * 会复用同一份状态,不会重新从库里拉一遍。
 */
@Composable
internal fun MiniPhoneChatRoute(
    threadId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** 顶栏拨号：把「拨给谁 + 哪一类」交给外壳，聊天页自己不开通话页。 */
    onStartCall: (characterId: String, kind: MpCallKind) -> Unit = { _, _ -> },
) {
    // 以会话 id 作 ViewModel 键:不同会话各一份状态,同一个会话退出再进复用
    val viewModel: MiniPhoneChatViewModel = koinViewModel(key = threadId) { parametersOf(threadId) }
    val state by viewModel.uiState.collectAsState()
    // 系统图片选择器:只认图片,一次最多 MAX_PICKED_IMAGES 张;选中的交给 VM 逐张落库
    val context = LocalContext.current
    var imageOptions by remember(threadId) { mutableStateOf(false) }
    var lookupOwner by remember(threadId) { mutableStateOf<String?>(null) }
    val gallery = remember {
        object : ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKED_IMAGES) {
            override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent =
                super.createIntent(context, input).preferGallery(context, includeVideos = false, multiple = true)
        }
    }
    val pickImages = rememberLauncherForActivityResult(
        contract = gallery,
    ) { uris ->
        val owner = lookupOwner
        lookupOwner = null
        val allowed = owner != null && owner == state.characterId && state.characters.any { it.id == owner }
        viewModel.sendImages(uris, allowed)
    }
    val pick: (Boolean) -> Unit = { lookup ->
        imageOptions = false
        lookupOwner = state.characterId.takeIf { lookup }
        runCatching {
            pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure {
            lookupOwner = null
            Toast.makeText(context, R.string.mp_access_pick_failed, Toast.LENGTH_SHORT).show()
        }
    }
    if (imageOptions && !state.isGroup && state.characters.any { it.id == state.characterId }) {
        ChatImageOptions(viewModel, state.characterId, pick, onClose = { imageOptions = false })
    }
    // 页面可见期间持续清未读:进页清一次,之后每来一条新消息再清一次。
    // 只在可见时挂着 —— 在别处也清的话,后台来的消息会永远看不到未读提示
    DisposableEffect(viewModel) {
        viewModel.setVisible(true)
        onDispose { viewModel.setVisible(false) }
    }
    MiniPhoneChatScreen(
        state = state,
        onBack = onBack,
        onStartCall = onStartCall,
        onLoadOlder = viewModel::loadOlder,
        input = ChatInputActions(
            sendWithReceipt = viewModel::send,
            onPickImages = {
                if (state.isGroup || state.characters.none { it.id == state.characterId }) {
                    pick(false)
                } else {
                    imageOptions = true
                }
            },
            onTranscribeVoice = viewModel::transcribeVoice,
            // 表情走的就是发图那条链：表情本是宿主库里的一张本地文件，
            // 另起一条落库路径只会多出「图片」与「表情」两种长得一样、行为却不同的消息。
            onSendSticker = { uri -> viewModel.sendImages(listOf(Uri.parse(uri))) },
        ),
        messageActions = ChatMessageActions(
            onResend = viewModel::resend,
            onDelete = viewModel::deleteMessage,
        ),
        modifier = modifier,
        groupActions = GroupAdminActions(
            onRename = viewModel.groupAdmin::renameGroup,
            onAddMembers = viewModel.groupAdmin::addMembers,
            onRemoveMember = viewModel.groupAdmin::removeMember,
            disbandAndWait = viewModel.groupAdmin::disbandAndWait,
        ),
    )
}

/**
 * 聊天页:顶栏 + 消息列表 + 输入栏,以及覆盖在最上面的看图层。
 *
 * 无状态:状态与回调都从外面来,换一份 [ChatUiState] 就能在任何地方预览或断言。
 * 当前放大的图片只活在本页([rememberSaveable]),关页就没了,不进 `ChatUiState`。
 *
 * 新消息提示也活在本页:人离开底部后又有消息到达时,底部浮出一枚「N 条新消息」,
 * 点一下平滑回到最新一条;人本来就停在最新一条上时不显示。判定逻辑在 [NewMessagesEffect]。
 *
 * @param input 输入栏的三个回调(发送 / 选图 / 录音转写)
 * @param messageActions 单条消息上的重发与删除
 * @param groupActions 群成员页的管理动作(改名 / 加人 / 移出 / 解散);私信里用不到
 */
// 日志里认出是哪条后台任务/动作失败了。
private const val TAG_CHAT_UI = "MiniPhoneChatScreen"

@Composable
internal fun MiniPhoneChatScreen(
    state: ChatUiState,
    onBack: () -> Unit,
    onStartCall: (String, MpCallKind) -> Unit = { _, _ -> },
    onLoadOlder: () -> Unit,
    input: ChatInputActions = ChatInputActions(),
    messageActions: ChatMessageActions = ChatMessageActions(),
    modifier: Modifier = Modifier,
    groupActions: GroupAdminActions = GroupAdminActions(),
) {
    val colors = MiniPhoneTheme.colors
    var viewingUri by rememberSaveable { mutableStateOf<String?>(null) }
    // 群成员页盖在聊天页上:只读一层,关掉就回到对话
    var membersOpen by rememberSaveable { mutableStateOf(false) }
    // 列表状态提到本页:新消息提示要读它推导「人在不在底部」
    val listState = rememberLazyListState()
    // 看图层盖在聊天页上时,返回键先关它
    BackHandler(enabled = viewingUri != null) { viewingUri = null }
    BackHandler(enabled = membersOpen) { membersOpen = false }
    // 名字可能是空的(没起名的群 / 已删的对手)。空在这里就地补一句当前语言的话——
    // 界面语言随时可切,占位词写在状态里就会跟着语言一起过期。
    val removedContactText = stringResource(R.string.mp_shell_unknown_character)
    val titleText = state.title.ifBlank {
        if (state.isGroup) stringResource(R.string.mp_shell_untitled_group) else removedContactText
    }
    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            ChatTopBar(
                name = titleText,
                // 通话只对私信开放：群里没有「对方」这一个可拨的人
                onStartCall = { kind -> onStartCall(state.characterId, kind) },
                isGroup = state.isGroup,
                avatarUri = if (state.isGroup) null else state.peerAvatarUri,
                onBack = onBack,
                // 群里顶栏就人多一行,私信里既没有人也不知道这个入口
                memberCount = state.memberCount.takeIf { state.isGroup },
                onOpenMembers = if (state.isGroup) {
                    { membersOpen = true }
                } else {
                    null
                },
            )
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                ChatMessageList(
                    state = state,
                    listState = listState,
                    maxBubbleWidth = maxWidth * BUBBLE_MAX_WIDTH_RATIO,
                    onLoadOlder = onLoadOlder,
                    onOpenImage = { uri -> viewingUri = uri },
                    messageActions = messageActions,
                    modifier = Modifier.fillMaxSize(),
                )
                ChatListFeedback(state, listState)
            }
            ChatInputBar(
                onSend = input.onSend,
                sendWithReceipt = input.sendWithReceipt,
                onPickImages = input.onPickImages,
                onTranscribeVoice = input.onTranscribeVoice,
                voiceInputEnabled = state.voiceInputAvailable,
                stickers = state.stickers,
                onSendSticker = input.onSendSticker,
            )
        }
        val viewing = viewingUri
        if (viewing != null) {
            MiniPhoneImageViewer(uri = viewing, onDismiss = { viewingUri = null })
        }
        if (membersOpen && state.isGroup) {
            val disband = io.zer0.muse.miniphone.ui.rememberMiniWrite()
            GroupMembersPage(
                members = state.members,
                title = titleText,
                characters = state.characters,
                onBack = { membersOpen = false },
                actions = GroupAdminActions(
                    onRename = groupActions.onRename,
                    onAddMembers = groupActions.onAddMembers,
                    onRemoveMember = groupActions.onRemoveMember,
                    onDisband = {
                        disband {
                            val wait = groupActions.disbandAndWait
                            if (wait != null) check(wait()) else groupActions.onDisband()
                            if (membersOpen) {
                                membersOpen = false
                                onBack()
                            }
                        }
                    },
                ),
            )
        }
    }
}

@Composable
private fun BoxScope.ChatListFeedback(state: ChatUiState, listState: LazyListState) {
    val dimens = MiniPhoneTheme.dimens
    val scope = rememberCoroutineScope()
    val motionEnabled = miniPhoneMotionEnabled()
    var newMessageCount by remember { mutableIntStateOf(0) }
    val newMessageAppearance = miniPhoneFeedbackProgress(newMessageCount > 0)
    NewMessagesEffect(
        listState = listState,
        messages = state.messages,
        onCountChanged = { count -> newMessageCount = count },
    )
    if (state.isLoadingMore) {
        LinearProgressIndicator(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .testTag("ui106-mini-chat-loading-history"),
        )
    }
    val isQuiet = state.activity == null && !state.isGenerating && !state.isLoadingMore
    val hasPeer = state.peerName.isNotBlank() || state.isGroup
    if (isQuiet && hasPeer && state.messages.isEmpty()) {
        Ui106MiniEmpty(
            title = stringResource(R.string.mp_msgs_empty_preview),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = dimens.pageMargin)
                .testTag("ui106-mini-empty-chat")
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (newMessageCount > 0) {
        ChatNewMessagesPill(
            count = newMessageCount,
            onClick = {
                // 先收起胶囊再滚:滚动过程中人已经在回底部的路上,不必等动画结束
                newMessageCount = 0
                scope.launchGuarded(TAG_CHAT_UI, "回到最新消息") {
                    if (motionEnabled) listState.animateScrollToItem(0) else listState.scrollToItem(0)
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dimens.settingsRowInset)
                .graphicsLayer { alpha = 0.82f + 0.18f * newMessageAppearance.value.coerceIn(0f, 1f) },
        )
    }
}

@Composable
private fun ChatTopBar(
    name: String,
    avatarUri: String?,
    onBack: () -> Unit,
    onStartCall: (MpCallKind) -> Unit = {},
    isGroup: Boolean = false,
    memberCount: Int? = null,
    onOpenMembers: (() -> Unit)? = null,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = dimens.pageHeaderHeight)
                .padding(horizontal = dimens.pageMargin / 2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ui106MiniIconButton(
                imageVector = MiniPhoneIcons.Back,
                description = stringResource(R.string.mp_back_cd),
                tag = MiniPhoneChatTags.BACK_BUTTON,
                onClick = onBack,
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .testTag(MiniPhoneChatTags.GROUP_TOP_BAR)
                    .clip(RoundedCornerShape(dimens.cardRadius))
                    .then(
                        if (onOpenMembers != null) Modifier.clickable(role = Role.Button, onClick = onOpenMembers) else Modifier,
                    )
                    .heightIn(min = dimens.pageHeaderHeight)
                    .padding(vertical = dimens.pageMargin / 4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiniPhoneChatAvatar(
                    name = name,
                    avatarUri = avatarUri,
                    size = dimens.avatarBubble,
                    modifier = Modifier.testTag(MiniPhoneChatTags.TOP_AVATAR),
                )
                Column(Modifier.weight(1f).padding(horizontal = dimens.pageMargin / 2)) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(MiniPhoneChatTags.PEER_NAME).semantics { heading() },
                    )
                    if (memberCount != null) {
                        Text(
                            text = memberCountLabelOf(memberCount),
                            style = MiniPhoneTheme.typography.timestamp,
                            color = colors.textSecondary,
                            modifier = Modifier.testTag(MiniPhoneChatTags.GROUP_MEMBER_COUNT),
                        )
                    }
                }
                if (onOpenMembers != null) Ui106MiniChevron()
            }
            if (!isGroup) {
                Ui106MiniIconButton(
                    imageVector = MiniPhoneIcons.Call,
                    description = stringResource(R.string.mp_chat_call_voice),
                    tag = MiniPhoneChatTags.CHAT_CALL_VOICE,
                    onClick = { onStartCall(MpCallKind.VOICE) },
                )
                Ui106MiniIconButton(
                    imageVector = MiniPhoneIcons.VideoCall,
                    description = stringResource(R.string.mp_simulated_video),
                    tag = MiniPhoneChatTags.CHAT_CALL_VIDEO,
                    onClick = { onStartCall(MpCallKind.VIDEO) },
                )
            }
        }
        HorizontalDivider(thickness = dimens.settingsHairline, color = colors.divider)
    }
}

/** 群人数写法:全角括号紧跟名字。 */
internal fun memberCountLabelOf(memberCount: Int): String = "（$memberCount）"

/**
 * 消息列表。
 *
 * `reverseLayout = true` 配一份「新 → 旧」的数据:下标 0 落在底部,进页就等于停在最新一条,
 * 而更早的消息在上方,滚到顶就是翻页方向。生成中的提示也插在下标 0。
 */
@Composable
private fun ChatMessageList(
    state: ChatUiState,
    listState: LazyListState,
    maxBubbleWidth: Dp,
    onLoadOlder: () -> Unit,
    onOpenImage: (String) -> Unit,
    messageActions: ChatMessageActions,
    modifier: Modifier = Modifier,
) {
    val dimens = MiniPhoneTheme.dimens
    val displayed = remember(state.items) { state.items.asReversed() }
    // 两侧的身份只随状态变,不必每行都重新算一次
    val self = remember(state.selfName, state.selfAvatarUri) { ChatPersona(state.selfName, state.selfAvatarUri) }
    val peer = remember(state.peerName, state.peerAvatarUri) { ChatPersona(state.peerName, state.peerAvatarUri) }
    val activity = state.activity
    val typingAppearance = miniPhoneFeedbackProgress(state.isGenerating)
    // 名字为空 = 对手已经不在名单里；那句话属于界面，在这里按当前语言补。
    val removedContactText = stringResource(R.string.mp_shell_unknown_character)
    LazyColumn(
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(vertical = dimens.pageMargin / 2),
        modifier = modifier.testTag(MiniPhoneChatTags.MESSAGE_LIST),
    ) {
        if (activity != null) {
            // 去做事的提示占掉「正在输入」那一格:知道对方在忙什么比三个点更具体
            item(key = ACTIVITY_ITEM_KEY, contentType = ACTIVITY_ITEM_KEY) {
                ChatActivityRow(kind = activity)
            }
        } else if (state.isGenerating) {
            item(key = TYPING_ITEM_KEY, contentType = TYPING_ITEM_KEY) {
                ChatTypingRow(
                    peerName = (state.typingName ?: state.peerName).ifBlank { removedContactText },
                    peerAvatarUri = if (state.typingName != null) state.typingAvatarUri else state.peerAvatarUri,
                    appearance = typingAppearance,
                    // 群里两个角色轮流说话:那一行要写清现在是谁在打
                    showName = state.isGroup,
                )
            }
        }
        items(items = displayed, key = { it.key }, contentType = ::contentTypeOf) { item ->
            when (item) {
                is ChatItem.Time -> ChatTimeDividerRow(at = item.at)
                is ChatItem.Message -> ChatMessageRow(
                    message = item.message,
                    innerVoice = state.innerVoices[item.message.id],
                    self = self,
                    peer = peer,
                    senderLabel = if (state.isGroup) {
                        state.memberNames[item.message.characterId]?.ifBlank { removedContactText }
                    } else {
                        null
                    },
                    maxBubbleWidth = maxBubbleWidth,
                    onOpenImage = onOpenImage,
                    messageActions = messageActions,
                )
            }
        }
    }
    LoadOlderEffect(listState = listState, hasMore = state.hasMore, onLoadOlder = onLoadOlder)
}

/** 滚到列表的「顶」(倒序布局里就是最后一个下标)附近时,要上一页。 */
@Composable
private fun LoadOlderEffect(listState: LazyListState, hasMore: Boolean, onLoadOlder: () -> Unit) {
    val loadOlder by rememberUpdatedState(onLoadOlder)
    LaunchedEffect(listState, hasMore) {
        if (!hasMore) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= info.totalItemsCount - LOAD_OLDER_THRESHOLD
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { loadOlder() }
    }
}

private fun contentTypeOf(item: ChatItem): String = when (item) {
    is ChatItem.Time -> "time"
    is ChatItem.Message -> "message"
}

/** 一次最多选九张:再多也不便于一屏看完,而且每张都要单独落一条消息。 */
private const val MAX_PICKED_IMAGES: Int = 9

/** 气泡最宽占屏宽的比例:再宽就顶到对侧,左右分栏看不出来了。 */
private const val BUBBLE_MAX_WIDTH_RATIO: Float = 0.72f

/** 离列表末端还剩几条时开始要上一页。 */
private const val LOAD_OLDER_THRESHOLD: Int = 2

private const val TYPING_ITEM_KEY: String = "mp-chat-typing-item"
private const val ACTIVITY_ITEM_KEY: String = "mp-chat-activity-item"
