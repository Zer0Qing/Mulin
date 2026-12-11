package io.zer0.muse.data.media

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaInputLimitsTest {
    @Test
    fun oversizedStreamReadsOnlyOneByteBeyondTheLimit() {
        val input = ByteArrayInputStream(ByteArray(100))
        val output = ByteArrayOutputStream()

        assertFalse(copyMediaWithinLimit(input, output, 16))
        assertEquals(83, input.available())
        assertTrue(output.size() <= 16)
    }

    @Test
    fun dataUriDecodesAtTheExactLimit() {
        val value = "data:image/png;base64, YWJj\r\nZA=="
        val output = ByteArrayOutputStream()

        base64MediaInput(value, value.indexOf(',') + 1).use { input ->
            assertTrue(copyMediaWithinLimit(input, output, 4))
        }
        assertEquals("abcd", output.toString(Charsets.US_ASCII.name()))
    }
}
