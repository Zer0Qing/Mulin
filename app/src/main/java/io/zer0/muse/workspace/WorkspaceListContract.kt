package io.zer0.muse.workspace

/**
 * 目录列举的**结果合同**（对比清单 P2-01「目录游标」）。
 *
 * 原来的问题：`workspace_list` 把目录里所有条目一次性拼出来。
 * 一个几千项的目录会直接把上下文吃光，而且用户看到的是一段没有尽头、也没法接着看的清单。
 *
 * 这里不做真正的分页游标（多一个 offset 参数会让模型反复试探），而是：
 * **截断到上限 + 明确告诉它还有多少项、下一步该怎么做**。
 * 对模型来说，"缩小范围"比"翻页"更可靠 —— 它看得见自己在哪一层。
 */
object WorkspaceListContract {

    /** 一次最多展示多少项。 */
    const val MAX_ENTRIES = 200

    data class Rendered(val text: String, val shown: Int, val hidden: Int) {
        val truncated: Boolean get() = hidden > 0
    }

    /** 一条目录项与它的资源标识；翻页游标和滚动锚点只用 key，不用会漂移的下标。 */
    data class Entry(val key: String, val line: String)

    data class Page(
        val entries: List<Entry>,
        val total: Int,
        val nextCursor: String?,
        val anchorIndex: Int?,
    ) {
        val shown: Int get() = entries.size
        val truncated: Boolean get() = nextCursor != null
    }

    /**
     * 按资源标识分页。
     *
     * [cursor] 是上一页给出的下一页首项标识：即使两页之间插入了别的文件，也从同一项继续，
     * 不按旧下标重算。给出 [anchor] 时按标识找到当前所在位置并返回目标附近的一页，
     * 找不到目标则从开头给出第一页（[Page.anchorIndex] 为 null 表示未定位到）。
     */
    fun page(
        entries: List<Entry>,
        cursor: String? = null,
        anchor: String? = null,
        maxEntries: Int = MAX_ENTRIES,
    ): Page {
        val cap = maxEntries.coerceAtLeast(1)
        if (entries.isEmpty()) return Page(emptyList(), 0, nextCursor = null, anchorIndex = null)
        val anchorIndex = anchor?.let { key -> entries.indexOfFirst { it.key == key }.takeIf { it >= 0 } }
        val start = when {
            anchorIndex != null -> (anchorIndex - cap / 2).coerceAtLeast(0)
            cursor != null -> entries.indexOfFirst { it.key == cursor }.let { if (it >= 0) it else 0 }
            else -> 0
        }
        val window = entries.drop(start).take(cap)
        val next = entries.getOrNull(start + window.size)?.key
        return Page(window, entries.size, nextCursor = next, anchorIndex = anchorIndex)
    }

    /** 分页版渲染：未截断时与 [render] 相同，截断时给出按标识续页的游标。 */
    fun renderPage(page: Page, maxEntries: Int = MAX_ENTRIES): Rendered {
        if (page.entries.isEmpty()) return Rendered("(empty)", shown = 0, hidden = page.total)
        val lines = page.entries.map(Entry::line)
        val hidden = (page.total - page.entries.size).coerceAtLeast(0)
        val text = when {
            !page.truncated -> lines.joinToString("\n")
            else -> {
                val cap = maxEntries.coerceAtLeast(1)
                val cursor = page.nextCursor?.let { "；继续请带 cursor=$it" }.orEmpty()
                val hint = "--- 还有 $hidden 项未显示（上限 $cap）：可缩小 path 到子目录$cursor，" +
                    "或用 workspace_grep 直接找内容 ---"
                (lines + hint).joinToString("\n")
            }
        }
        return Rendered(text, shown = lines.size, hidden = hidden)
    }

    /**
     * @param lines 每条目录项的展示行（调用方已排好序）
     */
    fun render(lines: List<String>, maxEntries: Int = MAX_ENTRIES): Rendered {
        val cap = maxEntries.coerceAtLeast(1)
        if (lines.isEmpty()) return Rendered("(empty)", shown = 0, hidden = 0)
        if (lines.size <= cap) return Rendered(lines.joinToString("\n"), shown = lines.size, hidden = 0)
        val shown = lines.take(cap)
        val hidden = lines.size - cap
        val hint = "--- 还有 $hidden 项未显示（上限 $cap）：请缩小 path 到子目录，或用 workspace_grep 直接找内容 ---"
        return Rendered((shown + hint).joinToString("\n"), shown = cap, hidden = hidden)
    }
}
