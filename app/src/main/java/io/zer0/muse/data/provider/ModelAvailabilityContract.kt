package io.zer0.muse.data.provider

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.withModelEdits

/**
 * 模型可用性探测阶段。
 *
 * 将目录拉取、文本回复、流式输出与多模态输入拆分为独立阶段，
 * 让设置页与诊断面板能准确指出失败发生在哪一步，避免把不同阶段的故障混为一谈。
 */
enum class ModelProbeStage(val displayName: String) {
    CATALOG_LIST("模型列表"),
    TEXT_REPLY("文本回复"),
    STREAMING("流式输出"),
    TOOLS("工具调用"),
    IMAGE_INPUT("图片输入"),
    AUDIO_INPUT("音频输入"),
}

/**
 * 单项能力或探测轴的状态。
 *
 * 显式区分未知、支持、不支持与探测失败，避免在尚未验证或探测失败时伪造支持结果。
 */
sealed interface CapabilityAxisStatus {
    data object Unknown : CapabilityAxisStatus
    data object Supported : CapabilityAxisStatus
    data object Unsupported : CapabilityAxisStatus

    data class ProbeFailed(
        val stage: ModelProbeStage,
        val reason: String,
    ) : CapabilityAxisStatus {
        val displayReason: String
            get() = reason.trim().ifEmpty { stage.name }
    }
}

/**
 * 供应商端点的网络落点分类。
 *
 * 明确区分本机、局域网与云端端点，用于提示连接属性，并在局域网不可达时防止静默回退到云端模型。
 */
enum class ModelEndpointLocality(val displayName: String) {
    LOCAL("本机服务"),
    LAN("局域网服务"),
    CLOUD("云端服务"),
}

/** 单条探测轴对外展示摘要。 */
data class ProbeAxisReport(
    val stage: ModelProbeStage,
    val status: CapabilityAxisStatus,
)

/**
 * 单个模型的五轴可用性与探测快照。
 *
 * 五个维度相互独立：目录可见不代表能文本回复，文本回复正常也不代表流式或图片输入可用。
 */
data class ModelAvailabilitySnapshot(
    val modelId: String,
    val providerId: String,
    val endpointLocality: ModelEndpointLocality,
    val catalogVisible: CapabilityAxisStatus = CapabilityAxisStatus.Unknown,
    val textReply: CapabilityAxisStatus = CapabilityAxisStatus.Unknown,
    val streaming: CapabilityAxisStatus = CapabilityAxisStatus.Unknown,
    val imageInput: CapabilityAxisStatus = CapabilityAxisStatus.Unknown,
    val audioInput: CapabilityAxisStatus = CapabilityAxisStatus.Unknown,
    val toolCalling: CapabilityAxisStatus = CapabilityAxisStatus.Unknown,
    val observedAt: Map<ModelProbeStage, Long> = emptyMap(),
    /** 已通过显式探测或真实回执得出过结论的轴（即使没有时间戳）。 */
    val observedAxes: Set<ModelProbeStage> = emptySet(),
) {
    /** 仅在文本回复实际验证通过时视为可正常对话。 */
    val isReachableForText: Boolean
        get() = textReply is CapabilityAxisStatus.Supported

    /** 返回全部探测失败的阶段明细，不吞掉任何失败轴。 */
    val failedStages: List<CapabilityAxisStatus.ProbeFailed>
        get() = listOf(catalogVisible, textReply, streaming, imageInput, audioInput, toolCalling)
            .filterIsInstance<CapabilityAxisStatus.ProbeFailed>()

    fun statusFor(stage: ModelProbeStage): CapabilityAxisStatus = when (stage) {
        ModelProbeStage.CATALOG_LIST -> catalogVisible
        ModelProbeStage.TEXT_REPLY -> textReply
        ModelProbeStage.STREAMING -> streaming
        ModelProbeStage.TOOLS -> toolCalling
        ModelProbeStage.IMAGE_INPUT -> imageInput
        ModelProbeStage.AUDIO_INPUT -> audioInput
    }

    /** 输出固定顺序的五轴报告，供设置与健康检查统一展示。 */
    fun toProbeSummary(): List<ProbeAxisReport> = ModelProbeStage.entries.map { stage ->
        ProbeAxisReport(stage = stage, status = statusFor(stage))
    }

    /**
     * 该轴结论的证据来源：
     * - [CapabilityEvidence.OBSERVED]：来自目录/文本/流式探测结果或真实使用回执；
     * - [CapabilityEvidence.DECLARED]：仅来自模型静态声明或用户手动编辑，未被实际验证；
     * - [CapabilityEvidence.NONE]：尚无任何证据，结论保持未知。
     */
    fun evidenceFor(stage: ModelProbeStage): CapabilityEvidence {
        val status = statusFor(stage)
        if (status is CapabilityAxisStatus.Unknown) return CapabilityEvidence.NONE
        if (stage in observedAt || stage in observedAxes || status is CapabilityAxisStatus.ProbeFailed) {
            return CapabilityEvidence.OBSERVED
        }
        return when (stage) {
            // 目录与文本回复的非 Unknown 结论只能来自实际探测结果。
            ModelProbeStage.CATALOG_LIST, ModelProbeStage.TEXT_REPLY -> CapabilityEvidence.OBSERVED
            // 未探测的流式、图片、音频与工具结论只来自静态声明或手动编辑。
            ModelProbeStage.STREAMING, ModelProbeStage.IMAGE_INPUT,
            ModelProbeStage.AUDIO_INPUT, ModelProbeStage.TOOLS -> CapabilityEvidence.DECLARED
        }
    }
}

/** 单项能力结论的证据来源。 */
enum class CapabilityEvidence { OBSERVED, DECLARED, NONE }

/**
 * 根据模型静态声明与实际探测结果组装五轴快照。
 *
 * 若某阶段未探测，保持 [CapabilityAxisStatus.Unknown] 或按手动编辑声明得出保守结论，
 * 绝不把探测失败或未验证能力改写为 [CapabilityAxisStatus.Supported]。
 */
internal fun buildModelAvailabilityFromProbes(
    model: Model,
    endpointLocality: ModelEndpointLocality,
    catalogResult: ProviderProbeResult? = null,
    replyResult: ProviderProbeResult.ReplyCheck? = null,
    streamResult: ProviderStreamProbeResult? = null,
    imageInputProbe: CapabilityAxisStatus? = null,
    audioInputProbe: CapabilityAxisStatus? = null,
    toolCallingProbe: CapabilityAxisStatus? = null,
): ModelAvailabilitySnapshot {
    val catalogAxis = when (catalogResult) {
        null -> CapabilityAxisStatus.Unknown
        is ProviderProbeResult.Listed -> if (catalogResult.containsRequestedModel == false) {
            CapabilityAxisStatus.Unsupported
        } else {
            CapabilityAxisStatus.Supported
        }
        is ProviderProbeResult.Replied -> CapabilityAxisStatus.Unknown
        is ProviderProbeResult.Failed -> CapabilityAxisStatus.ProbeFailed(
            stage = ModelProbeStage.CATALOG_LIST,
            reason = catalogResult.reason.name,
        )
        is ProviderProbeResult.Alternative -> CapabilityAxisStatus.ProbeFailed(
            stage = ModelProbeStage.CATALOG_LIST,
            reason = "ENDPOINT_PROTOCOL_MISMATCH",
        )
    }

    val replyAxis = when (replyResult) {
        null -> CapabilityAxisStatus.Unknown
        is ProviderProbeResult.Replied -> CapabilityAxisStatus.Supported
        is ProviderProbeResult.Failed -> CapabilityAxisStatus.ProbeFailed(
            stage = ModelProbeStage.TEXT_REPLY,
            reason = replyResult.reason.name,
        )
    }

    val streamAxis = when (streamResult) {
        null -> if (!model.supportsStreaming) {
            CapabilityAxisStatus.Unsupported
        } else {
            CapabilityAxisStatus.Unknown
        }
        ProviderStreamProbeResult.Verified -> CapabilityAxisStatus.Supported
        ProviderStreamProbeResult.Unconfirmed -> CapabilityAxisStatus.ProbeFailed(
            stage = ModelProbeStage.STREAMING,
            reason = "STREAM_UNCONFIRMED",
        )
        is ProviderStreamProbeResult.Failed -> CapabilityAxisStatus.ProbeFailed(
            stage = ModelProbeStage.STREAMING,
            reason = streamResult.reason.name,
        )
    }

    // 视觉与音频轴优先采信实际探测结果；无探测结果时统一沿用三态能力判定。
    val imageAxis = imageInputProbe ?: when (model.effectiveCapability(ModelEditField.VISION)) {
        io.zer0.ai.registry.CapabilitySupport.SUPPORTED -> CapabilityAxisStatus.Supported
        io.zer0.ai.registry.CapabilitySupport.UNSUPPORTED -> CapabilityAxisStatus.Unsupported
        io.zer0.ai.registry.CapabilitySupport.UNKNOWN -> CapabilityAxisStatus.Unknown
    }

    val audioAxis = audioInputProbe ?: when {
        "audio" in model.inputModalities -> CapabilityAxisStatus.Supported
        model.catalogEntry?.takesModality("audio") == false -> CapabilityAxisStatus.Unsupported
        else -> CapabilityAxisStatus.Unknown
    }

    // 工具调用：实际回执优先；没有回执时只在模型或目录明确声明不支持时标为不支持，不拿声明当作已验证。
    val toolsAxis = toolCallingProbe ?: when (model.effectiveCapability(ModelEditField.TOOLS)) {
        io.zer0.ai.registry.CapabilitySupport.UNSUPPORTED -> CapabilityAxisStatus.Unsupported
        else -> CapabilityAxisStatus.Unknown
    }

    val observedAxes = buildSet {
        if (catalogResult != null) add(ModelProbeStage.CATALOG_LIST)
        if (replyResult != null) add(ModelProbeStage.TEXT_REPLY)
        if (streamResult != null) add(ModelProbeStage.STREAMING)
        if (imageInputProbe != null) add(ModelProbeStage.IMAGE_INPUT)
        if (audioInputProbe != null) add(ModelProbeStage.AUDIO_INPUT)
        if (toolCallingProbe != null) add(ModelProbeStage.TOOLS)
    }

    return ModelAvailabilitySnapshot(
        modelId = model.id,
        providerId = model.providerId,
        endpointLocality = endpointLocality,
        catalogVisible = catalogAxis,
        textReply = replyAxis,
        streaming = streamAxis,
        imageInput = imageAxis,
        audioInput = audioAxis,
        toolCalling = toolsAxis,
        observedAxes = observedAxes,
    )
}

/** 单个字段在刷新目录时的变更记录。 */
data class CatalogFieldDiff(
    val field: ModelEditField,
    val previousValue: String,
    val incomingValue: String,
    val preservedManualOverride: Boolean,
)

/** 单个模型在刷新目录后的待确认差异。 */
data class CatalogModelDiff(
    val modelId: String,
    val fieldDiffs: List<CatalogFieldDiff>,
)

/** 目录刷新合并结果。 */
data class CatalogMergeResult(
    val mergedModels: List<Model>,
    val pendingDiffs: List<CatalogModelDiff>,
    val addedModelIds: List<String>,
    val removedFromCatalogIds: List<String>,
)

/**
 * 合并刷新后的供应商模型目录，并完整保留用户显式编辑过的能力字段。
 *
 * 所有与本地不同的目录字段都会输出到 [CatalogMergeResult.pendingDiffs]：
 * - 若该字段被用户手动编辑，合并结果继续保留用户值，并标记 `preservedManualOverride = true` 供审阅；
 * - 若该字段未手动编辑，合并结果采用新目录值，同时记录变更供用户核对。
 * - 用户手动添加或手动编辑过的模型即使暂时不在上游目录中，也不会被静默删除。
 */
fun mergeCatalogPreservingManualOverrides(
    existingModels: List<Model>,
    refreshedCatalog: List<Model>,
): CatalogMergeResult {
    val existingById = existingModels.associateBy(Model::id)
    val refreshedIds = refreshedCatalog.mapTo(LinkedHashSet(), Model::id)
    val merged = mutableListOf<Model>()
    val pendingDiffs = mutableListOf<CatalogModelDiff>()
    val addedIds = mutableListOf<String>()

    for (incoming in refreshedCatalog) {
        val existing = existingById[incoming.id]
        if (existing == null) {
            merged.add(incoming)
            addedIds.add(incoming.id)
            continue
        }

        val fieldDiffs = mutableListOf<CatalogFieldDiff>()
        for (field in ModelEditField.entries) {
            val previousVal = formatModelFieldValue(existing, field)
            val incomingVal = formatModelFieldValue(incoming, field)
            if (previousVal != incomingVal) {
                fieldDiffs.add(
                    CatalogFieldDiff(
                        field = field,
                        previousValue = previousVal,
                        incomingValue = incomingVal,
                        preservedManualOverride = existing.wasEdited(field),
                    ),
                )
            }
        }
        if (fieldDiffs.isNotEmpty()) {
            pendingDiffs.add(CatalogModelDiff(modelId = incoming.id, fieldDiffs = fieldDiffs))
        }

        // 复用核心字段合并逻辑，并保留 userAdded 标记，防止手动增补记录在刷新后退化。
        val resolved = incoming.withModelEdits(existing).copy(
            userAdded = existing.userAdded,
        )
        merged.add(resolved)
    }

    val removedIds = mutableListOf<String>()
    for (existing in existingModels) {
        if (existing.id !in refreshedIds) {
            removedIds.add(existing.id)
            if (existing.userAdded || existing.userEdited) {
                merged.add(existing)
            }
        }
    }

    return CatalogMergeResult(
        mergedModels = merged,
        pendingDiffs = pendingDiffs,
        addedModelIds = addedIds,
        removedFromCatalogIds = removedIds,
    )
}

private fun formatModelFieldValue(model: Model, field: ModelEditField): String = when (field) {
    ModelEditField.TOOLS -> model.supportsToolCalling().toString()
    ModelEditField.REASONING -> model.supportsReasoning().toString()
    ModelEditField.STREAMING -> model.supportsStreaming.toString()
    ModelEditField.VISION -> model.supportsVisionInput().toString()
    ModelEditField.IMAGE_OUTPUT -> model.supportsImageOutput().toString()
    ModelEditField.VIDEO_OUTPUT -> model.supportsVideoOutput().toString()
    ModelEditField.CONTEXT -> model.contextWindow?.toString() ?: "unset"
    ModelEditField.MAX_OUTPUT -> model.maxOutputTokens?.toString() ?: "unset"
}

/**
 * 按端点地址判断服务落点（本机 / 局域网 / 云端）。
 *
 * 采用纯字符串主机解析避免异常路径，兼容带端口、路径、IPv6 方括号及模拟器回环地址。
 */
fun classifyEndpointLocality(baseUrl: String): ModelEndpointLocality {
    val host = extractEndpointHost(baseUrl)?.lowercase() ?: return ModelEndpointLocality.CLOUD
    if (host == "localhost" ||
        isIpv4Loopback(host) ||
        host == "::1" ||
        host == "0.0.0.0" ||
        host == "10.0.2.2" ||
        host.endsWith(".localhost")
    ) {
        return ModelEndpointLocality.LOCAL
    }
    if (host.endsWith(".local") || isPrivateLanHost(host)) {
        return ModelEndpointLocality.LAN
    }
    return ModelEndpointLocality.CLOUD
}

private fun extractEndpointHost(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    val withoutScheme = trimmed.substringAfter("://", missingDelimiterValue = trimmed)
    val authority = withoutScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
        .trim()
    if (authority.isEmpty()) return null
    return if (authority.startsWith('[')) {
        val closing = authority.indexOf(']')
        if (closing > 1) authority.substring(1, closing) else null
    } else {
        authority.substringBefore(':').takeIf(String::isNotBlank)
    }
}

private fun isIpv4Loopback(host: String): Boolean {
    val octets = host.split('.')
    return octets.size == 4 && octets.first() == "127" &&
        octets.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
}

private fun isPrivateLanHost(host: String): Boolean {
    if (':' in host && (host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd"))) {
        return true
    }
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { part -> part.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    val first = octets[0]
    val second = octets[1]
    return first == 10 ||
        (first == 192 && second == 168) ||
        (first == 172 && second in 16..31) ||
        (first == 169 && second == 254)
}

/** 切换模型评估结果状态。 */
enum class ModelSwitchOutcome {
    APPLIED_NEXT_TURN,
    FAILED_ENDPOINT_UNREACHABLE,
    FAILED_MODEL_UNAVAILABLE,
}

/** 思考档位实际发生变化时的回落说明。 */
data class ThinkingLevelFallback(
    val requested: ReasoningLevel,
    val effective: ReasoningLevel,
    val reason: String,
)

/** 模型切换请求输入。 */
data class ModelSwitchRequest(
    val currentModel: Model?,
    val targetModel: Model,
    val targetLocality: ModelEndpointLocality,
    val targetReachable: Boolean,
    val targetSupportedThinkingLevels: Set<ReasoningLevel>,
    val activeThinkingLevel: ReasoningLevel,
    val isStreamingInProgress: Boolean,
    val hasDraftText: Boolean,
    val pendingAttachmentCount: Int,
    val switchedAtEpochMs: Long,
)

/** 模型切换回执，记录生效时机、推理档变化与草稿保护结论。 */
data class ModelSwitchReceipt(
    val outcome: ModelSwitchOutcome,
    val effectiveModelId: String?,
    val effectiveProviderId: String?,
    val endpointLocality: ModelEndpointLocality,
    val receiptLabel: String,
    val appliesOnNextTurn: Boolean,
    val deferredUntilStreamEnds: Boolean,
    val thinkingFallback: ThinkingLevelFallback?,
    val preservesDraftAndAttachments: Boolean,
    val offersConnectionTest: Boolean,
    val silentlySwappedToCloud: Boolean,
    val failureReason: String?,
    val evaluatedAtEpochMs: Long,
)

private val THINKING_FALLBACK_ORDER: List<ReasoningLevel> = listOf(
    ReasoningLevel.XHIGH,
    ReasoningLevel.HIGH,
    ReasoningLevel.MEDIUM,
    ReasoningLevel.LOW,
    ReasoningLevel.AUTO,
    ReasoningLevel.OFF,
)

/**
 * 评估一次前台模型切换并生成生效回执。
 *
 * 规则：
 * 1. 切换成功时统一标明「下一条消息使用」，若当前正在流式生成则仅标记延后到下一轮生效，不中断当前回复。
 * 2. 仅在当前激活的思考档位实际发生变更时才输出 [ThinkingLevelFallback]，避免无变化时弹出误导提示。
 * 3. 目标端点不可达或模型不可用时保留原模型选择与用户草稿/附件；局域网与本机模型绝不静默切换为云端模型，并提供测试连接入口。
 */
fun evaluateModelSwitch(request: ModelSwitchRequest): ModelSwitchReceipt {
    val fallbackModelId = request.currentModel?.id
    val fallbackProviderId = request.currentModel?.providerId

    if (request.targetModel.catalogUnavailable) {
        return ModelSwitchReceipt(
            outcome = ModelSwitchOutcome.FAILED_MODEL_UNAVAILABLE,
            effectiveModelId = fallbackModelId,
            effectiveProviderId = fallbackProviderId,
            endpointLocality = request.targetLocality,
            receiptLabel = "无法切换到 ${request.targetModel.name}",
            appliesOnNextTurn = false,
            deferredUntilStreamEnds = request.isStreamingInProgress,
            thinkingFallback = null,
            preservesDraftAndAttachments = true,
            offersConnectionTest = false,
            silentlySwappedToCloud = false,
            failureReason = "目标模型当前不可用，已保留当前草稿与附件",
            evaluatedAtEpochMs = request.switchedAtEpochMs,
        )
    }

    if (!request.targetReachable) {
        val localOrLan = request.targetLocality == ModelEndpointLocality.LOCAL ||
            request.targetLocality == ModelEndpointLocality.LAN
        val reason = when (request.targetLocality) {
            ModelEndpointLocality.LOCAL -> "本机服务不可达，已保留选择且未切换云端模型，可直接测试连接"
            ModelEndpointLocality.LAN -> "局域网服务不可达，已保留选择且未切换云端模型，可直接测试连接"
            ModelEndpointLocality.CLOUD -> "云端服务当前不可达，已保留当前草稿与附件"
        }
        return ModelSwitchReceipt(
            outcome = ModelSwitchOutcome.FAILED_ENDPOINT_UNREACHABLE,
            effectiveModelId = fallbackModelId,
            effectiveProviderId = fallbackProviderId,
            endpointLocality = request.targetLocality,
            receiptLabel = "${request.targetLocality.displayName}不可达",
            appliesOnNextTurn = false,
            deferredUntilStreamEnds = request.isStreamingInProgress,
            thinkingFallback = null,
            preservesDraftAndAttachments = true,
            offersConnectionTest = localOrLan,
            silentlySwappedToCloud = false,
            failureReason = reason,
            evaluatedAtEpochMs = request.switchedAtEpochMs,
        )
    }

    val effectiveThinking = resolveEffectiveThinkingLevel(
        requested = request.activeThinkingLevel,
        supported = request.targetSupportedThinkingLevels,
        targetSupportsReasoning = request.targetModel.supportsReasoning(),
    )
    val thinkingFallback = if (effectiveThinking != request.activeThinkingLevel) {
        ThinkingLevelFallback(
            requested = request.activeThinkingLevel,
            effective = effectiveThinking,
            reason = "目标模型不支持 ${request.activeThinkingLevel.name} 思考档，已调整为 ${effectiveThinking.name}",
        )
    } else {
        null
    }

    return ModelSwitchReceipt(
        outcome = ModelSwitchOutcome.APPLIED_NEXT_TURN,
        effectiveModelId = request.targetModel.id,
        effectiveProviderId = request.targetModel.providerId,
        endpointLocality = request.targetLocality,
        receiptLabel = "下一条消息使用 ${request.targetModel.name}",
        appliesOnNextTurn = true,
        deferredUntilStreamEnds = request.isStreamingInProgress,
        thinkingFallback = thinkingFallback,
        preservesDraftAndAttachments = true,
        offersConnectionTest = false,
        silentlySwappedToCloud = false,
        failureReason = null,
        evaluatedAtEpochMs = request.switchedAtEpochMs,
    )
}

private fun resolveEffectiveThinkingLevel(
    requested: ReasoningLevel,
    supported: Set<ReasoningLevel>,
    targetSupportsReasoning: Boolean,
): ReasoningLevel {
    val effectiveSupported = if (!targetSupportsReasoning) {
        setOf(ReasoningLevel.OFF)
    } else if (supported.isEmpty()) {
        setOf(ReasoningLevel.OFF)
    } else {
        supported
    }
    if (requested in effectiveSupported) return requested
    val requestedIndex = THINKING_FALLBACK_ORDER.indexOf(requested)
    val lowerMatch = THINKING_FALLBACK_ORDER
        .drop(requestedIndex + 1)
        .firstOrNull { it in effectiveSupported }
    return lowerMatch ?: THINKING_FALLBACK_ORDER.lastOrNull { it in effectiveSupported } ?: ReasoningLevel.OFF
}

/** 供应商配置保存目标。 */
enum class ConfigSaveTarget {
    LOCAL_DEVICE,
    REMOTE_BRIDGE,
}

/** 配置保存目标的可用性判定结果。 */
data class ConfigSaveDecision(
    val showTargetSelector: Boolean,
    val effectiveTarget: ConfigSaveTarget,
    val allowSave: Boolean,
    val modifiesLocalConfig: Boolean,
    val failureReason: String?,
)

/**
 * 评估配置保存落点：仅在跨设备连接功能开启时展示目标选择器，默认本机；
 * 选中远端目标且远端掉线时必须明确失败，不得静默改写本机配置。
 */
fun evaluateConfigSaveTarget(
    crossDeviceAvailable: Boolean,
    selectedTarget: ConfigSaveTarget,
    remoteOnline: Boolean,
): ConfigSaveDecision {
    if (!crossDeviceAvailable) {
        return ConfigSaveDecision(
            showTargetSelector = false,
            effectiveTarget = ConfigSaveTarget.LOCAL_DEVICE,
            allowSave = true,
            modifiesLocalConfig = true,
            failureReason = null,
        )
    }
    return when (selectedTarget) {
        ConfigSaveTarget.LOCAL_DEVICE -> ConfigSaveDecision(
            showTargetSelector = true,
            effectiveTarget = ConfigSaveTarget.LOCAL_DEVICE,
            allowSave = true,
            modifiesLocalConfig = true,
            failureReason = null,
        )
        ConfigSaveTarget.REMOTE_BRIDGE -> if (remoteOnline) {
            ConfigSaveDecision(
                showTargetSelector = true,
                effectiveTarget = ConfigSaveTarget.REMOTE_BRIDGE,
                allowSave = true,
                modifiesLocalConfig = false,
                failureReason = null,
            )
        } else {
            ConfigSaveDecision(
                showTargetSelector = true,
                effectiveTarget = ConfigSaveTarget.REMOTE_BRIDGE,
                allowSave = false,
                modifiesLocalConfig = false,
                failureReason = "远端设备已离线，保存失败且未修改本机配置",
            )
        }
    }
}
