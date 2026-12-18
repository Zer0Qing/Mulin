package io.zer0.muse.ui.agentbot

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLiveTargetConflictTest {
    @Test
    fun cancelBeforeChoiceCannotSubmitAnything() {
        assertFalse(
            botLiveTargetConflictChoiceAllowed(
                enabled = true,
                selectedTaskId = null,
                taskIds = listOf("task-a", "task-b"),
            ),
        )
    }

    @Test
    fun sameTitlesRemainDistinctByTaskId() {
        val taskIds = listOf("task-a", "task-b")

        assertTrue(botLiveTargetConflictChoiceAllowed(true, "task-a", taskIds))
        assertTrue(botLiveTargetConflictChoiceAllowed(true, "task-b", taskIds))
        assertFalse(botLiveTargetConflictChoiceAllowed(true, "task-c", taskIds))
    }

    @Test
    fun doubleConfirmWhileInFlightIsRejected() {
        assertFalse(
            botLiveTargetConflictChoiceAllowed(
                enabled = true,
                selectedTaskId = "task-a",
                taskIds = listOf("task-a", "task-b"),
                inFlight = true,
            ),
        )
    }

    @Test
    fun cancelRestoresOnlyWhenComposerAndScopeAreSafe() {
        assertTrue(botLiveTargetConflictRestoreAllowed(true, true, false, false, true))
        assertFalse(botLiveTargetConflictRestoreAllowed(true, true, false, false, false))
        assertFalse(botLiveTargetConflictRestoreAllowed(true, false, false, false, true))
    }

    @Test
    fun cancelNeverOverwritesExistingDraftOrSpecialInput() {
        assertFalse(botLiveTargetConflictRestoreAllowed(true, true, false, true, true))
        assertFalse(botLiveTargetConflictRestoreAllowed(true, true, true, false, true))
    }
}
