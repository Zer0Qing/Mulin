package io.zer0.muse.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M4.3: 统一上下文预算测试 — 分区上限、头部保留截断、截断注记可诊断。
 */
class ContextBudgetTest {

    @Test
    fun `text within limit passes through unchanged`() {
        val budget = ContextBudget()
        val result = budget.clamp(ContextSection.LONG_TERM_MEMORY, "短文本")
        assertFalse(result.truncated)
        assertEquals("短文本", result.text)
        assertEquals(3, result.originalChars)
    }

    @Test
    fun `oversized memory section is head-truncated with diagnostic notice`() {
        val budget = ContextBudget()
        val big = "m".repeat(30_000)
        val result = budget.clamp(ContextSection.LONG_TERM_MEMORY, big)
        assertTrue(result.truncated)
        assertEquals(30_000, result.originalChars)
        // 保留头部
        assertTrue(result.text.startsWith("m".repeat(1_000)))
        // 注记包含分区、原始长度与上限,可诊断
        assertTrue(result.text.contains("分区=LONG_TERM_MEMORY"))
        assertTrue(result.text.contains("原始 30000"))
        assertTrue(result.text.contains("上限 24000"))
    }

    @Test
    fun `attachment clamping keeps user text intact in buildSendText`() {
        // 用户输入在拼接顺序最后,不得被附件截断吞掉
        val budget = ContextBudget(
            mapOf(ContextSection.ATTACHMENT_TEXT to 100),
        )
        val docs = listOf("d".repeat(200))
        val raw = "用户的问题"
        // 模拟 buildSendText 的行为(真实函数在 app 模块,这里验证预算语义)
        val clampedDoc = budget.clampText(ContextSection.ATTACHMENT_TEXT, docs.joinToString("\n\n---\n\n"))
        val send = "$clampedDoc\n\n---\n\n$raw"
        assertTrue(send.endsWith(raw))
        assertTrue(send.contains("内容已按上下文预算截断"))
    }

    @Test
    fun `unlimited sections without configured limit pass through`() {
        val budget = ContextBudget(emptyMap())
        val big = "x".repeat(500_000)
        val result = budget.clamp(ContextSection.TOOL_SCHEMA, big)
        assertFalse(result.truncated)
        assertEquals(big, result.text)
    }

    @Test
    fun `default limits cover every section`() {
        ContextSection.entries.forEach { section ->
            assertTrue("分区 $section 应有默认上限", ContextBudget.DEFAULT_LIMITS.containsKey(section))
        }
    }

    @Test
    fun `vision description clamp bounds injected descriptions`() {
        val budget = ContextBudget()
        val big = "图里是".repeat(10_000) // 30_000 字符
        val result = budget.clamp(ContextSection.VISION_DESCRIPTION, big)
        assertTrue(result.truncated)
        // 审查修复(P2)回归:注记计入预算,结果总长不得超过配置上限
        assertTrue(result.text.length <= 12_000)
    }

    @Test
    fun `truncated result never exceeds the configured limit`() {
        val budget = ContextBudget(mapOf(ContextSection.RELEVANT_MEMORY to 500))
        val result = budget.clamp(ContextSection.RELEVANT_MEMORY, "x".repeat(10_000))
        assertTrue(result.truncated)
        assertTrue("实际长度 ${result.text.length}", result.text.length <= 500)
        assertTrue(result.text.contains("内容已按上下文预算截断"))
    }

    @Test
    fun `surrogate pairs straddling the budget cut are dropped whole`() {
        // 非基本平面汉字(U+20000)与 emoji 各占两个 char;任意预算下都不应留下孤立代理
        val section = ContextSection.RELEVANT_MEMORY
        val text = "a" + "\uD840\uDC00".repeat(300)
        (60..200).forEach { limit ->
            val notice = ContextBudget.truncationNotice(section, text.length, limit)
            val headLength = limit - notice.length
            val result = ContextBudget(mapOf(section to limit)).clamp(section, text)
            assertTrue("上限 $limit 结果 ${result.text.length} 超了", result.text.length <= limit)
            assertTrue("上限 $limit 留下了孤立代理", result.text.hasNoDanglingSurrogate())
            assertTrue("上限 $limit 未标记截断", result.truncated)
            if (headLength > 0) {
                assertTrue("上限 $limit 应保留注记", result.text.contains("内容已按上下文预算截断"))
                assertTrue("上限 $limit 应保留头部", result.text.startsWith("a"))
            }
        }
    }

    @Test
    fun `tiny budget drops the notice instead of exceeding the limit`() {
        val section = ContextSection.RELEVANT_MEMORY
        val text = "\uD83D\uDE00".repeat(100)
        listOf(1, 2, 3, 5, 9).forEach { limit ->
            val result = ContextBudget(mapOf(section to limit)).clamp(section, text)
            assertTrue("上限 $limit 结果 ${result.text.length} 超了", result.text.length <= limit)
            assertTrue("上限 $limit 留下了孤立代理", result.text.hasNoDanglingSurrogate())
            assertTrue(result.truncated)
            assertEquals(text.length, result.originalChars)
        }
        // 上限 3:首字符是代理对占 2 char,无法在 3 char 内保留整对加半个,只能留整对
        val three = ContextBudget(mapOf(section to 3)).clamp(section, text)
        assertEquals("\uD83D\uDE00", three.text)
    }

    @Test
    fun `non-positive limit yields empty truncated result`() {
        val section = ContextSection.RELEVANT_MEMORY
        val result = ContextBudget(mapOf(section to 0)).clamp(section, "任意内容")
        assertTrue(result.truncated)
        assertEquals("", result.text)
        assertEquals(4, result.originalChars)
    }

    private fun String.hasNoDanglingSurrogate(): Boolean {
        forEachIndexed { i, c ->
            if (c.isHighSurrogate() && (i + 1 >= length || !this[i + 1].isLowSurrogate())) return false
            if (c.isLowSurrogate() && (i == 0 || !this[i - 1].isHighSurrogate())) return false
        }
        return true
    }
}
