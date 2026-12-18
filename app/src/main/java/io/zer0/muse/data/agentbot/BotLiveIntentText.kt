package io.zer0.muse.data.agentbot

internal data class BotLiveClause(
    val text: String,
    val original: String,
    val questionMark: Boolean,
    val inheritedUncertainty: Boolean,
    val containsProtectedText: Boolean,
) {
    val isDirect: Boolean get() = !questionMark && !inheritedUncertainty
}

internal object BotLiveIntentText {
    private val protectedText = Regex(
        """(?m)^[\t ]*[>|][^\r\n]*|(?s:~~~.*?(?:~~~|\z)|\x60{3,}.*?(?:\x60{3,}|\z)|\x60{2}.*?(?:\x60{2}|\z)|\x60[^\x60]*(?:\x60|\z)|「[^」]*(?:」|\z)|『[^』]*(?:』|\z)|“[^”]*(?:”|\z)|‘[^’]*(?:’|\z)|«[^»]*(?:»|\z)|„[^“]*(?:“|\z)|"(?:\\.|[^"\\])*(?:"|\\?\z)|(?<![\p{L}\p{N}])'[^'\r\n]*'(?![\p{L}\p{N}]))|\[[^\]\r\n]*]\([^\)\r\n]*\)|(?i:https?://[^\s，。！？；]+)""",
    )
    private val sentenceBoundary = Regex("""[。！!？?\r\n]+|\.(?=\s|$)""")
    private val clauseBoundary = Regex(
        """[；;]+|(?<!\d)[，,]|[，,](?!\d)|(?<=\S)(?=顺便|順便|另外)|\s+(?:and\s+)?(?=(?:also\s+)?(?:what|why|how|where|when|who)\b)|\s+and(?:\s+then)?\s+(?=(?:pause|cancel|resume|submit|download|send|delete|continue)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val indirect = Regex(
        """^(?:(?:如果|假如|假设|假設|要是|假定|万一|萬一|比如|例如|举例|舉例|引用|转述|轉述|截图|截圖|网页|網頁|工具输出|工具輸出|文档里|文檔裡|它说|它說|他说|他說|她说|她說)|(?:if|unless|suppose|assuming|imagine|hypothetically|for example|e\.g|quoted?|the (?:page|website|tool|document|model|bot) (?:says|said|shows)|(?:he|she|they|it|someone) (?:said|says|wrote))\b|(?:仮に|もし|만약|si\b|wenn\b|falls\b|se\b|если\b))""",
        RegexOption.IGNORE_CASE,
    )
    private val conditionalTail = Regex(
        """(?:^|[，,\s])(?:如果|假如|要是|除非|还是|還是|或者说|或者說|先看看要不要|(?:if|unless|only if|or)\b)""",
        RegexOption.IGNORE_CASE,
    )

    fun clauses(text: String): List<BotLiveClause> {
        val original = text.trim()
        val masked = maskProtectedText(original)
        val clauses = mutableListOf<BotLiveClause>()
        var sentenceStart = 0

        fun appendSentence(sentenceEnd: Int, separator: String) {
            val maskedSentence = masked.substring(sentenceStart, sentenceEnd)
            val uncertain = indirect.containsMatchIn(normalizeBotLiveText(maskedSentence)) ||
                conditionalTail.containsMatchIn(maskedSentence)
            var clauseStart = 0
            fun appendClause(clauseEnd: Int, questionSuffix: String) {
                val untrimmedBody = maskedSentence.substring(clauseStart, clauseEnd)
                val body = normalizeBotLiveText(untrimmedBody)
                if (body.isBlank()) return
                val source = original.substring(sentenceStart + clauseStart, sentenceStart + clauseEnd).trim()
                clauses += BotLiveClause(
                    text = body,
                    original = source + questionSuffix,
                    questionMark = questionSuffix.isNotEmpty(),
                    inheritedUncertainty = uncertain,
                    containsProtectedText = source != untrimmedBody.trim(),
                )
            }
            for (match in clauseBoundary.findAll(maskedSentence)) {
                appendClause(match.range.first, "")
                clauseStart = match.range.first + match.value.length
            }
            val questionSuffix = separator.filter { it == '?' || it == '？' }
            appendClause(maskedSentence.length, questionSuffix)
        }

        for (match in sentenceBoundary.findAll(masked)) {
            appendSentence(match.range.first, match.value)
            sentenceStart = match.range.first + match.value.length
        }
        appendSentence(masked.length, "")
        return clauses
    }

    fun maskProtectedText(text: String): String {
        val masked = text.toCharArray()
        for (match in protectedText.findAll(text)) {
            for (index in match.range) {
                masked[index] = ' '
            }
        }
        return String(masked)
    }
}
