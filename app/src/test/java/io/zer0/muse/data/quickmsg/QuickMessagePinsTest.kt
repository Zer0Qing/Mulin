package io.zer0.muse.data.quickmsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMessagePinsTest {
    @Test
    fun pinsMoveEntriesForwardWithoutChangingExistingOrderOrFollowingReusedIds() {
        val a = QuickMessageEntity(id = "a", name = "A", sortIndex = -4, createdAt = 1)
        val b = QuickMessageEntity(id = "b", name = "B", sortIndex = 0, createdAt = 2)
        val c = QuickMessageEntity(id = "c", name = "C", sortIndex = 8, createdAt = 3)
        val entries = listOf(a, b, c)

        assertEquals(listOf(b, c, a), entries.withQuickMessagePins(setOf(b.pinKey, c.pinKey)))
        assertEquals(entries, entries.withQuickMessagePins(setOf(c.copy(createdAt = 4).pinKey)))
    }

    @Test
    fun assistantScopeRequiresMatchingOwnerAndExplicitBindingWhenConfigured() {
        val scoped = QuickMessageEntity(id = "private", name = "Private", scope = "assistant", assistantId = "owner")
        assertFalse(scoped.isInQuickMessageScope("other", setOf(scoped.id)))
        assertFalse(scoped.isInQuickMessageScope("owner", setOf("different")))
        assertTrue(scoped.isInQuickMessageScope("owner", emptySet()))
        assertTrue(scoped.isInQuickMessageScope("owner", setOf(scoped.id)))
        assertTrue(scoped.copy(scope = "global").isInQuickMessageScope("other", setOf("different")))
    }
}
