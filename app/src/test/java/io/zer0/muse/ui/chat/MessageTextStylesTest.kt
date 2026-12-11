package io.zer0.muse.ui.chat

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageTextStylesTest {
    private val highlight = SpanStyle(fontWeight = FontWeight.Bold)

    @Test
    fun blankQueriesLeaveTheOriginalBodyUnstyled() {
        val body = "Use **the original formatting**"
        for (query in listOf("", " \t")) {
            val result = buildHighlightedText(body, query, highlight)
            assertEquals(body, result.text)
            assertTrue(result.spanStyles.isEmpty())
        }
    }

    @Test
    fun highlightsUseOriginalOffsetsInTextWithUnicodeCaseExpansion() {
        val body = "Plan İ PLAN"
        val result = buildHighlightedText(body, "plan", highlight)

        assertEquals(body, result.text)
        assertEquals(listOf(0 to 4, 7 to 11), result.spanStyles.map { it.start to it.end })
    }
}
