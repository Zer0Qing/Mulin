package io.zer0.ai.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K04.06: 跨分片代理对缓冲 — 合法代理对跨分片不被拆坏,三路(正文/推理/工具参数)互相隔离,
 * 取消/出错不伪造内容。
 */
class SurrogateStreamBoundaryTest {

    private val emoji = "\uD83D\uDE00" // U+1F600

    // ── 正文 ──────────────────────────────────────────────────────────

    @Test
    fun `content surrogate pair split across chunks is reassembled`() {
        val high = emoji.substring(0, 1)
        val low = emoji.substring(1, 2)
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ContentDelta("看$high"),
            ChatStreamEvent.ContentDelta("${low}中文"),
            ChatStreamEvent.Done("stop"),
        ).normalize()
        assertEquals("看${emoji}中文", result.text)
    }

    @Test
    fun `trailing lone high surrogate at done becomes one replacement char`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ContentDelta("a\uD83D"),
            ChatStreamEvent.Done("stop"),
        ).normalize()
        assertEquals("a\uFFFD", result.text)
    }

    @Test
    fun `lone surrogates inside a chunk are replaced without touching valid pairs`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ContentDelta("x\uDE00y$emoji\uD83Dz"),
            ChatStreamEvent.Done("stop"),
        ).normalize()
        assertEquals("x\uFFFDy${emoji}\uFFFDz", result.text)
    }

    @Test
    fun `interrupted stream keeps text but does not invent a replacement for pending high surrogate`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ContentDelta("half\uD83D"),
            ChatStreamEvent.StreamInterrupted("cut"),
        ).normalize()
        assertEquals("half", result.text)
        assertTrue(result.interrupted)
    }

    @Test
    fun `error drops pending high surrogate and keeps completed pairs`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ContentDelta("$emoji\uD83D"),
            ChatStreamEvent.Error("boom"),
        ).normalize()
        assertEquals(emoji, result.text)
        assertEquals("boom", result.error)
    }

    @Test
    fun `cancellation leaves no fabricated content`() = runTest {
        val low = emoji.substring(1, 2)
        val gate = CompletableDeferred<Unit>()
        val firstPreview = CompletableDeferred<String>()
        val source = flow {
            emit(ChatStreamEvent.ContentDelta("part\uD83D"))
            gate.await()
            emit(ChatStreamEvent.ContentDelta(low + "tail"))
            emit(ChatStreamEvent.Done("stop"))
        }
        val previews = mutableListOf<String>()
        val job = backgroundScope.launch {
            source.collectCompletedText { text ->
                previews += text
                firstPreview.complete(text)
            }
        }
        // 等第一片进入预览后再取消:暂存的高代理项不得以替换字符形式写出
        assertEquals("part", firstPreview.await())
        job.cancel()
        job.join()
        assertEquals(listOf("part"), previews)
        assertFalse(previews.joinToString("").contains('\uFFFD'))
    }

    // ── 推理 ──────────────────────────────────────────────────────────

    @Test
    fun `reasoning surrogate pair split across chunks is reassembled independently of content`() {
        val high = emoji.substring(0, 1)
        val low = emoji.substring(1, 2)
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ReasoningDelta("想$high"),
            ChatStreamEvent.ContentDelta("正文"),
            ChatStreamEvent.ReasoningDelta(low),
            ChatStreamEvent.Done("stop"),
        ).normalize()
        assertEquals("正文", result.text)
        assertEquals("想$emoji", result.reasoning)
    }

    @Test
    fun `pending reasoning high surrogate never leaks into content`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ReasoningDelta("r\uD83D"),
            ChatStreamEvent.ContentDelta("c"),
            ChatStreamEvent.Done("stop"),
        ).normalize()
        assertEquals("c", result.text)
        assertEquals("r\uFFFD", result.reasoning)
    }

    // ── 工具参数 ──────────────────────────────────────────────────────

    @Test
    fun `tool arguments surrogate pair split across chunks is reassembled`() {
        val high = emoji.substring(0, 1)
        val low = emoji.substring(1, 2)
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ToolCallDelta(index = 0, id = "c1", name = "f", argumentsDelta = "{\"t\":\"$high"),
            ChatStreamEvent.ContentDelta("正文"),
            ChatStreamEvent.ToolCallDelta(index = 0, argumentsDelta = "${low}\"}"),
            ChatStreamEvent.Done("tool_calls"),
        ).normalize()
        assertEquals("{\"t\":\"$emoji\"}", result.toolCalls.single().arguments)
        assertEquals("正文", result.text)
    }

    @Test
    fun `pending tool argument surrogate is isolated per index and flushed only at done`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ToolCallDelta(index = 0, name = "f", argumentsDelta = "{\"t\":\"a\uD83D"),
            ChatStreamEvent.ToolCallDelta(index = 1, name = "g", argumentsDelta = "{\"t\":\"b"),
            ChatStreamEvent.Done("tool_calls"),
        ).normalize()
        assertEquals("{\"t\":\"a\uFFFD", result.toolCalls[0].arguments)
        assertEquals("{\"t\":\"b", result.toolCalls[1].arguments)
    }

    @Test
    fun `snapshot tool arguments clear pending surrogate before replacing`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ToolCallDelta(index = 0, name = "f", argumentsDelta = "{\"t\":\"\uD83D"),
            ChatStreamEvent.ToolCallDelta(index = 0, argumentsDelta = "{\"t\":\"ok\"}", isSnapshot = true),
            ChatStreamEvent.Done("tool_calls"),
        ).normalize()
        assertEquals("{\"t\":\"ok\"}", result.toolCalls.single().arguments)
    }

    @Test
    fun `interrupted stream does not fabricate replacement in tool arguments`() {
        val result = listOf<ChatStreamEvent>(
            ChatStreamEvent.ToolCallDelta(index = 0, name = "f", argumentsDelta = "{\"t\":\"$emoji\uD83D"),
            ChatStreamEvent.StreamInterrupted("cut"),
        ).normalize()
        assertEquals("{\"t\":\"$emoji", result.toolCalls.single().arguments)
        assertTrue(result.interrupted)
    }

    // ── collectCompletedText 预览 ─────────────────────────────────────

    @Test
    fun `preview never shows a half surrogate and final text is complete`() = runTest {
        val high = emoji.substring(0, 1)
        val low = emoji.substring(1, 2)
        val previews = mutableListOf<String>()
        val result = flowOf(
            ChatStreamEvent.ContentDelta("a$high"),
            ChatStreamEvent.ContentDelta(low),
            ChatStreamEvent.Done("stop"),
        ).collectCompletedText { previews += it }
        assertEquals("a$emoji", result.text)
        assertTrue(previews.none { it.endsWith(high) })
        assertEquals(listOf("a", "a$emoji"), previews)
    }
}
