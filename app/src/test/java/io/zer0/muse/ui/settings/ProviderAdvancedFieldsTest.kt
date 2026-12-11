package io.zer0.muse.ui.settings

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderAdvancedFieldsTest {
    @Test
    fun acceptsHeadersAndNestedJsonWithoutChangingTheirValues() {
        val result = parseProviderAdvancedFields(
            "X-Fake: fixture:value\n\nX-Flag: enabled",
            """{"limit":4,"nested":{"enabled":true}}""",
            " 10 ",
            "",
        )
        assertTrue(result.isValid)
        assertEquals("fixture:value", result.headers["X-Fake"])
        assertEquals(JsonPrimitive(4), result.body["limit"])
        assertEquals(10, result.requestsPerMinute)
        assertEquals(0, result.concurrentRequests)
    }

    @Test
    fun reportsEachInvalidFieldWithoutTreatingItAsAnEmptyValue() {
        val result = parseProviderAdvancedFields(
            "X-Valid: fixture\n\nInvalid Name: fixture",
            """["not an object"]""",
            "-2",
            "2147483648",
        )
        assertFalse(result.isValid)
        assertEquals(3, result.invalidHeaderLine)
        assertTrue(result.invalidBody)
        assertNull(result.requestsPerMinute)
        assertNull(result.concurrentRequests)
    }

    @Test
    fun blankOverridesAreValidAndInvalidJsonCanBeCorrected() {
        assertTrue(parseProviderAdvancedFields("", "", "", "").isValid)
        assertTrue(parseProviderAdvancedFields("", "{", "", "").invalidBody)
        assertTrue(parseProviderAdvancedFields("", "{}", "", "").isValid)
    }
}
