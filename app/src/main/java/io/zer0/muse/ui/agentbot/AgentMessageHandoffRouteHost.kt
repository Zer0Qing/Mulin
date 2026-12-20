package io.zer0.muse.ui.agentbot

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.zer0.muse.ui.common.state.MuseLoadingState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class HandoffPhase { BINDING, READY, FAILED, UNSAVED, RETURNING, RESTORED, HOME }

// 子页和旋转都会销毁组合。只有返回栈条目拥有初始化任务、请求和原会话身份。
internal class MessageHandoffEntry(
    private val sharedViewModel: ChatViewModel,
    private val botViewModel: AgentBotViewModel?,
    target: String,
    restoredEntry: Boolean,
) : ViewModel() {
    private var source: HandoffReturnSource? = null
    private val origin = if (restoredEntry) null else sharedViewModel.handoffSession()
    private val handoffRequestId: String?
    val requestedSession: String?
    private val targetId = target

    init {
        // 冷启动时旧条目不得认领同一助手的新请求。
        val request = PendingMessageHandoffBus.pending.value?.takeIf {
            val owner = it.destination?.origin?.sourceAssistantId ?: it.sourceAssistantId
            !restoredEntry && it.targetAssistantId == target && it.sourceSessionId == origin?.id &&
                it.generation == origin.generation && owner == origin.assistant
        }
        handoffRequestId = request?.requestId
        requestedSession = request?.destination?.origin?.targetSessionId
    }

    var phase by mutableStateOf(if (handoffRequestId == null) HandoffPhase.HOME else HandoffPhase.BINDING)
        private set
    var profileOpen by mutableStateOf(false)
    var bound by mutableStateOf<HandoffSession?>(null)
        private set
    private var operation: Job? = null
    private var popped = false
    private var consumed = false
    var canRetry by mutableStateOf(false)
        private set

    fun retry() {
        if (phase == HandoffPhase.FAILED && canRetry && !consumed) bind(targetId, initial = true)
    }

    fun start() {
        if (operation != null || phase != HandoffPhase.BINDING) return
        bind(targetId, initial = true)
    }

    fun switchAssistant(id: String) {
        if (phase == HandoffPhase.READY && id != bound?.assistant && id.isNotBlank()) {
            profileOpen = false
            bind(id, initial = false)
        }
    }

    private fun bind(targetAssistantId: String, initial: Boolean) {
        canRetry = false
        phase = HandoffPhase.BINDING
        operation = viewModelScope.launch {
            val ready = checked {
                val owner = handoffRequestId ?: return@checked false
                val request = PendingMessageHandoffBus.pending.value
                if (botViewModel == null || targetAssistantId.isBlank() || origin == null) return@checked false
                if (initial) {
                    if (consumed || request == null || request.requestId != owner ||
                        System.nanoTime() - request.expiresAtNanos >= 0 || origin != sharedViewModel.handoffSession()
                    ) return@checked false
                    canRetry = true
                    val verified = sharedViewModel.handoffReturnSource(origin)
                    if (verified == null || (source != null && source != verified)) {
                        canRetry = false
                        return@checked false
                    }
                    source = verified
                    if (botViewModel.awaitHandoffSpace() != verified.space || origin != sharedViewModel.handoffSession() ||
                        request != PendingMessageHandoffBus.pending.value || System.nanoTime() - request.expiresAtNanos >= 0
                    ) return@checked false
                    canRetry = false
                }
                if (!initial && !botViewModel.awaitHandoffDraft()) {
                    if (phase == HandoffPhase.BINDING) showUnsaved()
                    return@checked false
                }
                if (phase != HandoffPhase.BINDING) return@checked false
                val requested = requestedSession.takeIf { initial }
                val current = sharedViewModel.handoffSession() ?: return@checked false
                if (current.generation != origin.generation) return@checked false
                if (!current.agent || current.assistant != targetAssistantId || (requested != null && current.id != requested)) {
                    if (!sharedViewModel.switchToMessageHandoffAssistant(targetAssistantId, requested)) return@checked false
                }
                val session = sharedViewModel.handoffSession() ?: return@checked false
                val expected = session.id ?: return@checked false
                if (!session.authorizes(targetAssistantId, expected, enabled(targetAssistantId)) ||
                    session.generation != origin.generation || (requested != null && expected != requested)
                ) return@checked false
                sharedViewModel.markHandoffMirror(session, owner, botViewModel::awaitHandoffDraft)
                bound = session
                botViewModel.bind(targetAssistantId, expected, preserveBinding = true)
                val boundSessionId = botViewModel.boundSessionId.first { it == expected }
                if (!botViewModel.handoffBindingCurrent(targetAssistantId, boundSessionId) || !matches(targetAssistantId) ||
                    phase != HandoffPhase.BINDING
                ) return@checked false
                if (!initial) return@checked true
                val handoff = PendingMessageHandoffBus.consumeFor(targetAssistantId, requestId = owner)
                    ?: return@checked false
                consumed = true
                val destination = handoff.destination
                if (destination != null) {
                    destination.origin.targetSessionId == expected && botViewModel.openHandoffDestination(destination, handoff.generation)
                } else {
                    botViewModel.openMessageHandoff(handoff)
                    true
                }
            }
            if (phase == HandoffPhase.BINDING) phase = if (ready) HandoffPhase.READY else HandoffPhase.FAILED
        }
    }

    private fun enabled(id: String) = sharedViewModel.state.value.assistants.any { it.id == id && it.enabled }

    fun matches(id: String): Boolean {
        val session = bound ?: return false
        return botViewModel != null && session == sharedViewModel.handoffSession() &&
            session.authorizes(id, botViewModel.boundSessionId.value, enabled(id)) && botViewModel.composer.value.botId == id
    }

    suspend fun authorized(id: String): Boolean = checked {
        val session = bound?.id ?: return@checked false
        matches(id) && botViewModel?.handoffBindingCurrent(id, session) == true && matches(id) && phase == HandoffPhase.READY
    }

    var unsavedText by mutableStateOf<String?>(null)
        private set
    var discardOpen by mutableStateOf(false)
        private set

    private var failedVersion: Job? = null
    private var discardVersion: Job? = null

    private fun showUnsaved() {
        val target = bound
        val version = botViewModel?.handoffDraftVersion(target)
        if (version !== failedVersion) unsavedText = null
        failedVersion = version
        if (unsavedText == null && target != null) unsavedText = botViewModel?.failedHandoffComposer(target)?.text
        phase = HandoffPhase.UNSAVED
    }

    suspend fun canEdit(target: HandoffSession): Boolean = checked {
        val id = target.assistant ?: return@checked false
        val session = target.id ?: return@checked false
        enabled(id) && target == bound && botViewModel?.handoffBindingCurrent(id, session) == true &&
            botViewModel.failedHandoffComposer(target) != null
    }

    fun editUnsaved(text: String) {
        if (phase == HandoffPhase.UNSAVED && !discardOpen) unsavedText = text
    }

    fun leave() {
        if (phase == HandoffPhase.UNSAVED) {
            discardVersion = botViewModel?.handoffDraftVersion(bound)
            discardOpen = true
        } else finish(home = false)
    }

    fun cancelDiscard() {
        discardOpen = false
    }

    fun confirmDiscard() {
        if (!discardOpen || phase != HandoffPhase.UNSAVED) return
        discardOpen = false
        if (discardVersion !== botViewModel?.handoffDraftVersion(bound) || discardVersion !== failedVersion) {
            showUnsaved()
            return
        }
        unsavedText = null
        finish(home = true, discard = true)
    }

    fun retrySave() {
        if (phase != HandoffPhase.UNSAVED || discardOpen) return
        if (failedVersion !== botViewModel?.handoffDraftVersion(bound)) {
            showUnsaved()
            return
        }
        finish(home = false, retry = true)
    }

    fun exitHome() {
        if (phase == HandoffPhase.UNSAVED) leave() else finish(home = true)
    }

    private fun finish(home: Boolean, retry: Boolean = false, discard: Boolean = false) {
        if (phase == HandoffPhase.RETURNING || phase == HandoffPhase.RESTORED || phase == HandoffPhase.HOME) return
        phase = HandoffPhase.RETURNING
        canRetry = false
        viewModelScope.launch {
            operation?.join()
            val stale = origin != null && origin.generation != ProcessWriteGate.generation
            if (stale && !discard && (unsavedText != null || botViewModel?.hasUnsettledHandoffDraft(bound) == true)) {
                showUnsaved()
                return@launch
            }
            if (!stale && !discard) {
                val settled = checked {
                    val target = bound
                    val text = unsavedText
                    if (retry && text != null && target != null) {
                        botViewModel?.retryHandoffDraft(target, text) == true
                    } else {
                        botViewModel?.awaitHandoffDraft() != false
                    }
                }
                if (!settled) {
                    showUnsaved()
                    return@launch
                }
                unsavedText = null
            }
            if (home || stale || origin == null || source == null) {
                phase = HandoffPhase.HOME
                return@launch
            }
            var invalid = false
            val restored = checked {
                suspend fun valid(): Boolean {
                    if (ProcessWriteGate.restoring) return false
                    invalid = sharedViewModel.handoffReturnSource(origin) != source
                    return !invalid
                }
                if (!valid()) return@checked false
                val switched = origin.restore({ sharedViewModel.handoffSession() }, reloadAgent = bound != null) { sessionId ->
                    if (origin.agent) {
                        sharedViewModel.switchToMessageHandoffAssistant(origin.assistant ?: return@restore false, sessionId)
                    } else {
                        sharedViewModel.openTaskConversation(sessionId)
                    }
                }
                if (!switched) {
                    valid()
                    return@checked false
                }
                sharedViewModel.handoffSession() == origin
            }
            phase = when {
                invalid -> HandoffPhase.HOME
                restored -> HandoffPhase.RESTORED
                else -> HandoffPhase.FAILED
            }
        }
    }

    suspend fun pop(onBack: () -> Boolean, onHome: () -> Boolean) = withContext(Dispatchers.Main.immediate) {
        if (popped) return@withContext
        popped = when (phase) {
            HandoffPhase.HOME -> onHome()
            HandoffPhase.RESTORED -> {
                // 后台停留期间权限或源会话可能变化，真正出栈前再核一次。
                val original = origin ?: return@withContext
                var invalid = false
                val valid = checked {
                    invalid = sharedViewModel.handoffReturnSource(original) != source
                    !invalid && sharedViewModel.handoffSession() == original
                }
                if (invalid) onHome() else valid && onBack()
            }
            else -> return@withContext
        }
        if (popped) handoffRequestId?.let(sharedViewModel::releaseHandoffMirror)
        else phase = HandoffPhase.FAILED
    }

    private suspend fun checked(action: suspend () -> Boolean): Boolean = resultOf {
        withTimeoutOrNull(5_000L) { action() } == true
    }.onError { _, error -> Logger.w("Handoff", "Could not verify the conversation", error) }.getOrNull() == true

    override fun onCleared() {
        handoffRequestId?.let(sharedViewModel::releaseHandoffMirror)
        handoffRequestId?.let(PendingMessageHandoffBus::clearRequest)
        super.onCleared()
    }
}

@Composable
internal fun AgentMessageHandoffRouteHost(
    entry: NavBackStackEntry,
    targetAssistantId: String,
    sharedViewModel: ChatViewModel,
    botViewModel: AgentBotViewModel?,
    onBack: () -> Boolean,
    onHome: () -> Boolean,
    onOpenProfileDestination: (AgentProfileDestination, String, Long?) -> Unit,
    onOpenSearch: () -> Unit = {},
) {
    val state by sharedViewModel.state.collectAsStateWithLifecycle()
    val route = viewModel(viewModelStoreOwner = entry) {
        val restored = entry.savedStateHandle.contains("handoff.entered")
        entry.savedStateHandle["handoff.entered"] = true
        MessageHandoffEntry(sharedViewModel, botViewModel, targetAssistantId, restored)
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun openProfile(destination: AgentProfileDestination, id: String, createdAt: Long?) {
        scope.launch(Dispatchers.Main.immediate) {
            if (route.authorized(id) && entry.lifecycle.currentState == Lifecycle.State.RESUMED) {
                onOpenProfileDestination(destination, id, createdAt)
            } else {
                MuseToast.show(context.getString(R.string.ux91_identity_assistant_unavailable))
            }
        }
    }
    val lifecycle by entry.lifecycle.currentStateAsState()
    val revision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val assistantId = route.bound?.assistant.orEmpty()
    val session = botViewModel?.boundSessionId?.collectAsStateWithLifecycle()?.value
    val botId = botViewModel?.composer?.collectAsStateWithLifecycle()?.value?.botId
    val phase = route.phase
    val leave = route::leave
    val resumed = lifecycle == Lifecycle.State.RESUMED
    BackHandler(onBack = leave)
    LaunchedEffect(route, phase, resumed) {
        if (phase == HandoffPhase.BINDING) route.start()
        if (resumed && (phase == HandoffPhase.RESTORED || phase == HandoffPhase.HOME)) route.pop(onBack, onHome)
    }

    val eligible = phase == HandoffPhase.READY && resumed && !state.isSwitchingSession &&
        botId == assistantId && route.matches(assistantId)
    var authorized by remember(eligible, revision, session, route.bound) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(eligible, revision, session, route.bound) {
        if (eligible) authorized = route.authorized(assistantId)
    }

    when {
        phase == HandoffPhase.RETURNING || phase == HandoffPhase.RESTORED || phase == HandoffPhase.HOME -> Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MuseLoadingState(stringResource(R.string.chat_motion_handoff_return))
        }
        phase == HandoffPhase.UNSAVED -> {
            val target = route.bound
            val enabled = state.assistants.any { it.id == target?.assistant && it.enabled }
            var editable by remember(target, revision, enabled, resumed) { mutableStateOf(false) }
            LaunchedEffect(target, revision, enabled, resumed) {
                if (target != null && enabled && resumed) editable = route.canEdit(target)
            }
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.chat_draft_save_failed), style = MaterialTheme.typography.bodyLarge)
                val text = route.unsavedText
                if (editable && text != null) {
                    MuseTextField(
                        value = text,
                        onValueChange = route::editUnsaved,
                        fieldContentDescription = stringResource(R.string.chat_draft_unsent),
                    )
                }
                if (target?.generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring) {
                    MuseCapsuleButton(text = stringResource(R.string.common_retry), onClick = route::retrySave, fillWidth = false)
                }
                MuseCapsuleButton(text = stringResource(R.string.assistant_edit_discard), onClick = leave, fillWidth = false)
            }
            if (route.discardOpen) {
                MuseDialog(
                    onDismissRequest = route::cancelDiscard,
                    title = stringResource(R.string.settings_unsaved_changes_title),
                    content = { Text(stringResource(R.string.settings_unsaved_changes_content)) },
                    confirmText = stringResource(R.string.settings_unsaved_discard),
                    onConfirm = route::confirmDiscard,
                    dismissText = stringResource(R.string.common_cancel),
                    onDismiss = route::cancelDiscard,
                    destructive = true,
                )
            }
        }
        phase == HandoffPhase.FAILED || authorized == false ||
            (phase == HandoffPhase.READY && resumed && !state.isSwitchingSession && !eligible) -> Column(
            modifier = Modifier.fillMaxSize().padding(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(
                    if (route.requestedSession == null) R.string.hana_handoff_route_unavailable else R.string.hana_handoff_source_unavailable,
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (route.canRetry) {
                MuseCapsuleButton(text = stringResource(R.string.common_retry), onClick = route::retry, fillWidth = false)
            }
            MuseCapsuleButton(text = stringResource(R.string.action_back), onClick = leave, fillWidth = false)
            MuseCapsuleButton(text = stringResource(R.string.onboarding_button_open_home), onClick = route::exitHome, fillWidth = false)
        }
        authorized != true || botViewModel == null -> Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MuseLoadingState(stringResource(R.string.chat_motion_handoff_check))
        }
        else -> AgentBotScreen(
            viewModel = botViewModel,
            modifier = Modifier.fillMaxSize(),
            assistantName = state.currentAssistant?.name.orEmpty(),
            avatarUri = state.currentAssistant?.avatarImageUrl?.takeIf { it.isNotBlank() },
            providers = state.providers,
            onSwitchAssistant = route::switchAssistant,
            leadingIcon = MuseIcons.chevronLeft,
            leadingLabel = stringResource(R.string.action_back),
            onLeadingClick = leave,
            onOpenSearch = onOpenSearch,
            onOpenProfileDestination = { destination, id -> openProfile(destination, id, null) },
            onOpenAssistantChannels = { id, createdAt -> openProfile(AgentProfileDestination.CHANNELS, id, createdAt) },
            profileOpen = route.profileOpen,
            onProfileOpenChange = { route.profileOpen = it },
        )
    }
}
