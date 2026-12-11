package io.zer0.muse.ui.channel

import io.zer0.muse.ui.theme.titleSmallStrong
import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelContactMetaStore
import io.zer0.muse.channel.ChannelConversationStore
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelRuntimeRegistry
import io.zer0.muse.channel.ChannelRuntimeStatus
import io.zer0.muse.channel.DingtalkReceiver
import io.zer0.muse.channel.FeishuReceiver
import io.zer0.muse.channel.QqReceiver
import io.zer0.muse.channel.TelegramReceiver
import io.zer0.muse.channel.WeClawReceiver
import io.zer0.muse.channel.channelReplyScope
import io.zer0.muse.channel.replyScope
import io.zer0.muse.channel.requiresDeliveryReview
import io.zer0.muse.channel.canRetryReply
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.settings.KeepAliveGuideDialog
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal sealed interface UnifiedInboxFilter {
    val key: String

    data object All : UnifiedInboxFilter { override val key = "all" }
    data object Issues : UnifiedInboxFilter { override val key = "issues" }
    data class PlatformFilter(val platform: ChannelPlatform) : UnifiedInboxFilter {
        override val key get() = platform.name
    }
}

private data class UnifiedConversationItem(
    val key: String,
    val channelId: String,
    val from: String,
    val platform: ChannelPlatform,
    val displayName: String,
    val preview: String,
    val updatedAt: Long,
    val isGroup: Boolean,
    val aiPaused: Boolean,
    val blockedDispatchId: String?,
    val blockedError: String,
    val lastInboundState: ChannelInbox.DispatchState?,
    val canOpen: Boolean,
    val requiresDeliveryReview: Boolean,
    val canRetry: Boolean,
)

/**
 * 精装版消息渠道中心（Channels Hub）：
 *  - 顶部态势头卡（在线数 / 最近活动 / 后台常驻保护引导 / 一键接入）
 *  - 双 Tab 切换：
 *      0 · 渠道控制台（精装状态卡片 + 异常一键重试 / 修复 + 空态 5 平台快速接入舞台）
 *      1 · 统一消息（跨平台会话流，显示备注名/AI状态/接管状态，直接进入对话接管台）
 */
@Composable
fun ChannelHubScreen(
    onBack: () -> Unit,
    onOpenConversations: (String) -> Unit,
    onOpenChat: (String, String) -> Unit,
    onOpenAssistants: () -> Unit = {},
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val manager: ChannelManager = koinInject()
    val assistantRepository: AssistantRepository = koinInject()
    val settings: SettingsRepository = koinInject()
    val weClawReceiver: WeClawReceiver = koinInject()
    val telegramReceiver: TelegramReceiver = koinInject()
    val dingtalkReceiver: DingtalkReceiver = koinInject()
    val qqReceiver: QqReceiver = koinInject()
    val feishuReceiver: FeishuReceiver = koinInject()

    val restartReceiverFor: (ChannelPlatform) -> Unit = { platform ->
        when (platform) {
            ChannelPlatform.WECLAW -> weClawReceiver.restart()
            ChannelPlatform.TELEGRAM -> telegramReceiver.restart()
            ChannelPlatform.DINGTALK -> dingtalkReceiver.restart()
            ChannelPlatform.QQ -> qqReceiver.restart()
            ChannelPlatform.FEISHU -> feishuReceiver.restart()
        }
    }

    val channels by manager.channels.collectAsStateWithLifecycle()
    val inbox by ChannelInbox.messages.collectAsStateWithLifecycle(initialValue = emptyList())
    val capacityRejection by ChannelInbox.capacityRejection.collectAsStateWithLifecycle()
    val conversations by ChannelConversationStore.conversations.collectAsStateWithLifecycle()
    val metas by ChannelContactMetaStore.metas.collectAsStateWithLifecycle()
    val statuses by ChannelRuntimeRegistry.statuses.collectAsStateWithLifecycle()
    val loadedAssistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val defaultAssistantId by settings.defaultAssistantIdFlow.collectAsStateWithLifecycle(initialValue = null)
    var channelsLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        manager.refresh()
        ChannelInbox.attach(context)
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
        channelsLoaded = true
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var explicitAssistantId by rememberSaveable { mutableStateOf<String?>(null) }
    val channelsListState = rememberLazyListState()
    val messagesListState = rememberLazyListState()
    var wizardBotId by remember { mutableStateOf<String?>(null) }
    var wizardPlatform by remember { mutableStateOf<ChannelPlatform?>(null) }
    var editingTarget by remember { mutableStateOf<Pair<ChannelConfig, Int>?>(null) }
    var deleteTarget by remember { mutableStateOf<ChannelConfig?>(null) }
    var disconnectTarget by remember { mutableStateOf<ChannelConfig?>(null) }
    var showKeepAliveDialog by remember { mutableStateOf(false) }
    var inboxFilterKey by rememberSaveable { mutableStateOf(UnifiedInboxFilter.All.key) }
    var inboxFilterAssistantId by rememberSaveable { mutableStateOf<String?>(null) }
    val assistants = loadedAssistants.orEmpty()
    val ready = channelsLoaded && loadedAssistants != null && defaultAssistantId != null
    val assistantNames = remember(assistants) { assistants.associate { it.id to it.name } }
    val activeAssistants = remember(assistants) { assistants.filter { it.enabled } }
    val activeBotIds = remember(activeAssistants) { activeAssistants.mapTo(LinkedHashSet()) { it.id } }
    val pendingBots = channels.any { it.assistantId !in activeBotIds }
    val selectedScope = defaultAssistantId?.takeIf { ready }?.let {
        channelHubSelection(explicitAssistantId, it, activeBotIds, pendingBots)
    }
    val selectedOwner = selectedScope?.takeIf { it in activeBotIds }
    val scopedChannels = remember(channels, activeBotIds, selectedScope) {
        channelManagementScope(channels, activeBotIds, selectedScope)
    }
    val managedIds = remember(scopedChannels) { scopedChannels.mapTo(HashSet()) { it.id } }
    val managedInbox = remember(inbox, scopedChannels) {
        channelHubMessages(scopedChannels, inbox)
    }
    val startWizard: (ChannelPlatform?) -> Unit = { platform ->
        if (selectedOwner != null) {
            wizardPlatform = platform
            wizardBotId = selectedOwner
        }
    }
    LaunchedEffect(activeBotIds, wizardBotId) {
        val owner = wizardBotId
        if (owner != null && owner !in activeBotIds) wizardBotId = null
    }
    val blockedCount = if (selectedOwner == null) 0 else {
        managedInbox.count { it.dispatchState == ChannelInbox.DispatchState.BLOCKED }
    }
    val capacityStatus = remember(managedInbox, capacityRejection, managedIds) {
        ChannelInbox.CapacityStatus(
            pendingCount = managedInbox.count { it.dispatchState == ChannelInbox.DispatchState.PENDING || it.dispatchState == ChannelInbox.DispatchState.PROCESSING },
            lastRejection = capacityRejection?.takeIf { it.channelId in managedIds },
        )
    }
    val groupLabel = stringResource(R.string.channel_contact_group_label)

    val unifiedItems = remember(selectedOwner, scopedChannels, conversations, managedInbox, metas, groupLabel) {
        if (selectedOwner == null) emptyList()
        else buildUnifiedItems(scopedChannels, conversations, managedInbox, metas, groupLabel)
    }
    val inboxFilters = remember(scopedChannels) {
        listOf(UnifiedInboxFilter.All, UnifiedInboxFilter.Issues) +
            scopedChannels.map { it.platform }.distinct().map { UnifiedInboxFilter.PlatformFilter(it) }
    }
    val inboxFilter = inboxFilters.firstOrNull {
        inboxFilterAssistantId == selectedOwner && it.key == inboxFilterKey
    } ?: UnifiedInboxFilter.All

    val filteredItems = remember(unifiedItems, inboxFilter) {
        when (inboxFilter) {
            UnifiedInboxFilter.All -> unifiedItems
            UnifiedInboxFilter.Issues -> unifiedItems.filter { it.blockedDispatchId != null }
            is UnifiedInboxFilter.PlatformFilter -> unifiedItems.filter { it.platform == inboxFilter.platform }
        }
    }

    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.channel_page_title),
                onBack = onBack,
                actions = {
                    MuseTactileButton(
                        icon = MuseIcons.plus,
                        contentDescription = stringResource(R.string.channel_hub_add_action),
                        enabled = selectedOwner != null,
                        onClick = { startWizard(null) },
                    )
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusePaddings.pageMargin)
                    .padding(top = MusePaddings.sectionGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
            ) {
                if (ready && (activeAssistants.isNotEmpty() || pendingBots)) {
                    val choices = buildList {
                        addAll(activeAssistants.map { it.id to it.name })
                        if (pendingBots) add(CHANNEL_RECOVERY_SCOPE to stringResource(R.string.channel_owner_pending))
                    }
                    val chooseAssistant = stringResource(R.string.channel_choose_bot)
                    MuseDropdown(
                        value = selectedScope ?: chooseAssistant,
                        onValueChange = { explicitAssistantId = it },
                        label = chooseAssistant,
                        options = choices,
                        modifier = Modifier.testTag("channel_bot_selector"),
                    )
                }
                val messagesLabel = stringResource(R.string.channel_hub_tab_messages)
                MuseTwoPageTabs(
                    first = stringResource(R.string.channel_hub_tab_channels),
                    second = if (blockedCount > 0) "$messagesLabel ($blockedCount)" else messagesLabel,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it },
                )
            }
            LazyColumn(
                state = if (selectedTab == 0) channelsListState else messagesListState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(
                    start = MusePaddings.pageMargin,
                    end = MusePaddings.pageMargin,
                    top = MusePaddings.itemGap,
                    bottom = MusePaddings.listBottomClearance,
                ),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
            ) {
                if (!ready) return@LazyColumn
                if (selectedScope == null || (selectedTab == 1 && selectedOwner == null)) {
                    item(key = "no_assistant") {
                        ChannelHubEmptyState(
                            title = stringResource(
                                if (activeAssistants.isEmpty()) R.string.channel_hub_no_assistant
                                else R.string.channel_choose_bot,
                            ),
                            action = if (activeAssistants.isEmpty()) {
                                stringResource(R.string.channel_hub_manage_assistants) to onOpenAssistants
                            } else null,
                        )
                    }
                    return@LazyColumn
                }
                if (selectedTab == 0) {
                    if (selectedOwner != null && scopedChannels.isNotEmpty()) {
                        item(key = "hero_card") {
                            ChannelHeroStatusCard(
                                channels = scopedChannels,
                                statuses = statuses,
                                inbox = managedInbox,
                                capacityStatus = capacityStatus,
                                onAddClick = { startWizard(null) },
                                onKeepAliveClick = { showKeepAliveDialog = true },
                            )
                        }
                    }

                    if (scopedChannels.isEmpty() && selectedOwner != null) {
                        item(key = "empty_stage") {
                            EmptyChannelStarterStage(
                                onPickPlatform = { startWizard(it) },
                            )
                        }
                    } else {
                        items(scopedChannels, key = { it.id }) { cfg ->
                            val channelChatCount = remember(conversations, cfg.replyScope) {
                                conversations.keys.count { it.startsWith("${cfg.replyScope}|") }
                            }
                            val blockedForChannel = remember(inbox, cfg.id) {
                                inbox.filter {
                                    it.sourceChannelId == cfg.id &&
                                        it.replyRouteId == cfg.replyRouteId &&
                                        it.dispatchState == ChannelInbox.DispatchState.BLOCKED
                                }
                            }
                            val channelCapacity = remember(inbox, capacityRejection, cfg.id) {
                                ChannelInbox.journal.capacityStatus(cfg.id)
                            }
                            val boundAssistant = when {
                                cfg.assistantId in activeBotIds -> assistantNames[cfg.assistantId].orEmpty()
                                assistantNames.containsKey(cfg.assistantId) -> stringResource(
                                    R.string.channel_owner_stopped, assistantNames[cfg.assistantId].orEmpty(),
                                )
                                else -> stringResource(R.string.channel_owner_pending)
                            }

                            ChannelHubCard(
                                config = cfg,
                                runtime = statuses[cfg.id],
                                assistantLabel = boundAssistant,
                                chatCount = channelChatCount,
                                blockedItems = blockedForChannel,
                                capacityStatus = channelCapacity,
                                ownerAvailable = cfg.assistantId in activeBotIds && !cfg.accountDisconnected,
                                onToggle = { enabled ->
                                    scope.launch {
                                        val result = manager.setEnabled(cfg, enabled)
                                        if (result.ok) restartReceiverFor(cfg.platform) else MuseToast.show(result.errorDetail)
                                    }
                                },
                                onOpenChats = { onOpenConversations(cfg.id) },
                                onEdit = { tab -> editingTarget = cfg to tab },
                                onSendTest = {
                                    scope.launch {
                                        val result = manager.validateStructured(cfg)
                                        MuseToast.show(
                                            localizedResources.getString(
                                                if (result.ok) R.string.channel_wizard_authorized else R.string.channel_binding_rejected,
                                            ),
                                        )
                                    }
                                },
                                onReconnect = {
                                    restartReceiverFor(cfg.platform)
                                    MuseToast.show(
                                        localizedResources.getString(
                                            R.string.channel_card_reconnecting_toast,
                                            cfg.name.ifBlank { cfg.id },
                                        ),
                                    )
                                },
                                onDelete = if (cfg.assistantId.isNotBlank()) { { deleteTarget = cfg } } else null,
                                onDisconnect = if (!cfg.accountDisconnected && cfg.credentials.isComplete()) { { disconnectTarget = cfg } } else null,
                                onRetryBlocked = { dispatchId ->
                                    if (ChannelInbox.retryBlocked(dispatchId)) {
                                        MuseToast.show(localizedResources.getString(R.string.channel_retry_enqueued))
                                    }
                                },
                            )
                        }
                    }
                } else {
                    item(key = "inbox_filters") {
                        UnifiedInboxFilterRow(
                            filters = inboxFilters,
                            current = inboxFilter,
                            onSelect = {
                                inboxFilterAssistantId = selectedOwner
                                inboxFilterKey = it.key
                            },
                        )
                    }
                    if (scopedChannels.isEmpty()) {
                        item(key = "no_channels") {
                            ChannelHubEmptyState(
                                title = stringResource(R.string.channel_empty_title),
                                action = stringResource(R.string.channel_hub_add_action) to { startWizard(null) },
                            )
                        }
                        return@LazyColumn
                    }
                    if (filteredItems.isEmpty()) {
                        item(key = "inbox_empty") {
                            val title = when (inboxFilter) {
                                UnifiedInboxFilter.All -> R.string.channel_inbox_unified_empty
                                UnifiedInboxFilter.Issues -> R.string.channel_inbox_no_issues
                                is UnifiedInboxFilter.PlatformFilter -> R.string.channel_inbox_no_platform_messages
                            }
                            ChannelHubEmptyState(
                                title = stringResource(title),
                                description = if (inboxFilter == UnifiedInboxFilter.All) {
                                    stringResource(R.string.channel_inbox_unified_empty_desc)
                                } else null,
                            )
                        }
                    } else {
                        items(filteredItems, key = { it.key }) { item ->
                            UnifiedInboxConversationRow(
                                item = item,
                                onClick = { onOpenChat(item.channelId, item.from) },
                                onRetryBlocked = { dispatchId ->
                                    if (ChannelInbox.retryBlocked(dispatchId)) {
                                        MuseToast.show(localizedResources.getString(R.string.channel_retry_enqueued))
                                    }
                                },
                                onDismissBlocked = { dispatchId ->
                                    if (ChannelInbox.dismissBlocked(dispatchId)) {
                                        MuseToast.show(localizedResources.getString(R.string.channel_dismiss_done))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    wizardBotId?.takeIf { it in activeBotIds }?.let { botId ->
        ChannelSetupWizardSheet(
            initialPlatform = wizardPlatform,
            assistantId = botId,
            assistantName = assistantNames[botId].orEmpty(),
            onDismiss = { wizardBotId = null },
            onCompleted = { wizardBotId = null },
            onRestartReceiver = restartReceiverFor,
        )
    }

    editingTarget?.let { (cfg, tab) ->
        ChannelConfigSheet(
            initial = cfg,
            initialTab = tab,
            onDismiss = { editingTarget = null },
            onSave = { updated ->
                scope.launch {
                    val result = manager.saveEditedBinding(updated)
                    if (result.ok) {
                        restartReceiverFor(updated.platform)
                        editingTarget = null
                    } else {
                        MuseToast.show(result.errorDetail)
                    }
                }
            },
            onReconnectNow = restartReceiverFor,
        )
    }

    deleteTarget?.let { cfg ->
        MuseDialog(
            onDismissRequest = { deleteTarget = null },
            title = stringResource(R.string.channel_owner_unlink),
            content = { Text(stringResource(R.string.channel_owner_unlink_description)) },
            confirmText = stringResource(R.string.channel_owner_unlink),
            onConfirm = {
                scope.launch {
                    val result = manager.unlinkOwner(cfg)
                    if (result.ok) restartReceiverFor(cfg.platform) else MuseToast.show(result.errorDetail)
                }
                deleteTarget = null
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { deleteTarget = null },
            destructive = true,
        )
    }

    disconnectTarget?.let { cfg ->
        MuseDialog(
            onDismissRequest = { disconnectTarget = null },
            title = stringResource(R.string.channel_disconnect_account),
            content = { Text(stringResource(R.string.channel_disconnect_description)) },
            confirmText = stringResource(R.string.channel_disconnect_account),
            onConfirm = {
                disconnectTarget = null
                scope.launch {
                    val result = manager.disconnectAccount(cfg)
                    if (result.ok) restartReceiverFor(cfg.platform) else MuseToast.show(result.errorDetail)
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { disconnectTarget = null },
            destructive = true,
        )
    }

    if (showKeepAliveDialog) {
        KeepAliveGuideDialog(onDismiss = { showKeepAliveDialog = false })
    }
}

@Composable
private fun ChannelHeroStatusCard(
    channels: List<ChannelConfig>,
    statuses: Map<String, ChannelRuntimeStatus>,
    inbox: List<ChannelInbox.Inbound>,
    capacityStatus: ChannelInbox.CapacityStatus,
    onAddClick: () -> Unit,
    onKeepAliveClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val colors = MaterialTheme.statusColors
    val onlineCount = remember(channels, statuses) { ChannelRuntimeRegistry.onlineCount(channels) }
    val issueCount = remember(channels, statuses) { ChannelRuntimeRegistry.issueCount(channels) }
    val lastInboundAt = remember(inbox) { inbox.maxOfOrNull { it.timestamp } ?: 0L }

    val ignoringBattery = remember(channels.size) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }

    val (dotColor, titleText) = when {
        channels.isEmpty() -> colors.neutral to stringResource(R.string.channel_hub_hero_empty)
        issueCount > 0 -> colors.error to stringResource(R.string.channel_hub_hero_issue, issueCount)
        onlineCount > 0 -> colors.success to stringResource(R.string.channel_hub_hero_online, onlineCount)
        else -> colors.warning to stringResource(R.string.channel_hub_hero_idle)
    }

    val subText = when {
        channels.isEmpty() -> stringResource(R.string.channel_hub_hero_sub_empty)
        lastInboundAt > 0L -> stringResource(
            R.string.channel_hub_hero_sub_active,
            formatChannelRelativeTime(lastInboundAt, resources),
        )
        else -> stringResource(R.string.channel_hub_hero_sub_ready, channels.size)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
        ),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(MuseSpacing.sm)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = subText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_hub_add_action),
                    leadingIcon = MuseIcons.plus,
                    onClick = onAddClick,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }

            if (capacityStatus.hasRejection) {
                val rejection = capacityStatus.lastRejection
                if (rejection != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.medium,
                        color = colors.errorContainer,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.channel_hub_capacity_alert,
                                capacityStatus.pendingCount,
                                formatChannelRelativeTime(rejection.atMillis, resources),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                        )
                    }
                }
            }

            if (channels.any { it.enabled } && !ignoringBattery) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onKeepAliveClick),
                    shape = MuseShapes.medium,
                    color = colors.warningContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(
                            imageVector = MuseIcons.battery,
                            contentDescription = null,
                            tint = colors.warning,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                        Text(
                            text = stringResource(R.string.channel_hub_keep_alive_banner),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.warning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = MuseIcons.chevronRight,
                            contentDescription = null,
                            tint = colors.warning,
                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyChannelStarterStage(onPickPlatform: (ChannelPlatform) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = MusePaddings.contentGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusePaddings.contentGap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.channel_empty_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.channel_empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        WizardPlatformList(selected = null, onPick = onPickPlatform)
    }
}

@Composable
private fun ChannelHubEmptyState(
    title: String,
    description: String? = null,
    action: Pair<String, () -> Unit>? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
        ),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.largeGap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Icon(
                imageVector = MuseIcons.inbox,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconLarge),
            )
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (action != null) {
                MuseCapsuleButton(text = action.first, onClick = action.second, fillWidth = false)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelHubCard(
    config: ChannelConfig,
    runtime: ChannelRuntimeStatus?,
    assistantLabel: String,
    chatCount: Int,
    blockedItems: List<ChannelInbox.Inbound>,
    capacityStatus: ChannelInbox.CapacityStatus,
    onToggle: (Boolean) -> Unit,
    onOpenChats: () -> Unit,
    onEdit: (Int) -> Unit,
    onSendTest: () -> Unit,
    onReconnect: () -> Unit,
    onDelete: (() -> Unit)?,
    onDisconnect: (() -> Unit)?,
    ownerAvailable: Boolean,
    onRetryBlocked: (String) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.statusColors
    val triggerLabel = when (config.groupTriggerMode) {
        ChannelConfig.GROUP_TRIGGER_MENTION -> stringResource(R.string.channel_group_trigger_mention)
        ChannelConfig.GROUP_TRIGGER_KEYWORD -> stringResource(R.string.channel_group_trigger_keyword)
        else -> stringResource(R.string.channel_group_trigger_all)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenChats),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
        ),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                PlatformBrandBadge(platform = config.platform)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = config.name.ifBlank { stringResource(channelPlatformNameRes(config.platform)) },
                            style = MaterialTheme.typography.titleSmallStrong,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        LiveStatusPill(enabled = config.enabled && ownerAvailable, status = runtime)
                    }
                    Text(
                        text = "$assistantLabel · $triggerLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (ownerAvailable) MuseSwitch(checked = config.enabled, onCheckedChange = onToggle)
            }

            if (runtime != null && config.enabled &&
                (runtime.state == ChannelConnectionState.AUTH_ERROR || runtime.state == ChannelConnectionState.ERROR)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = colors.errorContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = runtime.lastError.ifBlank { stringResource(R.string.channel_status_error) },
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.channel_card_fix_config),
                            onClick = { onEdit(2) },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                        )
                    }
                }
            }

            if (capacityStatus.hasRejection) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = colors.errorContainer,
                ) {
                    Text(
                        text = stringResource(
                            R.string.channel_card_capacity_alert,
                            capacityStatus.pendingCount,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                    )
                }
            }

            if (blockedItems.isNotEmpty()) {
                val latestBlocked = blockedItems.first()
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = colors.errorContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = stringResource(R.string.channel_card_blocked_alert, blockedItems.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (latestBlocked.canRetryReply() && latestBlocked.replyRouteId == config.replyRouteId) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.channel_card_retry_now),
                                onClick = { onRetryBlocked(latestBlocked.dispatchId) },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                size = MuseButtonSize.Compact,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                ChannelTagPill(
                    text = stringResource(R.string.channel_card_chats_count, chatCount),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ChannelTagPill(
                    text = stringResource(
                        if (config.autoReply) R.string.channel_badge_ai_auto else R.string.channel_badge_manual_paused,
                    ),
                    containerColor = if (config.autoReply) colors.infoContainer else colors.neutralContainer,
                    contentColor = if (config.autoReply) colors.info else colors.neutral,
                )
                Box(modifier = Modifier.weight(1f))
                MuseCapsuleButton(
                    text = stringResource(R.string.channel_card_open_chats),
                    onClick = onOpenChats,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
                Box {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        contentDescription = stringResource(R.string.channel_card_more_cd),
                        onClick = { menuExpanded = true },
                        compact = true,
                    )
                    MuseAnchoredMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        alignEnd = true,
                    ) {
                        MuseListItem(
                            onClick = {
                                menuExpanded = false
                                onEdit(0)
                            },
                            headlineContent = { Text(stringResource(R.string.channel_card_edit_config)) },
                        )
                        if (ownerAvailable) MuseListItem(
                            onClick = {
                                menuExpanded = false
                                onSendTest()
                            },
                            headlineContent = { Text(stringResource(R.string.channel_card_send_test)) },
                        )
                        if (ownerAvailable) MuseListItem(
                            onClick = {
                                menuExpanded = false
                                onReconnect()
                            },
                            headlineContent = { Text(stringResource(R.string.channel_card_reconnect)) },
                        )
                        if (onDisconnect != null) MuseListItem(
                            onClick = {
                                menuExpanded = false
                                onDisconnect()
                            },
                            headlineContent = { Text(stringResource(R.string.channel_disconnect_account)) },
                        )
                        if (onDelete != null) MuseListItem(
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                            headlineContent = {
                                Text(
                                    text = stringResource(R.string.channel_owner_unlink),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnifiedInboxFilterRow(
    filters: List<UnifiedInboxFilter>,
    current: UnifiedInboxFilter,
    onSelect: (UnifiedInboxFilter) -> Unit,
) {
    MusePropertyOptions(
        title = stringResource(R.string.channel_inbox_filter_title),
        options = filters.map { filter ->
            stringResource(
                when (filter) {
                    UnifiedInboxFilter.All -> R.string.channel_inbox_filter_all
                    UnifiedInboxFilter.Issues -> R.string.channel_inbox_filter_issues
                    is UnifiedInboxFilter.PlatformFilter -> channelPlatformNameRes(filter.platform)
                },
            )
        },
        selectedIndex = filters.indexOf(current),
        onSelect = { onSelect(filters[it]) },
    )
}

@Composable
private fun UnifiedInboxConversationRow(
    item: UnifiedConversationItem,
    onClick: () -> Unit,
    onRetryBlocked: (String) -> Unit,
    onDismissBlocked: (String) -> Unit,
) {
    val resources = LocalResources.current
    val colors = MaterialTheme.statusColors

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = item.canOpen, onClick = onClick),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider),
        ),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                ContactAvatarWithPlatform(
                    displayName = item.displayName,
                    platform = item.platform,
                    isGroup = item.isGroup,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatChannelRelativeTime(item.updatedAt, resources),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = item.preview.ifBlank { stringResource(R.string.channel_conversation_attachment_placeholder) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val (tagRes, tagBg, tagFg) = when {
                            item.blockedDispatchId != null -> Triple(R.string.channel_badge_blocked, colors.errorContainer, colors.error)
                            item.lastInboundState == ChannelInbox.DispatchState.PENDING ||
                                item.lastInboundState == ChannelInbox.DispatchState.PROCESSING ->
                                Triple(R.string.channel_badge_pending, colors.infoContainer, colors.info)
                            item.aiPaused -> Triple(R.string.channel_badge_manual_paused, colors.warningContainer, colors.warning)
                            else -> Triple(R.string.channel_badge_ai_auto, colors.successContainer, colors.success)
                        }
                        ChannelTagPill(
                            text = stringResource(tagRes),
                            containerColor = tagBg,
                            contentColor = tagFg,
                        )
                    }
                }
            }

            if (item.blockedDispatchId != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = colors.errorContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = if (item.requiresDeliveryReview) {
                                stringResource(R.string.channel_reply_delivery_unknown)
                            } else {
                                item.blockedError.ifBlank { stringResource(R.string.channel_badge_blocked) }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.canOpen && item.canRetry) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.channel_card_retry_now),
                                onClick = { onRetryBlocked(item.blockedDispatchId) },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                size = MuseButtonSize.Compact,
                            )
                        }
                        MuseCapsuleButton(
                            text = stringResource(R.string.channel_card_ignore),
                            onClick = { onDismissBlocked(item.blockedDispatchId) },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                        )
                    }
                }
            }
        }
    }
}

private fun buildUnifiedItems(
    channels: List<ChannelConfig>,
    conversations: Map<String, ChannelConversationStore.Conversation>,
    inbox: List<ChannelInbox.Inbound>,
    metas: Map<String, ChannelContactMetaStore.ContactMeta>,
    groupLabel: String,
): List<UnifiedConversationItem> {
    val channelMap = channels.associateBy { it.id }
    val currentRoutes = channels.associateBy { it.replyScope }
    val inboxByConversation = inbox
        .filter { it.sourceChannelId.isNotBlank() && it.from.isNotBlank() }
        .groupBy { ChannelConversationStore.key(channelReplyScope(it.sourceChannelId, it.replyRouteId), it.from) }
    val keys = conversations.keys + inboxByConversation.keys
    return keys.mapNotNull { key ->
        val replyScope = key.substringBefore("|")
        val from = key.substringAfter("|")
        val conv = conversations[key]
        val relatedInbox = inboxByConversation[key].orEmpty()
        val latestInbox = relatedInbox.maxByOrNull { it.timestamp }
        val blocked = relatedInbox.firstOrNull { it.dispatchState == ChannelInbox.DispatchState.BLOCKED }
        val active = currentRoutes[replyScope]
        val cfg = active ?: blocked?.let { channelMap[it.sourceChannelId] } ?: return@mapNotNull null
        val meta = metas[key]
        val updatedAt = maxOf(conv?.updatedAt ?: 0L, latestInbox?.timestamp ?: 0L)
        val preview = conv?.turns?.lastOrNull()?.text?.takeIf { it.isNotBlank() }
            ?: latestInbox?.summary.orEmpty()
        UnifiedConversationItem(
            key = key,
            channelId = cfg.id,
            from = from,
            platform = latestInbox?.platform?.let { value -> ChannelPlatform.entries.find { it.name == value } } ?: cfg.platform,
            displayName = ChannelContactMetaStore.resolvedName(replyScope, from, groupLabel),
            preview = preview,
            updatedAt = updatedAt,
            isGroup = meta?.isGroup == true || from.startsWith("group:") || latestInbox?.isGroup == true,
            aiPaused = meta?.aiPaused == true,
            blockedDispatchId = blocked?.dispatchId,
            blockedError = blocked?.dispatchErrorCode.orEmpty(),
            lastInboundState = latestInbox?.dispatchState,
            canOpen = active != null,
            requiresDeliveryReview = blocked?.requiresDeliveryReview == true,
            canRetry = blocked?.canRetryReply() == true,
        )
    }.sortedByDescending { it.updatedAt }
}

internal const val CHANNEL_RECOVERY_SCOPE = "channel_owner_recovery"

internal fun channelHubMessages(channels: List<ChannelConfig>, inbox: List<ChannelInbox.Inbound>): List<ChannelInbox.Inbound> {
    val channelsById = channels.associateBy { it.id }
    return inbox.filter { message ->
        val channel = channelsById[message.sourceChannelId]
        channel != null && channel.platform.name == message.platform &&
            (channel.replyRouteId == message.replyRouteId ||
                channel.historicalReplyRoutes.any { it.routeId == message.replyRouteId && it.botId == channel.assistantId })
    }
}

internal fun channelHubSelection(
    explicitId: String?,
    defaultId: String,
    activeIds: Set<String>,
    hasUnassignedChannels: Boolean,
): String? = when {
    explicitId == CHANNEL_RECOVERY_SCOPE && hasUnassignedChannels -> explicitId
    explicitId != null && explicitId in activeIds -> explicitId
    defaultId in activeIds -> defaultId
    "default" in activeIds -> "default"
    else -> activeIds.firstOrNull()
}

internal fun channelManagementScope(channels: List<ChannelConfig>, activeBotIds: Set<String>, selected: String?): List<ChannelConfig> =
    when {
        selected == CHANNEL_RECOVERY_SCOPE -> channels.filter { it.assistantId !in activeBotIds }
        selected != null && selected in activeBotIds -> channels.filter { it.assistantId == selected }
        else -> emptyList()
    }
