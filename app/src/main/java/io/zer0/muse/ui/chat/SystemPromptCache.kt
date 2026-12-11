package io.zer0.muse.ui.chat

internal class SystemPromptCache {
    @Volatile
    private var contextPrompt: ContextPrompt? = null

    fun storeContextPrompt(sessionId: String?, assistantId: String?, text: String) {
        contextPrompt = ContextPrompt(sessionId, assistantId, text)
    }

    fun contextPromptFor(sessionId: String?, assistantId: String?): String =
        contextPrompt?.takeIf { it.sessionId == sessionId && it.assistantId == assistantId }?.text.orEmpty()

    private data class ContextPrompt(val sessionId: String?, val assistantId: String?, val text: String)

    @Volatile
    private var staticPrompt: StaticPrompt? = null

    fun storeStaticPrompt(key: String, text: String) {
        staticPrompt = StaticPrompt(key, text)
    }

    fun staticPromptFor(key: String): String? =
        staticPrompt?.takeIf { it.key == key && it.text.isNotBlank() }?.text

    private data class StaticPrompt(val key: String, val text: String)
}
