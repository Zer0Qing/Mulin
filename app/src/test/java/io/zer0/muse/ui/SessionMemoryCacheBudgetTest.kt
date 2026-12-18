package io.zer0.muse.ui

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.ui.memory.SessionMemoryCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话缓存的估算字节预算（观察 15.03）。
 *
 * 条数上限之外叠加保守内存预算：长正文、工具结果与图片 base64 会放大单条会话占用。
 * 这里只验证预算口径、淘汰顺序、回调语义与"超大单条不挤掉其余缓存"，
 * 不触碰数据库或任何磁盘资料。
 */
class SessionMemoryCacheBudgetTest {

    private fun pageOf(content: String, images: List<String> = emptyList()): MessageHistoryPage =
        MessageHistoryPage(
            listOf(
                UIMessage(
                    role = MessageRole.USER,
                    content = content,
                    imageBase64List = images,
                ),
            ),
            null,
        )

    @Test
    fun `估算随正文与图片单调增长且计入空页固定开销`() {
        val empty = SessionMemoryCache.estimateBytes(MessageHistoryPage(emptyList(), null))
        val short = SessionMemoryCache.estimateBytes(pageOf("短"))
        val long = SessionMemoryCache.estimateBytes(pageOf("长".repeat(1000)))
        val withImage = SessionMemoryCache.estimateBytes(pageOf("短", listOf("A".repeat(5000))))

        assertTrue("空页也应有固定开销", empty > 0L)
        assertTrue("正文更长估算应更大", long > short)
        assertTrue("1000 字符至少多出 2 字节/字符", long - short >= 2L * (1000 - 1))
        assertTrue("图片 base64 应计入估算", withImage > short + 2L * 5000)
    }

    @Test
    fun `工具结果与推理等嵌套字符串计入估算`() {
        val plain = pageOf("正文")
        val withReasoning = MessageHistoryPage(
            listOf(UIMessage(role = MessageRole.ASSISTANT, content = "正文", reasoning = "推".repeat(400))),
            null,
        )
        val withTool = MessageHistoryPage(
            listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    content = "正文",
                    toolCallInfo = ToolCallInfo(
                        toolName = "read_file",
                        arguments = "arg".repeat(200),
                        result = "res".repeat(600),
                        isSuccess = true,
                    ),
                ),
            ),
            null,
        )

        val base = SessionMemoryCache.estimateBytes(plain)
        assertTrue(SessionMemoryCache.estimateBytes(withReasoning) > base + 2L * 400)
        assertTrue(SessionMemoryCache.estimateBytes(withTool) > base + 2L * 600)
    }

    @Test
    fun `字节预算按访问序淘汰最久未使用的会话并回调`() {
        val page = pageOf("x")
        val unit = SessionMemoryCache.estimateBytes(page)
        var budget = unit * 2
        val cache = SessionMemoryCache(maxBytesProvider = { budget }, maxSizeProvider = { 10 })
        val evicted = mutableListOf<String>()
        cache.evictListener = { id, _ -> evicted.add(id) }

        cache.put("a", page)
        cache.put("b", page)
        assertEquals(2, cache.size())
        assertTrue("预算内不淘汰", evicted.isEmpty())

        cache.put("c", page)
        assertEquals("超出预算淘汰最久未访问的 a", listOf("a"), evicted)
        assertFalse(cache.contains("a"))
        assertTrue(cache.contains("b"))
        assertTrue(cache.contains("c"))

        cache.get("b")
        cache.put("d", page)
        assertEquals("命中后 b 变新，应淘汰 c", listOf("a", "c"), evicted)

        budget = unit
        cache.trimToSize()
        assertEquals("调低预算后只保留最近访问的 d", listOf("a", "c", "b"), evicted)
        assertEquals(1, cache.size())
        assertTrue(cache.contains("d"))
        assertTrue("淘汰后估算合计不超预算", cache.byteSize() <= unit)
    }

    @Test
    fun `超大单条不入缓存也不挤掉其余会话`() {
        val page = pageOf("x")
        val unit = SessionMemoryCache.estimateBytes(page)
        val cache = SessionMemoryCache(maxBytesProvider = { unit * 4 }, maxSizeProvider = { 10 })
        val evicted = mutableListOf<String>()
        cache.evictListener = { id, _ -> evicted.add(id) }

        cache.put("a", page)
        cache.put("b", page)
        cache.put("c", page)
        val before = cache.byteSize()

        val huge = pageOf("巨".repeat(10_000))
        assertTrue(SessionMemoryCache.estimateBytes(huge) > unit * 4)
        cache.put("huge", huge)

        assertEquals("其余会话原样保留", 3, cache.size())
        assertTrue(cache.contains("a") && cache.contains("b") && cache.contains("c"))
        assertFalse(cache.contains("huge"))
        assertNull(cache.get("huge"))
        assertTrue("超大单条不触发淘汰回调", evicted.isEmpty())
        assertEquals("估算合计不变", before, cache.byteSize())
    }

    @Test
    fun `已有键被超大新值覆盖时移除旧快照并回调一次`() {
        val old = pageOf("旧内容")
        val unit = SessionMemoryCache.estimateBytes(old)
        val cache = SessionMemoryCache(maxBytesProvider = { unit * 4 }, maxSizeProvider = { 10 })
        val evicted = mutableListOf<Pair<String, Int>>()
        cache.evictListener = { id, messages -> evicted.add(id to messages.size) }

        cache.put("a", old)
        cache.put("b", old)
        val huge = pageOf("巨".repeat(10_000))
        cache.put("a", huge)

        assertEquals("回调一次且带旧条目的消息", listOf("a" to 1), evicted)
        assertFalse("旧快照不应继续命中", cache.contains("a"))
        assertTrue("其他会话不受影响", cache.contains("b"))
        assertEquals("b 的估算", SessionMemoryCache.estimateBytes(old), cache.byteSize())
    }

    @Test
    fun `显式移除清理与命中读取都不触发淘汰回调`() {
        val page = pageOf("x")
        val unit = SessionMemoryCache.estimateBytes(page)
        val cache = SessionMemoryCache(maxBytesProvider = { unit * 10 }, maxSizeProvider = { 10 })
        val evicted = mutableListOf<String>()
        cache.evictListener = { id, _ -> evicted.add(id) }

        cache.put("a", page)
        cache.put("b", page)
        cache.put("c", page)
        cache.get("a")
        cache.put("a", page)
        cache.remove("b")
        assertEquals("只留下 a 时 c 属于表里已不存在", 1, cache.pruneAbsent(listOf("a")))
        cache.put("c", pageOf("y".repeat(100)))
        cache.clear()

        assertTrue("put 覆盖、get、remove、pruneAbsent、clear 都不应回调", evicted.isEmpty())
        assertEquals(0, cache.size())
        assertEquals(0L, cache.byteSize())
    }

    @Test
    fun `字节合计按键隔离并在覆盖时替换旧值`() {
        val small = pageOf("小")
        val big = pageOf("大".repeat(500))
        val cache = SessionMemoryCache(maxBytesProvider = { 1L shl 30 }, maxSizeProvider = { 10 })

        cache.put("a", small)
        cache.put("b", small)
        cache.put("a", big)
        assertEquals(2, cache.size())
        assertEquals(
            "同一键覆盖后只计新值",
            SessionMemoryCache.estimateBytes(big) + SessionMemoryCache.estimateBytes(small),
            cache.byteSize(),
        )

        cache.remove("a")
        assertEquals(SessionMemoryCache.estimateBytes(small), cache.byteSize())
        cache.remove("不存在")
        assertEquals(SessionMemoryCache.estimateBytes(small), cache.byteSize())
    }

    @Test
    fun `尾随 lambda 仍绑定条数上限`() {
        val page = MessageHistoryPage(emptyList(), null)
        val cache = SessionMemoryCache { 3 }
        val evicted = mutableListOf<String>()
        cache.evictListener = { id, _ -> evicted.add(id) }
        repeat(5) { cache.put("$it", page) }

        assertEquals(3, cache.size())
        assertEquals(listOf("0", "1"), evicted)
        assertTrue(cache.contains("4"))
    }
}
