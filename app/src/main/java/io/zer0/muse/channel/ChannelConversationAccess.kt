package io.zer0.muse.channel

import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.common.Logger
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.rag.RagService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
data class ChannelConversationAccess(
    val assistantId: String = "",
    val knowledge: Boolean = false,
    val memory: Boolean = false,
)

internal fun canAuthorizeChannelContext(config: ChannelConfig, target: String, isGroup: Boolean): Boolean =
    config.hasActiveBinding && !isGroup && target.isNotBlank() &&
        config.policyMode == ChannelPolicy.MODE_ALLOWLIST && target in config.policyTargets

internal fun ChannelConfig.contextAccess(target: String, isGroup: Boolean, assistantId: String): ChannelConversationAccess {
    if (!canAuthorizeChannelContext(this, target, isGroup)) return ChannelConversationAccess()
    val access = ChannelContactMetaStore.get(replyScope, target)?.contextAccess
    return access?.takeIf { it.assistantId == assistantId } ?: ChannelConversationAccess()
}

internal class ChannelKnowledgeContext(
    private val rag: RagService,
    private val assistantRepository: AssistantRepository,
    private val settings: SettingsRepository,
) {
    suspend fun sourcesCurrent(assistant: AssistantEntity, ids: Set<String>): Boolean {
        val access = rag.resolveReadAccess(assistant, assistantRepository)
        return assistant.enabled && rag.resolveSelectedKnowledge(access, ids.toList()).docIds.orEmpty().containsAll(ids)
    }

    suspend fun excerpts(assistant: AssistantEntity, query: String, ids: MutableSet<String> = mutableSetOf()): String {
        if (query.isBlank()) return ""
        return try {
            val knowledgeIds = assistantRepository.parseKnowledgeBaseIds(assistant)
            val folders = assistantRepository.parseKnowledgeFolderScopes(assistant)
            if (knowledgeIds.isEmpty() && folders.isEmpty()) return ""
            val binding = rag.resolveBindingScope(knowledgeIds, folders) as? KnowledgeScope.Resolved ?: return ""
            val docs = binding.docIds.toList()
            if (docs.isEmpty()) return ""
            val ragConfig = assistantRepository.mergeRagConfigOverride(assistant, settings.getRagConfig())
            if (!ragConfig.enabled) return ""
            rag.retrieve(query, topK = 3, threshold = 0.35f, ragConfig = ragConfig, scopeDocIds = docs)
                .filter { !it.isInternal && it.docId in docs }
                .joinToString("\n\n") { result ->
                    ids += result.docId
                    val title = result.docTitle.substringAfterLast('/').substringAfterLast('\\').take(80)
                    val excerpt = result.chunkContent.replace(CHANNEL_DOCUMENT_LINK, "[链接]").take(840)
                    listOf(title, excerpt).joinToString("\n")
                }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("ChannelKnowledgeContext", "Knowledge lookup failed (${error.javaClass.simpleName})")
            ""
        }
    }

    private companion object {
        val CHANNEL_DOCUMENT_LINK = Regex("(?i)\\b(?:https?|file|content)://[^\\s<>]+")
    }
}
