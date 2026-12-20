package io.zer0.muse.live

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.assistant.SpeechGuidePolicy
import io.zer0.muse.data.assistant.SpeechGuideStore
import io.zer0.muse.data.assistant.roleProfile
import io.zer0.muse.data.assistant.roleVoiceSettings
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskInput
import io.zer0.muse.quicktask.QuickTaskLibrary
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import io.zer0.muse.ui.speech.voiceConversationMatches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun LiveConversationPage(
    viewModel: ChatViewModel,
    origin: VoiceConversationOrigin,
    host: LiveCallController,
    onClose: () -> Unit,
    onOpenProviderSettings: () -> Unit,
) {
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val permissionScope = rememberCoroutineScope()
    val settings = koinInject<SettingsRepository>()
    val providerFlow: Flow<List<ProviderConfig>?> = settings.providersFlow
    val providers by providerFlow.collectAsStateWithLifecycle(initialValue = null)
    val chat by viewModel.state.collectAsStateWithLifecycle()
    val current = viewModel.modelPickerSelection(chat).current
    val available = remember(providers) { providers.orEmpty().flatMap { it.liveModels() } }
    val activeChat = providers.orEmpty().firstOrNull {
        current != null && it.id == current.providerId && it.enabled && !it.hiddenFromSettings && !it.catalogDisabled &&
            it.hasProviderCredentials(current.modelId) && current.modelId !in it.hiddenModelIds &&
            it.models.any { model -> model.id == current.modelId && !model.catalogUnavailable && model.supportsStreaming }
    }
    val chatChoice = if (activeChat != null && current != null) {
        LiveCallChoice("chat:${activeChat.id.length}:${activeChat.id}${current.modelId}", "${activeChat.displayName} · ${current.modelId}")
    } else null
    val choices = available.map { LiveCallChoice(it.id, it.label) } + listOfNotNull(chatChoice)
    var providerId by rememberSaveable(host.id) { mutableStateOf<String?>(null) }
    val preferred = available.firstOrNull { it.provider.id == current?.providerId && it.model.id == current?.modelId }
        ?: available.firstOrNull { it.provider.id == current?.providerId }
    val preferredId = preferred?.id ?: chatChoice?.id?.takeIf { activeChat?.oauthConfig != null } ?: choices.firstOrNull()?.id
    val choice = choices.firstOrNull { it.id == providerId } ?: choices.firstOrNull { it.id == preferredId }
    val selected = available.firstOrNull { it.id == choice?.id }
    val conversationMode = chatChoice != null && choice == chatChoice
    var inConversation by remember(host.id, chatChoice?.id) { mutableStateOf(false) }
    var pendingModel by remember(host.id) { mutableStateOf<LiveModel?>(null) }
    val tasks = remember(context) { QuickTaskStore(context) }
    val inboxFlow = remember(tasks) {
        tasks.library.catch {
            Logger.w("MuseLive", "Could not read call materials (${it.javaClass.simpleName})")
            emit(QuickTaskLibrary())
        }
    }
    val inbox by inboxFlow.collectAsStateWithLifecycle(initialValue = null)
    val materials = remember(inbox) { inbox?.materials.orEmpty().filter { it.text.isNotBlank() }.take(8) }
    var materialId by rememberSaveable(host.id) { mutableStateOf<String?>(null) }
    val guide = remember(context) { SpeechGuideStore.of(context) }
    val controller = host.session
    val state by controller.state.collectAsStateWithLifecycle()
    val background by host.background.collectAsStateWithLifecycle()
    val projection by LiveProjectionService.frames.state.collectAsStateWithLifecycle()
    val share = projection?.takeIf { it.owner == host.id && !it.failed }
    var projectionRequest by rememberSaveable(host.id) { mutableStateOf<LiveShareMode?>(null) }
    var microphoneRequest by remember(host.id) { mutableStateOf<String?>(null) }
    var requestedMaterial by remember(host.id) { mutableStateOf<String?>(null) }
    var microphoneApproved by remember(host.id) { mutableStateOf(false) }
    var microphoneDenied by rememberSaveable(host.id) { mutableStateOf(false) }
    var microphoneNeedsSettings by rememberSaveable(host.id) { mutableStateOf(false) }
    var savingUtterance by remember(host.id) { mutableStateOf(false) }

    fun microphoneGranted() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    LifecycleResumeEffect(host.id) {
        if (microphoneGranted()) {
            microphoneDenied = false
            microphoneNeedsSettings = false
        }
        onPauseOrDispose {}
    }

    fun start(provider: ProviderConfig, modelId: String, material: String?) {
        val character = viewModel.state.value.currentAssistant
        val instructions = listOf(
            character?.roleProfile()?.spokenInstructions().orEmpty(),
            SpeechGuidePolicy.instruction(guide.snapshot.value),
        ).filter(String::isNotBlank).joinToString("\n\n")
        host.start(
            provider,
            modelId,
            viewModel.messages.value,
            instructions,
            material,
            character?.roleVoiceSettings()?.live.orEmpty(),
        )
    }

    val requestAudio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (microphoneRequest != null) {
            if (granted) {
                microphoneApproved = true
            } else {
                microphoneRequest = null
                requestedMaterial = null
                pendingModel = null
                microphoneDenied = true
                microphoneNeedsSettings = context.findActivity()?.let { activity ->
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
                } == true
            }
        }
    }
    LaunchedEffect(microphoneApproved, providers, inbox, requestedMaterial) {
        if (!microphoneApproved || providers == null) return@LaunchedEffect
        val selection = resolveCallMaterial(inbox, requestedMaterial)
        if (selection == CallMaterial.Loading) return@LaunchedEffect
        val target = pendingModel
        try {
            if (selection == CallMaterial.Missing) {
                if (materialId == requestedMaterial) materialId = null
                MuseToast.show(localizedResources.getString(R.string.quick_task_inbox_material_unavailable))
            } else if (target != null && selection is CallMaterial.Ready && target.id == microphoneRequest &&
                selected?.id == target.id && microphoneGranted()
            ) {
                val authenticated = settings.prepareProviderForRequest(target.provider)
                lifecycle.withResumed {
                    if (microphoneGranted() && microphoneRequest == target.id &&
                        authenticated.liveRequest(target.model.id) != null
                    ) {
                        start(authenticated, target.model.id, selection.text)
                    } else {
                        MuseToast.show(localizedResources.getString(R.string.live_access_error))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MuseToast.show(localizedResources.getString(R.string.live_access_error))
        } finally {
            microphoneApproved = false
            microphoneRequest = null
            pendingModel = null
            requestedMaterial = null
        }
    }
    val requestScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val mode = projectionRequest
        projectionRequest = null
        host.finishProjection(mode, result.data.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            permissionScope.launch { lifecycle.withResumed { host.setBackground(true) } }
        } else {
            host.backgroundDenied()
        }
    }

    fun openAppSettings() {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }

    val startCall = startCall@{
        if (microphoneRequest != null) return@startCall
        if (conversationMode) {
            if (viewModel.modelPickerSelection(viewModel.state.value).current == current) inConversation = true
            return@startCall
        }
        val provider = selected ?: return@startCall
        // 第一次拨电话先检查能否接通：模型必须能流式输出，否则不进入空白通话。
        if (!SpeechProviderResolver.supportsStreamingCall(provider.provider)) {
            MuseToast.show(localizedResources.getString(R.string.live_call_model_not_streaming))
            return@startCall
        }
        pendingModel = provider
        microphoneRequest = provider.id
        requestedMaterial = materialId
        if (microphoneGranted()) {
            microphoneApproved = true
        } else {
            requestAudio.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val startSharing: (LiveShareMode) -> Unit = shareScreen@{ mode ->
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            controller.report(LiveFailure.SCREEN)
            return@shareScreen
        }
        if (!host.beginProjection()) return@shareScreen
        projectionRequest = mode
        try {
            requestScreen.launch(manager.createScreenCaptureIntent())
        } catch (error: Exception) {
            Logger.w("MuseLive", "Could not open screen sharing consent (${error.javaClass.simpleName})")
            projectionRequest = null
            host.finishProjection(null, null)
        }
    }
    val saveUtterance: (String) -> Unit = save@{ text ->
        if (savingUtterance || !voiceConversationMatches(viewModel.state.value, origin)) return@save
        savingUtterance = true
        viewModel.livePersistenceScope.launch {
            try {
                val saved = tasks.captureMaterial(
                    QuickTaskInput.Content(text),
                    System.currentTimeMillis(),
                    origin.restoreGeneration,
                    origin.sessionId,
                )
                if (saved == null) controller.report(LiveFailure.STORAGE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("MuseLive", "Could not save a call utterance (${error.javaClass.simpleName})")
                controller.report(LiveFailure.STORAGE)
            } finally {
                savingUtterance = false
            }
        }
    }

    LaunchedEffect(state.failure) {
        if (state.failure == LiveFailure.SCREEN) projectionRequest = null
    }
    val duration = callDuration(state.connectedAt.takeIf { state.connected })
    val savedCaption = savedCallCaption(inbox, origin.sessionId, state.userCaption)
    val providerIssue = liveProviderIssue(
        providers = providers,
        selected = selected?.provider ?: activeChat.takeIf { conversationMode },
        streamingModelAvailable = conversationMode || selected != null,
    )
    Dialog(
        onDismissRequest = { if (inConversation) host.hangUp() else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        if (inConversation && conversationMode) {
            io.zer0.muse.ui.speech.VoiceConversationMode(onClose = host::hangUp, viewModel = viewModel, origin = origin)
            return@Dialog
        }
        LiveConversationScreen(
            assistant = chat.currentAssistant,
            state = state,
            duration = duration,
            setup = LiveCallSetup(
                providers = choices,
                providerId = choice?.id,
                conversationMode = conversationMode,
                materials = materials.map { LiveCallChoice(it.id, it.label) },
                materialId = materialId,
                providerIssue = providerIssue,
                microphoneDenied = microphoneDenied,
                microphoneNeedsSettings = microphoneNeedsSettings,
                offerDictationFallback = providerIssue != null && providerIssue != R.string.live_call_provider_loading,
            ),
            actions = LiveCallActions(
                minimize = onClose,
                hangUp = host::hangUp,
                start = startCall,
                openProviderSettings = onOpenProviderSettings,
                openAppSettings = ::openAppSettings,
                chooseProvider = { if (microphoneRequest == null) providerId = it },
                chooseMaterial = { materialId = it },
                mute = controller::mute,
                chooseRoute = controller::selectRoute,
                changeMode = controller::changeInputMode,
                manualDown = controller::manualDown,
                manualUp = controller::manualUp,
                manualCancel = controller::manualCancel,
                interrupt = controller::interrupt,
                share = startSharing,
                stopSharing = host::stopProjection,
                setBackground = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        host.setBackground(enabled)
                    }
                },
                saveUtterance = saveUtterance,
                approve = controller::approve,
                openReceipt = { QuickTaskActivity.open(context, it) },
                startDictation = {
                    // 听写退路：退出通话后启用输入框的语音听写（结果进可编辑草稿，不自动发送）。
                    host.hangUp()
                    viewModel.startStreamingAsr()
                },
            ),
            modifier = Modifier.safeDrawingPadding(),
            share = share,
            requestingShare = projectionRequest != null,
            background = background,
            savedUtterance = savedCaption,
            savingUtterance = savingUtterance,
        )
    }
}

internal sealed interface CallMaterial {
    data object Loading : CallMaterial
    data object Missing : CallMaterial
    data class Ready(val text: String?) : CallMaterial
}

internal fun resolveCallMaterial(inbox: QuickTaskLibrary?, requestedId: String?): CallMaterial {
    if (requestedId == null) return CallMaterial.Ready(null)
    if (inbox == null) return CallMaterial.Loading
    // 授权期间有新材料入库时，已选项可能移出首页的八条预览。
    val match = inbox.materials.firstOrNull { it.id == requestedId && it.text.isNotBlank() }
    return if (match == null) CallMaterial.Missing else CallMaterial.Ready(match.text)
}

internal fun savedCallCaption(inbox: QuickTaskLibrary?, sessionId: String, caption: String): String {
    val saved = inbox?.materials.orEmpty().any {
        it.chatSessionId == sessionId && !it.fromFile && it.matchesSource(caption)
    }
    return if (saved) caption else ""
}

internal fun liveProviderIssue(
    providers: List<ProviderConfig>?,
    selected: ProviderConfig?,
    streamingModelAvailable: Boolean = true,
    ttsReady: Boolean = true,
): Int? {
    if (providers == null) return R.string.live_call_provider_loading
    if (selected != null) {
        // 拨号前预检与回退契约共用同一份判定，避免界面与契约各算一套。
        val readiness = io.zer0.muse.ui.speech.evaluateLiveCallReadiness(
            io.zer0.muse.ui.speech.LiveCallReadinessInput(
                entryExposedToUser = true,
                bidirectionalStreamingReady = true,
                micPermissionGranted = true,
                networkAvailable = true,
                cloudAudioUploadApproved = true,
                streamingModelConfigured = streamingModelAvailable,
                ttsReady = ttsReady,
            ),
        )
        return when {
            io.zer0.muse.ui.speech.LiveCallMissingPrerequisite.STREAMING_MODEL_UNAVAILABLE in readiness.missingPrerequisites ->
                R.string.live_call_model_not_streaming
            io.zer0.muse.ui.speech.LiveCallMissingPrerequisite.TTS_UNAVAILABLE in readiness.missingPrerequisites ->
                R.string.live_call_tts_unavailable
            else -> null
        }
    }
    return if (providers.none { it.callModels().isNotEmpty() }) {
        R.string.live_call_provider_disabled
    } else {
        R.string.live_call_provider_key
    }
}

@Composable
private fun callDuration(connectedAt: Long?): String? {
    var seconds by remember(connectedAt) { mutableStateOf(0L) }
    LaunchedEffect(connectedAt) {
        if (connectedAt == null) return@LaunchedEffect
        while (true) {
            val elapsed = (SystemClock.elapsedRealtime() - connectedAt).coerceAtLeast(0L)
            seconds = elapsed / 1000L
            delay(1000L - elapsed % 1000L)
        }
    }
    return connectedAt?.let { DateUtils.formatElapsedTime(seconds) }
}
