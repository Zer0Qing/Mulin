package io.zer0.muse.data

private val diagnosticText = Regex(
    """(?i)(?:^|\s)(?:traceback|(?:[a-z]+)?exception|stack\s*trace|logcat|\[(?:info|debug|error|warn|trace|fatal)\]|(?:INFO|ERROR|DEBUG|WARN|TRACE|FATAL):)(?:\b|\s|$)""",
)
private val logTimestamp = Regex("""(?:^|\s)\d{2}:\d{2}:\d{2}(?:[.,]\d+)?\s""")
private val uriScheme = Regex("""(?i)\b[a-z][a-z0-9+.-]*:\S""")
private val fileLabel =
    Regex("""(?i)(?:[\p{L}\d_@%+.-]+\.(?:log|txt|json|yaml|yml|xml|pdf|zip|png|jpg|jpeg|webp|kt|java|py|js|ts|sh|ps1))\b""")

internal fun briefingModelTextAllowed(text: String): Boolean =
    text.isNotBlank() && text.trimStart().first() !in listOf('{', '[') && text.none {
        it == '/' || it == '\\' || it == '`' || Character.isISOControl(it)
    } &&
        !diagnosticText.containsMatchIn(text) && !logTimestamp.containsMatchIn(text) && !uriScheme.containsMatchIn(text) && !fileLabel.containsMatchIn(text)

// These forms carry routing, execution, or test state instead of a user topic.
private val editorialMetadata = Regex(
    """(?im)^\s*(?:[<\[]?(?:system|developer|assistant|tool(?:_result| output)?)\s*[:：>\]]|""" +
        """(?:orca[ _-])?(?:session|dispatch|task|message|test|fixture|run)[ _-]?(?:id|metadata|status|result)\s*[:：=]|""" +
        """(?:synthetic (?:fixture|test)|test (?:fixture|metadata)|mock data|placeholder text)\b|""" +
        """(?:测试(?:夹具|元数据|用例编号|产物)|合成测试|系统消息|工具输出)\s*[:：]?|""" +
        """(?:task_|ctx_|msg_|orca_session_id:)\S+\s*$)""",
)
private val recapRequest = Regex(
    """(?iu)^(?:(?:请|帮我|给我)?(?:总结|回顾|复盘)(?:一下)?(?:今天|昨天|今日|昨日|刚才|之前)?(?:的)?(?:聊天|对话|会话|内容)?|""" +
        """(?:please\s+)?(?:summari[sz]e|recap|review)\s+(?:today|yesterday|(?:the |our )?(?:conversation|chat|session))""" +
        """(?:['’]s (?:conversation|chat|session))?)[\p{P}\s]*$""",
)
private val vagueRecapTitle = Regex(
    """(?iu)^(?:(?:今日|今天|昨天|昨日|每日)(?:的)?(?:总结|回顾|简报)|(?:聊天|对话|会话)(?:总结|回顾)|""" +
        """(?:daily|today['’]s|yesterday['’]s|conversation|chat|session)\s+(?:summary|recap|review|briefing))[\p{P}\s]*$""",
)

internal fun String.isBriefingEditorialNoise(): Boolean =
    diagnosticText.containsMatchIn(this) || logTimestamp.containsMatchIn(this) ||
        editorialMetadata.containsMatchIn(this) || recapRequest.matches(trim())

internal fun briefingEditorialSourceAllowed(text: String): Boolean =
    text.isNotBlank() && text.trimStart().first() !in listOf('{', '[') &&
        !text.isSensitiveBriefingText() && !text.isBriefingResolution() && !text.isBriefingEditorialNoise()

internal fun briefingEditorialTitleAllowed(text: String): Boolean =
    briefingEditorialSourceAllowed(text) && !vagueRecapTitle.matches(text)
