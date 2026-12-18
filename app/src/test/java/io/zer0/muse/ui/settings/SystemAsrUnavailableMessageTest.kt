package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.asr.local.LocalModelStore.ModelStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemAsrUnavailableMessageTest {
    @Test
    fun readyModelIsSuggestedImmediately() {
        assertEquals(
            R.string.settings_asr_system_unavailable_local_ready,
            systemAsrUnavailableMessage(ModelStatus.READY),
        )
    }

    @Test
    fun missingAndIncompleteModelsOfferDownload() {
        assertEquals(
            R.string.settings_asr_system_unavailable_local_missing,
            systemAsrUnavailableMessage(ModelStatus.NOT_DOWNLOADED),
        )
        assertEquals(
            R.string.settings_asr_system_unavailable_local_missing,
            systemAsrUnavailableMessage(ModelStatus.INCOMPLETE),
        )
    }

    @Test
    fun pendingModelCheckDoesNotClaimDownloadIsNeeded() {
        assertEquals(
            R.string.settings_asr_system_unavailable_local_checking,
            systemAsrUnavailableMessage(null),
        )
    }
}
