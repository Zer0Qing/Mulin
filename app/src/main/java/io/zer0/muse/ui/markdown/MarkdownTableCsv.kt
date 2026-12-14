package io.zer0.muse.ui.markdown

internal data class MarkdownTableCsv(val columns: Int, val rows: List<List<String>>) {
    fun writeTo(output: Appendable) {
        for (row in rows) {
            for (index in 0 until columns) {
                if (index > 0) output.append(',')
                output.append(csvCell(row.getOrElse(index) { "" }))
            }
            output.append("\r\n")
        }
    }
}

private val decimalCell = Regex("""[-+]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][-+]?[0-9]+)?""")

internal fun csvCell(value: String): String {
    val normalized = value.trimStart { it.isWhitespace() || it == '\uFEFF' || it.isISOControl() }
    val startsInControl = value.firstOrNull()?.let { it in "\t\r\n" } == true
    val startsFormula = normalized.firstOrNull()?.let { it in "=+-@＝＋－＠" } == true && !decimalCell.matches(normalized)
    val text = if (startsInControl || startsFormula) "'$value" else value
    return if (text.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
        "\"${text.replace("\"", "\"\"")}\""
    } else {
        text
    }
}
