package io.zer0.muse.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.DrawerHistory
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.intent.LaunchRequests
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.findActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject

internal fun HomeLaunchPreferences.previousAssistant(): AssistantOpeningOwner? {
    val history = drawerHistory?.takeIf { it.spaceId == spaceId } ?: return null
    val id = history.assistantId?.takeIf(String::isNotBlank) ?: return null
    return AssistantOpeningOwner(id, history.assistantCreatedAt ?: return null)
}

internal fun drawerTarget(tab: Int, current: DrawerHomeCanvas): DrawerHomeCanvas = when (tab) {
    ChatViewModel.RECENT_CONVERSATIONS -> current
    0 -> DrawerHomeCanvas.TASK
    2 -> DrawerHomeCanvas.GROUP_CHATS
    else -> if (FeatureFlags.AGENT_BOT) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK
}

@Composable
internal fun homeLaunchRequests(): LaunchRequests? {
    val activity = LocalContext.current.findActivity() as? ComponentActivity ?: return null
    return viewModel<LaunchRequests>(viewModelStoreOwner = activity)
}

// Share the launch decision with chat detail across rotation and visits to child screens.
// A new process must resolve the persisted room even when Android restores the back stack.
internal class DrawerHomeLaunch : ViewModel() {
    val canvas = mutableStateOf(DrawerHomeCanvas.TASK)
    var ready by mutableStateOf(false)
        private set
    private var creating: Job? = null

    private fun canContinue(chat: ChatViewModel, requests: LaunchRequests?, generation: Long): Boolean =
        !ready && requests?.head == null && chat.pendingHomeTab.value == null &&
            !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation

    suspend fun start(
        preferences: HomeLaunchPreferences,
        chat: ChatViewModel,
        settings: SettingsRepository,
        sessions: SessionRepository,
        recent: Boolean,
        requests: LaunchRequests?,
    ) {
        if (ready || requests?.head != null || ProcessWriteGate.restoring) return
        val generation = ProcessWriteGate.generation
        val current = { canContinue(chat, requests, generation) }
        val target = chat.pendingHomeTab.value
        if (target != null || recent) {
            val active = if (chat.state.value.isAgentMode) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK
            canvas.value = target?.let { drawerTarget(it, active) } ?: active
            ready = true
            return
        }
        if (creating == null) {
            val needsAssistant = preferences.drawerHistory == null || preferences.drawerHistory.agentSessionId != null
            val state = chat.state.first {
                !it.isSwitchingSession && !it.isSessionsLoading && (!needsAssistant || !it.isAssistantsLoading)
            }
            if (!current()) return
            val opened = resultOf {
                resumeAssistant(preferences, chat, settings, sessions, current)
            }.onError { _, error -> Logger.w("DrawerHome", "Could not resume the assistant conversation", error) }
                .getOrNull() == true
            if (!current()) return
            if (opened) {
                canvas.value = DrawerHomeCanvas.AGENT
            } else if (state.sessionsError == null) {
                creating = chat.createNewSession()
            }
        }
        // This job belongs to ChatViewModel. Reattach to it if the Activity is recreated.
        creating?.join()
        if (current()) ready = true
    }

    private suspend fun resumeAssistant(
        preferences: HomeLaunchPreferences,
        chat: ChatViewModel,
        settings: SettingsRepository,
        sessions: SessionRepository,
        current: () -> Boolean,
    ): Boolean {
        if (!FeatureFlags.AGENT_BOT) return false
        if (preferences.drawerHistory == null) {
            // First use or upgrade. Honor the primary assistant and its existing binding.
            val id = settings.proactiveMessageConfigFlow.first().agentId.ifBlank { "default" }
            return chat.state.value.assistants.any { it.enabled && it.id == id } &&
                settings.currentSpaceIdFlow.first() == preferences.spaceId && current() && chat.openDrawerAssistant(id)
        }
        val owner = preferences.previousAssistant()
        val room = preferences.drawerHistory.agentSessionId
        if (owner == null || room.isNullOrBlank()) return false
        val session = sessions.getSearchConversation(room)
        val available = session != null && session.isAgentSession && !session.archived &&
            session.deletedAt == null && session.assistantId == owner.id
        return available && chat.state.value.assistants.any { it.enabled && it.openingOwner == owner } &&
            settings.currentSpaceIdFlow.first() == preferences.spaceId && current() &&
            chat.switchToMessageHandoffAssistant(owner.id, room)
    }

    fun noteDirectChat(agent: Boolean) {
        if (!ready) {
            canvas.value = if (agent) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK
            ready = true
        }
    }
}

@Composable
private fun drawerLaunchState(): DrawerHomeLaunch {
    val activity = LocalContext.current.findActivity() as? ComponentActivity
    return if (activity != null) viewModel<DrawerHomeLaunch>(viewModelStoreOwner = activity) else viewModel()
}

@Composable
internal fun rememberDrawerHomeLaunch(
    preferences: HomeLaunchPreferences,
    chat: ChatViewModel,
    settings: SettingsRepository,
    recent: Boolean,
    requests: LaunchRequests?,
): DrawerHomeLaunch {
    val launch = drawerLaunchState()
    if (!launch.ready) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val sessions: SessionRepository = koinInject()
        val request = requests?.head
        val restore by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
        val pending by chat.pendingHomeTab.collectAsStateWithLifecycle()
        LaunchedEffect(request, pending, restore, preferences, recent) {
            if (request != null || ProcessWriteGate.restoring) return@LaunchedEffect
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            launch.start(preferences, chat, settings, sessions, recent, requests)
        }
    }
    return launch
}

@Composable
internal fun RecordDrawerConversation(
    state: ChatUiState,
    settings: SettingsRepository = koinInject(),
    roomSpace: String? = null,
) {
    val room = if (state.isAgentMode) state.agentSessionId else state.currentSessionId
    val owner = state.currentAssistant?.takeIf { it.enabled }?.openingOwner
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val launch = drawerLaunchState()
    val generation = remember(room, state.isAgentMode) { ProcessWriteGate.generation }
    LaunchedEffect(room, owner, state.isAgentMode, state.isSwitchingSession, lifecycle, roomSpace) {
        if (room.isNullOrBlank() || state.isSwitchingSession || ProcessWriteGate.restoring) return@LaunchedEffect
        if (state.isAgentMode && owner == null) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        resultOf {
            val prefs = settings.appearance.homeLaunchPreferencesFlow.first()
            if (prefs.layout != HomeLayoutMode.DRAWER) return@resultOf
            if (roomSpace != null && roomSpace != prefs.spaceId) return@resultOf
            launch.noteDirectChat(state.isAgentMode)
            val shortcut = if (state.isAgentMode) owner else prefs.previousAssistant()
            val history = DrawerHistory(prefs.spaceId, shortcut?.id, shortcut?.createdAt, room.takeIf { state.isAgentMode })
            if (history != prefs.drawerHistory) settings.appearance.saveDrawerHistory(history, generation)
        }.onError { _, error -> Logger.w("DrawerHome", "Could not save the last conversation", error) }
    }
}
