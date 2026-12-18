package io.zer0.muse.ui.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KnowledgeCitationRangeTest {
    @Test
    fun rangeUsesOneBasedInclusiveOffsetsAndRejectsInvalidLocations() {
        assertEquals(1..1, citationCharacterRange("chars:1–1"))
        assertEquals(321..356, citationCharacterRange("chars:321–356"))
        listOf("chars:0–2", "chars:5–2", "chars:1–999999999999", "text:2", "p1s2").forEach {
            assertNull(citationCharacterRange(it))
        }
    }
}
