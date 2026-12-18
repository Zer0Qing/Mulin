package io.zer0.muse.miniphone.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.call.MpCallKind
import io.zer0.muse.miniphone.ui.call.MiniPhoneCallFeature
import io.zer0.muse.miniphone.ui.chat.MiniPhoneChatRoute
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.moments.MiniPhoneMomentsRoute
import io.zer0.muse.miniphone.ui.rememberMiniWrite
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * 小手机外壳。
 *
 * 桌面与各小手机页面共用独立底栏；系统状态栏承载设备状态。
 * 桌面与页面在同一个壳里切换(桌面是「没选 tab」),tab 状态与当前会话都用 rememberSaveable 存,
 * 旋转、进程被回收再回来都还停在原来那一页。
 *
 * 聊天页与朋友圈都不进宿主导航:本模块只有一个「当前会话 id」与一个「朋友圈开没开」,
 * 任一成立就把内容区换成对应页面、同时收起 tab 栏,返回时清掉。
 * 朋友圈有两个入口:发现页开全部动态,我页的「我的朋友圈」只看自己发的。
 *
 * 发起群聊也是一层整页:消息页顶栏的「+」打开它,选够人点「完成」之后直接进那个群 ——
 * 建群页自己不碰库,建完拿到的会话 id 回到这里打开。
 *
 * @param chatContent 聊天页的渲染口,默认取本模块的 [MiniPhoneChatRoute];测试可注入替身
 * @param momentsContent 朋友圈的渲染口,第一个参数是「只看自己」模式;默认取 [MiniPhoneMomentsRoute]
 * @param onOpenCharacterChat 通讯录点一个人时要会话 id:已有会话就返回它,没有就地开一条;
 *   返回 null 表示没法开(角色 id 为空),外壳停在原页。导航在本壳,不交给上层
 * @param actions 页面上的用户动作(开关、会话动作、清空、开我的朋友圈、建群),由入口接到 ViewModel
 */
@Composable
fun MiniPhoneShell(
    state: ShellUiState,
    modifier: Modifier = Modifier,
    chatContent: @Composable (
        threadId: String,
        onBack: () -> Unit,
        onStartCall: (characterId: String, kind: MpCallKind) -> Unit,
    ) -> Unit = { threadId, onBack, onStartCall ->
        MiniPhoneChatRoute(threadId = threadId, onBack = onBack, onStartCall = onStartCall)
    },
    momentsContent: @Composable (onlyMine: Boolean, onBack: () -> Unit) -> Unit = { onlyMine, onBack ->
        MiniPhoneMomentsRoute(onlyMine = onlyMine, onBack = onBack)
    },
    featureContent: (@Composable (feature: MiniPhoneFeature, onBack: () -> Unit) -> Unit)? = null,
    onOpenCharacterChat: suspend (characterId: String) -> String? = { null },
    actions: MiniPhoneShellActions = MiniPhoneShellActions(),
) {
    // 模块页离开组合后保存它内部的 rememberSaveable 状态(朋友圈列表位置就在其中)
    val featureStateHolder = rememberSaveableStateHolder()
    val tabStateHolder = rememberSaveableStateHolder()
    val chatStateHolder = rememberSaveableStateHolder()
    var selectedTab by rememberSaveable { mutableStateOf<MiniPhoneTab?>(null) }
    var currentThreadId by rememberSaveable { mutableStateOf<String?>(null) }
    var momentsOnlyMine by rememberSaveable { mutableStateOf(false) }
    var groupCreateOpen by rememberSaveable { mutableStateOf(false) }
    // 发现页打开的模块：存 id 而不是枚举，进程重建后由注册表还原；
    // 加一个模块只需在注册表登记并补一个分派分支，不必再逐个加布尔状态。
    var activeFeatureId by rememberSaveable { mutableStateOf<String?>(null) }
    // 离开组合会结束当前通话；重建时恢复聊天，避免无意中再次拨号。
    var call by remember { mutableStateOf<MiniPhonePage.Call?>(null) }
    val activeFeature = activeFeatureId?.let { MiniPhoneFeatureCatalog.fromId(it) }
    val roomStore = io.zer0.muse.miniphone.data.room.miniPhoneRoomStore(
        androidx.compose.ui.platform.LocalContext.current,
    )
    // 建群所选中的人用 list 存:点击先后就是入群顺序,成员页也按这个顺序排
    var groupSelection by rememberSaveable { mutableStateOf(listOf<String>()) }
    val openThread: (String) -> Unit = { currentThreadId = it }
    val closeThread: () -> Unit = {
        currentThreadId?.let { threadId -> chatStateHolder.removeState(threadId) }
        call = null
        currentThreadId = null
    }
    val closeFeature: () -> Unit = { activeFeatureId = null }
    // 我页的「我的朋友圈」也走同一个模块，只是多带一个只看自己的标记。
    val openMoments: (Boolean) -> Unit = { onlyMine ->
        momentsOnlyMine = onlyMine
        activeFeatureId = MiniPhoneFeature.MOMENTS.id
    }
    // 从模块页发起私信后，返回回到原 Tab。
    val openChatFromFeature: suspend (String) -> String? = { characterId ->
        onOpenCharacterChat(characterId)?.also { threadId ->
            currentCoroutineContext().ensureActive()
            activeFeatureId = null
            currentThreadId = threadId
        }
    }
    val cancelGroup = {
        groupCreateOpen = false
        groupSelection = emptyList<String>()
    }
    if (!state.entriesReady) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(MiniPhoneTheme.dimens.pageMargin),
        ) {
            if (state.entriesFailed) {
                Text(stringResource(R.string.mp_chat_entries_failed))
                MiniTextAction(stringResource(R.string.mp_chat_entries_retry), actions.onRetryEntries)
            } else {
                androidx.compose.material3.LinearProgressIndicator()
            }
        }
        return
    }
    if (currentThreadId in state.hiddenThreads) {
        LaunchedEffect(currentThreadId) { closeThread() }
        return
    }
    val page = activeMiniPhonePage(call, currentThreadId, groupCreateOpen, activeFeature, momentsOnlyMine, selectedTab)
    val onBack: () -> Unit = {
        when (page) {
            is MiniPhonePage.Call -> call = null
            is MiniPhonePage.Chat -> closeThread()
            MiniPhonePage.Group -> cancelGroup()
            is MiniPhonePage.Feature -> closeFeature()
            is MiniPhonePage.Tab -> selectedTab = null
            MiniPhonePage.Launcher -> Unit
        }
    }
    MiniPhoneShellLayout(page, onBack, onSelectTab = { selectedTab = it }, modifier = modifier) {
        when (page) {
            is MiniPhonePage.Chat -> chatStateHolder.SaveableStateProvider(page.threadId) {
                chatContent(
                    page.threadId,
                    onBack,
                    { characterId, kind -> call = MiniPhonePage.Call(page.threadId, characterId, kind) },
                )
            }
            is MiniPhonePage.Call -> MiniPhoneCallFeature(
                threadId = page.threadId,
                characterId = page.characterId,
                requestedKind = page.kind,
                onBack = onBack,
            )
            MiniPhonePage.Group -> ShellGroupCreatePage(
                sections = state.contactSections,
                selection = groupSelection,
                onToggle = { id -> groupSelection = toggleGroupMember(groupSelection, id) },
                onBack = onBack,
                onCreate = { actions.onCreateGroup(groupSelection) },
                onCreated = { threadId ->
                    if (groupCreateOpen) {
                        cancelGroup()
                        currentThreadId = threadId
                    }
                },
            )
            is MiniPhonePage.Feature -> featureStateHolder.SaveableStateProvider(
                if (page.onlyMine) "moments-mine" else page.feature.id,
            ) {
                FeatureHost(
                    feature = page.feature,
                    state = state,
                    roomStore = roomStore,
                    momentsOnlyMine = page.onlyMine,
                    momentsContent = momentsContent,
                    featureContent = featureContent,
                    onBack = onBack,
                    onOpenThread = openThread,
                    onOpenCharacterChat = openChatFromFeature,
                )
            }
            MiniPhonePage.Launcher, is MiniPhonePage.Tab -> tabStateHolder.SaveableStateProvider(
                selectedTab?.id ?: "ui106-mini-launcher",
            ) {
                MiniPhonePageContent(
                    selectedTab = selectedTab,
                    state = state,
                    nav = PageNav(
                        selectTab = { selectedTab = it },
                        openMyMoments = { openMoments(true) },
                        openThread = openThread,
                        openContact = onOpenCharacterChat,
                        openGroupCreate = { groupCreateOpen = true },
                        openFeature = {
                            if (it == MiniPhoneFeature.MOMENTS) openMoments(false) else activeFeatureId = it.id
                        },
                        goHome = onBack,
                    ),
                    actions = actions,
                )
            }
        }
    }
}

private fun activeMiniPhonePage(
    call: MiniPhonePage.Call?,
    threadId: String?,
    groupCreateOpen: Boolean,
    feature: MiniPhoneFeature?,
    momentsOnlyMine: Boolean,
    selectedTab: MiniPhoneTab?,
): MiniPhonePage = when {
    call != null -> call
    threadId != null -> MiniPhonePage.Chat(threadId)
    groupCreateOpen -> MiniPhonePage.Group
    feature != null -> MiniPhonePage.Feature(feature, feature == MiniPhoneFeature.MOMENTS && momentsOnlyMine)
    selectedTab != null -> MiniPhonePage.Tab(selectedTab)
    else -> MiniPhonePage.Launcher
}

@Composable
private fun MiniPhoneShellLayout(
    page: MiniPhonePage,
    onBack: () -> Unit,
    onSelectTab: (MiniPhoneTab) -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier.fillMaxSize().background(MiniPhoneTheme.colors.background)) {
        val tab = (page as? MiniPhonePage.Tab)?.tab
        val mainPageVisible = page == MiniPhonePage.Launcher || tab != null
        val pageInsets = if (mainPageVisible) Modifier.imePadding() else Modifier
        val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxSize().statusBarsPadding().then(pageInsets)) {
            MiniPhonePageMotion(
                page = page,
                keyboardVisible = keyboardVisible,
                onBack = onBack,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                content = content,
            )
            if (mainPageVisible && !keyboardVisible) {
                MiniPhoneTabBar(selected = tab, onSelect = onSelectTab)
            }
        }
    }
}

@Composable
private fun ShellGroupCreatePage(
    sections: List<MiniPhoneContactSection>,
    selection: List<String>,
    onToggle: (String) -> Unit,
    onBack: () -> Unit,
    onCreate: suspend () -> String?,
    onCreated: (String) -> Unit,
) {
    val create = rememberMiniWrite()
    GroupCreatePage(
        sections = sections,
        selectedIds = selection.toSet(),
        onToggle = { id -> if (!create.busy) onToggle(id) },
        onBack = onBack,
        onDone = {
            create {
                val threadId = checkNotNull(onCreate())
                currentCoroutineContext().ensureActive()
                onCreated(threadId)
            }
        },
        submitting = create.busy,
    )
}

private fun toggleGroupMember(selection: List<String>, characterId: String): List<String> =
    if (characterId in selection) selection - characterId else selection + characterId

/**
 * 页面上全部用户动作,由入口接到 ViewModel。
 *
 * 聚成一份而不是逐个当参数:外壳的参数表里已经有四个渲染口与一个协程回调,
 * 再把七个回调平铺进来就该彻底看不出重点了;加一个动作也不必再动所有调用方。
 */
@Immutable
data class MiniPhoneShellActions(
    val onToggleAutoMoment: (Boolean) -> Unit = {},
    val onToggleChatProactive: (Boolean) -> Unit = {},
    val onSetQuietHours: (startHour: Int, endHour: Int) -> Unit = { _, _ -> },
    val onSetInteractiveCharacters: (characterIds: Set<String>?) -> Unit = {},
    val onRetryEntries: () -> Unit = {},
    val onChatEntry: (String, Boolean) -> Unit = { _, _ -> },
    val onToggleThreadPin: (threadId: String, pinned: Boolean) -> Unit = { _, _ -> },
    val onMarkThreadRead: (threadId: String) -> Unit = {},
    val onDeleteThread: (threadId: String) -> Unit = {},
    val onClearConversations: () -> Unit = {},
    /** 建群:参数是选中的角色 id(点击先后就是入群顺序),返回新会话 id;没建成时返回 null。 */
    val onCreateGroup: suspend (characterIds: List<String>) -> String? = { null },
)

/**
 * 内容区的跳转回调：切 tab、开朋友圈(全部 / 只看自己)、开会话、按角色开会话、建群、打开发现页模块、回桌面。
 *
 * 发现页模块统一走 [openFeature]，新增模块不改这里。
 */
private data class PageNav(
    val selectTab: (MiniPhoneTab) -> Unit = {},
    val openMyMoments: () -> Unit = {},
    val openThread: (String) -> Unit = {},
    val openContact: suspend (String) -> String? = { null },
    val openGroupCreate: () -> Unit = {},
    val openFeature: (MiniPhoneFeature) -> Unit = {},
    val goHome: () -> Unit = {},
)

/** 内容区:桌面、某一页或聊天页。 */
@Composable
private fun MiniPhonePageContent(selectedTab: MiniPhoneTab?, state: ShellUiState, nav: PageNav, actions: MiniPhoneShellActions) {
    if (selectedTab == null) {
        MiniPhoneLauncher(state = state, nav = nav)
        return
    }
    MiniPhonePageFrame(
        title = stringResource(selectedTab.titleRes),
        onGoHome = nav.goHome,
        headerAction = if (selectedTab == MiniPhoneTab.MESSAGES) {
            { GroupCreateEntry(onClick = nav.openGroupCreate) }
        } else {
            null
        },
    ) {
        when (selectedTab) {
            MiniPhoneTab.MESSAGES -> MessagesPage(
                threads = state.threads,
                onOpenThread = nav.openThread,
                // 空态里的按钮:直接切到通讯录,不用用户自己回去找 tab
                onGoContacts = { nav.selectTab(MiniPhoneTab.CONTACTS) },
                actions = ThreadMenuActions(
                    onHide = { actions.onChatEntry(it, false) },
                    onTogglePin = actions.onToggleThreadPin,
                    onMarkRead = actions.onMarkThreadRead,
                    onDelete = actions.onDeleteThread,
                ),
            )
            MiniPhoneTab.CONTACTS -> {
                val request = rememberMiniWrite()
                ContactsPage(
                    sections = state.contactSections,
                    openingContact = request.busy,
                    hidden = state.hiddenCharacters,
                    onChatEntry = actions.onChatEntry,
                    onOpenContact = { characterId ->
                        request {
                            val threadId = checkNotNull(nav.openContact(characterId))
                            currentCoroutineContext().ensureActive()
                            nav.openThread(threadId)
                        }
                    },
                )
            }
            MiniPhoneTab.DISCOVER -> DiscoverPage(onOpenFeature = nav.openFeature)
            MiniPhoneTab.ME -> MePage(
                profile = state.profile,
                appVersionName = state.appVersionName,
                schedulingEnabled = state.schedulingEnabled,
                autoMomentEnabled = state.autoMomentEnabled,
                chatProactiveEnabled = state.chatProactiveEnabled,
                quietHours = state.quietHours,
                interactiveCharacterIds = state.interactiveCharacterIds,
                characters = state.contactSections.flatMap { section -> section.contacts },
                actions = MePageActions(
                    onToggleAutoMoment = actions.onToggleAutoMoment,
                    onToggleChatProactive = actions.onToggleChatProactive,
                    onSetQuietHours = actions.onSetQuietHours,
                    onSetInteractiveCharacters = actions.onSetInteractiveCharacters,
                    onOpenMyMoments = nav.openMyMoments,
                    onClearConversations = actions.onClearConversations,
                ),
            )
        }
    }
}

@Composable
private fun rememberMinuteClock(): Long {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            val current = System.currentTimeMillis()
            nowMs = current
            delay(MINUTE_MS - current % MINUTE_MS + TICK_SLOP_MS)
        }
    }
    return nowMs
}

@Composable
private fun MiniPhoneLauncher(state: ShellUiState, nav: PageNav) {
    val dimens = MiniPhoneTheme.dimens
    val colors = MiniPhoneTheme.colors
    val now = rememberMinuteClock()
    val recent = remember(state.threads) { state.threads.maxByOrNull { it.lastMessageAt } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(dimens.pageMargin),
        verticalArrangement = Arrangement.spacedBy(dimens.pageMargin),
    ) {
        Ui106MiniPanel {
            Column(
                modifier = Modifier.fillMaxWidth().padding(dimens.pageMargin),
                verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
            ) {
                Text(
                    text = MiniPhoneTimeFormat.clock(now),
                    style = MiniPhoneTheme.typography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.testTag(MiniPhoneTags.STATUS_CLOCK),
                )
                Text(
                    text = stringResource(R.string.ui106_mini_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2)) {
            MiniPhoneApps.launcher.chunked(2).forEach { rowApps ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
                ) {
                    rowApps.forEach { app ->
                        LauncherTile(
                            app = app,
                            modifier = Modifier.weight(1f),
                            onClick = { nav.selectTab(app.tab) },
                        )
                    }
                }
            }
        }
        if (recent != null) {
            Column {
                Ui106MiniSectionTitle(stringResource(R.string.ui106_mini_recent))
                Ui106MiniPanel {
                    Box(Modifier.padding(horizontal = dimens.pageMargin)) {
                        ThreadRow(thread = recent, onOpen = { nav.openThread(recent.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun LauncherTile(app: MiniPhoneApp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(dimens.cardRadius))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(MiniPhoneTags.launcher(app))
            .heightIn(min = dimens.settingsRowHeight)
            .padding(horizontal = dimens.pageMargin / 2, vertical = dimens.pageMargin / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = app.icon,
            contentDescription = null,
            tint = colors.textPrimary,
            modifier = Modifier.size(dimens.tabIcon),
        )
        Text(
            text = stringResource(app.labelRes),
            style = MiniPhoneTheme.typography.caption,
            color = colors.textPrimary,
        )
    }
}

@Composable
private fun MiniPhonePageFrame(
    title: String,
    onGoHome: () -> Unit,
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Column(Modifier.fillMaxSize().background(colors.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = dimens.pageHeaderHeight)
                .padding(horizontal = dimens.pageMargin / 2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ui106MiniIconButton(
                imageVector = MiniPhoneIcons.Back,
                description = stringResource(R.string.mp_home_back_cd),
                tag = MiniPhoneTags.HOME_BUTTON,
                onClick = onGoHome,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).testTag(MiniPhoneTags.PAGE_TITLE).semantics { heading() },
            )
            headerAction?.invoke()
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
private fun GroupCreateEntry(onClick: () -> Unit) {
    Ui106MiniIconButton(
        imageVector = MiniPhoneIcons.Plus,
        description = stringResource(R.string.mp_group_create_cd),
        tag = MiniPhoneTags.GROUP_CREATE_ENTRY,
        onClick = onClick,
    )
}

@Composable
private fun MiniPhoneTabBar(selected: MiniPhoneTab?, onSelect: (MiniPhoneTab) -> Unit, modifier: Modifier = Modifier) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Ui106MiniPanel(
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = dimens.pageMargin, vertical = dimens.pageMargin / 2),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(dimens.pageMargin / 4)
                .selectableGroup(),
        ) {
            MiniPhoneTab.entries.forEach { tab ->
                val active = tab == selected
                val tint = if (active) colors.textPrimary else colors.textSecondary
                val shape = RoundedCornerShape(dimens.cardRadius)
                val tabBackground = if (active) {
                    Modifier.background(MaterialTheme.colorScheme.surfaceContainer)
                } else {
                    Modifier
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = dimens.tabBarHeight)
                        .clip(shape)
                        .then(tabBackground)
                        .selectable(selected = active, onClick = { onSelect(tab) }, role = Role.Tab)
                        .testTag(MiniPhoneTags.tab(tab))
                        .padding(vertical = dimens.pageMargin / 4),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = MiniPhoneApps.iconOf(tab),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(dimens.tabIcon),
                    )
                    Text(
                        text = stringResource(tab.titleRes),
                        style = MiniPhoneTheme.typography.timestamp,
                        color = tint,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private const val MINUTE_MS: Long = 60_000L
private const val TICK_SLOP_MS: Long = 40L

/**
 * 模块页的渲染口：调用方给了替身就用替身，否则走真实分派表。
 *
 * 单拎出来是因为壳本身的 `when` 已经很长了 —— 把「模块页怎么渲染」这段搬走后，
 * 壳只负责「现在该显示哪一层」，加一个模块也不会再让壳跟着变长。
 */
@Composable
private fun FeatureHost(
    feature: MiniPhoneFeature,
    state: ShellUiState,
    roomStore: io.zer0.muse.miniphone.data.room.MpRoomStore,
    momentsOnlyMine: Boolean,
    momentsContent: @Composable (onlyMine: Boolean, onBack: () -> Unit) -> Unit,
    featureContent: (@Composable (feature: MiniPhoneFeature, onBack: () -> Unit) -> Unit)?,
    onBack: () -> Unit,
    onOpenThread: (String) -> Unit,
    onOpenCharacterChat: suspend (String) -> String?,
) {
    if (featureContent != null) {
        featureContent(feature, onBack)
        return
    }
    MiniPhoneFeaturePage(
        feature = feature,
        state = state,
        roomStore = roomStore,
        momentsOnlyMine = momentsOnlyMine,
        momentsContent = momentsContent,
        onBack = onBack,
        onOpenThread = onOpenThread,
        onOpenCharacterChat = onOpenCharacterChat,
    )
}
