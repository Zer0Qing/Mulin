package io.zer0.memory.runtime

import io.zer0.memory.budget.LlmBudget
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.summary.SessionSummaryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPromptRendererTest {

    @Test
    fun `Chinese items retain complete conditions and order`() {
        val result = readResult(
            pinned = listOf("始终记得青羽计划，仅限本地。", "先问本人，再整理纸桥笔记。"),
            facts = listOf("周四仍走东门，不是周五。", "青羽只在下雨时取消。", "周四仍走东门，不是周五。"),
        )

        val text = compare(result, locale = "zh-CN", corpus = 1, round = 1)

        assertEquals(
            "## 置顶记忆（用户要求始终记住的内容）\n\n" +
                "- 始终记得青羽计划，仅限本地。\n- 先问本人，再整理纸桥笔记。\n\n" +
                "## 重要事实\n\n- 周四仍走东门，不是周五。\n- 青羽只在下雨时取消。\n- 周四仍走东门，不是周五。",
            text,
        )
    }

    @Test
    fun `English items retain exact names and qualifiers`() {
        val result = readResult(
            pinned = listOf("Always retain Paper Bridge", "Keep the north gate available"),
            facts = listOf("Rowan arrives on Thursday only", "Robin does not use the Blue Hall"),
        )

        val text = compare(result, locale = "en-US", corpus = 2, round = 1)

        assertEquals(
            "## Pinned Memories\n\n- Always retain Paper Bridge\n- Keep the north gate available\n\n" +
                "## Key facts\n\n- Rowan arrives on Thursday only\n- Robin does not use the Blue Hall",
            text,
        )
    }

    @Test
    fun `mixed turns render current selection with no memory of their own`() {
        val oldValue = "青羽 uses Blue Hall on Thursday only"
        val newValue = "青羽 uses Green Hall on Friday only"
        val recentFact = "行程 under review until noon"
        val first = readResult(
            pinned = listOf("保留 Rowan 的纸桥计划", "Keep East Gate available"),
            facts = listOf(oldValue, recentFact),
        )
        val corrected = first.copy(facts = factRows(listOf(recentFact, newValue)))

        val turnOne = compare(first, locale = "zh-CN", corpus = 3, round = 1)
        val turnTwo = compare(corrected, locale = "zh-CN", corpus = 3, round = 2)
        val turnThree = compare(corrected, locale = "zh-CN", corpus = 3, round = 3)

        assertTrue(turnOne.contains(oldValue))
        assertFalse(turnTwo.contains(oldValue))
        assertTrue(turnTwo.indexOf(recentFact) < turnTwo.indexOf(newValue))
        assertEquals(turnTwo, turnThree)
    }

    @Test
    fun `compiled block markdown and blank sections retain their existing layout`() {
        val result = readResult(
            sections = linkedMapOf(
                "facts" to "Unused compiled fact",
                "today" to "Paragraph one\n\nParagraph two",
                "week" to "  \n\t",
                "longterm" to "- Branch A\n  - Nested child\n\n> Quoted note",
                "## Other" to "```txt\nline one\n\nline two\n```",
            ),
        )

        assertEquals(
            "## Today\n\nParagraph one\n\nParagraph two\n\n" +
                "## Long-term context\n\n- Branch A\n  - Nested child\n\n> Quoted note\n\n" +
                "## Other\n\n```txt\nline one\n\nline two\n```",
            MemoryPromptRenderer.render(result, locale = "en-US"),
        )
    }

    @Test
    fun `unconfirmed item preserves surrounding and later block boundaries`() {
        val specialItems = listOf(
            "## User heading",
            "- nested item",
            "1. ordered item",
            "1.",
            "> quoted text",
            "---",
            "```txt",
            "<div>",
            "</agent_memory>",
            "A **marked** word",
            "A [link](https://example.invalid)",
            "A bare www.example.invalid link",
            "A | B",
            "A \\ literal escape",
            "A `code` span",
            "A &amp; B",
            "Indented\n    code",
            "A\n\nB",
            "A\r\nB",
            "A\rB",
            "A\u2028B",
            "A  ",
            " Leading space",
            "\tIndented",
            "",
        )

        specialItems.forEach { special ->
            val result = readResult(
                pinned = listOf("One plain item", special, "Another plain item", "Last plain item"),
                facts = listOf("First fact", "Second fact"),
            )
            assertEquals(legacyText(result, "en-US"), MemoryPromptRenderer.render(result, "en-US"))
        }
    }

    @Test
    fun `leading plain items compact without moving the following multiline block`() {
        val result = readResult(
            pinned = listOf("First pin", "Second pin", "Two lines\r\n  - Nested item", "Next pin"),
            facts = listOf("First fact", "Second fact"),
            sections = linkedMapOf("today" to "Today first\n\nToday second"),
        )
        val old = legacyText(result, "en-US")

        assertEquals(
            old.replace("- First pin\n\n- Second pin", "- First pin\n- Second pin"),
            MemoryPromptRenderer.render(result, "en-US"),
        )
    }

    @Test
    fun `budget checks use prepared text and preserve existing clip input`() {
        val result = readResult(
            pinned = listOf("Keep original context", "Keep ordering"),
            facts = listOf("First fact", "Second fact"),
            sections = linkedMapOf("today" to "Text </agent_memory>"),
        )
        val prepareForBudget: (String) -> String = {
            "Fixed preparation prefix ".repeat(8) + it.replace("</", "<\u200B/")
        }
        val expanded = legacyText(result, "en-US")
        val compact = MemoryPromptRenderer.render(result, "en-US")
        val expandedTokens = LlmBudget.countTokens(prepareForBudget(expanded))
        val compactTokens = LlmBudget.countTokens(prepareForBudget(compact))
        val tightBudget = expandedTokens - 1

        assertTrue(tightBudget > 0)
        assertFalse(expanded == compact)
        val rawBudget = LlmBudget.countTokens(expanded)
        assertTrue(rawBudget < expandedTokens)
        assertEquals(expanded, MemoryPromptRenderer.renderForBudget(result, "en-US", rawBudget, prepareForBudget))
        assertEquals(expanded, MemoryPromptRenderer.renderForBudget(result, "en-US", tightBudget, prepareForBudget))
        val fittingText = MemoryPromptRenderer.renderForBudget(result, "en-US", expandedTokens, prepareForBudget)
        assertEquals(if (compactTokens <= expandedTokens) compact else expanded, fittingText)
        assertTrue(LlmBudget.countTokens(prepareForBudget(fittingText)) <= expandedTokens)
        assertEquals(compact, MemoryPromptRenderer.renderForBudget(result, "en-US", 0, prepareForBudget))
    }

    @Test
    fun `non rendered memory retains read accounting without fabricating prompt text`() {
        val result = readResult(sections = mapOf("facts" to "Unused compiled fact")).copy(
            sessionSummary = SessionSummaryManager.SummaryData(
                sessionId = "fixture-session",
                createdAt = fixtureTime,
                updatedAt = fixtureTime,
                summary = "Summary for a separate injection path",
                messageCount = 4,
            ),
        )
        val rendered = MemoryPromptRenderer.renderDetailed(result)

        assertEquals("", rendered.text)
        assertEquals(0, rendered.renderedTokens)
        assertEquals(result.usedTokens, rendered.usedTokens)
        assertEquals(result.sources.map { it.key }, rendered.sourceKeys)
        assertEquals(result.truncated, rendered.truncated)
    }

    private fun compare(result: MemoryReadResult, locale: String, corpus: Int, round: Int): String {
        val expanded = legacyText(result, locale)
        val rendered = MemoryPromptRenderer.renderDetailed(result, locale)
        val expectedItems = result.pinned.map { it.content } + result.facts.map { it.fact }
        val expandedBytes = expanded.toByteArray(Charsets.UTF_8).size
        val compactBytes = rendered.text.toByteArray(Charsets.UTF_8).size
        val expandedTokens = LlmBudget.countTokens(expanded)
        val compactTokens = LlmBudget.countTokens(rendered.text)

        assertEquals(expectedItems, listItems(expanded))
        assertEquals(expectedItems, listItems(rendered.text))
        assertEquals(result.sources.map { it.key }, rendered.sourceKeys)
        assertEquals(result.usedTokens, rendered.usedTokens)
        assertEquals(result.truncated, rendered.truncated)
        assertEquals(compactTokens, rendered.renderedTokens)
        assertEquals(rendered.text, MemoryPromptRenderer.render(result, locale))
        assertEquals(expandedBytes - (result.pinned.size - 1) - (result.facts.size - 1), compactBytes)
        assertTrue(compactBytes < expandedBytes)

        println(
            "memmeter corpus=$corpus round=$round items=${expectedItems.size} " +
                "oldTokens=$expandedTokens newTokens=$compactTokens oldUtf8=$expandedBytes newUtf8=$compactBytes",
        )
        return rendered.text
    }

    private fun listItems(text: String): List<String> = text.lineSequence()
        .filter { it.startsWith("- ") }
        .map { it.removePrefix("- ") }
        .toList()

    private fun readResult(
        pinned: List<String> = emptyList(),
        facts: List<String> = emptyList(),
        sections: Map<String, String> = emptyMap(),
    ): MemoryReadResult = MemoryReadResult(
        pinned = pinned.mapIndexed { index, text ->
            PinnedMemoryStore.PinnedEntry("pin-$index", text, fixtureTime, fixtureTime)
        },
        facts = factRows(facts),
        compiled = CompiledMemorySnapshot(sections, emptyList()),
        sources = listOf(
            MemorySourceRevision(MemorySourceKind.PINNED, "pin-source", 1, "pin-fingerprint"),
            MemorySourceRevision(MemorySourceKind.COMPILED_SECTION, "facts", 2, "compiled-fingerprint"),
            MemorySourceRevision(MemorySourceKind.FACT, "fact-source", 3, "fact-fingerprint"),
        ),
        usedTokens = 2_001,
        truncated = true,
    )

    private fun factRows(texts: List<String>): List<FactStore.Fact> = texts.mapIndexed { index, text ->
        FactStore.Fact(id = index.toLong() + 1, fact = text, importance = index, createdAt = fixtureTime)
    }

    private fun legacyText(result: MemoryReadResult, locale: String): String {
        val isZh = locale.startsWith("zh")
        val parts = buildList {
            if (result.pinned.isNotEmpty()) {
                add(if (isZh) "## 置顶记忆（用户要求始终记住的内容）" else "## Pinned Memories")
                result.pinned.forEach { add("- ${it.content}") }
            }
            if (result.facts.isNotEmpty()) {
                add(if (isZh) "## 重要事实" else "## Key facts")
                result.facts.forEach { add("- ${it.fact}") }
            }
            result.compiled?.sections.orEmpty().forEach { (name, body) ->
                if (name != "facts" && body.isNotBlank()) {
                    add(
                        when (name) {
                            "today" -> if (isZh) "## 今天" else "## Today"
                            "week" -> if (isZh) "## 本周早些时候" else "## Earlier this week"
                            "longterm" -> if (isZh) "## 长期情况" else "## Long-term context"
                            else -> name
                        },
                    )
                    add(body)
                }
            }
        }
        return parts.joinToString("\n\n").trim()
    }

    private companion object {
        const val fixtureTime = "2026-12-13T00:00:00Z"
    }
}
