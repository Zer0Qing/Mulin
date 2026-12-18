package io.zer0.muse.ui.common

import io.zer0.muse.data.ChatPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatReadingPreferencesTest {
    @Test
    fun densityMasksProcessWhileTheOriginalPreferencesCanRestoreIt() {
        val classic = ChatPreferences(
            showReasoning = true, showReasoningReceipt = true, showTokenEstimate = true,
            showModelName = true, showToolCallDetails = false, agentShowThinking = true,
        )
        val quiet = classic.copy(showProcess = false).forReading()
        assertFalse(quiet.showReasoning)
        assertFalse(quiet.showModelName)
        assertFalse(quiet.showTokenEstimate)
        assertFalse(quiet.agentShowThinking)
        assertTrue(classic.forReading().showReasoningReceipt)
        assertFalse(classic.forReading().showToolCallDetails)
        assertEquals(classic, classic.copy(showProcess = false).copy(showProcess = true).forReading())
    }
}
