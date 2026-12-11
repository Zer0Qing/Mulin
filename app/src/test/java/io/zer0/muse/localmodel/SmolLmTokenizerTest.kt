package io.zer0.muse.localmodel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmolLmTokenizerTest {
    @Test
    fun usesRankedByteMergesAndKeepsDigitsSeparate() {
        val ids = tokenizer.encodeText("hello 12!")
        assertArrayEquals(intArrayOf(27, 20, 28, 29, 30), ids)
        assertEquals("hello 12!", tokenizer.decode(ids.toList()))
    }

    @Test
    fun decodesUtf8AcrossTokenBoundariesAndSkipsSpecialTokens() {
        assertEquals("", tokenizer.decode(listOf(33)))
        assertEquals("😀", tokenizer.decode(listOf(1, 33, 34, 2)))
        assertTrue(tokenizer.isStop(2))
    }

    @Test
    fun speedMeasuresIntervalsAfterFirstToken() {
        assertEquals(10.0, LocalTextTimings(85L, 200L, 200L, 3, false).tokensPerSecond ?: 0.0, 0.0)
        assertNull(LocalTextTimings(85L, 200L, 0L, 1, false).tokensPerSecond)
    }

    private val tokenizer = SmolLmTokenizer.parse(
        """
        {
          "added_tokens": [
            {"id":0,"content":"<|endoftext|>"},
            {"id":1,"content":"<|im_start|>"},
            {"id":2,"content":"<|im_end|>"}
          ],
          "model": {
            "type":"BPE",
            "vocab":{"Ġ":20,"h":21,"e":22,"l":23,"o":24,"he":25,"llo":26,"hello":27,"1":28,"2":29,"!":30,
                     "ll":31,"ð":32,"ðŁĺ":33,"Ģ":34},
            "merges":["h e","l l","ll o","he llo"]
          }
        }
        """.trimIndent(),
    )
}
