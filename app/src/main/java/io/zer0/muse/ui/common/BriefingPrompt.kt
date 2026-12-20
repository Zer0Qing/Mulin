package io.zer0.muse.ui.common

internal suspend fun openBriefingPrompt(
    prompt: String,
    canOpen: suspend () -> Boolean,
    resolveSession: suspend () -> String?,
    open: suspend (String, String, suspend () -> Boolean) -> Boolean,
): Boolean {
    if (prompt.isBlank() || !canOpen()) return false
    val session = resolveSession() ?: return false
    return canOpen() && open(session, prompt, canOpen)
}

internal fun briefingPromptAssistant(original: String?, picked: String?, enabled: Set<String>): String? =
    (picked ?: original)?.takeIf { it in enabled }

// A disposed panel never becomes current again, including when the same record reappears.
internal class BriefingPromptOwner {
    @Volatile
    private var attached = true

    fun detach() {
        attached = false
    }

    suspend fun current(
        authorized: () -> Boolean,
        readable: suspend () -> Boolean,
        recordCurrent: suspend () -> Boolean,
    ): Boolean {
        if (!attached || !authorized() || !recordCurrent()) return false
        // The target read is the last suspension. The ticket also catches disable / enable cycles.
        return attached && authorized() && readable() && attached && authorized()
    }
}
