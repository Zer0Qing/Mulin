package io.zer0.muse.ui.chat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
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
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseIconSizes

@Composable
internal fun rememberComposerAudioCapture(): ComposerAudioCapture {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val capture = remember(context, scope) { ComposerAudioCapture(context, scope) }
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

@Composable
internal fun ComposerVoiceButton(
    isRecording: Boolean,
    status: ASRStatus,
    cancelling: Boolean,
    expansion: () -> Float,
    onSlide: (Boolean, Float) -> Unit,
    onStart: () -> Boolean,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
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
    val window = LocalWindowInfo.current
    val focused = window.isWindowFocused
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    var accessibilityRecording by remember { mutableStateOf(false) }
    DisposableEffect(focused, lifecycleState) {
        onDispose {
            if (accessibilityRecording) {
                accessibilityRecording = false
                cancel()
            }
        }
    }
    Box(
        modifier = modifier.size(MuseIconSizes.touchTarget)
            .semantics {
                role = Role.Button
                onClick(if (accessibilityRecording) sendLabel else startLabel) {
                    when {
                        accessibilityRecording -> {
                            accessibilityRecording = false
                            stop()
                            true
                        }
                        !isRecording && focused && lifecycleState == Lifecycle.State.RESUMED -> {
                            start().also { accessibilityRecording = it }
                        }
                        else -> false
                    }
                }
                if (accessibilityRecording) {
                    customActions = listOf(CustomAccessibilityAction(cancelLabel) {
                        accessibilityRecording = false
                        cancel()
                        true
                    })
                }
            }
            .pointerInput(focused, lifecycleState) {
                if (!focused || lifecycleState != Lifecycle.State.RESUMED) return@pointerInput
                val threshold = MuseIconSizes.touchTarget.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val beforeHold = withTimeoutOrNull(200L) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                            if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) return@withTimeoutOrNull false
                            if (change.changedToUp()) return@withTimeoutOrNull true
                            if (down.position.y - change.position.y > threshold) return@withTimeoutOrNull false
                            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) {
                                return@withTimeoutOrNull false
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        false
                    }
                    if (beforeHold != null) {
                        if (beforeHold) MuseToast.show(hint)
                        return@awaitEachGesture
                    }
                    if (!window.isWindowFocused || lifecycle.currentState != Lifecycle.State.RESUMED || !start()) {
                        return@awaitEachGesture
                    }
                    MuseHaptics.medium(haptic)
                    var send = false
                    var crossed = false
                    var cancelledBySwipe = false
                    try {
                        withTimeoutOrNull(120_000L) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                val distance = down.position.y - change.position.y
                                val shouldCancel = distance > threshold
                                if (change.changedToUp()) {
                                    change.consume()
                                    send = !shouldCancel && window.isWindowFocused && lifecycle.currentState == Lifecycle.State.RESUMED
                                    cancelledBySwipe = shouldCancel
                                    break
                                }
                                if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) break
                                if (shouldCancel && !crossed) MuseHaptics.light(haptic)
                                crossed = shouldCancel
                                slide(shouldCancel, (distance / threshold).coerceIn(0f, 1f))
                            }
                        }
                    } finally {
                        slide(false, 0f)
                        if (send) stop() else cancel()
                        if (cancelledBySwipe) MuseToast.show(cancelled)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        VoiceRecordButtonVisual(
            isRecording = isRecording,
            asrStatus = status,
            isSlideCancelling = cancelling,
            expansion = expansion,
            recognizingCd = stringResource(R.string.chat_recognizing_cd),
            recordingCd = stringResource(R.string.chat_recording_cd),
            holdToRecordCd = stringResource(R.string.chat_hold_to_record_cd),
        )
    }
}
