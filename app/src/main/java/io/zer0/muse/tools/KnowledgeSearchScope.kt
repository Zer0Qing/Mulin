package io.zer0.muse.tools

import io.zer0.ai.core.ToolCall

internal enum class KnowledgeSearchScope {
    USER,
    PRODUCT_HELP,
    MIXED;

    companion object {
        fun requested(args: Map<String, String>): KnowledgeSearchScope = when {
            args["internal_only"].toBoolean() -> PRODUCT_HELP
            args["include_internal"].toBoolean() -> MIXED
            else -> USER
        }
    }
}

internal fun ToolCall.isProductHelpSearch(): Boolean =
    name == "knowledge_search" &&
        KnowledgeSearchScope.requested(ToolArgsParser.parse(arguments, name)) == KnowledgeSearchScope.PRODUCT_HELP
