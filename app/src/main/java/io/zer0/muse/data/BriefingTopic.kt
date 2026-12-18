package io.zer0.muse.data

private val Clarification = Regex(
    """^(?:(?:你澄清了|不是(?:这|那|说|别|我|让)|不对[，、。\s]|我(?:的意思|是指|说的)|更正[：:]|(?:no[,.\s]+)?i (?:mean|meant)\b|correction[:\s]))""",
    RegexOption.IGNORE_CASE,
)
private val Filler = Regex(
    """^(?:你?好(?:啊|呀)?|早上好|晚上好|谢谢(?:你)?|好的?|可以|对(?:的)?|是的?|嗯+|收到|明白(?:了)?|没问题|继续|hello|hi|okay|ok|thanks(?: you)?|yes|sure|got it)[\p{P}\s]*$""",
    RegexOption.IGNORE_CASE,
)

internal fun String.isBriefingClarification(): Boolean = Clarification.containsMatchIn(trimStart())

internal fun String.isBriefingTopic(): Boolean =
    !isBriefingClarification() && !Filler.matches(trim()) &&
        (count { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } >= 6 ||
            count(Char::isLetterOrDigit) >= 12)

private val Resolution = Regex(
    """^(?:已经解决|已解决|问题解决了|解决了[，。！!\s]*$|不用(?:再|继续)|不用了|取消(?:这个|这项)|(?:the issue is |it's |it is )?(?:fixed|resolved)(?: now)?[.!]?$|(?:this |that )?(?:worked|solved it)[.!]?$|no need to (?:continue|follow up))""",
    RegexOption.IGNORE_CASE,
)
private val Sensitive = Regex(
    """(?iu)(?:\b(?:password|passphrase|secret key|api key|private key|access token|refresh token|ssn|credit card|bank account)\b|密码|密钥|身份证|银行卡|病历|处方|手机号|住址|[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}|\b(?:\d[ -]?){10,19}\b)""",
)
private val Whitespace = Regex("""\s+""")
private val TopicTokens = Regex("""[\p{IsHan}]{2,}|[a-zA-Z][a-zA-Z0-9-]{2,}""")
private val CommonWords = setOf(
    "about", "after", "again", "also", "another", "before", "could", "from", "have",
    "help", "here", "into", "look", "need", "please", "should", "some", "that", "them", "then",
    "there", "these", "they", "this", "today", "want", "what", "when", "where", "which", "will",
    "with", "would", "yesterday", "your", "compare", "learn", "explain", "study",
)
private val LeadingChinese = Regex("""^(?:请帮我|我想|帮我|请|昨天|今天|关于|如何|怎么|为什么)+""")

internal fun String.isBriefingResolution(): Boolean = Resolution.containsMatchIn(trim())

internal fun String.isSensitiveBriefingText(): Boolean = Sensitive.containsMatchIn(this)

internal fun String.toBriefingExcerpt(): String? =
    trim().replace(Whitespace, " ").take(180).takeIf { line ->
        line.any(Char::isLetterOrDigit) && !isSensitiveBriefingText() && briefingModelTextAllowed(line)
    }

internal fun String.briefingSearchTerms(): List<String> = TopicTokens.findAll(this).mapNotNull { match ->
    val token = match.value
    when {
        token.first().code in 0x3400..0x9FFF -> token.replace(LeadingChinese, "").take(4).takeIf { it.length >= 2 }
        token.lowercase() in CommonWords -> null
        token.length >= 4 || token.any(Char::isDigit) -> token.take(40)
        else -> null
    }
}.distinctBy(String::lowercase).take(6).toList()

internal fun String.briefingFingerprint(): String =
    briefingDigest(lowercase().filter(Char::isLetterOrDigit))

internal fun String.inferredBriefingTopic(): String =
    "inferred:" + briefingDigest(briefingSearchTerms().firstOrNull()?.lowercase() ?: briefingFingerprint()).take(24)

internal fun briefingSuperseded(original: String, later: List<String>): Boolean {
    val terms = original.briefingSearchTerms()
    return later.any { next ->
        if ((!next.isBriefingResolution() && !next.isBriefingClarification()) || next.isSensitiveBriefingText()) {
            return@any false
        }
        next == later.first() || terms.any { next.contains(it, ignoreCase = true) }
    }
}
