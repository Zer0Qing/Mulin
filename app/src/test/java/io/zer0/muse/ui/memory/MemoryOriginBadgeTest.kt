package io.zer0.muse.ui.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MemoryOriginBadgeTest {
    @Test
    fun `fact badges follow the same origin rule as the detail sheet`() {
        val explicit = MemoryItem(id = "1", title = "t", content = "c", source = "Fact", originSource = "user_explicit")
        val inferred = MemoryItem(id = "2", title = "t", content = "c", source = "Fact", originSource = "inferred")
        val quoted = MemoryItem(id = "3", title = "t", content = "c", source = "Fact", originSource = "inferred", evidenceQuote = "原话")
        val imported = MemoryItem(id = "4", title = "t", content = "c", source = "Fact", originSource = "imported")
        assertEquals(MemoryOriginBadge.USER_QUOTE, memoryOriginBadge(explicit))
        assertEquals(MemoryOriginBadge.ASSISTANT_SUMMARY, memoryOriginBadge(inferred))
        assertEquals(MemoryOriginBadge.USER_QUOTE, memoryOriginBadge(quoted))
        assertEquals(MemoryOriginBadge.IMPORTED, memoryOriginBadge(imported))
    }

    @Test
    fun `experience badges separate handwritten notes from assistant records`() {
        val manual = MemoryItem(id = "1", title = "t", content = "c", source = "Experience", originSource = "manual")
        val assistant = MemoryItem(id = "2", title = "t", content = "c", source = "Experience", originSource = "llm")
        val imported = MemoryItem(id = "3", title = "t", content = "c", source = "Experience", originSource = "imported")
        assertEquals(MemoryOriginBadge.MANUAL_EXPERIENCE, memoryOriginBadge(manual))
        assertEquals(MemoryOriginBadge.ASSISTANT_EXPERIENCE, memoryOriginBadge(assistant))
        assertNull(memoryOriginBadge(imported))
        val summary = MemoryItem(id = "4", title = "t", content = "c", source = "Summary")
        assertNull(memoryOriginBadge(summary))
    }
}
