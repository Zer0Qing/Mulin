package io.zer0.muse.data

internal sealed interface ChatBackgroundTarget {
    data object Default : ChatBackgroundTarget
    data object Dark : ChatBackgroundTarget
    data class Assistant(val id: String) : ChatBackgroundTarget
    data class Conversation(val id: String) : ChatBackgroundTarget
}

internal data class ChatBackgroundSelection(
    val target: ChatBackgroundTarget,
    val previous: String?,
    val generation: Long,
)

internal sealed interface ChatBackgroundUpdate {
    data class Applied(val referencedPaths: List<String>) : ChatBackgroundUpdate
    data object Stale : ChatBackgroundUpdate
}
