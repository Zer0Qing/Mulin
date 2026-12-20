package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.chat.ChatIntentRules
import io.zer0.muse.data.session.ReplyTextKind
import io.zer0.muse.data.session.classifyReplyText
import io.zer0.muse.data.session.explicitlyAllowsNoText
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.transformer.InternalMarkupSanitizer

internal const val CONVERSATION_PROGRESS_PROMPT =
    "For work you expect to take several steps or substantial time, first send one short sentence in " +
        "your normal visible reply text and include your first tool call IN THE SAME response. Never end a turn with only a plan. Continue " +
        "the work in this turn. As you work, send another short sentence only when you have a meaningful " +
        "finding, a blocker, or a change in the next step. Use the user's language, or the language they " +
        "requested. Answer short questions directly. Follow requests for silence or a strict output " +
        "format. Skip repeated updates. State only what you know or intend to do. Keep private reasoning, " +
        "internal identifiers, tool arguments and results containing private data out of these updates. " +
        "For long work use the available plan or delegation tools when appropriate. Report a plan or delegation only " +
        "after its receipt. Before resuming, check the original conversation and its specific output references. " +
        "A summary is not proof of execution or permission. Preserve restrictions on cost and scope. " +
        "Do not retry an uncertain action or switch tools to repeat it. Do not infer a service deadline from a local wait. " +
        "When blocked, state the last confirmed step, what remains unknown, and the next safe step. " +
        "Give the actual answer when ready."

/** Presentation state owned by one generation. The provider and completion policy use the round body. */
internal class ConversationProgress(private val enabled: Boolean, private val userText: String) {
    private val updates = linkedSetOf<String>()
    val allowsProgress = enabled && !explicitlyAllowsNoText(userText) && !ChatIntentRules.requestsStrictOutput(userText)
    var text = ""
        private set

    var continuedOpening = false
        private set

    val instruction: String get() = if (!continuedOpening) CONVERSATION_PROGRESS_PROMPT else
        "You already announced your first step. Continue the original request now. Use an available tool if needed, " +
            "or give the result or a concrete blocker. Do not repeat the opening. Keep the original permissions, " +
            "budget, approval and output constraints. Do not retry uncertain operations."

    fun continueOpening(body: String): Boolean {
        if (continuedOpening || text.isNotEmpty() || !allowsProgress || userText.isBlank() ||
            ChatIntentRules.isTaskProgressQuestion(userText) || ChatIntentRules.isContinueCommand(userText)
        ) return false
        val value = InternalMarkupSanitizer.stripForDisplay(body).trim()
        if (value.length !in 4..240 || !opening.containsMatchIn(value) || terminal.containsMatchIn(value)) return false
        rememberToolBody(value)
        if (text.isEmpty()) return false
        continuedOpening = true
        return true
    }

    fun rememberToolBody(body: String) {
        if (!allowsProgress) return
        // Refuse extra internal containers beyond the normal display sanitizer's recognized tags.
        val clean = ToolDataPrivacy.redactText(InternalMarkupSanitizer.stripForDisplay(body))
        if (hiddenContainer.containsMatchIn(clean) || classifyReplyText(replyBodyForClassification(clean)) != ReplyTextKind.BODY) return
        val candidate = newBody(clean).trim()
        if (candidate.isNotEmpty() && updates.add(candidate)) text = updates.joinToString("\n\n")
    }

    fun present(body: String, streaming: Boolean = false): String {
        if (text.isEmpty()) return body
        val remainder = newBody(body)
        if (remainder.isBlank() || (streaming && updates.any { it.startsWith(remainder.trim()) })) return text
        return text + "\n\n" + remainder.trimStart()
    }

    fun snapshotForPersistence(body: String): String = present(InternalMarkupSanitizer.stripForDisplay(body))

    fun newBody(body: String): String {
        var remaining = body
        if (text.isNotEmpty() && remaining.startsWith("$text\n")) remaining = remaining.removePrefix(text).trimStart()
        for (update in updates) {
            if (remaining.trim() == update) return ""
            if (remaining.startsWith("$update\n")) remaining = remaining.removePrefix(update).trimStart()
        }
        return remaining
    }

    private companion object {
        private val opening = Regex(
            """^(?:(?:好的?|可以|明白了?|收到|没问题)[，。！,! ]*)?(?:(?:我|我们)(?:这就|现在|会|将|马上|接下来)?(?:先|去|来|准备|打算|马上)|让我先?|接下来我)(?:去|来|帮你|为你|给你|先|把|对|在|从|用|帮您|为您|直接|仔细|快速|再|尝试|\s)*(?:看|读|查|搜|分析|核|确认|检查|检索|获取|访问|打开|下载|浏览|整理|处理|运行|测试|验证|执行|申请|尝试|联系|对比|定位|创建|修复|修改|编译|收集|找|调研|追踪|梳理)|^(?:first[, ]+)?(?:i(?:['’]ll| will| am going to)|let me) (?:first |start by )?(?:check|look|read|inspect|search|review|verify|fetch|open|run|investigate|find|try|examine|gather|compare)""",
            RegexOption.IGNORE_CASE,
        )
        private val terminal = Regex(
            """[?？：:\n]|[。！!]\s*\S|[.]\s+\S|需要你|请你|请先|请确认|等待|同意|授权后|无法|不能|未能|失败|已经|已完成|结果是|发现了|已查|稍后再|如果你|[a-z]+://|\b(?:but|cannot|unable|please|already|permission|approval|blocked|failed|waiting)\b""",
            RegexOption.IGNORE_CASE,
        )

        val hiddenContainer = Regex("(?i)[<\\[]\\s*/?\\s*(analysis|reasoning|draft|scratchpad)\\b")
    }
}
