package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/** The page owns an immutable snapshot. Recycling the source row must not dismiss its dialog. */
internal class ConversationTextSelection {
    data class Snapshot(val messageId: String, val versionId: String, val text: String, val keepWhole: Boolean)

    var snapshot by mutableStateOf<Snapshot?>(null)
        private set

    val active: Boolean get() = snapshot != null

    fun open(messageId: String, versionId: String, text: String, keepWhole: Boolean = true) {
        snapshot = Snapshot(messageId, versionId, text, keepWhole)
    }

    fun close() {
        snapshot = null
    }
}

internal val LocalConversationSelection = staticCompositionLocalOf<ConversationTextSelection?> { null }

@Composable
internal fun ConversationSelectionPanel(selection: ConversationTextSelection, copy: ((String) -> Unit)? = null) {
    selection.snapshot?.let { selected ->
        androidx.compose.runtime.key(selected.messageId, selected.versionId) {
            TextSelectionPanel(
                text = selected.text,
                onDismiss = selection::close,
                onCopyAll = copy?.let { copyText ->
                    {
                        selection.close()
                        copyText(selected.text)
                    }
                },
            )
        }
    }
}
