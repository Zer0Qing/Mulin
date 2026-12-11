package io.zer0.muse.ui.speech

import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCloneFailureTest {
    @Test
    fun userFacingFailureKindsKeepDifferentRecoveryActions() {
        val cases = mapOf(
            401 to R.string.voice_clone_error_key,
            403 to R.string.voice_clone_error_account,
            415 to R.string.voice_clone_error_sample,
            429 to R.string.voice_clone_error_rate,
            503 to R.string.voice_clone_error_service,
        )
        cases.forEach { (code, resource) ->
            assertEquals(resource, voiceCloneFailureMessage(VoiceCloneFailure.http(code, uploading = true), 0))
        }
    }
}
