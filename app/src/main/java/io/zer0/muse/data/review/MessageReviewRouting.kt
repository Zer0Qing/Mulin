package io.zer0.muse.data.review

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.credentialDestinationEquals
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.ai.core.isToolPkgProvider
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import kotlinx.coroutines.flow.first

/** 复核助手实际使用的模型与供应商配置。 */
internal data class ResolvedReviewModel(
    val provider: ProviderConfig,
    val model: Model,
)

/**
 * 解析某位助手当前可用的文本模型。
 *
 * 只沿用已有绑定：助手自己的 provider/model，否则全局激活 provider + 已选模型，
 * 再否则该 provider 的首个文本模型。解析失败直接返回 null，不偷偷改投工具档模型。
 */
internal suspend fun resolveReviewAssistantModel(
    settings: SettingsRepository,
    assistant: AssistantEntity,
): ResolvedReviewModel? {
    val activeProviderId = runCatching { settings.activeProviderIdFlow.first() }.getOrNull()
    val selectedModelId = runCatching { settings.selectedModelIdFlow.first() }.getOrNull()
    val explicitProviderId = assistant.providerId?.takeIf { it.isNotBlank() }
    val providerId = explicitProviderId ?: activeProviderId ?: return null
    val provider = runCatching { settings.getProviderById(providerId) }.getOrNull() ?: return null
    // 插件形态的 Provider 可能会执行插件代码，不属于只读复核通道。
    if (provider.isToolPkgProvider) return null
    val modelId = assistant.modelId?.takeIf { it.isNotBlank() }
        ?: selectedModelId?.takeIf { explicitProviderId == null || explicitProviderId == activeProviderId }
        ?: provider.models.firstOrNull { isReviewTextModel(it) }?.id
        ?: return null
    val model = provider.models.firstOrNull { it.id == modelId } ?: return null
    if (!isReviewTextModel(model)) return null
    if (!runCatching { provider.hasProviderCredentials(modelId) }.getOrDefault(false)) return null
    return ResolvedReviewModel(provider, model)
}

internal fun isReviewTextModel(model: Model): Boolean =
    (model.inputModalities.isEmpty() || "text" in model.inputModalities) &&
        (model.outputModalities.isEmpty() || "text" in model.outputModalities)

/** 原助手侧用于展示的供应商；原助手已不可查或未绑定且无法判断时按“未知”处理，复核预览会标成跨供应商。 */
internal suspend fun resolveReviewSourceProvider(
    settings: SettingsRepository,
    assistant: AssistantEntity?,
): ProviderConfig? {
    if (assistant == null) return null
    val providerId = assistant.providerId?.takeIf { it.isNotBlank() }
        ?: runCatching { settings.activeProviderIdFlow.first() }.getOrNull()
        ?: return null
    return runCatching { settings.getProviderById(providerId) }.getOrNull()
}

internal fun reviewProviderHost(provider: ProviderConfig): String {
    val normalized = provider.resolvedBaseUrl().trim().trimEnd('/')
    val host = runCatching { java.net.URI(normalized).host }.getOrNull()
        ?.lowercase()
        ?.takeIf { it.isNotBlank() }
    return host.orEmpty()
}

/**
 * 判断本次复核是否跨供应商。
 *
 * 供应商 id、类型、实际协议端点（scheme/host/port）或项目任一不同，或来源供应商不可知时，
 * 都按跨供应商处理：预览必须明确说明发送范围并要求额外确认。
 */
internal fun reviewProviderScope(
    source: ProviderConfig?,
    target: ProviderConfig,
    targetModel: Model,
): ReviewProviderScope {
    val targetHost = reviewProviderHost(target)
    val vertex = (target.resolvedSpecific() as? io.zer0.ai.core.ProviderSpecificConfig.Gemini)?.takeIf { it.useVertexAI }
    val destination = listOf(target.type.name, target.resolvedBaseUrl(), vertex?.projectId, vertex?.location)
        .joinToString("\u0000")
    val sameDestination = source != null &&
        source.id == target.id &&
        source.type == target.type &&
        source.resolvedBaseUrl() == target.resolvedBaseUrl() &&
        source.credentialDestinationEquals(target)
    return ReviewProviderScope(
        sourceProviderId = source?.id,
        sourceProviderName = source?.let { it.displayName.ifBlank { it.id } }.orEmpty(),
        sourceProviderHost = source?.let(::reviewProviderHost).orEmpty(),
        targetProviderId = target.id,
        targetProviderName = target.displayName.ifBlank { target.id },
        targetProviderHost = targetHost,
        targetModelId = targetModel.id,
        targetModelName = targetModel.name.ifBlank { targetModel.id },
        crossProvider = !sameDestination,
        targetDestinationDigest = io.zer0.common.Hashing.sha256Hex(destination),
    )
}
