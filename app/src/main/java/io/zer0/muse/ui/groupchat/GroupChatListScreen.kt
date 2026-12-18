package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatListPreview
import io.zer0.muse.ui.chat.ClassicConversationSectionTitle
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.RegionErrorBoundary
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.fillPageContent
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseCardPress
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeEmphasis
import io.zer0.muse.ui.theme.bodyLargeStrong
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 群聊列表页 — 展示全部群聊,卡片点击进入详情。
 *
 * 设计(warm-paper 风格):
 *  - 顶部标题栏(标题 + 新建群聊按钮,不用 FAB)
 *  - LazyColumn 展示群聊卡片(群聊名 + 成员头像行 + 最新消息预览 + 时间)
 *  - 空状态:居中图标 + "还没有群聊" + "新建群聊"按钮
 *
 * @param onOpenChat 点击群聊卡片回调(参数为 chatId)
 * @param viewModel 群聊 ViewModel
 */
@Composable
fun GroupChatListScreen(
    onOpenChat: (String) -> Unit,
    viewModel: GroupChatViewModel = koinViewModel(),
    createRequested: Boolean = false,
    onCreateRequestConsumed: () -> Unit = {},
    classicHeader: (@Composable () -> Unit)? = null,
    floatingDockClearance: Dp = Dp.Hairline,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val list by viewModel.activeList.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val archiveActions = rememberGroupArchiveActions(viewModel::setArchived)
    LaunchedEffect(state.errorMessage) {
        state.errorMessage?.let {
            MuseToast.show(it)
            viewModel.clearError()
        }
    }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(createRequested) {
        if (createRequested) {
            showCreateDialog = true
            onCreateRequestConsumed()
        }
    }
    // P2-1: 大屏(Expanded)下内容区居中限宽 720dp
    val widthClass = rememberWindowWidthClass()
    // 前端修复 (性能-4): 页面级共享时间 ticker — 单协程每 60s 广播一次
    // 当前时间戳,所有群聊卡片共用;替代原先每张卡片一个 produceState 无限循环。
    val timeTicker by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            delay(60_000)
            value = System.currentTimeMillis()
        }
    }

    // I3: 群聊列表数据异常时只降级当前 Tab,不影响首页其它区域。
    RegionErrorBoundary(
        regionName = "groupChat",
        data = remember(list.entries, state.assistants, viewModel) {
            val entries = list.entries
            val assistants = state.assistants
            val prepare = {
                val byId = assistants.associateBy { it.id }
                entries.map { chat ->
                    val ids = viewModel.parseMemberIds(chat)
                    Triple(chat, ids.mapNotNull(byId::get), ids.size)
                }
            }
            prepare
        },
    ) { rows ->
        // P2-1: Box 包裹,Expanded 模式下居中限宽
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillPageContent(widthClass == WindowWidthClass.Expanded)
                    .navigationBarsPadding(),
            ) {
                classicHeader?.invoke()
                // v2.1: 移除独立标题栏(Tab 已标注"群聊"),直接展示列表
                // v1.72: 首次加载时显示 loading,避免闪"还没有群聊"空状态
                // CHAT-13/14: 三态统一走 MuseLoadingState / MuseEmptyState(此前裸 CircularProgressIndicator + 自绘磁贴)
                if (list.loading) {
                    MuseLoadingState(
                        modifier = Modifier.fillMaxSize().padding(bottom = floatingDockClearance),
                    )
                } else if (list.failed) {
                    MuseEmptyState(
                        icon = MuseIcons.alertCircle,
                        title = stringResource(R.string.groupchat_list_load_failed),
                        actionText = stringResource(R.string.common_retry),
                        onAction = { viewModel.retryGroupList(archived = false) },
                        modifier = Modifier.fillMaxSize().padding(bottom = floatingDockClearance),
                    )
                } else if (rows.isEmpty()) {
                    // 空状态:统一 MuseEmptyState,保留"新建群聊"操作入口
                    MuseEmptyState(
                        icon = MuseIcons.plus,
                        title = stringResource(R.string.groupchat_list_empty_title),
                        actionText = stringResource(R.string.groupchat_create_cd),
                        onAction = { showCreateDialog = true },
                        modifier = Modifier.fillMaxSize().padding(bottom = floatingDockClearance),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = if (classicHeader != null) MuseSpacing.xxl else MusePaddings.screen,
                            end = if (classicHeader != null) MuseSpacing.xxl else MusePaddings.screen,
                            top = MusePaddings.itemGap,
                            bottom = MusePaddings.sectionGap + floatingDockClearance,
                        ),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        if (classicHeader != null) {
                            item(key = "recent_groups") {
                                ClassicConversationSectionTitle(R.string.paper_home_recent_groups)
                            }
                        }
                        items(
                            items = rows,
                            key = { it.first.id },
                        ) { (chat, members, memberCount) ->
                            // E5 (H4): 群聊列表项入场/位移动画
                            Box(museAnimateItem()) {
                                GroupChatCard(
                                    chat = chat,
                                    members = members,
                                    memberCount = memberCount,
                                    now = timeTicker,
                                    maxVisibleAvatars = if (widthClass == WindowWidthClass.Expanded) 4 else 2,
                                    onClick = { onOpenChat(chat.id) },
                                    onTogglePin = { viewModel.setPinned(chat.id, !chat.pinned) },
                                    onDelete = { viewModel.deleteChat(chat.id) },
                                    onClearMemory = { viewModel.clearChatMemory(chat.id) },
                                    archiving = archiveActions.isUpdating(chat.id),
                                    onArchive = { archiveActions.change(chat.id, chat.name, archived = true) },
                                )
                            }
                        }
                        // 经典顶栏缺席时在列表末尾提供新建入口。
                        if (classicHeader == null) {
                            item(key = "create_new") {
                                MuseCardPress(
                                    onClick = { showCreateDialog = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MuseShapes.extraLarge,
                                    containerColor = MaterialTheme.colorScheme.surface,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.surfaceContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = MuseIcons.plus,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Text(
                                            text = stringResource(R.string.groupchat_create_cd),
                                            style = MaterialTheme.typography.bodyLargeStrong,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            SnackbarHost(archiveActions.snackbarHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }

    // 新建群聊对话框
    if (showCreateDialog) {
        CreateGroupChatDialog(
            // Assistant.allowGroupChat 是成员候选开关;P2-6: 停用的助手不进入候选列表。
            assistants = state.assistants.filter { it.allowGroupChat && it.enabled },
            teams = state.teams,
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, members, teamId, mode, length, creationId ->
                val id = viewModel.createChat(name, members, teamId, mode, length, creationId)
                if (id != null) onOpenChat(id)
                id != null
            },
        )
    }
}

@Composable
private fun GroupChatCard(
    chat: GroupChatListEntry,
    members: List<AssistantEntity>,
    memberCount: Int,
    /** 前端修复 (性能-4): 页面级共享 ticker 时间戳,用于相对时间刷新。 */
    now: Long,
    maxVisibleAvatars: Int,
    onClick: () -> Unit,
    onTogglePin: suspend () -> Boolean,
    onDelete: suspend () -> Boolean,
    onClearMemory: suspend () -> Boolean,
    archiving: Boolean,
    onArchive: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    var pinning by remember { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable(chat.id) { mutableStateOf(false) }
    var showClearMemoryConfirm by rememberSaveable(chat.id) { mutableStateOf(false) }
    val hapticFeedback = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val actionsEnabled = !archiving && !pinning

    val pinError = stringResource(R.string.groupchat_pin_failed)

    MuseCardPress(
        onClick = onClick,
        onLongClick = if (actionsEnabled) {
            (
                {
                    MuseHaptics.medium(hapticFeedback)
                    showMenu = true
                }
                )
        } else {
            null
        },
        modifier = Modifier.fillMaxWidth()
            .border(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant, MuseShapes.extraLarge),
        shape = MuseShapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = MusePaddings.screen,
                    end = MusePaddings.tinyGap,
                    top = MusePaddings.tightGap,
                    bottom = MusePaddings.tightGap,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            MemberAvatarRow(
                members = members,
                memberCount = memberCount,
                avatarSize = MuseAvatarSize.list,
                maxVisible = maxVisibleAvatars,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                ) {
                    if (chat.pinned) {
                        Icon(
                            imageVector = MuseIcons.pin,
                            contentDescription = stringResource(R.string.chat_list_section_pinned),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                        )
                    }
                    Text(
                        text = chat.name,
                        style = MaterialTheme.typography.bodyLargeEmphasis,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatRelativeTime(chat.activityAt, now),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Text(
                    text = latestMessagePreview(chat.preview),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    onClick = { showMenu = true },
                    enabled = actionsEnabled,
                    contentDescription = stringResource(R.string.groupchat_card_actions_cd, chat.name),
                )
                if (showMenu) {
                    MuseFloatingActionMenu(
                        items = listOf(
                            MuseFloatingActionItem(
                                "pin",
                                MuseIcons.pin,
                                stringResource(if (chat.pinned) R.string.groupchat_unpin else R.string.groupchat_pin),
                                enabled = actionsEnabled,
                            ) {
                                showMenu = false
                                pinning = true
                                scope.launch {
                                    val saved = try {
                                        onTogglePin()
                                    } finally {
                                        pinning = false
                                    }
                                    if (!saved) MuseToast.show(pinError)
                                }
                            },
                            MuseFloatingActionItem(
                                "archive",
                                MuseIcons.archive,
                                stringResource(R.string.groupchat_archive),
                                enabled = actionsEnabled,
                            ) {
                                showMenu = false
                                onArchive()
                            },
                            MuseFloatingActionItem(
                                "clear",
                                MuseIcons.brain,
                                stringResource(R.string.groupchat_clear_memory),
                                enabled = actionsEnabled,
                                destructive = true,
                            ) {
                                showMenu = false
                                showClearMemoryConfirm = true
                            },
                            MuseFloatingActionItem(
                                "delete",
                                MuseIcons.trash,
                                stringResource(R.string.groupchat_delete_chat),
                                enabled = actionsEnabled,
                                destructive = true,
                            ) {
                                showMenu = false
                                showDeleteConfirm = true
                            },
                        ),
                        onDismiss = { showMenu = false },
                    )
                }
            }
        }
    }

    if (showClearMemoryConfirm) {
        val cleared = stringResource(R.string.groupchat_memory_cleared)
        GroupChatRemovalDialog(
            title = stringResource(R.string.groupchat_clear_memory),
            body = stringResource(R.string.groupchat_clear_memory_scope, chat.name),
            confirmText = stringResource(R.string.common_clear),
            failureText = R.string.audit_group_memory_clear_failed,
            busyText = R.string.groupchat_clearing_memory,
            onDismiss = { showClearMemoryConfirm = false },
            onRemove = {
                onClearMemory().also { saved -> if (saved) MuseToast.show(cleared) }
            },
        )
    }

    if (showDeleteConfirm) {
        GroupChatRemovalDialog(
            title = stringResource(R.string.groupchat_delete_chat),
            body = stringResource(R.string.groupchat_delete_scope, chat.name),
            onDismiss = { showDeleteConfirm = false },
            onRemove = onDelete,
        )
    }
}

/**
 * v2.2: 成员头像平铺行 — 最多显示4个,紧凑排列。
 */
@Composable
private fun MemberAvatarRow(members: List<AssistantEntity>, memberCount: Int, avatarSize: androidx.compose.ui.unit.Dp, maxVisible: Int) {
    val visibleCount = minOf(maxVisible, members.size)
    Row(
        horizontalArrangement = Arrangement.spacedBy((-6).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until visibleCount) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.size(avatarSize),
            ) {
                AssistantAvatar(
                    assistant = members[i],
                    avatarSize = avatarSize,
                )
            }
        }
        if (memberCount > visibleCount) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(avatarSize),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "+${memberCount - visibleCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * v2.2: 最新消息预览 — 发送者简称 + 冒号 + 内容。
 */
@Composable
private fun latestMessagePreview(message: GroupChatListPreview?): String {
    if (message == null) return stringResource(R.string.groupchat_no_messages)
    val displayText = remember(message) {
        groupMessageText(message.body, message.senderType, message.messageType)
            .lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(" ").take(160)
    }
    val content = displayText.ifBlank {
        stringResource(
            when {
                message.hasVideo -> R.string.artifact_type_video
                message.hasImage -> R.string.groupchat_image
                message.hasFile -> R.string.chat_tool_attachment
                else -> R.string.groupchat_preview_message
            },
        )
    }
    val sender = if (message.senderType == "user" && message.messageType != "system") {
        stringResource(R.string.groupchat_sender_user)
    } else {
        message.senderName
    }
    return if (sender.isBlank() || message.messageType == "system") {
        content
    } else {
        stringResource(R.string.groupchat_preview_sender, sender, content)
    }
}

/**
 * 格式化相对时间(刚刚 / N分钟前 / HH:mm / MM-dd)。
 *
 * 前端修复 (性能-4): now 由页面级共享 ticker 传入,卡片不再各自起
 * 60s 无限循环 produceState 协程;ticker 刷新时统一重算时间文本。
 */
@Composable
private fun formatRelativeTime(timestamp: Long, now: Long): String {
    // v1.71: 用 remember 缓存 SimpleDateFormat(必须在条件分支之前调用)
    val timeFmt = remember { SimpleDateFormat(MuseDateFormats.TIME_SHORT, Locale.getDefault()) }
    val dateFmt = remember { MuseDateFormats.dateShort() }
    if (timestamp <= 0) return ""
    val diff = now - timestamp
    val justNow = stringResource(R.string.groupchat_just_now)
    val minutesAgoFmt = stringResource(R.string.groupchat_minutes_ago)
    return when {
        diff < 60_000 -> justNow
        diff < 3_600_000 -> minutesAgoFmt.format(diff / 60_000)
        diff < 86_400_000 -> timeFmt.format(Date(timestamp))
        else -> dateFmt.format(Date(timestamp))
    }
}
