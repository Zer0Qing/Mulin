package io.zer0.muse.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRetryBudgetTest {

    @Test
    fun `corrected arguments start a separate failure history`() {
        val budget = ToolRetryBudget()
        assertFalse(budget.recordResult("read_file", """{"path":"old.txt"}""", success = false))
        assertTrue(budget.recordResult("read_file", """{"path":"old.txt"}""", success = false))
        assertFalse(budget.recordResult("read_file", """{"path":"fixed.txt"}""", success = false))
        assertFalse(budget.recordResult("list_files", """{"path":"old.txt"}""", success = false))
    }

    @Test
    fun `object key order and whitespace do not create new arguments`() {
        val budget = ToolRetryBudget()
        assertFalse(budget.recordResult("fixture", """{"a":2, "b":{"y":3,"x":4}}""", success = false))
        assertTrue(budget.recordResult("fixture", """{ "b": {"x":4,"y":3}, "a": 2 }""", success = false))
    }

    @Test
    fun `success clears the failed signature for the same arguments`() {
        val budget = ToolRetryBudget()
        assertFalse(budget.recordResult("calculator", """{"expression":"1+2"}""", success = false))
        budget.recordResult("calculator", """{"expression":"1+2"}""", success = true)
        assertFalse(budget.recordResult("calculator", """{"expression":"1+2"}""", success = false))
    }
}
