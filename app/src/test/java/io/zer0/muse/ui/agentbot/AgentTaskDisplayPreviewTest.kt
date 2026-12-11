package io.zer0.muse.ui.agentbot

import io.zer0.muse.automation.vdisplay.UiAgentDisplayControl
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTaskDisplayPreviewTest {
    @Test
    fun onlyStandaloneDisplaysAndDisplaysInTheCurrentTaskScopeCanBeShown() {
        val displays = listOf(
            ActiveVirtualDisplay(2, "current", "task-a", updatedAt = 12),
            ActiveVirtualDisplay(3, "foreign", "task-b", updatedAt = 20),
            ActiveVirtualDisplay(4, "standalone", updatedAt = 4),
            ActiveVirtualDisplay(6, "current", "task-a", updatedAt = 13),
            ActiveVirtualDisplay(0, "main", "task-a", updatedAt = 25),
        )
        assertEquals(listOf(6, 2, 4), liveDisplaysInTaskScope(displays, setOf("task-a")).map { it.displayId })
    }

    @Test
    fun aSelectedDisplayNeverFollowsAnotherTaskOrTheNextLeaseUsingItsId() = runTest {
        val control = UiAgentDisplayControl(9)
        val selected = ActiveVirtualDisplay(9, "sample", "task-a", control = control)
        assertTrue(selected.matchesLiveDisplay(selected.copy(action = "updated")))
        assertFalse(selected.matchesLiveDisplay(selected.copy(taskId = "task-b")))
        assertFalse(selected.matchesLiveDisplay(selected.copy(control = UiAgentDisplayControl(9))))
        assertFalse(selected.matchesLiveDisplay(null))
        control.close()
        assertFalse(selected.matchesLiveDisplay(selected))
    }
}
