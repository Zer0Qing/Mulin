package io.zer0.muse.ui.chat

import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.ui.common.safeFraction

internal fun ASRStatus.showsVoiceStatus(holding: Boolean): Boolean =
    holding || this == ASRStatus.Listening || this == ASRStatus.Stopping ||
        this == ASRStatus.Connecting || this == ASRStatus.Reconnecting

// Some engines enter Listening before PCM arrives.
internal fun hasVoiceCapture(status: ASRStatus, amplitudes: List<Float>): Boolean =
    (status == ASRStatus.Listening || status == ASRStatus.Reconnecting) && amplitudes.isNotEmpty()

internal class VoiceCancelSwipe(private val threshold: Float) {
    private var upwardTravel = 0f

    val cancelling: Boolean get() = upwardTravel > threshold
    val progress: Float get() = (upwardTravel / threshold).safeFraction()

    fun move(upwardDelta: Float) {
        upwardTravel += upwardDelta
    }
}
