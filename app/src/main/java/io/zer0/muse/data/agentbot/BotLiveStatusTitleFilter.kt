package io.zer0.muse.data.agentbot

/** Filters Bot live status titles down to short, plain and non-sensitive labels. */
internal object BotLiveStatusTitleFilter {
    private val plainStatusTitle = Regex("""[\p{L}\p{M}\p{N} -]{1,48}""")
    private val sensitiveStatusTitle = Regex(
        """(?i)\b(?:password|passwd|secret|token|bearer|otp|pin|credentials?|passport|api[ -]?key|private[ -]?key|username|account|iban)\b|密码|密碼|口令|令牌|密钥|密鑰|验证码|驗證碼|身份证|身分證|护照|護照|账号|帳號""",
    )

    fun shortStatusTitle(raw: String): String? = raw.trim().takeIf {
        plainStatusTitle.matches(it) && !sensitiveStatusTitle.containsMatchIn(it) && AgentReplyCompletion.isSafeText(it)
    }
}
