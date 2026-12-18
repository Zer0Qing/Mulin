package io.zer0.muse.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDisplayPreferencesTest {
    @Test
    fun newInstallsHideMetadataAndKeepReplyContentVisible() {
        val preferences = decodeChatDisplayPreferences(null, legacy = false)
        assertFalse(preferences.showModelName)
        assertFalse(preferences.agentShowModelName)
        assertFalse(preferences.showReasoningReceipt)
        assertTrue(preferences.showReasoning)
        assertFalse(preferences.agentShowThinking)
        assertTrue(preferences.agentShowMood)
    }

    @Test
    fun legacyMissingFieldsKeepModelNameWithoutEnablingRequestDetails() {
        val preferences = decodeChatDisplayPreferences("{}", legacy = true)
        assertTrue(preferences.showModelName)
        assertFalse(preferences.agentShowModelName)
        assertFalse(preferences.showReasoningReceipt)
    }

    @Test
    fun explicitPreferencesAreKeptIndependently() {
        val preferences = decodeChatDisplayPreferences(
            """{"showModelName":false,"agentShowModelName":true,"showReasoningReceipt":false,"showReasoning":false}""",
            legacy = true,
        )
        assertFalse(preferences.showModelName)
        assertTrue(preferences.agentShowModelName)
        assertFalse(preferences.showReasoningReceipt)
        assertFalse(preferences.showReasoning)
    }
}
