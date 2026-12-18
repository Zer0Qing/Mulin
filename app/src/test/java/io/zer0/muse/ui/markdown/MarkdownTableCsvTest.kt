package io.zer0.muse.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTableCsvTest {
    @Test
    fun preservesColumnCountAndQuotesMultilineCells() {
        val table = MarkdownTableCsv(3, listOf(listOf("列", "说明", "金额"), listOf("a,b", "A\rB\n\"C\"", "-12.5"), listOf("尾行")))
        assertEquals("列,说明,金额\r\n\"a,b\",\"A\rB\n\"\"C\"\"\",-12.5\r\n尾行,,\r\n", buildString { table.writeTo(this) })
    }

    @Test
    fun protectsFormulaLikeTextAndPreservesOrdinaryNumbers() {
        val unsafe = listOf("=1+1", "  +A1", "-A1", "@SUM(A1)", "\t123", "＝1+1", "\uFEFF=1+1")
        unsafe.forEach { assertEquals("'$it", csvCell(it)) }
        listOf("-12.5", "+20", "-2.3E-4", "合计", "").forEach { assertEquals(it, csvCell(it)) }
    }
}
