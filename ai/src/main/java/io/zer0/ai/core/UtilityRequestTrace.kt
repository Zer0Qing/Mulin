package io.zer0.ai.core

import io.zer0.common.Logger
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class UtilityPurpose {
    UNCLASSIFIED,
    MEMORY,
    MEMORY_EDGE,
    DAILY_SUMMARY,
    GREETING,
    PROACTIVE,
    AGENT_FOREGROUND,
    AGENT_BACKGROUND,
    AGENT_ROUTER,
    AGENT_WATCHER,
    CHAT_BACKGROUND,
    CHAT_TITLE,
    CHANNEL,
    SCHEDULE,
    AUTOMATION,
    MINIPHONE,
    COMPRESS,
    TRANSLATE,
    OCR,
    VISION,
    IMAGE_PROMPT,
    PLUGIN,
    KNOWLEDGE,
    TOOL,
    A2A,
    PROVIDER_CHECK,
}

enum class UtilityTrigger { INITIAL, EDGE_BATCH, EDGE_SINGLE, EDGE_FORMAT_RETRY, TRANSPORT_RETRY, STREAM_FALLBACK, FIRST_EVENT_FALLBACK }

class UtilityRequestOrigin(
    val purpose: UtilityPurpose,
    val trigger: UtilityTrigger = UtilityTrigger.INITIAL,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<UtilityRequestOrigin>
}

internal object UtilityRequestTrace {
    private val counts = AtomicLongArray(UtilityPurpose.entries.size)

    fun record(origin: UtilityRequestOrigin, stream: Boolean) {
        val count = counts.incrementAndGet(origin.purpose.ordinal)
        Logger.d("UtilityRequest", "purpose=${origin.purpose} trigger=${origin.trigger} stream=$stream count=$count")
    }
}
