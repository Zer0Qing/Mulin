package io.zer0.memory.runtime

import io.zer0.memory.budget.LlmBudget

/**
 * 把 [MemoryReadResult] 渲染成注入文本。
 *
 * 与数据读取解耦，保证列表、搜索、prompt 看到的是同一份结构化结果；
 * 这里只做确定性文本拼接，不调用模型。
 */
object MemoryPromptRenderer {

    private val plainListItem = Regex(
        """(?![0-9]{1,9}\.(?: |$))[\p{L}\p{N}][\p{L}\p{M}\p{N} .,!?;:'"，。！？；：、‘’“”]*""",
    )

    data class RenderedPrompt(
        val text: String,
        val sourceKeys: List<String>,
        /** 运行时选取记忆时的用量。 */
        val usedTokens: Int,
        val truncated: Boolean,
    ) {
        /** 按完整渲染正文估算，包含标题、列表符号和分隔。 */
        val renderedTokens: Int get() = LlmBudget.countTokens(text)
    }

    fun render(result: MemoryReadResult, locale: String = "zh-CN"): String {
        return renderText(result, locale, compactLists = true)
    }

    fun renderDetailed(result: MemoryReadResult, locale: String = "zh-CN"): RenderedPrompt = RenderedPrompt(
        text = render(result, locale),
        sourceKeys = result.sources.map { it.key },
        usedTokens = result.usedTokens,
        truncated = result.truncated,
    )

    /** 用调用方的正文处理规则检查预算，返回保留原裁剪行为的渲染正文。 */
    fun renderForBudget(result: MemoryReadResult, locale: String, tokenBudget: Int, prepareForBudget: (String) -> String): String {
        val compact = render(result, locale)
        if (tokenBudget <= 0) return compact

        val expanded = renderText(result, locale, compactLists = false)
        if (compact == expanded) return compact

        val expandedTokens = LlmBudget.countTokens(prepareForBudget(expanded))
        return if (expandedTokens > tokenBudget || LlmBudget.countTokens(prepareForBudget(compact)) > expandedTokens) {
            expanded
        } else {
            compact
        }
    }

    private fun renderText(result: MemoryReadResult, locale: String, compactLists: Boolean): String {
        val isZh = locale.startsWith("zh")
        val parts = mutableListOf<String>()
        var canCompact = compactLists

        fun appendList(heading: String, items: List<String>) {
            if (items.isEmpty()) return
            parts += heading
            parts += buildString {
                items.forEachIndexed { index, item ->
                    val plain = canCompact && isPlainListItem(item)
                    if (index > 0) append(if (plain) "\n" else "\n\n")
                    append("- ").append(item)
                    // 未确认的内容可以打开跨行块，后续分隔保留原样。
                    canCompact = plain
                }
            }
        }

        appendList(
            if (isZh) "## 置顶记忆（用户要求始终记住的内容）" else "## Pinned Memories",
            result.pinned.map { it.content },
        )
        appendList(if (isZh) "## 重要事实" else "## Key facts", result.facts.map { it.fact })

        result.compiled?.sections.orEmpty().entries
            .filter { it.value.isNotBlank() }
            .forEach { (section, content) ->
                if (section == "facts") return@forEach
                parts += when (section) {
                    "today" -> if (isZh) "## 今天" else "## Today"
                    "week" -> if (isZh) "## 本周早些时候" else "## Earlier this week"
                    "longterm" -> if (isZh) "## 长期情况" else "## Long-term context"
                    else -> section
                }
                parts += content
            }

        return parts.joinToString("\n\n").trim()
    }

    private fun isPlainListItem(item: String): Boolean =
        !item.endsWith(' ') && !item.contains("www.", ignoreCase = true) && plainListItem.matches(item)
}
