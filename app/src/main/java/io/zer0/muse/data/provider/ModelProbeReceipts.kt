package io.zer0.muse.data.provider

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.data.routing.ModelCallHealth
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole

private const val CHECK_CHAT = "CHAT"
private const val MODEL_NOT_LISTED = "MODEL_NOT_LISTED"
private const val STREAM_UNCONFIRMED = "STREAM_UNCONFIRMED"
internal const val CHECK_TOOLS = "TOOLS"

internal fun recordModelCatalogProbe(
    reference: ModelReference,
    result: ProviderProbeResult,
) {
    val failure = when (result) {
        is ProviderProbeResult.Listed -> MODEL_NOT_LISTED.takeIf { result.containsRequestedModel == false }
        is ProviderProbeResult.Replied -> return
        is ProviderProbeResult.Failed -> result.reason.name
        is ProviderProbeResult.Alternative -> ProviderProbeFailure.ENDPOINT.name
    }
    recordAxis(reference, ModelCallRole.MODEL_CATALOG_PROBE, failure)
}

internal fun recordModelReplyProbe(reference: ModelReference, result: ProviderProbeResult.ReplyCheck) {
    val failure = when (result) {
        is ProviderProbeResult.Replied -> null
        is ProviderProbeResult.Failed -> result.reason.name
    }
    recordAxis(reference, ModelCallRole.PROVIDER_TEST, failure, checkKind = CHECK_CHAT)
}

internal fun recordModelStreamingProbe(reference: ModelReference, result: ProviderStreamProbeResult) {
    val failure = when (result) {
        ProviderStreamProbeResult.Verified -> null
        ProviderStreamProbeResult.Unconfirmed -> STREAM_UNCONFIRMED
        is ProviderStreamProbeResult.Failed -> result.reason.name
    }
    recordAxis(reference, ModelCallRole.MODEL_STREAM_PROBE, failure)
}

/** 记录最近一次真实带工具调用的请求结果，与文本回复、流式、图片分开。 */
internal fun recordModelToolsProbe(reference: ModelReference, succeeded: Boolean, reason: String? = null) {
    recordAxis(
        reference,
        ModelCallRole.PROVIDER_TEST,
        if (succeeded) null else (reason?.takeIf(String::isNotBlank) ?: ProviderProbeFailure.OTHER.name),
        checkKind = CHECK_TOOLS,
    )
}

private fun recordAxis(reference: ModelReference, role: ModelCallRole, failure: String?, checkKind: String? = null) {
    if (failure == null) {
        ModelCallHealthStore.recordSuccess(reference.providerId, reference.modelId, role, checkKind = checkKind)
    } else {
        ModelCallHealthStore.recordFailure(
            reference.providerId, reference.modelId, role, errorKind = failure, checkKind = checkKind,
        )
    }
}

internal fun modelProbeSnapshot(
    provider: ProviderConfig,
    model: Model,
    entries: Collection<ModelCallHealth>,
    now: Long = System.currentTimeMillis(),
): ModelAvailabilitySnapshot {
    val reference = ModelReference(provider.id, model.id)
    val local = classifyEndpointLocality(provider.baseUrl)
    val inferred = buildModelAvailabilityFromProbes(model.copy(providerId = provider.id), local)
    val current = entries.filter { entry ->
        entry.providerId == reference.providerId && entry.modelId == reference.modelId &&
            entry.latestAt()?.let { now - it in 0..ModelCallHealthStore.MAX_AGE_MS } == true
    }
    val catalog = current.newest { it.role == ModelCallRole.MODEL_CATALOG_PROBE.name }
    val reply = current.newest {
        it.role == ModelCallRole.CHAT.name ||
            (it.role == ModelCallRole.PROVIDER_TEST.name && it.lastCheckKind == CHECK_CHAT)
    }
    val stream = current.newest { it.role == ModelCallRole.MODEL_STREAM_PROBE.name }
    val visionManuallyDisabled = model.wasEdited(ModelEditField.VISION) && !model.supportsVisionInput()
    val vision = current.newest {
        !visionManuallyDisabled && it.role == ModelCallRole.VISION.name &&
            it.lastCheckKind == ModelCallHealthStore.CHECK_VISIBLE_VISION
    }
    val tools = current.newest {
        it.role == ModelCallRole.PROVIDER_TEST.name && it.lastCheckKind == CHECK_TOOLS
    }
    val observations = listOf(
        ModelProbeStage.CATALOG_LIST to catalog,
        ModelProbeStage.TEXT_REPLY to reply,
        ModelProbeStage.STREAMING to stream,
        ModelProbeStage.IMAGE_INPUT to vision,
        ModelProbeStage.TOOLS to tools,
    ).mapNotNull { (stage, entry) -> entry?.latestAt()?.let { stage to it } }.toMap()
    val observedAxes = inferred.observedAxes + listOfNotNull(
        catalog?.let { ModelProbeStage.CATALOG_LIST },
        reply?.let { ModelProbeStage.TEXT_REPLY },
        stream?.let { ModelProbeStage.STREAMING },
        vision?.let { ModelProbeStage.IMAGE_INPUT },
        tools?.let { ModelProbeStage.TOOLS },
    )
    return inferred.copy(
        catalogVisible = catalog?.axisStatus(ModelProbeStage.CATALOG_LIST) ?: inferred.catalogVisible,
        textReply = reply?.axisStatus(ModelProbeStage.TEXT_REPLY) ?: inferred.textReply,
        streaming = stream?.axisStatus(ModelProbeStage.STREAMING) ?: inferred.streaming,
        imageInput = vision?.axisStatus(ModelProbeStage.IMAGE_INPUT) ?: inferred.imageInput,
        toolCalling = tools?.axisStatus(ModelProbeStage.TOOLS) ?: inferred.toolCalling,
        observedAt = observations,
        observedAxes = observedAxes,
    )
}

/** 只探测需要的能力：模型不支持或不确定能力时跳过对应阶段。 */
internal fun canProbeModelStage(provider: ProviderConfig, model: Model, stage: ModelProbeStage): Boolean = when (stage) {
    ModelProbeStage.CATALOG_LIST -> provider.enabled && provider.hasProviderCredentials()
    ModelProbeStage.TEXT_REPLY -> provider.enabled && model.canCheckTextReply() && provider.hasProviderCredentials(model.id)
    ModelProbeStage.STREAMING -> provider.canCheckModelStream(model)
    ModelProbeStage.TOOLS, ModelProbeStage.IMAGE_INPUT, ModelProbeStage.AUDIO_INPUT -> false
}

/** 该阶段的探测是否会发送对话请求并可能产生费用。 */
internal fun modelProbeCostsTokens(stage: ModelProbeStage): Boolean = stage != ModelProbeStage.CATALOG_LIST

private fun List<ModelCallHealth>.newest(matches: (ModelCallHealth) -> Boolean): ModelCallHealth? =
    filter(matches).maxByOrNull { it.latestAt() ?: Long.MIN_VALUE }

private fun ModelCallHealth.axisStatus(stage: ModelProbeStage): CapabilityAxisStatus {
    if (lastFailureAt == null || (lastSuccessAt ?: Long.MIN_VALUE) > lastFailureAt) {
        return CapabilityAxisStatus.Supported
    }
    if (lastErrorKind == MODEL_NOT_LISTED) return CapabilityAxisStatus.Unsupported
    return CapabilityAxisStatus.ProbeFailed(stage, lastErrorKind ?: ProviderProbeFailure.OTHER.name)
}

private val modelSelectionBlockingFailures = setOf(
    ProviderProbeFailure.AUTH.name,
    ProviderProbeFailure.PERMISSION.name,
    ProviderProbeFailure.MODEL.name,
    ProviderProbeFailure.ENDPOINT.name,
    ProviderProbeFailure.NETWORK.name,
)

internal fun ModelAvailabilitySnapshot.selectionBlockingFailure(): CapabilityAxisStatus.ProbeFailed? =
    (textReply as? CapabilityAxisStatus.ProbeFailed)?.takeIf { it.reason in modelSelectionBlockingFailures }
