package io.zer0.muse.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolExecutionPolicyTest {

    @Test
    fun `dispatch reserves the remaining call slots before results arrive`() {
        val policy = ToolExecutionPolicy(ToolExecutionLimits(maxTotalCalls = 5))
        repeat(5) {
            assertTrue(policy.checkRoundBudget().allowed)
            assertTrue(policy.tryStartCall().allowed)
        }
        assertEquals(ToolExecutionPolicy.StopReason.MAX_TOTAL_CALLS, policy.tryStartCall().reason)
        assertEquals(ToolExecutionPolicy.StopReason.MAX_TOTAL_CALLS, policy.checkRoundBudget().reason)
        assertEquals(5, policy.executedCalls)
    }

    @Test
    fun `checking the budget before approval does not count as dispatch`() {
        val policy = ToolExecutionPolicy(ToolExecutionLimits(maxTotalCalls = 1))
        repeat(5) { assertTrue(policy.checkRoundBudget().allowed) }
        assertEquals(0, policy.executedCalls)
        assertTrue(policy.tryStartCall().allowed)
    }

    @Test
    fun `time budget only applies when configured`() {
        val unlimited = ToolExecutionPolicy()
        assertTrue(unlimited.checkRoundBudget(nowMs = unlimited.startedAtMs + Long.MAX_VALUE / 2).allowed)

        val timed = ToolExecutionPolicy(ToolExecutionLimits(totalBudgetMs = 1_000))
        assertTrue(timed.checkRoundBudget(nowMs = timed.startedAtMs + 500).allowed)
        assertEquals(
            ToolExecutionPolicy.StopReason.TIME_BUDGET_EXHAUSTED,
            timed.checkRoundBudget(nowMs = timed.startedAtMs + 2_500).reason,
        )
    }

    @Test
    fun `explicit output size limit clamps with notice`() {
        val policy = ToolExecutionPolicy(ToolExecutionLimits(maxOutputChars = 100))
        val (clamped, truncated) = policy.clampOutput("x".repeat(250))
        assertTrue(truncated)
        assertTrue(clamped.startsWith("x".repeat(100)))
        assertTrue(clamped.contains("输出已截断"))
        assertEquals("small" to false, policy.clampOutput("small"))
    }

    @Test
    fun `output budgets are unlimited by default`() {
        val policy = ToolExecutionPolicy()
        val output = "tool response ".repeat(20_000)
        assertEquals(output to false, policy.clampOutput(output))
        policy.recordOutputChars(1_000_001)
        assertTrue(policy.checkRoundBudget().allowed)
    }

    @Test
    fun `explicit total output budget blocks further dispatch`() {
        val policy = ToolExecutionPolicy(ToolExecutionLimits(maxTotalOutputChars = 100))
        policy.recordOutputChars(0)
        policy.recordOutputChars(-5)
        policy.recordOutputChars(60)
        assertTrue(policy.checkRoundBudget().allowed)
        policy.recordOutputChars(50)

        assertEquals(110L, policy.totalOutputChars)
        assertFalse(policy.checkRoundBudget().allowed)
        assertEquals(ToolExecutionPolicy.StopReason.MAX_TOTAL_OUTPUT_CHARS, policy.tryStartCall().reason)
    }

    @Test
    fun `stats remain independent from dispatched call count`() {
        val policy = ToolExecutionPolicy()
        policy.recordEmittedToolCalls(3)
        policy.recordStreamedChars(120)
        policy.recordEmittedToolCalls(2)
        policy.recordStreamedChars(40)

        assertEquals(5, policy.emittedToolCallCount)
        assertEquals(160, policy.streamedCharCount)
        assertEquals(0, policy.executedCalls)
    }
}
