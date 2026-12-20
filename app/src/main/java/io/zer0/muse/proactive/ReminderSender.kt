package io.zer0.muse.proactive

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity

internal fun reminderAssistantId(configured: String): String = configured.ifBlank { "default" }

/** Captured before an asynchronous action, never persisted as a substitute for the configured ID. */
data class ReminderSender internal constructor(
    val id: String,
    val createdAt: Long,
    val generation: Long = ProcessWriteGate.generation,
) {
    internal fun matches(assistant: AssistantEntity?): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
            assistant != null && assistant.enabled && assistant.id == id && assistant.createdAt == createdAt
}
