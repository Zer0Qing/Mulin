package io.zer0.muse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class DailyBriefingOriginArchiveTest {
    private fun record(
        date: String,
        text: String,
        slotKey: String? = null,
        source: BriefingSource? = null,
    ) = DailyBriefingRecord(date = date, text = text, slotKey = slotKey, source = source)

    @Test
    fun `handwritten and legacy entries stay separate from assistant summaries`() {
        val manual = record("2026-12-18", "手写的一条")
        val legacy = legacyBriefing("2026-12-17", "旧版总结")!!
        val assistant = record(
            "2026-12-18",
            "",
            slotKey = "2026-12-18#0900",
            source = BriefingSource("s", "m", "default", "digest"),
        )
        assertEquals(DailyBriefingOrigin.MANUAL, manual.origin())
        assertEquals(DailyBriefingOrigin.MANUAL, legacy.origin())
        assertEquals(DailyBriefingOrigin.ASSISTANT, assistant.origin())
    }

    @Test
    fun `archive groups by stored attributed date and ignores timezone drift`() {
        val entries = listOf(
            record("2026-12-17", "昨天"),
            record("2026-12-18", "今天一"),
            record("2026-12-18", "今天二"),
            record("bad-date", "无法归属"),
        )
        val archived = entries.archivedByAttributedDate()
        assertEquals(listOf(LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 17)), archived.map { it.first })
        assertEquals(2, archived.first().second.size)
        assertEquals(1, archived.last().second.size)
        assertNull(entries.last().attributedDate())
    }
}
