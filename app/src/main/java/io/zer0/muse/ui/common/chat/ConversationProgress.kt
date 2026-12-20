package io.zer0.muse.ui.common.chat

import io.zer0.muse.data.session.ReplyTextKind
import io.zer0.muse.data.session.classifyReplyText
import io.zer0.muse.data.session.explicitlyAllowsNoText
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.transformer.InternalMarkupSanitizer

internal const val CONVERSATION_PROGRESS_PROMPT =
    "For work you expect to take several steps or substantial time, first send one short sentence in " +
        "your normal visible reply text, before calling tools, saying what you will do next. Continue " +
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
    val allowsProgress = enabled && !explicitlyAllowsNoText(userText) && !strictOutput.containsMatchIn(userText)
    var text = ""
        private set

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
        val hiddenContainer = Regex("(?i)[<\\[]\\s*/?\\s*(analysis|reasoning|draft|scratchpad)\\b")
        val strictOutput = Regex(
            """(?i)\b(?:only|just|exactly|strict(?:ly)?)\b.{0,32}\b(?:JSON|CSV|XML|YAML|code)\b|""" +
                """(?i)^\s*(?:please )?(?:reply|answer|respond) (?:only|just) with (?:an? |one )?emoji[.!]?\s*$|""" +
                """(?i)\b(?:JSON|CSV|XML|YAML|code)\b.{0,16}\bonly\b|(?:仅|只|不要.{0,6}额外).{0,12}(?:JSON|CSV|XML|YAML|代码|正文)""",
        )
    }
}
