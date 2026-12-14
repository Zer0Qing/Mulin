package io.zer0.muse.privacy

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.PiiEngine

/** Compatibility facade for the app PII API. */
object PiiGuard {
    enum class PiiType { PHONE, EMAIL, ID_CARD, BANK_CARD, IP_ADDRESS, ADDRESS }
    data class PiiMatch(val type: PiiType, val original: String, val masked: String, val start: Int, val end: Int)

    fun detect(text: String): List<PiiMatch> = PiiEngine.detectApp(text).map(::fromShared)

    fun mask(text: String): Pair<String, List<PiiMatch>> {
        val (masked, matches) = PiiEngine.maskApp(text)
        return masked to matches.map(::fromShared)
    }

    fun unmask(text: String, matches: List<PiiMatch>): String =
        PiiEngine.unmaskApp(text, matches.map { PiiEngine.AppMatch(toSharedType(it.type), it.original, it.masked, it.start, it.end) })

    /** A generation owns one mapping across history, tool rounds and retry snapshots. */
    internal class HistoryMask {
        private val byValue = linkedMapOf<Pair<PiiType, String>, PiiMatch>()
        private val reserved = mutableSetOf<String>()
        private val counters = mutableMapOf<String, Int>()
        private val placeholder = Regex("""\[[A-Z_]+_\d+]""")

        fun protect(messages: List<UIMessage>): List<UIMessage> {
            messages.forEach { message ->
                placeholder.findAll(message.content).forEach { reserved += it.value }
            }
            return messages.map { message ->
                if (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT) {
                    message
                } else {
                    val content = protectText(message.content)
                    val reasoning = message.reasoning?.let(::protectText)
                    if (content == message.content && reasoning == message.reasoning) {
                        message
                    } else {
                        message.copy(
                            content = content,
                            reasoning = reasoning.takeIf { it == message.reasoning || message.thinkingSignature == null },
                            thinkingSignature = message.thinkingSignature.takeIf { reasoning == message.reasoning },
                            thinkingEncryptedContent = message.thinkingEncryptedContent.takeIf { reasoning == message.reasoning },
                        )
                    }
                }
            }
        }

        fun protectText(text: String): String {
            val matches = mask(text).second
            if (matches.isEmpty()) return text
            return buildString(text.length) {
                var cursor = 0
                for (m in matches) {
                    append(text, cursor, m.start)
                    val entry = byValue.getOrPut(m.type to m.original) {
                        val prefix = m.masked.substringBeforeLast('_')
                        var count = counters[prefix] ?: 0
                        var token: String
                        do {
                            count++
                            token = prefix + "_" + count.toString().padStart(3, '0') + "]"
                        } while (!reserved.add(token))
                        counters[prefix] = count
                        m.copy(masked = token)
                    }
                    append(entry.masked)
                    cursor = m.end
                }
                append(text, cursor, text.length)
            }
        }

        fun restore(text: String): String = if (byValue.isEmpty() || '[' !in text) text else unmask(text, byValue.values.toList())
    }

    private fun fromShared(match: PiiEngine.AppMatch) = PiiMatch(
        PiiType.valueOf(match.type.name),
        match.original,
        match.masked,
        match.start,
        match.end,
    )

    private fun toSharedType(type: PiiType) = PiiEngine.AppType.valueOf(type.name)
}
