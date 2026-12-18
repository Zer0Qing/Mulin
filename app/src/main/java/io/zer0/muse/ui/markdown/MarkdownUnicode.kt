package io.zer0.muse.ui.markdown

/**
 * Markdown 入口的 Unicode 清洗。
 *
 * 孤立代理项(无配对的高/低代理)进入 Compose 文本布局会渲染为缺字方块或触发字体回退异常,
 * 也会让缓存键与解析结果按原始损坏文本分裂。这里只把孤立代理替换为 U+FFFD,
 * 合法代理对(emoji 等增补平面字符)原样保留;没有代理项时零拷贝返回原串。
 */
internal const val LONE_SURROGATE_REPLACEMENT: Char = '\uFFFD'

internal fun sanitizeMarkdownText(text: String): String {
    var firstLone = -1
    var i = 0
    val length = text.length
    while (i < length) {
        val c = text[i]
        if (c.isHighSurrogate()) {
            if (i + 1 < length && text[i + 1].isLowSurrogate()) {
                i += 2
                continue
            }
            if (firstLone < 0) firstLone = i
        } else if (c.isLowSurrogate()) {
            if (firstLone < 0) firstLone = i
        }
        i++
    }
    if (firstLone < 0) return text
    val out = StringBuilder(length)
    out.append(text, 0, firstLone)
    var j = firstLone
    while (j < length) {
        val c = text[j]
        if (c.isHighSurrogate()) {
            if (j + 1 < length && text[j + 1].isLowSurrogate()) {
                out.append(c).append(text[j + 1])
                j += 2
                continue
            }
            out.append(LONE_SURROGATE_REPLACEMENT)
        } else if (c.isLowSurrogate()) {
            out.append(LONE_SURROGATE_REPLACEMENT)
        } else {
            out.append(c)
        }
        j++
    }
    return out.toString()
}
