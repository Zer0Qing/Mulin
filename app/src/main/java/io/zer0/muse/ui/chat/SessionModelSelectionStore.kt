package io.zer0.muse.ui.chat

/**
 * v1.x: 会话级 Provider/模型 override 的写接口。
 * ChatViewModel 持有一对 @Volatile override map,由各 Flow collector 重赋值;
 * 这里只暴露"写"操作(设置/清除),供 ChatSettingsController 在不反向依赖宿主的情况下更新。
 */
interface SessionModelSelectionStore {
    /** 设置会话级 provider override(null = 清除,回退全局默认)。 */
    fun setProviderOverride(sessionId: String, providerId: String?)

    /** 设置会话级 model override(null = 清除,回退 Provider 首模型)。 */
    fun setModelOverride(sessionId: String, modelId: String?)
}

/** 下一条消息将要使用的模型与最近一次真实请求的模型分开记录，保存设置不等于请求已切换。 */
data class NextSendModelReceipt(
    val nextTurn: io.zer0.ai.core.ModelReference?,
    val lastActual: io.zer0.ai.core.ModelReference?,
    val lastActualAt: Long?,
    val lastActualFailed: Boolean,
)

/**
 * 以待发送模型为起点组装回执：只有该模型自己的真实请求记录才算它的实际结果；
 * 没有记录时保留其它模型最近一次成功回复，避免旧模型冒充新选择或新模型冒充已切换。
 */
fun resolveNextSendModelReceipt(
    nextTurn: io.zer0.ai.core.ModelReference?,
    entries: Collection<io.zer0.muse.data.routing.ModelCallHealth>,
): NextSendModelReceipt {
    val chat = entries.filter { it.role == io.zer0.muse.data.routing.ModelCallRole.CHAT.name && it.latestAt() != null }
    val own = nextTurn?.let { ref ->
        chat.firstOrNull { it.providerId == ref.providerId && it.modelId == ref.modelId }
    }
    if (own != null) {
        val at = own.latestAt()
        val failed = own.lastFailureAt != null && (own.lastSuccessAt ?: Long.MIN_VALUE) < own.lastFailureAt
        return NextSendModelReceipt(nextTurn, nextTurn, at, failed)
    }
    val latestSuccess = chat
        .filter { it.lastSuccessAt != null && it.lastSuccessAt > (it.lastFailureAt ?: Long.MIN_VALUE) }
        .maxByOrNull { it.lastSuccessAt ?: Long.MIN_VALUE }
    val reference = latestSuccess?.takeIf { it.providerId.isNotBlank() && it.modelId.isNotBlank() }?.let {
        io.zer0.ai.core.ModelReference(it.providerId, it.modelId)
    }
    return NextSendModelReceipt(
        nextTurn = nextTurn,
        lastActual = reference,
        lastActualAt = latestSuccess?.lastSuccessAt,
        lastActualFailed = false,
    )
}

/** 最近一条助手回复的模型归属：找不到回复、唯一供应商命中，或多家同名无法确认。 */
sealed interface LastAssistantModelResolution {
    data object NoReply : LastAssistantModelResolution
    data class Resolved(val reference: io.zer0.ai.core.ModelReference) : LastAssistantModelResolution
    data class Unknown(val modelId: String, val reason: String) : LastAssistantModelResolution
}

/**
 * 从对话消息里取最近一条助手回复记录的模型，用于标注"当前实际模型"。
 *
 * 同名模型出现在多家供应商时不能拿第一家冒充，返回未知。
 */
fun resolveLastAssistantModelResolution(
    messages: List<io.zer0.ai.core.UIMessage>,
    providers: List<io.zer0.ai.core.ProviderConfig>,
): LastAssistantModelResolution {
    val modelId = messages.lastOrNull {
        it.role == io.zer0.ai.core.MessageRole.ASSISTANT && !it.modelId.isNullOrBlank()
    }?.modelId?.takeIf(String::isNotBlank) ?: return LastAssistantModelResolution.NoReply
    val matches = providers.filter { provider -> provider.models.any { it.id == modelId } }
    val provider = matches.singleOrNull()
        ?: return LastAssistantModelResolution.Unknown(
            modelId = modelId,
            reason = if (matches.isEmpty()) "PROVIDER_NOT_FOUND" else "AMBIGUOUS_PROVIDER",
        )
    return LastAssistantModelResolution.Resolved(io.zer0.ai.core.ModelReference(provider.id, modelId))
}

/** 仅返回可确认归属的最近实际模型；未知或无回复时返回 null（UI 用 [resolveLastAssistantModelResolution] 区分）。 */
fun resolveLastAssistantModel(
    messages: List<io.zer0.ai.core.UIMessage>,
    providers: List<io.zer0.ai.core.ProviderConfig>,
): io.zer0.ai.core.ModelReference? =
    (resolveLastAssistantModelResolution(messages, providers) as? LastAssistantModelResolution.Resolved)?.reference
