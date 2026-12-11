package io.zer0.ai.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
enum class CallReceiptStatus { COMPLETED, INTERRUPTED }

@Serializable
enum class CallSpeaker { USER, ASSISTANT }

@Immutable
@Serializable
data class CallTranscriptTurn(val role: CallSpeaker, val text: String)

@Immutable
@Serializable
data class CallOutput(val id: String, val title: String, val items: List<String>)

@Immutable
@Serializable
data class CallReceipt(
    val callId: Uuid,
    val startedAt: Long,
    val endedAt: Long,
    val status: CallReceiptStatus,
    val turns: List<CallTranscriptTurn>,
    val outputs: List<CallOutput> = emptyList(),
    val summary: String? = null,
) {
    val durationMs: Long get() = (endedAt - startedAt).coerceAtLeast(0L)

    val preview: String?
        get() = summary?.takeIf(String::isNotBlank)
            ?: turns.firstOrNull { it.text.isNotBlank() }?.text
            ?: outputs.firstOrNull()?.title
}
