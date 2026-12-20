package io.zer0.muse.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.ComposerAudioCapture
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.voiceControlKeys
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes

@Composable
internal fun rememberComposerAudioCapture(): ComposerAudioCapture {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val speech = org.koin.compose.koinInject<io.zer0.muse.ui.speech.TtsManager>()
    val playback = org.koin.compose.koinInject<io.zer0.muse.ui.speech.VoicePlaybackController>()
    val capture = remember(context, scope, speech, playback) {
        ComposerAudioCapture(context, scope) {
            speech.stop()
            playback.stop()
        }
    }
    DisposableEffect(lifecycle, capture) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) capture.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            capture.cancel()
        }
    }
    return capture
}

private const val HOLD_DELAY_MS = 200L
private const val MAX_HOLD_MS = 120_000L

@Composable
internal fun ComposerVoiceButton(
    isRecording: Boolean,
    status: ASRStatus,
    cancelling: Boolean,
    cancelApproach: () -> Float,
    onSlide: (Boolean, Float) -> Unit,
    onStart: () -> Boolean,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tapToRecord: Boolean = false,
    tapRecording: androidx.compose.runtime.MutableState<Boolean> = remember { mutableStateOf(false) },
) {
    val haptic = LocalHapticFeedback.current
    val hint = stringResource(R.string.chat_hold_to_record_hint)
    val cancelled = stringResource(R.string.chat_cancelled)
    val startLabel = stringResource(R.string.chat_voice_start_accessible)
    val sendLabel = stringResource(R.string.chat_voice_send_accessible)
    val cancelLabel = stringResource(R.string.chat_voice_cancel_accessible)
    val start by rememberUpdatedState(onStart)
    val stop by rememberUpdatedState(onStop)
    val cancel by rememberUpdatedState(onCancel)
    val slide by rememberUpdatedState(onSlide)
    val canStart by rememberUpdatedState(enabled && !isRecording)
    val window = LocalWindowInfo.current
    val focused = window.isWindowFocused
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    var pressed by remember { mutableStateOf(false) }
    val tapMode by rememberUpdatedState(tapToRecord)

    fun canInteract(): Boolean = window.isWindowFocused && lifecycle.currentState == Lifecycle.State.RESUMED

    LaunchedEffect(isRecording, status) {
        if (!status.showsVoiceStatus(isRecording)) tapRecording.value = false
    }
    DisposableEffect(focused, lifecycleState) {
        onDispose {
            if (tapRecording.value) {
                tapRecording.value = false
                cancel()
            }
        }
    }
    fun activate(): Boolean = when {
        pressed || !canInteract() -> false
        tapRecording.value -> {
            tapRecording.value = false
            stop()
            true
        }
        canStart -> start().also { tapRecording.value = it }
        else -> false
    }

    fun cancelRecording(): Boolean {
        if (!tapRecording.value) return false
        tapRecording.value = false
        cancel()
        return true
    }

    val activateTap by rememberUpdatedState(::activate)
    androidx.activity.compose.BackHandler(enabled = tapRecording.value) { cancelRecording() }
    LaunchedEffect(tapRecording.value) {
        if (tapRecording.value) {
            kotlinx.coroutines.delay(MAX_HOLD_MS)
            cancelRecording()
        }
    }
    val busy = status == ASRStatus.Connecting || status == ASRStatus.Reconnecting || status == ASRStatus.Stopping
    val capturing = status == ASRStatus.Listening
    val label = stringResource(
        when {
            cancelling -> R.string.voice_release_to_cancel
            status == ASRStatus.Connecting -> R.string.voice_connecting
            status == ASRStatus.Reconnecting -> R.string.voice_reconnecting
            status == ASRStatus.Stopping -> R.string.chat_recognizing_cd
            tapRecording.value -> R.string.chat_voice_send_accessible
            capturing -> R.string.chat_recording_cd
            tapToRecord -> R.string.chat_voice_start_accessible
            else -> R.string.chat_hold_to_record_cd
        },
    )
    Box(
        modifier = modifier.size(MuseIconSizes.touchTarget)
            .semantics {
                role = Role.Button
                contentDescription = label
                if (enabled || tapRecording.value) {
                    onClick(if (tapRecording.value) sendLabel else startLabel) { activate() }
                } else {
                    disabled()
                }
                if (tapRecording.value) {
                    customActions = listOf(CustomAccessibilityAction(cancelLabel) { cancelRecording() })
                }
            }
            .voiceControlKeys(::activate, ::cancelRecording)
            .pointerInput(focused, lifecycleState) {
                if (!focused || lifecycleState != Lifecycle.State.RESUMED) return@pointerInput
                detectVoiceHold(
                    tapMode = { tapRecording.value || tapMode },
                    onToggle = { wasRecording ->
                        if (wasRecording == tapRecording.value && activateTap()) MuseHaptics.light(haptic)
                    },
                    recording = { tapRecording.value },
                    canStart = { canStart && !tapRecording.value && canInteract() },
                    onPress = { pressed = it },
                    onTap = { if (canInteract()) MuseToast.show(hint) },
                    onStart = {
                        val stopCapture = stop
                        val cancelCapture = cancel
                        if (start()) {
                            MuseHaptics.medium(haptic)
                            val finish: (VoiceHoldEnd) -> Unit = { end ->
                                if (end == VoiceHoldEnd.Send && canInteract()) stopCapture() else cancelCapture()
                                if (end == VoiceHoldEnd.CancelSwipe) MuseToast.show(cancelled)
                            }
                            finish
                        } else {
                            null
                        }
                    },
                    onSlide = { cancellingNow, progress, crossed ->
                        if (crossed) MuseHaptics.light(haptic)
                        slide(cancellingNow, progress)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        VoiceRecordButtonVisual(
            isRecording = capturing,
            isBusy = busy,
            isSlideCancelling = cancelling,
            pressed = pressed,
            cancelApproach = cancelApproach,
        )
    }
}

private suspend fun PointerInputScope.detectVoiceHold(
    tapMode: () -> Boolean,
    recording: () -> Boolean,
    onToggle: (Boolean) -> Unit,
    canStart: () -> Boolean,
    onPress: (Boolean) -> Unit,
    onTap: () -> Unit,
    onStart: () -> ((VoiceHoldEnd) -> Unit)?,
    onSlide: (cancelling: Boolean, progress: Float, enteredCancelZone: Boolean) -> Unit,
) {
    val threshold = MuseIconSizes.touchTarget.toPx()
    awaitEachGesture {
        val down = awaitFirstDown()
        // Freeze the gesture on down. Hiding the keyboard during capture must not change its release action.
        if (tapMode()) {
            val stopping = recording()
            if (!stopping && !canStart()) return@awaitEachGesture
            down.consume()
            val up = awaitVoiceTap(down)
            if (up != null) {
                up.consume()
                onToggle(stopping)
            }
            return@awaitEachGesture
        }
        if (!canStart()) return@awaitEachGesture
        down.consume()
        val swipe = VoiceCancelSwipe(threshold)

        onPress(true)
        try {
            val beforeHold = withTimeoutOrNull(HOLD_DELAY_MS) { awaitHold(down.id, swipe) }
            if (beforeHold != null) {
                if (beforeHold) onTap()
                return@awaitEachGesture
            }
            if (!canStart()) return@awaitEachGesture
            val finish = onStart() ?: return@awaitEachGesture
            var result = VoiceHoldEnd.Interrupted
            try {
                result = withTimeoutOrNull(MAX_HOLD_MS) { trackVoiceSwipe(down.id, swipe, onSlide) }
                    ?: VoiceHoldEnd.Interrupted
            } finally {
                onSlide(false, 0f, false)
                finish(result)
            }
        } finally {
            onPress(false)
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitVoiceTap(down: PointerInputChange): PointerInputChange? {
    while (true) {
        val change = awaitVoicePointer(down.id) ?: return null
        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) return null
        if (change.changedToUp()) return change
        if (wasVoicePointerConsumed(down.id)) return null
    }
}

private suspend fun AwaitPointerEventScope.awaitHold(pointer: PointerId, swipe: VoiceCancelSwipe): Boolean {
    while (true) {
        val change = awaitVoicePointer(pointer) ?: return false
        if (change.changedToUp()) return true
        swipe.move(change.previousPosition.y - change.position.y)
        if (swipe.cancelling || wasVoicePointerConsumed(pointer)) return false
    }
}

private enum class VoiceHoldEnd { Send, CancelSwipe, Interrupted }

private suspend fun AwaitPointerEventScope.trackVoiceSwipe(
    pointer: PointerId,
    swipe: VoiceCancelSwipe,
    onSlide: (cancelling: Boolean, progress: Float, enteredCancelZone: Boolean) -> Unit,
): VoiceHoldEnd {
    var crossed = false
    while (true) {
        val change = awaitVoicePointer(pointer) ?: return VoiceHoldEnd.Interrupted
        // Use deltas in the current coordinate space when the composer or keyboard is moving.
        swipe.move(change.previousPosition.y - change.position.y)
        if (change.changedToUp()) {
            change.consume()
            return if (swipe.cancelling) VoiceHoldEnd.CancelSwipe else VoiceHoldEnd.Send
        }
        if (wasVoicePointerConsumed(pointer)) return VoiceHoldEnd.Interrupted
        onSlide(swipe.cancelling, swipe.progress, swipe.cancelling && !crossed)
        crossed = swipe.cancelling
    }
}

private suspend fun AwaitPointerEventScope.awaitVoicePointer(pointer: PointerId): PointerInputChange? {
    val event = awaitPointerEvent()
    if (event.changes.any { it.id != pointer && it.pressed }) return null
    return event.changes.firstOrNull { it.id == pointer && !it.isConsumed }
}

private suspend fun AwaitPointerEventScope.wasVoicePointerConsumed(pointer: PointerId): Boolean =
    awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == pointer && it.isConsumed }
