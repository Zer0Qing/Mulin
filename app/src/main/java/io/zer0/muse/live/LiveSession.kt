package io.zer0.muse.live

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.CallSpeaker
import io.zer0.ai.core.CallTranscriptTurn
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.muse.diagnostics.WorkflowCode
import io.zer0.muse.diagnostics.WorkflowKind
import io.zer0.muse.diagnostics.WorkflowSource
import io.zer0.muse.diagnostics.WorkflowStage
import io.zer0.muse.diagnostics.WorkflowTraceRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

internal enum class LivePhase { IDLE, CONNECTING, LISTENING, THINKING, SPEAKING, FAILED }
internal enum class LiveFailure { CONNECTION, ACCESS, AUDIO, STORAGE, SCREEN, BACKGROUND }

internal data class LiveApproval(val call: String, val id: String, val checklist: LiveChecklist, val source: String)

internal data class LiveCaption(val id: String, val text: String, val isUser: Boolean, val interrupted: Boolean = false)

internal data class LiveState(
    val phase: LivePhase = LivePhase.IDLE,
    val failure: LiveFailure? = null,
    val providerName: String = "",
    val muted: Boolean = false,
    val handsFree: Boolean = true,
    val recording: Boolean = false,
    val userCaption: String = "",
    val shortRecording: Boolean = false,
    val caption: String = "",
    val captions: List<LiveCaption> = emptyList(),
    val connectedAt: Long? = null,
    val route: LiveRoute? = null,
    val routes: Set<LiveRoute> = emptySet(),
    val routeFailed: Boolean = false,
    val approval: LiveApproval? = null,
    val saving: Boolean = false,
    val receipt: String? = null,
) {
    val connected: Boolean get() = phase in setOf(LivePhase.LISTENING, LivePhase.THINKING, LivePhase.SPEAKING)
}

internal fun LiveState.connecting(providerName: String): LiveState = LiveState(
    phase = LivePhase.CONNECTING,
    providerName = providerName,
    muted = phase == LivePhase.FAILED && muted,
    handsFree = phase != LivePhase.FAILED || handsFree,
)

internal fun LiveState.allowsMicrophone() = !muted && (handsFree || recording)

internal fun liveId(owner: String, kind: String, remote: String): String =
    UUID.nameUUIDFromBytes("muse-live:$owner:$kind:$remote".toByteArray(Charsets.UTF_8)).toString()

internal class LiveSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val persistScope: CoroutineScope,
    private val isCurrent: () -> Boolean,
    private val screenForTurn: () -> String?,
    private val storeReceipt: suspend (CallReceipt) -> Boolean,
    private val storeApproval: suspend (LiveApproval) -> Unit,
) {
    private val ui = MutableStateFlow(LiveState())
    val state = ui.asStateFlow()
    private var current: Connection? = null

    fun start(provider: ProviderConfig, history: List<UIMessage>, instructions: String, material: String? = null, voice: String = "") {
        if (!isCurrent() || !provider.isLiveProvider()) return
        val source = if (ui.value.phase == LivePhase.FAILED) WorkflowSource.LIVE_RECONNECT else WorkflowSource.LIVE_START
        if (current != null) return
        val link = Connection(WorkflowTraceRecorder.shared.start(WorkflowKind.LIVE, source))
        link.instructions = instructions.take(16_000)
        link.voice = voice
        link.material = material?.take(8_000)
        current = link
        ui.value = ui.value.connecting(provider.displayName)
        link.history = history.asSequence().flatMap { message ->
            val receipt = message.callReceipt
            when {
                receipt != null -> receipt.turns.asSequence().map { turn ->
                    val role = if (turn.role == CallSpeaker.ASSISTANT) "assistant" else "user"
                    role to turn.text
                }
                message.toolCalls.isNullOrEmpty() && message.toolCallId == null && message.role in setOf(MessageRole.USER, MessageRole.ASSISTANT) -> {
                    val role = if (message.role == MessageRole.ASSISTANT) "assistant" else "user"
                    sequenceOf(role to message.content)
                }
                else -> emptySequence()
            }
        }.filter { it.second.isNotBlank() }.toList().takeLast(8)
        val request = Request.Builder().url(LiveProtocol.url)
            .header("Authorization", "Bearer ${provider.apiKey.trim()}")
            .build()
        link.eventsJob = scope.launch {
            for (event in link.events) {
                if (current !== link) return@launch
                if (!isCurrent()) {
                    stop(interrupted = true)
                    return@launch
                }
                handle(link, event)
            }
        }
        link.timeout = scope.launch {
            delay(15_000)
            if (current === link && ui.value.phase == LivePhase.CONNECTING) fail(link, LiveFailure.CONNECTION)
        }
        link.socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = publish(link, Transport.Open)
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.length <= 512_000) publish(link, Transport.Message(text)) else publish(link, Transport.Lost)
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    publish(link, Transport.Lost)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = publish(link, Transport.Lost)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val failure = if (response?.code in setOf(401, 403, 404, 429)) LiveFailure.ACCESS else LiveFailure.CONNECTION
                    publish(link, Transport.Failed(failure))
                }
            },
        )
    }

    private fun publish(link: Connection, event: Transport) {
        if (!link.events.trySend(event).isSuccess && !link.closed) {
            scope.launch { fail(link, LiveFailure.CONNECTION) }
        }
    }

    private fun handle(link: Connection, event: Transport) {
        when (event) {
            Transport.Open -> send(link, LiveProtocol.configure(ui.value.handsFree, link.instructions, link.voice))
            Transport.Lost -> fail(link, LiveFailure.CONNECTION)
            is Transport.Failed -> fail(link, event.failure)
            is Transport.Message -> LiveProtocol.read(event.raw)?.let { receive(link, it) }
            is Transport.Microphone -> sendMicrophone(link, event)
        }
    }

    private fun receive(link: Connection, event: LiveEvent) {
        when (event) {
            LiveEvent.Ready -> ready(link)
            LiveEvent.Speech -> if (link.capture && canInterruptByVoice(link)) interrupt(link)
            LiveEvent.BufferCleared -> if (link.pendingClears > 0) {
                link.pendingClears--
                if (link.pendingClears == 0) {
                    link.clearTimeout?.cancel()
                    if (!link.manual.flush { sendFrame(link, it) }) return
                    if (link.awaitingCommit && !send(link, LiveProtocol.commit())) return
                }
                refreshCapture(link)
            }
            is LiveEvent.Committed -> acceptCommit(link, event)
            is LiveEvent.UserText -> {
                val position = link.userTurns.remove(event.id) ?: return
                val text = event.text.take(12_000)
                link.transcript[position] = LiveCaption(event.id, text, isUser = true)
                updateCaptions(link)
            }
            is LiveEvent.Started -> {
                if (!link.requested || link.response != null || !link.responses.add(event.response)) return
                link.requested = false
                link.response = event.response
                if (link.cancelUpcoming) {
                    link.cancelUpcoming = false
                    link.cancelled = true
                    send(link, LiveProtocol.cancel(event.response))
                }
            }
            is LiveEvent.Audio -> if (isOutput(link, event.response)) {
                val pcm = runCatching { Base64.decode(event.pcm, Base64.DEFAULT) }.getOrNull()
                if (pcm == null || !link.sound.offer(event.item, pcm)) {
                    fail(link, LiveFailure.AUDIO)
                } else {
                    link.item = event.item
                    ui.value = ui.value.copy(phase = LivePhase.SPEAKING)
                }
            }
            is LiveEvent.Caption -> if (isOutput(link, event.response)) {
                val text = if (event.complete) event.text.take(16_000) else (link.captions[event.item].orEmpty() + event.text).take(16_000)
                link.captions[event.item] = text
                ui.value = ui.value.copy(caption = text)
            }
            is LiveEvent.Finished -> finishResponse(link, event)
            is LiveEvent.Error -> when (event.code) {
                "input_audio_buffer_commit_empty" -> if (link.awaitingCommit) clearInput(link) else Unit
                "response_cancel_not_active" -> Unit
                else -> fail(link, LiveFailure.CONNECTION)
            }
        }
    }

    private fun acceptCommit(link: Connection, event: LiveEvent.Committed) {
        if (link.suspended || ui.value.muted || link.pendingClears > 0 || !link.awaitingCommit && !link.capture) return
        if (!link.commits.add(event.id)) return
        link.awaitingCommit = false
        link.userTurns[event.id] = link.transcript.size
        link.transcript.add(LiveCaption(event.id, "", isUser = true))
        ask(link, withScreen = true, turn = event.id)
    }

    private fun ready(link: Connection) {
        if (link.ready) return
        link.ready = true
        link.timeout?.cancel()
        for ((role, text) in link.history) {
            if (!send(link, LiveProtocol.text(role, text.take(1_200)))) return
        }
        link.history = emptyList()
        val material = link.material
        link.material = null
        if (material != null && !send(link, LiveProtocol.material(material))) return
        if (!link.suspended && !link.sound.acquireFocus()) {
            fail(link, LiveFailure.AUDIO)
            return
        }
        link.connectionRecorded = true
        link.connectedAt = SystemClock.elapsedRealtime()
        link.startedAt = System.currentTimeMillis()
        ui.value = ui.value.copy(phase = LivePhase.LISTENING, connectedAt = link.connectedAt)
        link.trace.record(WorkflowStage.CONNECT)
        refreshCapture(link)
    }

    private fun sendMicrophone(link: Connection, event: Transport.Microphone) {
        if (!link.capture || link.captureGeneration != event.capture) return
        val playback = event.audio.interruptPlayback
        if (playback != null) {
            val active = link.sound.audiblePlayback()
            if (active != null && active != playback) return
            if (active == playback && canInterruptByVoice(link)) interrupt(link, playback)
        }
        for (pcm in event.audio.frames) {
            if (link.pendingClears > 0) {
                if (!link.manual.buffer(pcm)) {
                    fail(link, LiveFailure.CONNECTION)
                    return
                }
            } else if (!sendFrame(link, pcm)) return
            link.byteCount = (link.byteCount + pcm.size).coerceAtMost(LIVE_SAMPLE_RATE * 2)
        }
    }

    private fun sendFrame(link: Connection, pcm: ByteArray) =
        send(link, LiveProtocol.microphone(Base64.encodeToString(pcm, Base64.NO_WRAP)))

    private fun clearInput(link: Connection): Boolean {
        link.manual.clear()
        link.awaitingCommit = false
        link.pendingClears++
        refreshCapture(link)
        if (link.pendingClears == 1) {
            link.clearTimeout = scope.launch {
                // 静音期间远端清空可能迟到：只有非静音状态才把超时当网络错误。
                var waited = 0L
                while (link.pendingClears > 0 && ui.value.muted && waited < MUTED_CLEAR_WAIT_MS) {
                    delay(1_000)
                    waited += 1_000
                }
                if (link.pendingClears > 0 && !ui.value.muted) fail(link, LiveFailure.CONNECTION)
            }
        }
        return send(link, LiveProtocol.clear())
    }

    fun mute() = setMuted(!ui.value.muted)

    fun setMuted(muted: Boolean) {
        val link = current ?: return
        if (ui.value.muted == muted) return
        ui.value = ui.value.copy(muted = muted, recording = false)
        if (muted) clearInput(link) else refreshCapture(link)
    }

    fun changeInputMode() {
        val link = current ?: return
        if (!ui.value.connected || link.requested || link.awaitingCommit || link.response != null || link.item != null ||
            ui.value.recording || link.suspended
        ) {
            return
        }
        ui.value = ui.value.copy(handsFree = !ui.value.handsFree, shortRecording = false)
        if (clearInput(link)) send(link, LiveProtocol.changeTurnMode(ui.value.handsFree))
    }

    fun manualDown(): Boolean {
        val link = current ?: return false
        if (!ui.value.connected || ui.value.handsFree || ui.value.muted || ui.value.recording || link.suspended || link.awaitingCommit) return false
        interrupt(link)
        link.byteCount = 0
        if (link.pendingClears == 0 && !clearInput(link)) return false
        ui.value = ui.value.copy(recording = true, shortRecording = false)
        refreshCapture(link)
        return current === link && ui.value.recording
    }

    fun manualUp() {
        finishManual(commit = true)
    }

    fun manualCancel() {
        finishManual(commit = false)
    }

    private fun finishManual(commit: Boolean) {
        val link = current ?: return
        if (!ui.value.recording) return
        ui.value = ui.value.copy(recording = false)
        refreshCapture(link)
        if (commit && link.byteCount >= LIVE_SAMPLE_RATE * 2 * 110 / 1_000) {
            link.awaitingCommit = true
            if (link.pendingClears == 0) send(link, LiveProtocol.commit())
        } else {
            ui.value = ui.value.copy(shortRecording = commit)
            clearInput(link)
        }
    }

    fun pauseForProjection() {
        val link = current ?: return
        link.suspended = true
        ui.value = ui.value.copy(recording = false)
        if (!clearInput(link)) return
        interrupt(link)
        link.sound.stopCapture()
    }

    fun resumeAfterProjection() {
        val link = current ?: return
        link.suspended = false
        if (link.ready && !link.sound.acquireFocus()) {
            fail(link, LiveFailure.AUDIO)
            return
        }
        refreshCapture(link)
    }

    private fun refreshCapture(link: Connection) {
        val value = ui.value
        val shouldCapture = link.ready && !link.closed && !link.suspended && value.allowsMicrophone() &&
            (!value.handsFree || link.pendingClears == 0)
        if (link.capture == shouldCapture) return
        val capture = ++link.captureGeneration
        link.capture = shouldCapture
        if (shouldCapture) {
            link.sound.startRecording(value.handsFree) { audio -> publish(link, Transport.Microphone(capture, audio)) }
        } else {
            link.sound.stopRecording()
        }
    }

    fun selectRoute(route: LiveRoute) {
        current?.sound?.selectRoute(route)
    }

    fun interrupt() {
        current?.let { interrupt(it) }
    }

    private fun canInterruptByVoice(link: Connection): Boolean {
        val state = ui.value
        return state.handsFree && !state.muted && !link.suspended &&
            (link.item != null || link.response != null && !link.cancelled || link.requested && !link.cancelUpcoming)
    }

    private fun interrupt(link: Connection, expectedPlayback: Long? = null) {
        val heard = if (expectedPlayback != null) {
            link.sound.interrupt(expectedPlayback) ?: return
        } else {
            link.item?.let { link.sound.interrupt() }
        }
        link.pendingQuestion = false
        link.pendingScreen = false
        link.pendingScreenOnly = false
        link.pendingTurn = null
        val interruptedItem = link.item
        link.item = null
        val response = link.response
        if (response != null && !link.cancelled) {
            link.cancelled = true
            send(link, LiveProtocol.cancel(response))
        } else if (link.requested) {
            link.cancelUpcoming = true
        }
        heard?.let { (item, duration) -> send(link, LiveProtocol.truncate(item, duration)) }
        if (interruptedItem != null && heard != null && heard.second > 0) {
            link.transcript.add(LiveCaption(interruptedItem.id, "", isUser = false, interrupted = true))
            updateCaptions(link)
        }
        link.captions.clear()
        if (current === link) ui.value = ui.value.copy(phase = LivePhase.LISTENING, caption = "")
    }

    private fun isOutput(link: Connection, response: String): Boolean = link.response == response && !link.cancelled && !link.suspended

    private fun ask(link: Connection, withScreen: Boolean, turn: String? = null, screenOnly: Boolean = false) {
        if (link.suspended) return
        if (link.response != null || link.requested || link.item != null || link.approvals.isNotEmpty() || ui.value.saving) {
            link.pendingQuestion = true
            link.pendingScreen = link.pendingScreen || withScreen
            link.pendingScreenOnly = link.pendingScreenOnly || screenOnly
            if (turn != null) link.pendingTurn = turn
            return
        }
        link.pendingQuestion = false
        link.pendingScreen = false
        link.pendingScreenOnly = false
        link.pendingTurn = null
        if (withScreen) {
            val screen = screenForTurn()
            if (screen == null && screenOnly && turn == null) {
                report(LiveFailure.SCREEN)
                return
            }
            if (screen != null && !send(link, LiveProtocol.screen(screen))) return
        }
        link.responseTurn = turn
        link.requested = true
        link.requestedAudioAt = SystemClock.elapsedRealtime()
        link.captions.clear()
        ui.value = ui.value.copy(phase = LivePhase.THINKING, caption = "")
        send(link, LiveProtocol.respond())
    }

    fun requestScreenReply() {
        val link = current ?: return
        if (link.ready && !link.suspended) ask(link, withScreen = true, screenOnly = true)
    }

    private fun finishResponse(link: Connection, event: LiveEvent.Finished) {
        if (link.response != event.response) return
        val completed = !link.cancelled && event.completed && !link.suspended
        link.response = null
        link.cancelled = false
        if (completed) {
            var declined = false
            for (tool in event.calls) {
                if (!link.calls.add(tool.id)) continue
                val proposal = LiveChecklist.parse(tool.arguments)?.takeIf { tool.name == LIVE_CHECKLIST }
                if (proposal != null && link.approvals.size < 4) {
                    val source = link.responseTurn?.let { turn -> link.transcript.firstOrNull { it.id == turn }?.text }.orEmpty()
                    link.approvals.addLast(LiveApproval(tool.id, liveId(link.id, "checklist", tool.id), proposal, source))
                } else {
                    if (!send(link, LiveProtocol.toolResult(tool.id, false))) return
                    declined = true
                }
            }
            if (declined && link.approvals.isEmpty()) link.pendingQuestion = true
            ui.value = ui.value.copy(approval = link.approvals.firstOrNull())
            val item = link.item
            if (item != null) {
                if (!link.sound.seal(item)) fail(link, LiveFailure.AUDIO)
                return
            }
        } else if (link.item != null) {
            interrupt(link)
        }
        settled(link)
    }

    private fun drained(link: Connection, item: LiveAudioItem, played: Boolean) {
        if (current !== link || link.item != item) return
        link.item = null
        val text = link.captions.remove(item).orEmpty()
        if (played && text.isNotBlank()) {
            link.transcript.add(LiveCaption(item.id, text, isUser = false))
            updateCaptions(link)
        } else if (!played) {
            link.transcript.add(LiveCaption(item.id, "", isUser = false, interrupted = true))
            updateCaptions(link)
        }
        ui.value = ui.value.copy(caption = "")
        settled(link)
    }

    private fun settled(link: Connection) {
        if (current !== link) return
        ui.value = ui.value.copy(phase = LivePhase.LISTENING)
        if (link.pendingQuestion) ask(link, link.pendingScreen, link.pendingTurn, link.pendingScreenOnly)
    }

    fun approve(expected: LiveApproval, accepted: Boolean) {
        val link = current ?: return
        if (link.approvals.firstOrNull() != expected || ui.value.saving || !isCurrent()) return
        if (!accepted) {
            finishApproval(link, expected, false)
            return
        }
        ui.value = ui.value.copy(saving = true)
        link.approvalWrite = persistScope.launch {
            try {
                storeApproval(expected)
                link.outputs.add(CallOutput(expected.id, expected.checklist.title, expected.checklist.items))
                if (current === link) {
                    ui.value = ui.value.copy(receipt = expected.id, saving = false)
                    finishApproval(link, expected, true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("MuseLive", "Live checklist write failed (${error.javaClass.simpleName})")
                if (current === link) {
                    ui.value = ui.value.copy(saving = false)
                    report(LiveFailure.STORAGE)
                }
            }
        }
    }

    private fun finishApproval(link: Connection, approval: LiveApproval, accepted: Boolean) {
        link.approvals.removeFirst()
        ui.value = ui.value.copy(approval = link.approvals.firstOrNull())
        if (send(link, LiveProtocol.toolResult(approval.call, accepted)) && link.approvals.isEmpty()) {
            ask(link, link.pendingScreen, link.pendingTurn, link.pendingScreenOnly)
        }
    }

    private fun updateCaptions(link: Connection) {
        if (current !== link) return
        ui.value = ui.value.copy(
            captions = link.transcript.filter { it.interrupted || it.text.isNotBlank() }.takeLast(100),
            userCaption = latestUserCaption(link.transcript),
        )
    }

    fun report(problem: LiveFailure) {
        ui.value = ui.value.copy(failure = problem)
    }

    private fun fail(link: Connection, problem: LiveFailure) {
        if (current !== link) return
        val stage = if (link.connectionRecorded) WorkflowStage.SESSION else WorkflowStage.CONNECT
        val code = when (problem) {
            LiveFailure.ACCESS -> WorkflowCode.ACCESS_DENIED
            LiveFailure.CONNECTION -> WorkflowCode.CONNECTION_LOST
            LiveFailure.AUDIO -> WorkflowCode.AUDIO_FAILED
            LiveFailure.STORAGE, LiveFailure.SCREEN, LiveFailure.BACKGROUND -> WorkflowCode.FAILED
        }
        link.trace.record(stage, code)
        link.connectionRecorded = true
        stop(interrupted = true)
        ui.value = ui.value.copy(phase = LivePhase.FAILED, failure = problem)
    }

    fun endOutsideApp() {
        current?.let { fail(it, LiveFailure.BACKGROUND) }
    }

    fun stop(interrupted: Boolean = false) {
        val link = current ?: return
        val stopping = SystemClock.elapsedRealtime()
        current = null
        if (!link.connectionRecorded) link.trace.record(WorkflowStage.CONNECT, WorkflowCode.CANCELLED)
        link.closed = true
        link.capture = false
        link.manual.clear()
        link.socket?.cancel()
        link.sound.close { released ->
            link.trace.record(
                WorkflowStage.RELEASE_AUDIO,
                if (released) WorkflowCode.OK else WorkflowCode.AUDIO_FAILED,
                fromMillis = stopping,
            )
        }
        link.events.close()
        link.eventsJob?.cancel()
        link.timeout?.cancel()
        link.clearTimeout?.cancel()
        saveReceipt(link, stopping, interrupted)
        ui.value = ui.value.copy(phase = LivePhase.IDLE, approval = null, saving = false, recording = false, connectedAt = null)
    }

    fun close(interrupted: Boolean = false) = stop(interrupted)

    private fun saveReceipt(link: Connection, stopping: Long, interrupted: Boolean) {
        val connected = link.connectedAt ?: return
        val started = link.startedAt
        val turns = link.transcript.asSequence().filter { it.text.isNotBlank() }.map {
            CallTranscriptTurn(if (it.isUser) CallSpeaker.USER else CallSpeaker.ASSISTANT, it.text)
        }.toList()
        persistScope.launch {
            try {
                link.approvalWrite?.join()
                val receipt = CallReceipt(
                    callId = Uuid.parse(link.id),
                    startedAt = started,
                    endedAt = started + (stopping - connected).coerceAtLeast(0),
                    status = if (interrupted) CallReceiptStatus.INTERRUPTED else CallReceiptStatus.COMPLETED,
                    turns = turns,
                    outputs = link.outputs.toList(),
                )
                if (!storeReceipt(receipt) && current == null && isCurrent()) report(LiveFailure.STORAGE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("MuseLive", "Live receipt write failed (${error.javaClass.simpleName})")
                if (current == null && isCurrent()) report(LiveFailure.STORAGE)
            }
        }
    }

    private fun send(link: Connection, payload: String): Boolean {
        if (current !== link) return false
        val socket = link.socket
        val sent = socket != null && socket.queueSize() < MAX_SOCKET_QUEUE && socket.send(payload)
        if (!sent) fail(link, LiveFailure.CONNECTION)
        return sent
    }

    private inner class Connection(val trace: WorkflowTraceRecorder.Span) {
        val id = UUID.randomUUID().toString()
        val events = Channel<Transport>(96)
        val sound = LiveAudio(
            context,
            scope,
            failed = { scope.launch { fail(this@Connection, LiveFailure.AUDIO) } },
            routeChanged = { route, choices, failed ->
                if (current === this) ui.value = ui.value.copy(route = route, routes = choices, routeFailed = failed)
            },
            audible = { item ->
                val requestedAt = requestedAudioAt
                if (current === this && !closed && this.item == item && !firstAudioRecorded && requestedAt != null) {
                    firstAudioRecorded = true
                    trace.record(WorkflowStage.FIRST_AUDIO, fromMillis = requestedAt)
                }
            },
            drained = { id, played -> scope.launch { drained(this@Connection, id, played) } },
        )
        val commits = mutableSetOf<String>()
        val userTurns = mutableMapOf<String, Int>()
        val transcript = mutableListOf<LiveCaption>()
        val outputs = mutableListOf<CallOutput>()
        val responses = mutableSetOf<String>()
        val calls = mutableSetOf<String>()
        val approvals = ArrayDeque<LiveApproval>()
        var history = emptyList<Pair<String, String>>()
        var instructions = ""
        var voice = ""
        var material: String? = null
        var eventsJob: Job? = null
        var timeout: Job? = null
        var clearTimeout: Job? = null
        var approvalWrite: Job? = null

        @Volatile var socket: WebSocket? = null

        @Volatile var closed = false
        var capture = false
        var captureGeneration = 0L
        val manual = ManualAudioBuffer()
        var pendingClears = 0
        var awaitingCommit = false
        var suspended = false
        var byteCount = 0
        var ready = false
        var connectionRecorded = false
        var connectedAt: Long? = null
        var startedAt = 0L
        var firstAudioRecorded = false
        var requestedAudioAt: Long? = null
        var item: LiveAudioItem? = null
        var response: String? = null
        var requested = false
        var cancelled = false
        var cancelUpcoming = false
        var pendingQuestion = false
        var pendingScreen = false
        var pendingScreenOnly = false
        var pendingTurn: String? = null
        var responseTurn: String? = null
        val captions = mutableMapOf<LiveAudioItem, String>()
    }

    private sealed interface Transport {
        data object Open : Transport
        data object Lost : Transport
        data class Failed(val failure: LiveFailure) : Transport
        data class Message(val raw: String) : Transport
        data class Microphone(val capture: Long, val audio: LiveCapturedAudio) : Transport
    }

    private companion object {
        const val MAX_SOCKET_QUEUE = 512 * 1_024L
        const val MUTED_CLEAR_WAIT_MS = 90_000L
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}

internal fun ProviderConfig.isLiveProvider(): Boolean = enabled && !hiddenFromSettings &&
    apiKey.isNotBlank() && apiKey.trim().all { it in '!'..'~' } && LiveProtocol.isOfficialEndpoint(baseUrl)

internal fun latestUserCaption(history: List<LiveCaption>) = history.lastOrNull { it.isUser && it.text.isNotBlank() }?.text.orEmpty()

/** 远端清空确认最多等五秒，超时或丢弃时不能把帧带到下一轮。 */
internal class ManualAudioBuffer {
    private val frames = ArrayDeque<ByteArray>()
    private var bytes = 0

    fun buffer(frame: ByteArray): Boolean {
        if (frame.size > LIVE_SAMPLE_RATE * 2 * 5 - bytes) return false
        frames.addLast(frame.copyOf())
        bytes += frame.size
        return true
    }

    fun flush(send: (ByteArray) -> Boolean): Boolean {
        while (frames.isNotEmpty()) {
            val frame = frames.removeFirst()
            bytes -= frame.size
            if (!send(frame)) return false
        }
        return true
    }

    fun clear() {
        frames.clear()
        bytes = 0
    }
}
