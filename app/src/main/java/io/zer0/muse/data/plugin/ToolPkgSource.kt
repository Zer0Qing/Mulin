package io.zer0.muse.data.plugin

/** Filter literal snippets in preflight. Runtime module resolution always applies its own allowlist. */
internal object ToolPkgSource {
    fun isCode(source: String, offset: Int): Boolean {
        var quote = ' '
        var i = 0
        while (i < offset) {
            val current = source[i++]
            when {
                quote == '\n' -> if (current == '\n') quote = ' '
                quote == '*' -> if (current == '*' && source.getOrNull(i) == '/') {
                    i++
                    quote = ' '
                }
                quote != ' ' -> when {
                    current == '\\' -> i++
                    current == quote || (quote != '`' && current == '\n') -> quote = ' '
                }
                current == '\'' || current == '"' || current == '`' -> quote = current
                current == '/' && source.getOrNull(i) == '/' -> {
                    quote = '\n'
                    i++
                }
                current == '/' && source.getOrNull(i) == '*' -> {
                    quote = '*'
                    i++
                }
            }
        }
        return quote == ' '
    }
}
