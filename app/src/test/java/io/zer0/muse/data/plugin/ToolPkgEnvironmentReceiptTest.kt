package io.zer0.muse.data.plugin

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgEnvironmentReceiptTest {
    @Test
    fun writeReceiptRedactsTheValueAndKeepsSafeStatusFields() {
        val rawValue = "synthetic-env-value-42"
        val receipt = environmentReceipt("fixture_key", rawValue, writing = true)

        assertFalse(receipt.containsKey("value"))
        assertFalse(receipt.containsKey("requestedValue"))
        assertFalse(receipt.toString().contains(rawValue))
        assertEquals("fixture_key", receipt.getValue("key").jsonPrimitive.content)
        assertEquals("fixture_key", receipt.getValue("name").jsonPrimitive.content)
        assertTrue(receipt.getValue("exists").jsonPrimitive.content.toBoolean())
        assertTrue(receipt.getValue("redacted").jsonPrimitive.content.toBoolean())
        assertFalse(receipt.getValue("cleared").jsonPrimitive.content.toBoolean())
        assertTrue(receipt.getValue("success").jsonPrimitive.content.toBoolean())
        assertTrue(receipt.getValue("updated").jsonPrimitive.content.toBoolean())
    }

    @Test
    fun clearedReceiptRedactsTheRemovedValue() {
        val receipt = environmentReceipt("fixture_key", null, writing = true)

        assertFalse(receipt.containsKey("value"))
        assertFalse(receipt.containsKey("requestedValue"))
        assertFalse(receipt.getValue("exists").jsonPrimitive.content.toBoolean())
        assertTrue(receipt.getValue("cleared").jsonPrimitive.content.toBoolean())
        assertTrue(receipt.getValue("redacted").jsonPrimitive.content.toBoolean())
    }

    @Test
    fun readReceiptKeepsTheAuthorizedValue() {
        val rawValue = "synthetic-env-value-42"
        val receipt = environmentReceipt("fixture_key", rawValue, writing = false)

        assertEquals(rawValue, receipt.getValue("value").jsonPrimitive.content)
        assertTrue(receipt.getValue("exists").jsonPrimitive.content.toBoolean())
        assertFalse(receipt.containsKey("redacted"))
    }

    @Test
    fun approvalSummaryDescribesOnlyTheTransition() {
        val oldValue = "synthetic-env-old"
        val newValue = "synthetic-env-new"

        val created = environmentTransitionSummary(null, newValue)
        val updated = environmentTransitionSummary(oldValue, newValue)
        val cleared = environmentTransitionSummary(oldValue, null)
        val unchanged = environmentTransitionSummary(oldValue, oldValue)

        assertEquals("未设置 → 已设置", created)
        assertEquals("已设置 → 已更新", updated)
        assertEquals("已设置 → 已清除", cleared)
        assertEquals("已设置（不变）", unchanged)
        assertFalse(listOf(created, updated, cleared, unchanged).joinToString().contains(oldValue))
        assertFalse(listOf(created, updated, cleared, unchanged).joinToString().contains(newValue))
    }
}
