package io.zer0.muse.ui.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朗读分片:无标点长段按完整字符切分,代理对不被拆开,拼回后与原文一致。
 */
class TextChunkerTest {

    private fun String.hasNoDanglingSurrogate(): Boolean {
        forEachIndexed { i, c ->
            if (c.isHighSurrogate() && (i + 1 >= length || !this[i + 1].isLowSurrogate())) return false
            if (c.isLowSurrogate() && (i == 0 || !this[i - 1].isHighSurrogate())) return false
        }
        return true
    }

    @Test
    fun `chunks without punctuation rejoin to the original text`() {
        // 非基本平面汉字(U+20000)与 emoji 各占两个 char
        val text = "a" + "\uD840\uDC00".repeat(40) + "b" + "\uD83D\uDE00".repeat(20)
        listOf(1, 2, 3, 4, 5, 7, 10, 150).forEach { limit ->
            val chunks = TextChunker.chunk(text, limit)
            assertTrue("上限 $limit 不应产出空片", chunks.all { it.isNotEmpty() })
            assertEquals("上限 $limit 拼回后应与原文一致", text, chunks.joinToString(""))
            chunks.forEach { chunk ->
                assertTrue("上限 $limit 的片 '$chunk' 留下孤立代理", chunk.hasNoDanglingSurrogate())
            }
        }
    }

    @Test
    fun `limit of one keeps surrogate pairs whole and makes progress`() {
        val text = "\uD840\uDC00\uD840\uDC01a\uD83D\uDE00"
        val chunks = TextChunker.chunk(text, 1)
        assertEquals(text, chunks.joinToString(""))
        chunks.forEach { assertTrue(it.hasNoDanglingSurrogate()) }
        // 代理对占两个 char,上限 1 时整对保留(允许超 1);普通字符每片 1 个
        assertEquals(listOf("\uD840\uDC00", "\uD840\uDC01", "a", "\uD83D\uDE00"), chunks)
    }

    @Test
    fun `non-positive limit still terminates with bounded chunks`() {
        val text = "\uD840\uDC00\uD840\uDC01\uD840\uDC02"
        val chunks = TextChunker.chunk(text, 0)
        assertEquals(text, chunks.joinToString(""))
        chunks.forEach { assertTrue(it.hasNoDanglingSurrogate()) }
        // 每个代理对整对保留,不得停滞或丢字
        assertEquals(3, chunks.size)
    }

    @Test
    fun `punctuation splitting still merges short sentences up to the limit`() {
        val chunks = TextChunker.chunk("你好。世界！再见？", 150)
        assertEquals(listOf("你好。世界！再见？"), chunks)
        val limited = TextChunker.chunk("你好。世界！再见？", 4)
        assertEquals("你好。世界！再见？", limited.joinToString(""))
        limited.forEach { assertTrue(it.length <= 4) }
    }

    @Test
    fun `blank input yields no chunks`() {
        assertTrue(TextChunker.chunk("").isEmpty())
        assertTrue(TextChunker.chunk("   \n ").isEmpty())
        assertFalse(TextChunker.chunk("a").isEmpty())
    }
}
