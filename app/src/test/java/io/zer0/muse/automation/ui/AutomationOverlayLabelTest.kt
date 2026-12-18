package io.zer0.muse.automation.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationOverlayLabelTest {
    @Test
    fun progressUpdateKeepsDeviceName() {
        assertEquals("正在控制：TestPhone · 第 2 步", automationOverlayLabel("正在控制：%2\$s · %1\$s", "第 2 步", "TestPhone"))
    }
}
