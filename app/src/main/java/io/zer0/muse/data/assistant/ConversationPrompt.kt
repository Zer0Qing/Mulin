package io.zer0.muse.data.assistant

/** 普通对话和主对话共用助手配置。保留用户模板的原始缩进。 */
internal fun AssistantEntity.conversationPrompt(): String =
    listOf(personaDefinition.trim(), systemPrompt.trim(), messageTemplate)
        .filter { it.isNotBlank() }
        .joinToString("\n\n")
