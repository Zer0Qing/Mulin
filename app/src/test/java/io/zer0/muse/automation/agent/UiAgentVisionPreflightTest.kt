package io.zer0.muse.automation.agent

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.vision.VisionBridge
import io.zer0.muse.vision.VisionPreflight
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAgentVisionPreflightTest {

    @Test
    fun `missing vision configuration fails before any screen work with a fix target`() = runBlocking {
        val vision = mockk<VisionBridge> {
            coEvery { preflight(any()) } returns VisionPreflight.Unavailable(
                reason = "视觉辅助未启用(请在设置-视觉辅助中开启总开关)",
                fixTarget = "Agent 工作台的视觉模型设置",
            )
        }
        val runner = UiAgentRunner(
            manager = mockk<AutomationManager>(relaxed = true),
            vision = vision,
        )

        val result = runner.run(task = "打开设置", maxSteps = 3)

        assertFalse(result.finished)
        assertTrue(result.summary.contains("视觉能力预检未通过"))
        assertTrue(result.summary.contains("视觉辅助未启用"))
        assertTrue(result.summary.contains("Agent 工作台的视觉模型设置"))
    }
}
