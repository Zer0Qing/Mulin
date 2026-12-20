package io.zer0.muse.live

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.quicktask.QuickTaskAction
import io.zer0.muse.quicktask.QuickTaskDraft
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskInput
import io.zer0.muse.quicktask.QuickTaskReceipt
import io.zer0.muse.quicktask.QuickTaskStatus
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.speech.VoiceConversationOrigin
import io.zer0.muse.ui.speech.voiceConversationMatches
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

internal enum class LiveBackground { OFF, STARTING, ACTIVE, UNAVAILABLE }

// Accessed on the main thread by the activity and the foreground service.
internal object LiveCalls {
    private val current = MutableStateFlow<LiveCallController?>(null)
    val call = current.asStateFlow()
    var visible = false
        private set

    fun open(context: Context, viewModel: ChatViewModel, origin: VoiceConversationOrigin) {
        if (!visible || !voiceConversationMatches(viewModel.state.value, origin)) return
        current.value?.let {
            it.expand()
            return
        }
        current.value = LiveCallController(context, viewModel, origin)
    }

    fun resumed() {
        visible = true
        current.value?.resumed()
    }

    fun stopped() {
        visible = false
        current.value?.stopped()
    }

    fun close(call: LiveCallController, interrupted: Boolean = false) {
        if (current.value !== call) return
        current.value = null
        call.release(interrupted)
    }

    fun forId(id: String?): LiveCallController? = current.value?.takeIf { it.id == id }
}

internal class LiveCallController(
    callContext: Context,
    val viewModel: ChatViewModel,
    val origin: VoiceConversationOrigin,
) {
    private val context = callContext.applicationContext
    val id = UUID.randomUUID().toString()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)
    private val isExpanded = MutableStateFlow(true)
    val expanded = isExpanded.asStateFlow()
    private val backgroundState = MutableStateFlow(LiveBackground.OFF)
    val background = backgroundState.asStateFlow()
    private var projectionPending = false
    private var awaitingResume = false
    private var projectionTimeout: Job? = null
    private var repliedScreenRequest = 0L
    private val tasks = QuickTaskStore(context)
    val session = LiveSession(
        context = context,
        scope = scope,
        persistScope = viewModel.livePersistenceScope,
        isCurrent = ::originMatches,
        screenForTurn = { LiveProjectionService.frameForTurn(context, id) },
        storeReceipt = { viewModel.persistLiveCallReceipt(origin, it) },
        storeApproval = { approval ->
            check(originMatches())
            val input = approval.source.ifBlank {
                (listOf(approval.checklist.title) + approval.checklist.items).joinToString("\n")
            }
            val material = QuickTaskInboxMaterial.capture(QuickTaskInput.Content(input), System.currentTimeMillis(), origin.sessionId)
            tasks.addApprovedLiveChecklist(
                QuickTaskReceipt(
                    id = approval.id,
                    action = QuickTaskAction.CHECKLIST,
                    source = material?.text.orEmpty(),
                    draft = QuickTaskDraft(approval.checklist.title, items = approval.checklist.items),
                    reminderMinutes = 0,
                    savedRuleApplied = false,
                    status = QuickTaskStatus.SAVED,
                ),
                origin.restoreGeneration,
                material,
            )
        },
    )

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            stopProjection()
            val paused = projectionPending || awaitingResume
            clearProjectionRequest()
            if (!hasBackgroundAccess()) endOutsideApp() else awaitingResume = paused
        }
    }

    init {
        ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            session.state.collect { state ->
                if (state.phase == LivePhase.IDLE || state.phase == LivePhase.FAILED) {
                    stopProjection()
                    clearProjectionRequest()
                    dropBackground()
                }
            }
        }
        scope.launch {
            LiveProjectionService.frames.state.collect { share ->
                if (share?.owner == id && share.failed) {
                    stopProjection()
                    session.report(LiveFailure.SCREEN)
                } else {
                    requestReadyFrame(share)
                }
            }
        }
        scope.launch {
            viewModel.state.collect {
                if (!originMatches()) LiveCalls.close(this@LiveCallController, interrupted = true)
            }
        }
        scope.launch {
            while (true) {
                delay(500)
                if (!originMatches()) {
                    LiveCalls.close(this@LiveCallController, interrupted = true)
                    break
                }
                if (background.value == LiveBackground.ACTIVE && !LiveCallService.notificationsAllowed(context)) backgroundDenied()
            }
        }
    }

    private fun originMatches(): Boolean {
        val state = viewModel.state.value
        return !state.isSwitchingSession && voiceConversationMatches(state, origin)
    }

    fun expand() {
        isExpanded.value = true
    }

    fun collapse() {
        when (session.state.value.phase) {
            LivePhase.IDLE, LivePhase.FAILED -> hangUp()
            else -> {
                session.manualCancel()
                isExpanded.value = false
            }
        }
    }

    fun start(provider: ProviderConfig, modelId: String, history: List<UIMessage>, instructions: String, material: String?, voice: String) {
        if (!LiveCalls.visible || !originMatches() || !liveScreenUnlocked(context)) return
        // 模型不支持流式时不得进入空白通话。
        if (!io.zer0.muse.data.SpeechProviderResolver.supportsStreamingCall(provider)) return
        if (session.state.value.phase !in setOf(LivePhase.IDLE, LivePhase.FAILED)) return
        session.start(provider, modelId, history, instructions, material, voice)
    }

    fun setBackground(enabled: Boolean) {
        if (!enabled) {
            dropBackground()
            return
        }
        if (!LiveCalls.visible || !session.state.value.connected || !originMatches() || !liveScreenUnlocked(context)) return
        if (background.value in setOf(LiveBackground.STARTING, LiveBackground.ACTIVE)) return
        if (!LiveCallService.notificationsAllowed(context)) {
            backgroundDenied()
            return
        }
        backgroundState.value = LiveBackground.STARTING
        if (!LiveCallService.start(context, id)) backgroundDenied()
    }

    fun backgroundDenied() {
        dropBackground()
        backgroundState.value = LiveBackground.UNAVAILABLE
        if (!LiveCalls.visible) endOutsideApp()
    }

    fun backgroundStarted() {
        if (background.value == LiveBackground.STARTING) backgroundState.value = LiveBackground.ACTIVE
    }

    private fun hasBackgroundAccess() = background.value == LiveBackground.ACTIVE && LiveCallService.notificationsAllowed(context)

    private fun dropBackground() {
        val previous = background.value
        if (previous == LiveBackground.STARTING || previous == LiveBackground.ACTIVE) {
            backgroundState.value = LiveBackground.OFF
            LiveCallService.stop(context)
        }
    }

    fun beginProjection(): Boolean {
        if (!LiveCalls.visible || !session.state.value.connected || projectionPending || !liveScreenUnlocked(context)) return false
        projectionPending = true
        stopProjection()
        session.pauseForProjection()
        projectionTimeout = scope.launch {
            delay(45_000)
            finishProjection(null, null)
        }
        return true
    }

    fun finishProjection(mode: LiveShareMode?, consent: Intent?) {
        if (!projectionPending) return
        clearProjectionRequest()
        if (!session.state.value.connected || !originMatches()) return
        if (mode != null && consent != null && liveScreenUnlocked(context)) {
            LiveProjectionService.start(context, id, mode, consent)
        } else {
            session.report(LiveFailure.SCREEN)
        }
        if (LiveCalls.visible) {
            session.resumeAfterProjection()
            requestReadyFrame(LiveProjectionService.frames.state.value)
        } else if (hasBackgroundAccess()) {
            awaitingResume = true
        } else {
            // Activity results can arrive just before onResume.
            awaitingResume = true
            scope.launch {
                delay(1_000)
                if (awaitingResume && !LiveCalls.visible && !hasBackgroundAccess()) endOutsideApp()
            }
        }
    }

    fun stopProjection() = LiveProjectionService.stop(context, id)

    private fun requestReadyFrame(share: LiveShareState?) {
        if (share?.owner != id || share.mode != LiveShareMode.ONCE || !share.ready || repliedScreenRequest == share.request ||
            projectionPending || awaitingResume || !liveScreenUnlocked(context)
        ) {
            return
        }
        repliedScreenRequest = share.request
        session.requestScreenReply()
    }

    private fun clearProjectionRequest() {
        projectionPending = false
        awaitingResume = false
        projectionTimeout?.cancel()
        projectionTimeout = null
    }

    fun resumed() {
        if (awaitingResume && liveScreenUnlocked(context)) {
            awaitingResume = false
            session.resumeAfterProjection()
            requestReadyFrame(LiveProjectionService.frames.state.value)
        }
        if (session.state.value.failure == LiveFailure.BACKGROUND) expand()
    }

    fun stopped() {
        session.manualCancel()
        if (!LiveProjectionService.frames.continuing(id)) stopProjection()
        if (!projectionPending && !hasBackgroundAccess()) endOutsideApp()
    }

    private fun endOutsideApp() {
        if (session.state.value.phase == LivePhase.IDLE || session.state.value.phase == LivePhase.FAILED) return
        stopProjection()
        clearProjectionRequest()
        session.endOutsideApp()
    }

    fun hangUp() {
        // 挂断电话只结束通话，不停止仍在执行的任务；若任务还在跑，明确告知用户。
        val taskStillRunning = viewModel.state.value.isStreaming || session.state.value.approval != null
        if (taskStillRunning) {
            io.zer0.muse.ui.common.feedback.MuseToast.show(context.getString(R.string.live_call_ended_task_running))
        }
        LiveCalls.close(this)
    }

    fun release(interrupted: Boolean) {
        context.unregisterReceiver(screenOff)
        stopProjection()
        clearProjectionRequest()
        dropBackground()
        session.close(interrupted)
        scope.cancel()
    }
}
