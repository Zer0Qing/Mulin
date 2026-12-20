package io.zer0.muse.ui.common

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BriefingPromptTest {
    @Test fun continuationUsesEditedPromptAndNeedsPositiveReceipt() = runBlocking {
        val received = mutableListOf<String>()
        for (accepted in listOf(false, true)) {
            val result = openBriefingPrompt("edited", { true }, { "new" }) { id, text, check ->
                assertTrue(check())
                received += "$id/$text"
                accepted
            }
            assertEquals(accepted, result)
        }
        assertEquals(listOf("new/edited", "new/edited"), received)
    }

    @Test fun revokedOrUnavailableSourceCannotOpen() = runBlocking {
        var readable = true
        assertFalse(openBriefingPrompt("edited", { readable }, { readable = false; "old" }) { _, _, _ -> error("revoked") })
        assertFalse(openBriefingPrompt("edited", { true }, { null }) { _, _, _ -> error("missing") })
        assertFalse(openBriefingPrompt(" ", { true }, { error("blank") }) { _, _, _ -> error("blank") })
    }

    @Test fun selectedAssistantWinsAndDisablingItRequiresExplicitReselection() {
        val enabled = setOf("original", "chosen")
        assertEquals("chosen", briefingPromptAssistant("original", "chosen", enabled))
        assertTrue(briefingPromptAssistant("original", "chosen", setOf("original")) == null)
        assertEquals("original", briefingPromptAssistant("original", null, enabled))
    }

    @Test fun aLateSessionCannotConsumeAnotherPanelsPrompt() = runBlocking {
        val owner = BriefingPromptOwner()
        var allowed = true
        var present = true
        suspend fun current() = owner.current({ allowed }, { true }, { present })
        for (reason in listOf("removed", "revoked", "disposed")) {
            allowed = true
            present = true
            val accepted = openBriefingPrompt("draft", ::current, {
                when (reason) {
                    "removed" -> present = false
                    "revoked" -> allowed = false
                    else -> owner.detach()
                }
                "old"
            }) { _, _, _ -> error("late navigation") }
            assertFalse(accepted)
        }
        assertFalse(current())
    }

    @Test fun changeDuringSuspendedValidationInvalidatesTheSameSpace() = runBlocking {
        val owner = BriefingPromptOwner()
        var revision = 0
        val current = owner.current(
            authorized = { revision == 0 },
            readable = { true },
            recordCurrent = {
                revision += 2
                true
            },
        )
        assertFalse(current)
    }

    @Test fun assistantDisabledDuringRecordReadCannotAcceptThePrompt() = runBlocking {
        val owner = BriefingPromptOwner()
        var enabled = true
        var attempts = 0
        suspend fun current() = owner.current(
            authorized = { true },
            readable = { enabled },
            recordCurrent = {
                if (++attempts == 3) enabled = false
                true
            },
        )
        val edits = mutableListOf<String>()
        val accepted = openBriefingPrompt("retained draft", ::current, { "session" }) { _, draft, finalCheck ->
            if (finalCheck()) edits.add(draft) else false
        }
        assertFalse(enabled)
        assertFalse(accepted)
        assertTrue(edits.isEmpty())
    }
}
