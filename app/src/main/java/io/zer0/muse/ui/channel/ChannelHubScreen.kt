package io.zer0.muse.ui.channel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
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
import io.zer0.muse.channel.ChannelValidationResult
import io.zer0.muse.channel.DingtalkReceiver
import io.zer0.muse.channel.FeishuReceiver
import io.zer0.muse.channel.QqReceiver
import io.zer0.muse.channel.TelegramReceiver
import io.zer0.muse.channel.WeClawReceiver
import io.zer0.muse.channel.canViewConversationRoute
import io.zer0.muse.channel.channelReplyScope
import io.zer0.muse.channel.conversationRouteOwner
import io.zer0.muse.channel.hasActiveBinding
import io.zer0.muse.channel.replyScope
import io.zer0.muse.channel.requiresDeliveryReview
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.channelChoice
import io.zer0.muse.schedule.BackgroundWakeDiagnostics
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.settings.KeepAliveGuideDialog
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.ui.theme.titleSmallStrong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal sealed interface UnifiedInboxFilter {
    val key: String

    data object All : UnifiedInboxFilter {
        override val key = "all"
    }
    data object Unread : UnifiedInboxFilter {
        override val key = "unread"
    }
    data object Issues : UnifiedInboxFilter {
        override val key = "issues"
    }
    data class PlatformFilter(val platform: ChannelPlatform) : UnifiedInboxFilter {
        override val key get() = platform.name
    }
}

private data class UnifiedConversationItem(
    val key: String,
    val channelId: String,
    val replyRouteId: String,
    val from: String,
    val platform: ChannelPlatform,
    val displayName: String,
    val preview: String,
    val updatedAt: Long,
    val isGroup: Boolean,
    val aiPaused: Boolean,
    val unread: Boolean,
    val historyOnly: Boolean,
    val automaticReply: Boolean,
    val blockedDispatchId: String?,
    val blockedError: String,
    val lastInboundState: ChannelInbox.DispatchState?,
    val requiresDeliveryReview: Boolean,
    val blocked: ChannelInbox.Inbound?,
)

// A committed table still needs its receiver even when the originating page has gone away.
internal suspend fun ChannelValidationResult.finishChannelCommit(
    platform: ChannelPlatform,
    restart: (ChannelPlatform) -> Unit,
): ChannelValidationResult {
    if (ok) restart(platform)
    currentCoroutineContext().ensureActive()
    return this
}

// Clicks and delivery both run on the page dispatcher. Choosing the same owner again supersedes queued errors.
internal class ChannelChoiceFeedback(private val page: CoroutineScope, private val visibleChoice: () -> String?) {
    private var latest = 0L

    fun forSelection(choice: String, show: () -> Unit): () -> Unit {
        val request = ++latest
        return {
            page.launch {
                if (request == latest && visibleChoice() == choice) show()
            }
        }
    }
}

@Composable
private fun ChannelHubSession(
    initialAssistantId: String?,
    initialAssistantCreatedAt: Long?,
    content: @Composable (SettingsRepository, SettingsRepository.ChannelHubPreferences?) -> Unit,
) {
    val settings: SettingsRepository = koinInject()
    val revision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val preferences by key(revision) { settings.channelHubView.collectAsStateWithLifecycle(initialValue = null) }
    val current = preferences?.takeUnless { ProcessWriteGate.restoring }
    key(initialAssistantId, initialAssistantCreatedAt, current?.scope, revision) { content(settings, current) }
}

@Composable
fun ChannelHubScreen(
    onBack: () -> Unit,
    onOpenConversations: (String) -> Unit,
    onOpenChat: (String, String) -> Unit,
    onOpenAssistants: () -> Unit = {},
    initialAssistantId: String? = null,
    onOpenWebAccess: (() -> Unit)? = null,
    onOpenConnectors: (() -> Unit)? = null,
    onOpenScopedChat: ((String, String, String) -> Unit)? = null,
    onOpenScopedConversations: ((String, String) -> Unit)? = null,
    initialAssistantCreatedAt: Long? = null,
) = ChannelHubSession(initialAssistantId, initialAssistantCreatedAt) { settings, preferences ->
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val generation = remember { ProcessWriteGate.generation }
    val manager: ChannelManager = koinInject()
    val assistantRepository: AssistantRepository = koinInject()
    val weClawReceiver: WeClawReceiver = koinInject()
    val telegramReceiver: TelegramReceiver = koinInject()
    val dingtalkReceiver: DingtalkReceiver = koinInject()
    val qqReceiver: QqReceiver = koinInject()
    val feishuReceiver: FeishuReceiver = koinInject()

    val restartReceiverFor: (ChannelPlatform) -> Unit = { platform ->
        when (platform) {
            ChannelPlatform.WECLAW -> weClawReceiver.restart()
            ChannelPlatform.TELEGRAM -> telegramReceiver.ensureStarted()
            ChannelPlatform.DINGTALK -> dingtalkReceiver.restart()
            ChannelPlatform.QQ -> qqReceiver.restart()
            ChannelPlatform.FEISHU -> feishuReceiver.restart()
        }
    }

    val retryReceiverFor: (ChannelConfig) -> Unit = { config ->
        if (config.platform == ChannelPlatform.TELEGRAM) {
            telegramReceiver.retry(config)
        } else {
            restartReceiverFor(config.platform)
        }
    }

    val channels by manager.channels.collectAsStateWithLifecycle()
    val inbox by ChannelInbox.messages.collectAsStateWithLifecycle(initialValue = emptyList())
    val capacityRejection by ChannelInbox.capacityRejection.collectAsStateWithLifecycle()
    val conversations by ChannelConversationStore.conversations.collectAsStateWithLifecycle()
    val metas by ChannelContactMetaStore.metas.collectAsStateWithLifecycle()
    val statuses by ChannelRuntimeRegistry.statuses.collectAsStateWithLifecycle()
    val loadedAssistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    var channelsLoaded by remember { mutableStateOf(false) }
    var channelReadFailed by remember { mutableStateOf(false) }
    var refreshRequest by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshRequest) {
        if (preferences == null) return@LaunchedEffect
        channelsLoaded = false
        manager.refresh()
        channelReadFailed = manager.configReadFailed
        ChannelInbox.attach(context)
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
        channelsLoaded = true
    }

    val pageScope = rememberCoroutineScope()
    val pageLifecycle = LocalLifecycleOwner.current.lifecycle
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var pageChoice by rememberSaveable { mutableStateOf<String?>(null) }
    var showAssistantPicker by rememberSaveable { mutableStateOf(false) }
    val assistants = loadedAssistants.orEmpty()
    val activeAssistants = remember(assistants) {
        assistants.filter { it.enabled && it.id.isNotBlank() && it.id != CHANNEL_RECOVERY_SCOPE }
    }
    val activeOwners = remember(activeAssistants) { activeAssistants.associate { it.id to it.openingOwner } }
    val activeBotIds = activeOwners.keys
    val unnamed = stringResource(R.string.settings_agent_unnamed_assistant)
    val assistantNames = remember(assistants, unnamed, localizedResources.configuration.locales) {
        val names = assistants.associate { it.id to it.name.trim().ifEmpty { unnamed } }
        val duplicates = names.keys.groupBy { names.getValue(it) }.values.filter { it.size > 1 }
        names.toMutableMap().apply {
            duplicates.forEach { ids ->
                ids.sorted().forEachIndexed { index, id ->
                    this[id] = localizedResources.getString(R.string.ux89_world_same_name, names.getValue(id), index + 1)
                }
            }
        }
    }
    val pendingBots = channels.any { it.assistantId !in activeBotIds }
    val ready = channelsLoaded && loadedAssistants != null && preferences != null
    fun resolveChoice(choice: String?) = activeOwners.values.firstOrNull { it.channelChoice == choice }?.id
    val selectedScope = if (ready && !channelReadFailed) {
        channelHubSelection(
            explicitId = if (pageChoice == CHANNEL_RECOVERY_SCOPE) CHANNEL_RECOVERY_SCOPE else resolveChoice(pageChoice),
            defaultId = preferences.defaultId,
            activeIds = activeBotIds,
            hasUnassignedChannels = pendingBots,
            initialAssistantId = initialAssistantId,
            initialOwnerMatches = activeOwners[initialAssistantId]?.createdAt == initialAssistantCreatedAt,
            lastAssistantId = resolveChoice(preferences.lastChoice),
        )
    } else {
        null
    }
    val selectedOwner = selectedScope?.takeIf { it in activeBotIds }
    val viewKey = activeOwners[selectedOwner]?.channelChoice ?: selectedScope
    // A failure can arrive before recomposition after a click. Resolve the current click against the latest active owners.
    val visibleChoice by rememberUpdatedState {
        pageChoice?.takeIf { ready && !channelReadFailed && resolveChoice(it) != null }
    }
    val feedback = remember { ChannelChoiceFeedback(pageScope) { visibleChoice() } }
    val scope = key(viewKey) { rememberCoroutineScope() }
    val channelsListState = key(viewKey) { rememberLazyListState() }
    val messagesListState = key(viewKey) { rememberLazyListState() }
    var showWizard by remember(viewKey) { mutableStateOf(false) }
    var editingTarget by remember(viewKey) { mutableStateOf<Pair<ChannelConfig, Int>?>(null) }
    val checkingChannels = remember(viewKey) { mutableStateMapOf<String, Unit>() }
    val changing = remember(viewKey) { mutableStateMapOf<String, Unit>() }
    val changeErrors = remember(viewKey) { mutableStateMapOf<String, String>() }
    val changeFailed = stringResource(R.string.settings_fix_save_failed)
    fun changeBinding(config: ChannelConfig, update: suspend () -> ChannelValidationResult) {
        if (config.id in checkingChannels || config !in manager.channels.value || changing.put(config.id, Unit) != null) return
        changeErrors.remove(config.id)
        scope.launch {
            try {
                val result = update().finishChannelCommit(config.platform, restartReceiverFor)
                if (!result.ok) changeErrors[config.id] = result.errorDetail.ifBlank { changeFailed }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("ChannelHub", "Channel update failed: " + failure.javaClass.simpleName)
                changeErrors[config.id] = changeFailed
            } finally {
                changing.remove(config.id)
            }
        }
    }
    var savingBinding by remember(viewKey) { mutableStateOf(false) }
    var deleteTarget by remember(viewKey) { mutableStateOf<ChannelConfig?>(null) }
    var disconnectTarget by remember(viewKey) { mutableStateOf<ChannelConfig?>(null) }
    var showKeepAliveDialog by remember(viewKey) { mutableStateOf(false) }
    var inboxFilterKey by rememberSaveable { mutableStateOf(UnifiedInboxFilter.All.key) }
    var inboxFilterOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val scopedChannels = remember(channels, activeBotIds, selectedScope) {
        channelManagementScope(channels, activeBotIds, selectedScope)
    }
    val managedIds = remember(scopedChannels) { scopedChannels.mapTo(HashSet()) { it.id } }
    val managedInbox = remember(inbox, scopedChannels) {
        channelHubMessages(scopedChannels, inbox)
    }
    val inboundByChannel = remember(scopedChannels, managedInbox) {
        val messages = managedInbox.groupBy { it.sourceChannelId }
        scopedChannels.associate { it.id to it.ux89LatestInboundAt(messages[it.id].orEmpty()) }
    }
    val currentRuntimes = remember(scopedChannels, statuses) {
        scopedChannels.associate { it.id to it.ux89CurrentRuntime(statuses[it.id]) }
    }
    fun openChannelConversations(channelId: String, assistantId: String) {
        val current = manager.channels.value.firstOrNull { it.id == channelId }
        if (current?.assistantId == assistantId) {
            onOpenScopedConversations?.invoke(channelId, assistantId) ?: onOpenConversations(channelId)
        } else {
            MuseToast.show(localizedResources.getString(R.string.channel_reply_route_changed))
        }
    }
    val orderedChannels = remember(scopedChannels, currentRuntimes) {
        scopedChannels.sortedByDescending { config ->
            val state = currentRuntimes[config.id]?.state
            config.accountDisconnected || state == ChannelConnectionState.AUTH_ERROR || state == ChannelConnectionState.ERROR
        }
    }
    val startWizard: () -> Unit = {
        if (selectedOwner != null && !channelReadFailed) showWizard = true
    }
    val capacityStatus = remember(managedInbox, capacityRejection, managedIds) {
        ChannelInbox.CapacityStatus(
            pendingCount = managedInbox.count {
                it.dispatchState == ChannelInbox.DispatchState.PENDING || it.dispatchState == ChannelInbox.DispatchState.PROCESSING
            },
            lastRejection = capacityRejection?.takeIf { it.channelId in managedIds },
        )
    }
    val groupLabel = stringResource(R.string.channel_contact_group_label)

    val unifiedItems = remember(selectedOwner, channels, scopedChannels, conversations, managedInbox, metas, groupLabel, onOpenScopedChat) {
        if (selectedOwner == null) {
            emptyList()
        } else {
            val archives = if (onOpenScopedChat != null) {
                channels.flatMap { config ->
                    config.historicalReplyRoutes.filter { it.botId == selectedOwner }.map { archive ->
                        channelReplyScope(config.id, archive.routeId) to (config to archive.routeId)
                    }
                }.toMap()
            } else {
                emptyMap()
            }
            buildUnifiedItems(scopedChannels, conversations, managedInbox, metas, groupLabel, archives)
        }
    }
    val unreadCount = unifiedItems.count { it.unread }
    val inboxFilters = remember(scopedChannels, unifiedItems) {
        listOf(UnifiedInboxFilter.All, UnifiedInboxFilter.Unread, UnifiedInboxFilter.Issues) +
            (scopedChannels.map { it.platform } + unifiedItems.map { it.platform }).distinct()
                .map { UnifiedInboxFilter.PlatformFilter(it) }
    }
    val inboxFilter = inboxFilters.firstOrNull {
        inboxFilterOwner == viewKey && it.key == inboxFilterKey
    } ?: UnifiedInboxFilter.All

    val filteredItems = remember(unifiedItems, inboxFilter) {
        when (inboxFilter) {
            UnifiedInboxFilter.All -> unifiedItems
            UnifiedInboxFilter.Unread -> unifiedItems.filter { it.unread }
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
                    if (selectedOwner != null && !channelReadFailed && scopedChannels.isNotEmpty()) {
                        MuseTactileButton(
                            icon = MuseIcons.plus,
                            contentDescription = stringResource(R.string.channel_hub_add_action),
                            onClick = startWizard,
                        )
                    }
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
                if (ready && !channelReadFailed && (activeAssistants.isNotEmpty() || pendingBots)) {
                    CardGroup {
                        navigationItem(
                            title = when (selectedScope) {
                                CHANNEL_RECOVERY_SCOPE -> stringResource(R.string.channel_owner_pending)
                                null -> stringResource(R.string.channel_choose_bot)
                                else -> assistantNames[selectedScope].orEmpty()
                            },
                            subtitle = if (selectedOwner != null) {
                                stringResource(R.string.ui106_channels_receiving_assistant)
                            } else {
                                null
                            },
                            titleMaxLines = 2,
                            modifier = Modifier.testTag("channel_bot_selector"),
                            onClick = { showAssistantPicker = true },
                        )
                    }
                }
                if (selectedOwner != null && !channelReadFailed) {
                    val messagesLabel = stringResource(R.string.channel_hub_tab_messages)
                    MuseTwoPageTabs(
                        first = stringResource(R.string.channel_hub_tab_channels),
                        second = if (unreadCount > 0) "$messagesLabel ($unreadCount)" else messagesLabel,
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                    )
                }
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
                if (!channelsLoaded || (!channelReadFailed && !ready)) {
                    item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(MusePaddings.sectionGap), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(modifier = Modifier.size(MuseIconSizes.iconMedium))
                        }
                    }
                    return@LazyColumn
                }
                if (channelReadFailed) {
                    item(key = "read_error") {
                        ChannelHubEmptyState(
                            title = stringResource(R.string.channel_settings_read_failed),
                            action = stringResource(R.string.common_retry) to { refreshRequest++ },
                        )
                    }
                    return@LazyColumn
                }
                if (selectedScope == null || (selectedTab == 1 && selectedOwner == null)) {
                    item(key = "no_assistant") {
                        ChannelHubEmptyState(
                            title = stringResource(
                                if (activeAssistants.isEmpty()) {
                                    R.string.channel_hub_no_assistant
                                } else {
                                    R.string.settings141_scope_reselect
                                },
                            ),
                            action = if (activeAssistants.isEmpty()) {
                                stringResource(R.string.channel_hub_manage_assistants) to onOpenAssistants
                            } else {
                                stringResource(R.string.channel_choose_bot) to { showAssistantPicker = true }
                            },
                        )
                    }
                    channelRelatedSettings(onOpenWebAccess, onOpenConnectors)
                    return@LazyColumn
                }
                if (selectedTab == 0) {
                    if (selectedOwner != null && scopedChannels.isNotEmpty()) {
                        item(key = "hero_card") {
                            ChannelHeroStatusCard(
                                channels = scopedChannels,
                                statuses = currentRuntimes,
                                latestInboundAt = inboundByChannel.values.filterNotNull().maxOrNull(),
                                capacityStatus = capacityStatus,
                                onKeepAliveClick = { showKeepAliveDialog = true },
                            )
                        }
                    }

                    if (scopedChannels.isEmpty() && selectedOwner != null) {
                        item(key = "empty_stage") {
                            ChannelHubEmptyState(
                                title = stringResource(R.string.channel_empty_title),
                                action = stringResource(R.string.channel_hub_add_action) to startWizard,
                            )
                        }
                    } else {
                        item(key = "bindings_heading") {
                            Ui106ChannelsHeading(stringResource(R.string.ui106_channels_bindings))
                        }
                        items(orderedChannels, key = { it.id }) { cfg ->
                            val channelChatCount = remember(conversations, cfg.replyScope) {
                                conversations.keys.count { it.startsWith("${cfg.replyScope}|") }
                            }
                            val blockedForChannel = remember(inbox, cfg.id, cfg.replyRouteId) {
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
                                    R.string.channel_owner_stopped,
                                    assistantNames[cfg.assistantId].orEmpty(),
                                )
                                else -> stringResource(R.string.channel_owner_pending)
                            }

                            ChannelHubCard(
                                config = cfg,
                                runtime = currentRuntimes[cfg.id],
                                checking = cfg.id in checkingChannels,
                                changing = cfg.id in changing,
                                changeError = changeErrors[cfg.id],
                                latestInboundAt = inboundByChannel[cfg.id],
                                assistantLabel = boundAssistant,
                                chatCount = channelChatCount,
                                blockedItems = blockedForChannel,
                                capacityStatus = channelCapacity,
                                ownerAvailable = cfg.assistantId in activeBotIds && !cfg.accountDisconnected,
                                onToggle = { enabled -> changeBinding(cfg) { manager.setEnabled(cfg, enabled) } },
                                onOpenChats = { openChannelConversations(cfg.id, cfg.assistantId) },
                                onEdit = { tab ->
                                    if (cfg.id !in changing && cfg.id !in checkingChannels && cfg in manager.channels.value) {
                                        changeErrors.remove(cfg.id)
                                        editingTarget = cfg to tab
                                    }
                                },
                                onCheck = {
                                    if (cfg.id !in changing && cfg.id !in checkingChannels && cfg in manager.channels.value) {
                                        changeErrors.remove(cfg.id)
                                        if (cfg.platform == ChannelPlatform.WECLAW) {
                                            val message = if (!cfg.enabled) {
                                                R.string.channel_status_stopped
                                            } else {
                                                weClawConnectionMessage(
                                                    cfg.ux89CurrentRuntime(ChannelRuntimeRegistry.statuses.value[cfg.id])?.state,
                                                )
                                            }
                                            MuseToast.show(localizedResources.getString(message))
                                        } else {
                                            checkingChannels[cfg.id] = Unit
                                            scope.launch {
                                                try {
                                                    val result = manager.validateStructured(cfg).ux89AccountCheck()
                                                    currentCoroutineContext().ensureActive()
                                                    if (cfg in manager.channels.value) {
                                                        MuseToast.show(localizedResources.getString(result.messageRes))
                                                    }
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (failure: Exception) {
                                                    Logger.w("ChannelHub", "Check failed: " + failure.javaClass.simpleName)
                                                    if (cfg in manager.channels.value) {
                                                        changeErrors[cfg.id] = localizedResources.getString(R.string.settings_fix_load_failed)
                                                    }
                                                } finally {
                                                    checkingChannels.remove(cfg.id)
                                                }
                                            }
                                        }
                                    }
                                },
                                onReconnect = {
                                    if (cfg.enabled && cfg.id !in changing && cfg.id !in checkingChannels && cfg in manager.channels.value) {
                                        changeErrors.remove(cfg.id)
                                        retryReceiverFor(cfg)
                                        MuseToast.show(
                                            localizedResources.getString(
                                                R.string.channel_card_reconnecting_toast,
                                                cfg.name.ifBlank { cfg.id },
                                            ),
                                        )
                                    }
                                },
                                onDelete = if (cfg.assistantId.isNotBlank()) {
                                    { deleteTarget = cfg }
                                } else {
                                    null
                                },
                                onDisconnect = if (!cfg.accountDisconnected && cfg.credentials.isComplete()) {
                                    { disconnectTarget = cfg }
                                } else {
                                    null
                                },
                                onRetryBlocked = { dispatchId ->
                                    updateBlockedMessage(localizedResources, dispatchId, retry = true)
                                },
                            )
                        }
                    }
                    channelRelatedSettings(onOpenWebAccess, onOpenConnectors)
                } else {
                    if (scopedChannels.isEmpty() && unifiedItems.isEmpty()) {
                        item(key = "no_channels") {
                            ChannelHubEmptyState(
                                title = stringResource(R.string.channel_empty_title),
                                action = stringResource(R.string.channel_hub_add_action) to startWizard,
                            )
                        }
                        return@LazyColumn
                    }
                    item(key = "inbox_filters") {
                        UnifiedInboxFilterRow(
                            filters = inboxFilters,
                            current = inboxFilter,
                            onSelect = {
                                inboxFilterOwner = viewKey
                                inboxFilterKey = it.key
                            },
                        )
                    }
                    if (filteredItems.isEmpty()) {
                        item(key = "inbox_empty") {
                            val title = when (inboxFilter) {
                                UnifiedInboxFilter.All -> R.string.channel_inbox_unified_empty
                                UnifiedInboxFilter.Unread -> R.string.ui107_channels_no_unread
                                UnifiedInboxFilter.Issues -> R.string.channel_inbox_no_issues
                                is UnifiedInboxFilter.PlatformFilter -> R.string.channel_inbox_no_platform_messages
                            }
                            ChannelHubEmptyState(
                                title = stringResource(title),
                                description = if (inboxFilter == UnifiedInboxFilter.All) {
                                    stringResource(R.string.channel_inbox_unified_empty_desc)
                                } else {
                                    null
                                },
                            )
                        }
                    } else {
                        items(filteredItems, key = { it.key }) { item ->
                            UnifiedInboxConversationRow(
                                item = item,
                                onClick = {
                                    val current = manager.channels.value.firstOrNull { it.id == item.channelId }
                                    if (current != null && current.conversationRouteOwner(item.replyRouteId) == selectedOwner) {
                                        onOpenScopedChat?.invoke(item.channelId, item.from, item.replyRouteId)
                                            ?: onOpenChat(item.channelId, item.from)
                                    } else {
                                        MuseToast.show(localizedResources.getString(R.string.channel_reply_route_changed))
                                    }
                                },
                                onRetryBlocked = { dispatchId ->
                                    updateBlockedMessage(localizedResources, dispatchId, retry = true)
                                },
                                onDismissBlocked = { dispatchId ->
                                    updateBlockedMessage(localizedResources, dispatchId, retry = false)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAssistantPicker && ready && !channelReadFailed && (activeBotIds.isNotEmpty() || pendingBots)) {
        MuseSelectionSheet(
            title = stringResource(R.string.channel_choose_bot),
            onDismissRequest = { showAssistantPicker = false },
        ) {
            val dismiss = LocalMuseSheetDismiss.current ?: { showAssistantPicker = false }
            val choices = buildList {
                addAll(activeBotIds.map { it to assistantNames.getValue(it) })
                if (pendingBots) add(CHANNEL_RECOVERY_SCOPE to stringResource(R.string.channel_owner_pending))
            }
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                choices.forEach { (id, label) ->
                    MuseChoiceRow(title = label, selected = id == selectedScope) {
                        if (id == CHANNEL_RECOVERY_SCOPE) {
                            pageChoice = CHANNEL_RECOVERY_SCOPE
                            selectedTab = 0
                        } else {
                            val owner = activeOwners.getValue(id)
                            pageChoice = owner.channelChoice
                            val failure = feedback.forSelection(owner.channelChoice) {
                                if (pageLifecycle.currentState == Lifecycle.State.RESUMED && ProcessWriteGate.generation == generation) {
                                    MuseToast.show(localizedResources.getString(R.string.settings_preference_save_failed))
                                }
                            }
                            settings.rememberChannelAssistant(preferences.scope, owner, assistantRepository, generation, failure)
                        }
                        dismiss()
                    }
                }
            }
        }
    }

    if (showWizard && selectedOwner != null) {
        ChannelSetupWizardSheet(
            initialPlatform = null,
            assistantId = selectedOwner,
            assistantName = assistantNames.getValue(selectedOwner),
            onDismiss = { showWizard = false },
            onCompleted = { showWizard = false },
            onRestartReceiver = restartReceiverFor,
            onOpenConversations = { openChannelConversations(it, selectedOwner) },
        )
    }

    editingTarget?.takeIf { it.first in scopedChannels }?.let { (cfg, tab) ->
        ChannelConfigSheet(
            initial = cfg,
            initialTab = tab,
            onDismiss = { if (!savingBinding) editingTarget = null },
            saving = savingBinding,
            onSave = save@{ updated ->
                if (savingBinding) return@save
                savingBinding = true
                scope.launch {
                    try {
                        val result = manager.saveEditedBinding(updated)
                            .finishChannelCommit(updated.platform, restartReceiverFor)
                        if (result.ok) {
                            editingTarget = null
                        } else {
                            MuseToast.show(result.errorDetail)
                        }
                    } finally {
                        savingBinding = false
                    }
                }
            },
            onReconnectNow = { retryReceiverFor(cfg) },
        )
    }

    deleteTarget?.takeIf { it in scopedChannels }?.let { cfg ->
        MuseDialog(
            onDismissRequest = { deleteTarget = null },
            title = stringResource(R.string.channel_owner_unlink),
            content = {
                Text(
                    stringResource(
                        R.string.settings141_scope_channel_effect,
                        cfg.name.ifBlank { stringResource(channelPlatformNameRes(cfg.platform)) },
                        stringResource(R.string.channel_owner_unlink_description),
                    ),
                )
            },
            confirmText = stringResource(R.string.channel_owner_unlink),
            onConfirm = {
                changeBinding(cfg) { manager.unlinkOwner(cfg) }
                deleteTarget = null
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { deleteTarget = null },
            destructive = true,
        )
    }

    disconnectTarget?.takeIf { it in scopedChannels }?.let { cfg ->
        MuseDialog(
            onDismissRequest = { disconnectTarget = null },
            title = stringResource(R.string.channel_disconnect_account),
            content = {
                Text(
                    stringResource(
                        R.string.settings141_scope_channel_effect,
                        cfg.name.ifBlank { stringResource(channelPlatformNameRes(cfg.platform)) },
                        stringResource(R.string.channel_disconnect_description),
                    ),
                )
            },
            confirmText = stringResource(R.string.channel_disconnect_account),
            onConfirm = {
                disconnectTarget = null
                changeBinding(cfg) { manager.disconnectAccount(cfg) }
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

private fun LazyListScope.channelRelatedSettings(onOpenWebAccess: (() -> Unit)?, onOpenConnectors: (() -> Unit)?) {
    if (onOpenWebAccess == null && onOpenConnectors == null) return
    item(key = "related_settings") {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
            Ui106ChannelsHeading(stringResource(R.string.ui107_channels_related_settings))
            CardGroup {
                if (onOpenWebAccess != null) {
                    navigationItem(
                        title = stringResource(R.string.settings_nav_device_service),
                        icon = MuseIcons.globe,
                        onClick = onOpenWebAccess,
                    )
                }
                if (onOpenConnectors != null) {
                    navigationItem(
                        title = stringResource(R.string.settings_nav_connector),
                        icon = MuseIcons.link,
                        onClick = onOpenConnectors,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelHeroStatusCard(
    channels: List<ChannelConfig>,
    statuses: Map<String, ChannelRuntimeStatus?>,
    latestInboundAt: Long?,
    capacityStatus: ChannelInbox.CapacityStatus,
    onKeepAliveClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val colors = MaterialTheme.statusColors
    val activeBindings = remember(channels) { channels.filter { it.hasActiveBinding } }
    val receiverStates = activeBindings.map { statuses[it.id]?.state }
    val onlineCount = receiverStates.count { it == ChannelConnectionState.CONNECTED }
    val issueCount = receiverStates.count { it == ChannelConnectionState.AUTH_ERROR || it == ChannelConnectionState.ERROR }

    var ignoringBattery by remember { mutableStateOf<Boolean?>(null) }
    LifecycleResumeEffect(context, channels.size) {
        ignoringBattery = BackgroundWakeDiagnostics.isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }

    val (dotColor, titleText) = when {
        channels.isEmpty() -> colors.neutral to stringResource(R.string.channel_hub_hero_empty)
        issueCount > 0 -> colors.error to stringResource(R.string.channel_hub_hero_issue, issueCount)
        onlineCount > 0 -> colors.success to stringResource(R.string.ux89_channel_listening_count, onlineCount)
        activeBindings.isEmpty() -> colors.neutral to stringResource(R.string.channel_hub_hero_idle)
        ChannelConnectionState.RECONNECTING in receiverStates ->
            colors.warning to stringResource(R.string.channel_status_reconnecting)
        ChannelConnectionState.CONNECTING in receiverStates ->
            colors.info to stringResource(R.string.channel_status_connecting)
        receiverStates.all { it == ChannelConnectionState.STOPPED } ->
            colors.neutral to stringResource(R.string.ux89_channel_listener_stopped)
        else -> colors.neutral to stringResource(R.string.ux89_channel_listener_unconfirmed)
    }

    val subText = when {
        channels.isEmpty() -> stringResource(R.string.channel_hub_hero_sub_empty)
        latestInboundAt != null -> stringResource(
            R.string.channel_hub_hero_sub_active,
            formatChannelRelativeTime(latestInboundAt, resources),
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

            if (channels.any { it.enabled } && ignoringBattery != true) {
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
                            text = stringResource(
                                if (ignoringBattery == null) {
                                    R.string.perf_battery_unknown
                                } else {
                                    R.string.channel_hub_keep_alive_banner
                                },
                            ),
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
private fun ChannelHubEmptyState(title: String, description: String? = null, action: Pair<String, () -> Unit>? = null) {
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
    checking: Boolean,
    changing: Boolean,
    changeError: String?,
    latestInboundAt: Long?,
    assistantLabel: String,
    chatCount: Int,
    blockedItems: List<ChannelInbox.Inbound>,
    capacityStatus: ChannelInbox.CapacityStatus,
    onToggle: (Boolean) -> Unit,
    onOpenChats: () -> Unit,
    onEdit: (Int) -> Unit,
    onCheck: () -> Unit,
    onReconnect: () -> Unit,
    onDelete: (() -> Unit)?,
    onDisconnect: (() -> Unit)?,
    ownerAvailable: Boolean,
    onRetryBlocked: (String) -> Unit,
) {
    val busy = checking || changing
    var menuExpanded by remember(config.id, busy) { mutableStateOf(false) }
    val colors = MaterialTheme.statusColors
    val replyLabel = when (config.ux89ReplyScope()) {
        Ux89ChannelReplyScope.OFF -> stringResource(R.string.channel_auto_reply_off)
        Ux89ChannelReplyScope.PRIVATE -> stringResource(R.string.ux89_channel_reply_private)
        Ux89ChannelReplyScope.MENTIONS -> stringResource(R.string.channel_group_trigger_mention)
        Ux89ChannelReplyScope.ALL_GROUP -> stringResource(R.string.channel_group_trigger_all)
        Ux89ChannelReplyScope.GROUP_KEYWORDS -> stringResource(R.string.channel_group_trigger_keyword)
        Ux89ChannelReplyScope.NOBODY -> stringResource(R.string.ux89_channel_reply_nobody)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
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
                    Text(
                        text = config.name.ifBlank { stringResource(channelPlatformNameRes(config.platform)) },
                        style = MaterialTheme.typography.titleSmallStrong,
                    )
                    Ux89ChannelListenerStatus(
                        enabled = config.enabled && ownerAvailable,
                        disconnected = config.accountDisconnected,
                        status = runtime,
                    )
                    if (changing || changeError != null || checking) {
                        Text(
                            text = when {
                                changing -> stringResource(R.string.groupchat_saving)
                                checking -> stringResource(R.string.agent_reconnect_checking)
                                else -> changeError.orEmpty()
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Text(
                        text = "$assistantLabel · $replyLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Ux89ChannelInboundStatus(latestInboundAt)
                }
                if (ownerAvailable) {
                    MuseSwitch(
                        contentDescription = config.name.ifBlank {
                            stringResource(channelPlatformNameRes(config.platform))
                        },
                        checked = config.enabled,
                        onCheckedChange = if (busy) null else onToggle,
                    )
                }
            }

            if (runtime != null && config.enabled && ownerAvailable &&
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
                        Box(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    if (runtime.state == ChannelConnectionState.AUTH_ERROR) {
                                        R.string.ux89_channel_listener_access_help
                                    } else {
                                        R.string.ux89_channel_listener_error_help
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.error,
                            )
                        }
                        MuseCapsuleButton(
                            text = stringResource(R.string.channel_card_fix_config),
                            enabled = !busy,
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
                        if (latestBlocked.retryAvailable() && latestBlocked.replyRouteId == config.replyRouteId) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.channel_card_retry_now),
                                enabled = !busy,
                                onClick = { onRetryBlocked(latestBlocked.dispatchId) },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                                size = MuseButtonSize.Compact,
                            )
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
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
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    if (!ownerAvailable) {
                        Ui106ChannelsAction(
                            text = stringResource(
                                if (config.accountDisconnected) R.string.channel_card_fix_config
                                else R.string.channel_owner_transfer,
                            ),
                            enabled = !busy,
                            onClick = { onEdit(if (config.accountDisconnected) 2 else 0) },
                        )
                    }
                    Ui106ChannelsAction(
                        text = stringResource(R.string.channel_card_open_chats),
                        onClick = onOpenChats,
                    )
                }
                Box {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        contentDescription = stringResource(R.string.channel_card_more_cd),
                        enabled = !busy,
                        onClick = { menuExpanded = true },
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
                        if (ownerAvailable) {
                            MuseListItem(
                                onClick = if (checking) null else {
                                    {
                                        menuExpanded = false
                                        onCheck()
                                    }
                                },
                                headlineContent = {
                                    Text(
                                        stringResource(
                                            if (config.platform == ChannelPlatform.WECLAW) {
                                                R.string.ux89_channel_check_listener
                                            } else {
                                                R.string.ux89_channel_check_account
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                        if (ownerAvailable) {
                            MuseListItem(
                                onClick = if (config.enabled) {
                                    {
                                        menuExpanded = false
                                        onReconnect()
                                    }
                                } else {
                                    null
                                },
                                supportingContent = if (!config.enabled) { // essential: Tell users why reconnect is disabled and how to enable it.
                                    { Text(stringResource(R.string.channel_enable_first)) }
                                } else {
                                    null
                                },
                                headlineContent = { Text(stringResource(R.string.channel_card_reconnect)) },
                            )
                        }
                        if (onDisconnect != null) {
                            MuseListItem(
                                onClick = {
                                    menuExpanded = false
                                    onDisconnect()
                                },
                                headlineContent = { Text(stringResource(R.string.channel_disconnect_account)) },
                            )
                        }
                        if (onDelete != null) {
                            MuseListItem(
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
                    UnifiedInboxFilter.Unread -> R.string.ui107_channels_unread
                    UnifiedInboxFilter.Issues -> R.string.channel_inbox_filter_issues
                    is UnifiedInboxFilter.PlatformFilter -> channelPlatformNameRes(filter.platform)
                },
            )
        },
        selectedIndex = filters.indexOf(current),
        onSelect = { onSelect(filters[it]) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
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
            .clickable(onClick = onClick),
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
                            maxLines = 2,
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
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(
                            text = item.preview.ifBlank { stringResource(R.string.channel_conversation_attachment_placeholder) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.unread) ChannelUnreadLabel()
                        val (tagRes, tagBg, tagFg) = when {
                            item.historyOnly -> Triple(
                                R.string.channel_history_read_only,
                                MaterialTheme.colorScheme.surfaceContainer,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            item.blockedDispatchId != null -> Triple(R.string.channel_badge_blocked, colors.errorContainer, colors.error)
                            item.lastInboundState == ChannelInbox.DispatchState.PENDING ||
                                item.lastInboundState == ChannelInbox.DispatchState.PROCESSING ->
                                Triple(R.string.channel_badge_pending, colors.infoContainer, colors.info)
                            item.aiPaused -> Triple(R.string.channel_badge_manual_paused, colors.warningContainer, colors.warning)
                            item.automaticReply -> Triple(R.string.channel_badge_ai_auto, colors.successContainer, colors.success)
                            else -> Triple(R.string.channel_auto_reply_off, colors.neutralContainer, colors.neutral)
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
                    Column(
                        modifier = Modifier.padding(MusePaddings.chipInnerLoose),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = if (item.requiresDeliveryReview) {
                                stringResource(R.string.channel_reply_delivery_unknown)
                            } else {
                                channelFailureText(resources, item.blockedError)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.error,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            if (item.blocked?.retryAvailable() == true) {
                                Ui106ChannelsAction(
                                    text = stringResource(R.string.channel_card_retry_now),
                                    onClick = { onRetryBlocked(item.blockedDispatchId) },
                                )
                            }
                            Ui106ChannelsAction(
                                text = stringResource(R.string.channel_card_ignore),
                                onClick = { onDismissBlocked(item.blockedDispatchId) },
                            )
                        }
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
    archives: Map<String, Pair<ChannelConfig, String>>,
): List<UnifiedConversationItem> {
    val currentRoutes = channels.associateBy { it.replyScope }
    val inboxByConversation = inbox
        .filter { it.sourceChannelId.isNotBlank() && it.from.isNotBlank() }
        .groupBy { ChannelConversationStore.key(channelReplyScope(it.sourceChannelId, it.replyRouteId), it.from) }
    val keys = conversations.keys + inboxByConversation.keys
    return keys.mapNotNull { key ->
        val replyScope = key.substringBefore("|")
        val from = key.substringAfter("|")
        val conv = conversations[key]
        val active = currentRoutes[replyScope]
        val archive = archives[replyScope]
        val cfg = active ?: archive?.first ?: return@mapNotNull null
        if (active == null && conv == null) return@mapNotNull null
        val relatedInbox = if (active != null) inboxByConversation[key].orEmpty() else emptyList()
        val latestInbox = relatedInbox.maxByOrNull { it.timestamp }
        val blocked = relatedInbox.firstOrNull { it.dispatchState == ChannelInbox.DispatchState.BLOCKED }
        val meta = metas[key]
        val updatedAt = maxOf(conv?.updatedAt ?: 0L, latestInbox?.timestamp ?: 0L)
        val preview = conv?.turns?.lastOrNull()?.text?.takeIf { it.isNotBlank() }
            ?: latestInbox?.summary.orEmpty()
        UnifiedConversationItem(
            key = key,
            channelId = cfg.id,
            replyRouteId = archive?.second ?: cfg.replyRouteId,
            from = from,
            platform = latestInbox?.platform?.let { value -> ChannelPlatform.entries.find { it.name == value } } ?: cfg.platform,
            displayName = ChannelContactMetaStore.resolvedName(replyScope, from, groupLabel),
            preview = preview,
            updatedAt = updatedAt,
            isGroup = meta?.isGroup == true || from.startsWith("group:") || latestInbox?.isGroup == true,
            aiPaused = active != null && meta?.aiPaused == true,
            unread = (conv?.readLedger?.unreadCount ?: 0L) > 0L,
            historyOnly = active == null,
            automaticReply = active?.let { it.enabled && !it.accountDisconnected && it.autoReply } == true,
            blockedDispatchId = blocked?.dispatchId,
            blockedError = blocked?.dispatchErrorCode.orEmpty(),
            lastInboundState = latestInbox?.dispatchState,
            requiresDeliveryReview = blocked?.requiresDeliveryReview == true,
            blocked = blocked,
        )
    }.sortedByDescending { it.updatedAt }
}

internal fun channelHubMessages(channels: List<ChannelConfig>, inbox: List<ChannelInbox.Inbound>): List<ChannelInbox.Inbound> {
    val channelsById = channels.associateBy { it.id }
    return inbox.filter { message ->
        val channel = channelsById[message.sourceChannelId]
        channel != null && channel.platform.name == message.platform && channel.canViewConversationRoute(message.replyRouteId)
    }
}

internal fun channelManagementScope(channels: List<ChannelConfig>, activeBotIds: Set<String>, selected: String?): List<ChannelConfig> =
    when {
        selected == CHANNEL_RECOVERY_SCOPE -> channels.filter { it.assistantId !in activeBotIds }
        selected != null && selected in activeBotIds -> channels.filter { it.assistantId == selected }
        else -> emptyList()
    }

internal fun weClawConnectionMessage(state: ChannelConnectionState?): Int = when (state) {
    ChannelConnectionState.AUTH_ERROR -> R.string.channel_status_auth_error
    ChannelConnectionState.ERROR -> R.string.channel_status_error
    ChannelConnectionState.CONNECTED -> R.string.ux89_channel_listening
    ChannelConnectionState.CONNECTING -> R.string.channel_status_connecting
    ChannelConnectionState.RECONNECTING -> R.string.channel_status_reconnecting
    ChannelConnectionState.STOPPED -> R.string.ux89_channel_listener_stopped
    ChannelConnectionState.IDLE, null -> R.string.channel_connection_unconfirmed
}
