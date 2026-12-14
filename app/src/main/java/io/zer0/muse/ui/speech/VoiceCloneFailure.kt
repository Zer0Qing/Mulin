package io.zer0.muse.ui.speech

import io.zer0.muse.R
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

internal class VoiceCloneFailure(val kind: Kind) : IOException(kind.name) {
    enum class Kind { KEY, ACCOUNT, SAMPLE, SAMPLE_TOO_LARGE, RATE, PROCESSING, TIMEOUT, NETWORK, SERVICE }

    companion object {
        fun http(code: Int, uploading: Boolean = false) = VoiceCloneFailure(
            when (code) {
                401 -> Kind.KEY
                402, 403 -> Kind.ACCOUNT
                408 -> Kind.TIMEOUT
                413, 415 -> Kind.SAMPLE
                400, 422 -> if (uploading) Kind.SAMPLE else Kind.SERVICE
                429 -> Kind.RATE
                else -> Kind.SERVICE
            },
        )
    }
}

internal fun voiceCloneFailureMessage(error: Throwable?, fallback: Int): Int = when (
    val kind = when (error) {
        is VoiceCloneFailure -> error.kind
        is SocketTimeoutException -> VoiceCloneFailure.Kind.TIMEOUT
        is UnknownHostException, is java.net.ConnectException -> VoiceCloneFailure.Kind.NETWORK
        else -> null // No classified cause was supplied by this operation.
    }
) {
    VoiceCloneFailure.Kind.KEY -> R.string.voice_clone_error_key
    VoiceCloneFailure.Kind.ACCOUNT -> R.string.voice_clone_error_account
    VoiceCloneFailure.Kind.SAMPLE -> R.string.voice_clone_error_sample
    VoiceCloneFailure.Kind.SAMPLE_TOO_LARGE -> R.string.voice_clone_sample_too_large
    VoiceCloneFailure.Kind.RATE -> R.string.voice_clone_error_rate
    VoiceCloneFailure.Kind.PROCESSING -> R.string.voice_clone_error_processing
    VoiceCloneFailure.Kind.TIMEOUT -> R.string.voice_clone_error_timeout
    VoiceCloneFailure.Kind.NETWORK -> R.string.voice_clone_error_network
    VoiceCloneFailure.Kind.SERVICE -> R.string.voice_clone_error_service
    null -> fallback
}
