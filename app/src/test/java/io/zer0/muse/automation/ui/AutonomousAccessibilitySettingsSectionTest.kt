package io.zer0.muse.automation.ui

import io.zer0.muse.automation.core.AutomationAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutonomousAccessibilitySettingsSectionTest {
    @Test
    fun `autonomous gate defaults to the xiaohongshu plan but remains off`() {
        val initial = AutonomousAccessibilityDraftState()

        assertFalse(initial.enabled)
        assertEquals(setOf("com.xingin.xhs"), initial.allowedPackages)
        assertEquals(14 * 60, initial.startMinute)
        assertEquals(17 * 60, initial.endMinute)
        assertEquals(6, initial.maxRunsPerDay)
    }

    @Test
    fun newDraftExcludesInputAndCannotEnableIt() {
        val initial = AutonomousAccessibilityDraftState()
        assertEquals(setOf(AutomationAction.READ_SCREEN, AutomationAction.CLICK, AutomationAction.SCROLL), initial.allowedActions)
        assertEquals(initial, initial.toggleAction(AutomationAction.INPUT))
        assertFalse(AutomationAction.CLICK in initial.toggleAction(AutomationAction.CLICK).allowedActions)
    }

    @Test
    fun legacyInputBitSurvivesPlanEditingWithoutGrantingInput() {
        val window = AutonomousAccessibilityDraftState(allowedActions = AutomationAction.entries.toSet()).toWindow()
        val draft = AutonomousAccessibilityDraftState.fromWindow(window)
        assertEquals(window, draft.toWindow())
        assertTrue(AutomationAction.INPUT in draft.toggleAction(AutomationAction.CLICK).toWindow().allowedActions)
    }

    @Test
    fun emptyListAndZeroSurviveReloadAndMatchingIsIndependentOfOrder() {
        val empty = io.zer0.muse.automation.core.AutonomousAccessibilityWindow()
        assertEquals(empty, AutonomousAccessibilityDraftState.fromWindow(empty).toWindow())
        val task = "打开 com.example.second"
        assertTrue(matchingTaskPackages("", task).isEmpty())
        assertTrue(matchingTaskPackages("com.example.first", task).isEmpty())
        for (list in listOf("com.example.first\ncom.example.second", "com.example.second\ncom.example.first")) {
            assertEquals(listOf("com.example.second"), matchingTaskPackages(list, task))
        }
        assertEquals(null, buildAutonomousGrant("session", task, "com.example.first", 1L))
        assertEquals("com.example.second", buildAutonomousGrant("session", task, "com.example.second", 1L)?.packageName)
    }

    @Test
    fun `package editor uses one trimmed package per nonempty line`() {
        assertEquals(
            setOf("com.xingin.xhs", "com.example.app"),
            parseAutonomousPackages(" com.xingin.xhs \n\ncom.example.app\n"),
        )
    }
}
