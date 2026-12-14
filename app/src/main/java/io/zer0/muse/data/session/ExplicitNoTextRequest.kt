package io.zer0.muse.data.session

import java.text.Normalizer

private val inlineSpaces = Regex("""[\p{Z}\t]+""")
private const val SENTENCE_END = ".!?。！？"
private const val FINAL_PUNCTUATION = ".!。！"

private const val ENGLISH_EMOJI = "(?:emojis?|emoticons?)"
private const val ENGLISH_QUANTITY = "(?:an?|one|a single) "
private const val ENGLISH_EMOJI_TARGET = "(?:$ENGLISH_QUANTITY)?$ENGLISH_EMOJI"
private const val ENGLISH_EMOJI_ACTION = "(?:(?:reply|answer|respond|react)(?: with| using)?|use|send)"

private val englishEmojiOnly = Regex(
    """(?:please,? )?(?:no (?:words|text)[,;:]? )?(?:(?:only|just) $ENGLISH_EMOJI_TARGET|""" +
        """$ENGLISH_EMOJI[ -]only|""" +
        """(?:only|just) $ENGLISH_EMOJI_ACTION $ENGLISH_EMOJI_TARGET|""" +
        """$ENGLISH_EMOJI_ACTION (?:(?:only|just) $ENGLISH_EMOJI_TARGET|$ENGLISH_EMOJI_TARGET only|""" +
        """$ENGLISH_QUANTITY$ENGLISH_EMOJI))(?:,? please)?""",
)
private val politeEmojiRequest = Regex("""(?:can|could|would|will) you (.+)\?""")

private val emojiOnlyRequests = listOf(
    """(?:请|請)?(?:只|僅|仅|只要|仅需|僅需)(?:用|回|回覆|回复|回答|发|發|發送|发送)?""" +
        """(?:一[个個]|几个|幾個)?\s*(?:表情(?:符号|符號|包)?|emojis?)\s*(?:回覆|回复|回答|即可|就好|就行|就可以了?)?""",
    """(?:请|請)?(?:用|发|發)\s*(?:表情(?:符号|符號|包)?|emojis?)\s*(?:回答|回复|回覆)?\s*[,，]?\s*(?:就好|就行|即可|不用(?:写字|寫字|文字)|不要(?:写字|寫字|用文字))""",
    """(?:请|請)?(?:用|发|發|回复|回覆)?\s*一[个個]\s*(?:表情(?:符号|符號|包)?|emoji)\s*(?:回答|回复|回覆|就好|即可)(?:我)?""",
    """不用(?:文字|写字|寫字)\s*[,，]\s*(?:只|仅|僅)用\s*(?:表情(?:符号|符號|包)?|emojis?)(?:回答|回复|回覆)?""",
    """(?:絵文字|えもじ)だけ(?:で)?(?:返して|返事して|返信して|答えて|回答して|反応して)?(?:ください)?""",
    """이모지(?:로만|만)(?: (?:답장|답변|응답|반응)(?:해|해 줘|해 주세요|해주세요))?""",
    """(?:(?:responde|responda|contesta|conteste|reacciona) )?(?:solo|sólo|solamente) (?:con )?(?:un )?emojis?""",
    """(?:(?:responde|responda|reaja) )?(?:só|apenas|somente) (?:com )?(?:um )?emojis?""",
    """(?:(?:réponds|répondez|réagis|réagissez) )?(?:uniquement|seulement) (?:(?:avec|par) )?(?:un |des )?[ée]mojis?""",
    """(?:(?:antworte|reagiere) )?(?:bitte )?nur (?:mit )?(?:einem )?emojis?(?: antworten| reagieren)?""",
    """(?:(?:ответь|ответьте|отреагируй) )?только (?:одним )?(?:эмодзи|смайликами?)""",
).map(::Regex)

private val silenceRequests = listOf(
    """(?:please )?(?:(?:do not|don't) (?:reply|respond|answer)(?: to this)?|""" +
        """(?:you (?:do not|don't) need|no need) to (?:reply|respond|answer)(?: to this)?|""" +
        """(?:reply|response|answer) (?:is )?(?:not needed|not required)|""" +
        """no (?:reply|response|answer) (?:is )?(?:needed|required|necessary)|no need for (?:a reply|a response|an answer)|""" +
        """you can (?:stay silent|skip replying)|""" +
        """(?:it's|it is) (?:okay|ok) (?:to stay silent|not to (?:reply|respond|answer)))""",
    """(?:(?:这条|這條)(?:消息|訊息)?|这句|這句)?(?:请|請)?(?:无需|無需|不需(?:要)?|不用|不必|别|別|不要|可以不)(?:回复|回覆|回应|回應|回|回答)(?:我|这条消息|這條訊息)?|""" +
        """不(?:回复|回覆|回应|回應|回|回答)也可以""",
    """(?:返信|返事|回答)(?:は)?(?:不要(?:です)?|しなくて(?:いい|大丈夫)(?:です)?|しないで(?:ください)?)""",
    """(?:답장|답변|응답)(?:은|을|이)? (?:필요 없(?:어|어요|습니다)|안 해도 (?:돼|돼요|됩니다)|하지 마(?:세요)?)""",
    """(?:por favor )?(?:no (?:respondas|responda|contestes|conteste)|no (?:hace falta|es necesario) (?:responder|contestar))""",
    """(?:por favor )?(?:não (?:responda|respondes)|não (?:é necessário|precisa) responder|sem necessidade de resposta)""",
    """(?:s'il (?:vous|te) plaît,? )?(?:ne (?:réponds|répondez) pas|pas besoin de répondre|aucune réponse (?:nécessaire|requise))""",
    """(?:bitte )?(?:nicht antworten|keine antwort (?:nötig|erforderlich)|du musst nicht antworten)""",
    """(?:пожалуйста,? )?(?:не отвечай(?:те)?|не нужно отвечать|ответ не (?:нужен|требуется)|можно не отвечать)""",
).map(::Regex)

private val emojiSymbolRequest = Regex(
    """(?:please )?(?:reply|answer|respond|react) (?:with|using) (?:only |just )?(.+?)|""" +
        """(?:请|請)?(?:只)?用\s*(.+?)\s*(?:回复|回覆|回答|回应|回應|即可|就好)""",
)

private val markdownQuotation = Regex("""(?m)^[ \t]*(?:>|`{3,}|~{3,})""")
private val quoteTokens = Regex("""`+|["'“”‘’«»„‚‹›「」『』]""")
private val closingQuote = mapOf(
    '"' to '"', '\'' to '\'', '“' to '”', '‘' to '’', '«' to '»', '‹' to '›',
    '„' to '“', '‚' to '‘', '「' to '」', '『' to '』',
)
private val ambiguousPrefix = Regex(
    """(?:^|[.!?;。！？\n])\s*(?:please,? )?(?:(?:first|then|also),? )?(?:""" +
        """(?:if|unless|provided that|as long as|assuming)\b|(?:for example|for instance)\b|e\.g\.|""" +
        """(?:do not|don['’]t|never) [^.!?\n]*\b$ENGLISH_EMOJI\b|""" +
        """(?:translate|repeat|quote|copy|rewrite|transcribe|paraphrase|reproduce|explain|describe)\b|""" +
        """(?:give|provide|include|add|write) (?:[a-z]+ ){0,5}(?:reasons?|explanations?|details|summary)\b|""" +
        """(?:the |this )?(?:prompt|text|sample|example|quotation|quote|passage|instruction) (?:says|reads|starts|ends)\b|""" +
        """(?:here is|this is|it['’]s) (?:an?|the) (?:prompt|sample|example|quotation|quote|passage)\b|""" +
        """(?:someone|she|he|they|the model) (?:said|wrote)\b)""",
)

internal fun explicitlyAllowsNoText(userText: String): Boolean {
    val request = Normalizer.normalize(userText, Normalizer.Form.NFKC).lowercase()
        .trim().trimEnd { it in FINAL_PUNCTUATION || it.isWhitespace() }
    if (isNoTextDirective(request)) return true
    // The question mark in a polite request can belong to the directive itself.
    val boundary = request.dropLastWhile { it == '?' }.indexOfLast { it in SENTENCE_END || it == '\n' }
    if (boundary < 0) return false
    val prefix = request.substring(0, boundary).trimEnd()
    val suffix = request.substring(boundary + 1)
    if (request[boundary] == '\n') {
        val preceding = prefix.lastOrNull() ?: return false
        if (preceding !in SENTENCE_END || suffix.startsWith('\t') || suffix.startsWith("    ")) return false
    }
    return isNoTextDirective(suffix) &&
        !markdownQuotation.containsMatchIn(prefix) && !hasOpenQuote(prefix) && !ambiguousPrefix.containsMatchIn(prefix)
}

private fun isNoTextDirective(text: String): Boolean {
    val directive = inlineSpaces.replace(text, " ").trim()
    val polite = politeEmojiRequest.matchEntire(directive)?.groupValues?.get(1)
    if (englishEmojiOnly.matches(polite ?: directive)) return true
    if (emojiOnlyRequests.any { it.matches(directive) }) return true
    val normalizedApostrophe = directive.replace('’', '\'')
    if (silenceRequests.any { it.matches(normalizedApostrophe) }) return true
    val match = emojiSymbolRequest.matchEntire(directive) ?: return false
    val requestedSymbol = match.groupValues[1].ifEmpty { match.groupValues[2] }
    return !quoteTokens.containsMatchIn(requestedSymbol) && classifyReplyText(requestedSymbol) == ReplyTextKind.EMOJI
}

private fun hasOpenQuote(prefix: String): Boolean {
    val expected = ArrayDeque<Char>()
    var codeDelimiter = 0
    for (token in quoteTokens.findAll(prefix)) {
        val symbol = token.value.first()
        if (symbol == '`') {
            val width = token.value.length
            codeDelimiter = when (codeDelimiter) {
                0 -> width
                width -> 0
                else -> codeDelimiter
            }
            continue
        }
        if (codeDelimiter != 0) continue
        val followsWord = prefix.getOrNull(token.range.first - 1)?.isLetterOrDigit() == true
        val precedesWord = prefix.getOrNull(token.range.last + 1)?.isLetterOrDigit() == true
        if ((symbol == '\'' || symbol == '’') && followsWord && precedesWord) continue
        if (expected.lastOrNull() == symbol) {
            expected.removeLast()
        } else if (symbol != '\'' || !followsWord) {
            closingQuote[symbol]?.let(expected::addLast)
        }
    }
    return codeDelimiter != 0 || expected.isNotEmpty()
}
