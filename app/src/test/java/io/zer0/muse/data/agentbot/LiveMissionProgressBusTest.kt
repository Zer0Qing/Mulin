package io.zer0.muse.data.agentbot

import io.zer0.muse.automation.vdisplay.UiAgentDisplayControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveMissionProgressBusTest {

    @Test
    fun `virtual display lifecycle never changes task step counts`() {
        val bus = LiveMissionProgressBus()
        bus.onStepStarted(
            LiveMissionProgressBus.LiveStep(
                stepId = "s1",
                taskId = "task-1",
                stepIndex = 0,
                toolName = "ui_agent",
                displayLabel = "打开设置",
                status = StepExecutionStatus.RUNNING,
            ),
        )

        bus.reportVirtualDisplay(displayId = 7, packageName = "com.android.settings", taskId = "task-1")
        bus.clearVirtualDisplay(7)

        assertEquals(1, bus.liveSteps.value["task-1"]?.size)
        assertTrue(bus.activeVirtualDisplays.value.isEmpty())
    }

    @Test
    fun `an old control cannot clear the new display that reused the same id`() {
        val bus = LiveMissionProgressBus()
        val oldControl = UiAgentDisplayControl(7)
        val newControl = UiAgentDisplayControl(7)

        bus.reportVirtualDisplay(7, "com.example.old", control = oldControl)
        bus.reportVirtualDisplay(7, "com.example.new", control = newControl)
        bus.clearVirtualDisplay(7, control = oldControl)

        assertEquals("com.example.new", bus.activeVirtualDisplays.value[7]?.packageName)

        bus.clearVirtualDisplay(7, control = newControl)
        assertTrue(bus.activeVirtualDisplays.value.isEmpty())
    }
}
