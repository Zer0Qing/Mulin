package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import java.nio.ByteBuffer
import java.security.MessageDigest

internal sealed interface ChatAssistantIdentity {
    data object BuiltIn : ChatAssistantIdentity
    data class Code(val value: String) : ChatAssistantIdentity
}

internal fun assistantChoiceIdentities(
    assistants: List<AssistantEntity>,
    unnamed: String,
): Map<String, ChatAssistantIdentity> = buildMap {
    val groups = assistants.filter { it.enabled }.distinctBy { it.id }
        .groupBy { it.name.ifBlank { unnamed }.trim() }
    for (group in groups.values.filter { it.size > 1 }) {
        val taken = mutableSetOf<String>()
        // Reserve codes in ID order so a collision cannot make the label depend on display order.
        for (assistant in group.sortedBy { it.id }) {
            put(assistant.id, if (assistant.id == BUILT_IN_ASSISTANT_ID) {
                ChatAssistantIdentity.BuiltIn
            } else {
                var attempt = 0
                var code: String
                do {
                    code = assistantChoiceCode(assistant.id, attempt++)
                } while (!taken.add(code))
                ChatAssistantIdentity.Code(code)
            })
        }
    }
}

private fun assistantChoiceCode(id: String, attempt: Int): String {
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    val bytes = MessageDigest.getInstance("SHA-256").digest("assistant-choice:$attempt:$id".toByteArray())
    var number = ByteBuffer.wrap(bytes).int.toUInt()
    val radix = alphabet.length.toUInt()
    return buildString {
        repeat(6) {
            append(alphabet[(number % radix).toInt()])
            number /= radix
        }
    }
}

@Composable
internal fun ChatAssistantIdentity.label(): String = when (this) {
    ChatAssistantIdentity.BuiltIn -> stringResource(R.string.prompt_template_manager_built_in)
    is ChatAssistantIdentity.Code -> value
}
