package io.zer0.muse.data.assistant

internal enum class AssistantExtensionKind {
    QUICK_MESSAGE,
    LOREBOOK,
    MODE_INJECTION,
    SKILL,
    MCP_SERVER,
    KNOWLEDGE_BASE,
    ;

    fun fields(assistant: AssistantEntity): List<String> = when (this) {
        QUICK_MESSAGE -> listOf(assistant.quickMessageIdsJson)
        LOREBOOK -> listOf(assistant.lorebookIdsJson)
        MODE_INJECTION -> listOf(assistant.modeInjectionIdsJson)
        SKILL -> listOf(assistant.skillIdsJson)
        MCP_SERVER -> listOf(assistant.mcpServerIdsJson)
        KNOWLEDGE_BASE -> listOf(assistant.knowledgeBaseIdsJson, assistant.knowledgeFolderScopesJson)
    }
}
