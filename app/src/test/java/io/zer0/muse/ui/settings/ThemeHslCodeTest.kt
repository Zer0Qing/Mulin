package io.zer0.muse.ui.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeHslCodeTest {
    @Test
    fun explicitPercentagesAndFractionsHaveDistinctMeanings() {
        assertArrayEquals(floatArrayOf(267f, 0.01f, 0.005f), parseHslCode("hsl(267 1% 0.5%)"), 0.00001f)
        assertArrayEquals(floatArrayOf(267f, 1f, 0.5f), parseHslCode("hsl(267, 1, 0.5)"), 0.00001f)
        assertArrayEquals(floatArrayOf(267f, 0.36f, 0.48f), parseHslCode("267 36 48"), 0.00001f)
        val formatted = formatHslCode(267f, 0.01f, 0.5f)
        assertArrayEquals(floatArrayOf(267f, 0.01f, 0.5f), parseHslCode(formatted), 0.00001f)
    }

    @Test
    fun rejectsExtraOrOutOfRangeValuesInsteadOfSavingAnUnrelatedColor() {
        listOf(
            "hsl(0 0% 0%)junk",
            "hsl(0 0% 0% 2%)",
            "foo 267 30 48",
            "361 30 48",
            "10,-5%,50%",
            "10 0 101%",
        ).forEach { assertNull(it, parseHslCode(it)) }
    }
}
