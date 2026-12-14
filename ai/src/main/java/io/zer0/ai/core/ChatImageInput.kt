package io.zer0.ai.core

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class ChatImagesUnavailableException(message: String) : IllegalArgumentException(message)

class ChatImageInputObserver(
    internal val onOmitted: (Int) -> Unit,
    internal val unavailableMessage: () -> String,
    internal val userInputHasOtherContent: Boolean? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChatImageInputObserver>
}

internal data class ChatImageInput(
    val messages: List<UIMessage>,
    val currentImageMessage: UIMessage?,
) {
    fun notifyAfterFitting(fitted: List<UIMessage>, observer: ChatImageInputObserver?) {
        val original = currentImageMessage ?: return
        val retained = fitted.firstOrNull { it.id == original.id }
        val count = retained?.imageBase64List?.size ?: 0
        val omitted = original.imageBase64List.size - count
        if (omitted <= 0) return
        val hasOtherContent = observer?.userInputHasOtherContent ?: (
            original.content.isNotBlank() || !original.videoFileUri.isNullOrBlank() || original.attachments.isNotEmpty()
            )
        if (count == 0 && !hasOtherContent) {
            throw ChatImagesUnavailableException(
                observer?.unavailableMessage?.invoke() ?: "No attached image could be sent to this model.",
            )
        }
        observer?.onOmitted?.invoke(omitted)
    }
}

internal fun prepareChatImageInput(messages: List<UIMessage>, model: Model, protocol: ProviderType): ChatImageInput {
    if (messages.none { it.imageBase64List.isNotEmpty() }) return ChatImageInput(messages, null)
    val current = messages.lastOrNull { it.role == MessageRole.USER }?.takeIf { it.imageBase64List.isNotEmpty() }
    val projected = messages.toMutableList()
    val emptiedHistory = hashSetOf<Int>()
    var remainingBytes = chatImagePayloadBudget(protocol)
    // Newer input gets the available wire budget first. Within a message, maintain the original order.
    for (index in messages.indices.reversed()) {
        val message = messages[index]
        if (message.imageBase64List.isEmpty()) continue
        val acceptsImages = model.supportsVisionInput() &&
            (message.role == MessageRole.USER || protocol == ProviderType.GEMINI && message.role == MessageRole.ASSISTANT)
        val kept = if (acceptsImages) {
            buildList {
                for (value in message.imageBase64List) {
                    val image = normalizeChatImage(value, minOf(remainingBytes - IMAGE_PART_OVERHEAD, chatImagePartBudget(protocol)))
                        ?: continue
                    remainingBytes -= image.length + IMAGE_PART_OVERHEAD
                    add(image)
                }
            }
        } else {
            emptyList()
        }
        if (kept != message.imageBase64List) {
            projected[index] = message.copy(imageBase64List = kept)
            val hasToolOrReasoning = !message.toolCalls.isNullOrEmpty() || !message.reasoning.isNullOrBlank() ||
                !message.thinkingEncryptedContent.isNullOrBlank()
            if (message !== current && (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT) &&
                kept.isEmpty() && message.content.isBlank() && message.videoFileUri.isNullOrBlank() &&
                message.attachments.isEmpty() && !hasToolOrReasoning
            ) {
                emptiedHistory.add(index)
            }
        }
    }
    // Older image-only turns cannot be represented by an empty provider message.
    return ChatImageInput(projected.filterIndexed { index, _ -> index !in emptiedHistory }, current)
}

// Leave room for JSON framing, tools and text within the inline request size.
fun chatImagePayloadBudget(protocol: ProviderType): Int = when (protocol) {
    ProviderType.GEMINI -> 18_000_000
    ProviderType.ANTHROPIC -> 29_000_000
    ProviderType.OPENAI, ProviderType.OPENAI_RESPONSES -> 24_000_000
}

fun chatImagePartBudget(protocol: ProviderType): Int = when (protocol) {
    ProviderType.ANTHROPIC -> 5_000_000
    ProviderType.GEMINI, ProviderType.OPENAI, ProviderType.OPENAI_RESPONSES -> chatImagePayloadBudget(protocol)
}

const val IMAGE_PART_OVERHEAD = 128

fun normalizeChatImage(value: String, maxEncodedLength: Int): String? {
    if (value.isBlank() || maxEncodedLength <= 0) return null
    val start = if (value.startsWith("data:image/", ignoreCase = true)) {
        val separator = value.indexOf(',')
        if (separator !in 12..100 || !value.substring(0, separator).endsWith(";base64", ignoreCase = true)) return null
        separator + 1
    } else {
        0
    }
    var size = 0
    var padding = 0
    var whitespace = false
    for (index in start until value.length) {
        val ch = value[index]
        when {
            ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t' -> {
                whitespace = true
                continue
            }
            ch == '=' -> if (++padding > 2) return null
            padding == 0 && (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '/') -> Unit
            else -> return null
        }
        if (++size > maxEncodedLength) return null
    }
    if (size < 12 || size % 4 == 1 || (padding > 0 && size % 4 != 0)) return null
    val data = if (whitespace) {
        buildString(size) {
            for (index in start until value.length) {
                val ch = value[index]
                if (!ch.isWhitespace()) append(ch)
            }
        }
    } else if (start > 0) {
        value.substring(start)
    } else {
        value
    }
    return data.takeIf { hasChatImageHeader(it) }
}

private fun hasChatImageHeader(data: String): Boolean {
    if (data.startsWith("/9j/") || data.startsWith("iVBORw0KGgo") || data.startsWith("R0lGOD")) return true
    if (data.length < 16 || !data.startsWith("UklGR") || '=' in data.subSequence(0, 16)) return false
    val header = java.util.Base64.getDecoder().decode(data.substring(0, 16))
    return header.copyOfRange(8, 12).decodeToString() == "WEBP"
}
