package io.zer0.muse.ui.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** H69：切换克隆音色库只影响切换后新克隆的音色，旧库音色留在原库。 */
class VoiceCloneLibrarySwitchTest {

    @Test
    fun `existing voice stays in previous library and later clone goes to new library`() {
        val existing = ClonedVoice(voiceId = "voice-old", name = "Old", createdAt = 1_000L)
        val plan = planVoiceLibrarySwitch(
            newLibraryId = "fish::key-2",
            existingVoices = listOf(existing),
            switchAtMs = 5_000L,
        )

        assertEquals("fish::key-2", plan.newLibraryId)
        assertEquals(listOf("voice-old"), plan.stayInPreviousLibrary)
        assertTrue(plan.newLibraryReceives.isEmpty())

        val clonedAfterSwitch = ClonedVoice(voiceId = "voice-new", name = "New", createdAt = 6_000L)
        val after = planVoiceLibrarySwitch(
            newLibraryId = "fish::key-2",
            existingVoices = listOf(clonedAfterSwitch),
            switchAtMs = 5_000L,
        )

        assertTrue(after.stayInPreviousLibrary.isEmpty())
        assertEquals(listOf("voice-new"), after.newLibraryReceives)
    }
}
