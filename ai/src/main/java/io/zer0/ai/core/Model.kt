package io.zer0.ai.core

import io.zer0.ai.registry.CapabilitySupport
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * 模型标识。同一 Provider 下多个模型通过 [id] 区分,
 * 调用时填入 OpenAI 的 `model` 字段。
 *
 * Phase 8.1 扩展: 加 [abilities] / [tools] / [inputModalities] / [outputModalities] 字段,
 * 独立编写。
 * 用于声明模型能力(工具调用/推理/视觉),让 UI 和 Provider 据此决定可用功能。
 *
 * @param abilities 模型能力集合(空集表示未声明,按保守"不支持"兜底)
 * @param tools 内置工具声明(如 Gemini 的 Search/UrlContext/ImageGeneration)
 * @param inputModalities 输入模态(默认 ["text"]);视觉模型加 "image"
 * @param outputModalities 输出模态(默认 ["text"]);绘图模型加 "image"
 */
@Serializable
data class Model(
    val id: String,
    val name: String = id,
    val providerId: String,
    val maxOutputTokens: Int? = null,
    /**
     * v0.45: 模型上下文窗口大小(token 数)。
     *
     * 用于 UI 层展示"上下文占用小圈"(当前对话 token / contextWindow 比例)。
     * null 或 0 表示未知,UI 不显示占用圆环。
     * 序列化兼容:旧 JSON 无此字段时回退到 null 默认值。
     */
    val contextWindow: Int? = null,
    val supportsVision: Boolean = false,
    val supportsStreaming: Boolean = true,
    val supportsVideo: Boolean = false,
    val abilities: Set<ModelAbility> = emptySet(),
    val tools: Set<BuiltInTool> = emptySet(),
    val inputModalities: Set<String> = setOf("text"),
    val outputModalities: Set<String> = setOf("text"),
    /**
     * v1.0.4: 视觉能力声明(grounding 坐标定位 + 输出格式)。
     *
     * 当模型支持在图片上定位物体(返回坐标框)时设为非 null,VisionBridge 会走 structured+primitives 路径,
     * 让视觉模型不仅描述图片,还返回归一化坐标,纯文本模型可基于坐标说"点击 [320,240]"。
     *
     * null 或 grounding=false 表示模型只能描述图片(note-only 路径)。
     */
    val visionCapabilities: VisionCapabilities? = null,
    /**
     * v1.0.53: 模型数据来源与可信度标注,让 UI 向用户提示"未验证/异常字段"。
     *
     * - [ModelVerification.VERIFIED]: 命中本地规格文档(KnownModels),字段已校准,可放心使用
     * - [ModelVerification.UNVERIFIED]: 未命中本地文档,完全采用上游返回数据,字段可能不准
     * - [ModelVerification.SUSPICIOUS]: 命中本地文档但上游返回存在明显异常(如 contextWindow=0、
     *   纯文本模型被标为 vision),已用本地数据覆盖,但提示用户上游声明可疑
     *
     * 默认 UNVERIFIED,由 [ModelRegistry.enhanceModel] 在 listModels 流程中填充。
     */
    val verification: ModelVerification = ModelVerification.UNVERIFIED,
    /** 旧记录只保存整行编辑标志。当时未记录逐字段来源。 */
    val userEdited: Boolean = false,
    /** 空集合表示未改动能力。null 表示旧记录未保存逐字段来源。 */
    val editedFields: Set<ModelEditField>? = null,
    val userAdded: Boolean = false,
    @Transient val catalogProviderId: String? = null,
    @Transient val catalogModelId: String? = null,
    @Transient val catalogSource: Model? = null,
    @Transient val catalogEntry: ModelCatalogEntry? = null,
    @Transient val maxInputTokens: Int? = null,
    @Transient val catalogUnavailable: Boolean = false,
) {
    val hasCatalogEntry: Boolean get() = catalogSource != null

    val isLegacyUserEdited: Boolean get() = userEdited && editedFields == null

    fun wasEdited(field: ModelEditField): Boolean = editedFields?.contains(field) ?: userEdited

    fun catalogCapability(field: ModelEditField): CapabilitySupport {
        val entry = catalogEntry ?: return CapabilitySupport.UNKNOWN
        val declared = when (field) {
            ModelEditField.TOOLS -> entry.toolUse?.supportsTools
            ModelEditField.REASONING -> entry.reasoning
            ModelEditField.VISION -> entry.takesModality("image")
            ModelEditField.IMAGE_OUTPUT -> entry.declaresOutputModality("image")
            ModelEditField.VIDEO_OUTPUT -> entry.declaresOutputModality("video")
            ModelEditField.STREAMING, ModelEditField.CONTEXT, ModelEditField.MAX_OUTPUT -> null
        }
        return when (declared) {
            true -> CapabilitySupport.SUPPORTED
            false -> CapabilitySupport.UNSUPPORTED
            null -> CapabilitySupport.UNKNOWN
        }
    }

    fun effectiveCapability(field: ModelEditField): CapabilitySupport {
        if (wasEdited(field)) {
            val enabled = when (field) {
                ModelEditField.TOOLS -> supportsToolCalling()
                ModelEditField.REASONING -> supportsReasoning()
                ModelEditField.STREAMING -> supportsStreaming
                ModelEditField.VISION -> supportsVisionInput()
                ModelEditField.IMAGE_OUTPUT -> supportsImageOutput()
                ModelEditField.VIDEO_OUTPUT -> supportsVideoOutput()
                ModelEditField.CONTEXT, ModelEditField.MAX_OUTPUT -> return CapabilitySupport.UNKNOWN
            }
            return if (enabled) CapabilitySupport.SUPPORTED else CapabilitySupport.UNSUPPORTED
        }
        if (catalogEntry != null) {
            if (field == ModelEditField.STREAMING) {
                return if (supportsStreaming) CapabilitySupport.SUPPORTED else CapabilitySupport.UNSUPPORTED
            }
            return catalogCapability(field)
        }
        return when (field) {
            ModelEditField.TOOLS -> if (supportsToolCalling()) CapabilitySupport.SUPPORTED else CapabilitySupport.UNKNOWN
            ModelEditField.REASONING -> if (supportsReasoning()) CapabilitySupport.SUPPORTED else CapabilitySupport.UNKNOWN
            ModelEditField.STREAMING -> if (supportsStreaming) CapabilitySupport.SUPPORTED else CapabilitySupport.UNSUPPORTED
            ModelEditField.VISION -> if (supportsVisionInput()) CapabilitySupport.SUPPORTED else CapabilitySupport.UNKNOWN
            ModelEditField.IMAGE_OUTPUT -> if (supportsImageOutput()) CapabilitySupport.SUPPORTED else CapabilitySupport.UNKNOWN
            ModelEditField.VIDEO_OUTPUT -> if (supportsVideoOutput()) CapabilitySupport.SUPPORTED else CapabilitySupport.UNKNOWN
            ModelEditField.CONTEXT, ModelEditField.MAX_OUTPUT -> CapabilitySupport.UNKNOWN
        }
    }

    fun resolvedEditedFields(): Set<ModelEditField> {
        editedFields?.let { return it }
        if (!userEdited) return emptySet()
        val entry = catalogEntry
        return buildSet {
            fun addIfExplicitlyDifferent(field: ModelEditField, current: Boolean, catalogValue: Boolean?, defaultValue: Boolean) {
                val differs = if (entry != null) {
                    if (catalogValue != null) current != catalogValue else current != defaultValue
                } else {
                    current != defaultValue
                }
                if (differs) add(field)
            }
            addIfExplicitlyDifferent(ModelEditField.TOOLS, supportsToolCalling(), entry?.toolUse?.supportsTools, false)
            addIfExplicitlyDifferent(ModelEditField.REASONING, supportsReasoning(), entry?.reasoning, false)
            addIfExplicitlyDifferent(ModelEditField.STREAMING, supportsStreaming, null, true)
            addIfExplicitlyDifferent(ModelEditField.VISION, supportsVisionInput(), entry?.takesModality("image"), false)
            addIfExplicitlyDifferent(
                ModelEditField.IMAGE_OUTPUT,
                supportsImageOutput(),
                entry?.declaresOutputModality("image"),
                false,
            )
            addIfExplicitlyDifferent(
                ModelEditField.VIDEO_OUTPUT,
                supportsVideoOutput(),
                entry?.declaresOutputModality("video"),
                false,
            )
            val catalogContext = entry?.context?.toInt()
            if (contextWindow != null && contextWindow != catalogContext) add(ModelEditField.CONTEXT)
            val catalogOutput = entry?.maxOutput?.toInt()
            if (maxOutputTokens != null && maxOutputTokens != catalogOutput) add(ModelEditField.MAX_OUTPUT)
        }
    }

    fun editorCapabilityOverride(field: ModelEditField): ModelCapabilityOverride {
        if (field !in resolvedEditedFields()) return ModelCapabilityOverride.FOLLOW_CATALOG
        val enabled = when (field) {
            ModelEditField.TOOLS -> supportsToolCalling()
            ModelEditField.REASONING -> supportsReasoning()
            ModelEditField.STREAMING -> supportsStreaming
            ModelEditField.VISION -> supportsVisionInput()
            ModelEditField.IMAGE_OUTPUT -> supportsImageOutput()
            ModelEditField.VIDEO_OUTPUT -> supportsVideoOutput()
            ModelEditField.CONTEXT, ModelEditField.MAX_OUTPUT -> return ModelCapabilityOverride.FOLLOW_CATALOG
        }
        return if (enabled) ModelCapabilityOverride.ENABLED else ModelCapabilityOverride.DISABLED
    }

    fun withCapabilityEdits(
        tools: ModelCapabilityOverride = editorCapabilityOverride(ModelEditField.TOOLS),
        reasoning: ModelCapabilityOverride = editorCapabilityOverride(ModelEditField.REASONING),
        vision: ModelCapabilityOverride = editorCapabilityOverride(ModelEditField.VISION),
        imageOutput: ModelCapabilityOverride = editorCapabilityOverride(ModelEditField.IMAGE_OUTPUT),
        videoOutput: ModelCapabilityOverride = editorCapabilityOverride(ModelEditField.VIDEO_OUTPUT),
        supportsStreaming: Boolean = this.supportsStreaming,
        streamingEdited: Boolean = ModelEditField.STREAMING in resolvedEditedFields(),
        contextWindow: Int? = this.contextWindow,
        contextEdited: Boolean = ModelEditField.CONTEXT in resolvedEditedFields(),
        maxOutputTokens: Int? = this.maxOutputTokens,
        maxOutputEdited: Boolean = ModelEditField.MAX_OUTPUT in resolvedEditedFields(),
    ): Model {
        val entry = catalogEntry
        fun resolveFlag(override: ModelCapabilityOverride, catalogValue: Boolean?, defaultValue: Boolean): Boolean = when (override) {
            ModelCapabilityOverride.ENABLED -> true
            ModelCapabilityOverride.DISABLED -> false
            ModelCapabilityOverride.FOLLOW_CATALOG -> catalogValue ?: defaultValue
        }

        val resolvedTools = resolveFlag(tools, entry?.toolUse?.supportsTools, false)
        val resolvedReasoning = resolveFlag(reasoning, entry?.reasoning, false)
        val resolvedVision = resolveFlag(vision, entry?.takesModality("image"), false)
        val resolvedImageOutput = resolveFlag(imageOutput, entry?.declaresOutputModality("image"), false)
        val resolvedVideoOutput = resolveFlag(videoOutput, entry?.declaresOutputModality("video"), false)
        val resolvedContext = if (contextEdited) contextWindow else entry?.context?.toInt()
        val resolvedMaxOutput = if (maxOutputEdited) maxOutputTokens else entry?.maxOutput?.toInt()
        val resolvedStreaming = if (streamingEdited) supportsStreaming else true

        val newAbilities = buildSet {
            addAll(abilities - setOf(ModelAbility.TOOL, ModelAbility.REASONING))
            if (resolvedTools) add(ModelAbility.TOOL)
            if (resolvedReasoning) add(ModelAbility.REASONING)
        }
        val newInput = buildSet {
            addAll(inputModalities - "image")
            if (resolvedVision) add("image")
        }
        val newOutput = buildSet {
            addAll(outputModalities - setOf("image", "video"))
            if (resolvedImageOutput) add("image")
            if (resolvedVideoOutput) add("video")
        }
        val newEditedFields = buildSet {
            if (tools != ModelCapabilityOverride.FOLLOW_CATALOG) add(ModelEditField.TOOLS)
            if (reasoning != ModelCapabilityOverride.FOLLOW_CATALOG) add(ModelEditField.REASONING)
            if (vision != ModelCapabilityOverride.FOLLOW_CATALOG) add(ModelEditField.VISION)
            if (imageOutput != ModelCapabilityOverride.FOLLOW_CATALOG) add(ModelEditField.IMAGE_OUTPUT)
            if (videoOutput != ModelCapabilityOverride.FOLLOW_CATALOG) add(ModelEditField.VIDEO_OUTPUT)
            if (streamingEdited) add(ModelEditField.STREAMING)
            if (contextEdited) add(ModelEditField.CONTEXT)
            if (maxOutputEdited) add(ModelEditField.MAX_OUTPUT)
        }
        val restoredVisionCaps = when (vision) {
            ModelCapabilityOverride.DISABLED -> null
            ModelCapabilityOverride.ENABLED -> visionCapabilities ?: entry?.visionCapabilities
            ModelCapabilityOverride.FOLLOW_CATALOG -> entry?.visionCapabilities?.takeIf { resolvedVision }
                ?: visionCapabilities.takeIf { resolvedVision }
        }
        return copy(
            abilities = newAbilities,
            supportsStreaming = resolvedStreaming,
            supportsVision = resolvedVision,
            supportsVideo = resolvedVideoOutput,
            inputModalities = newInput,
            outputModalities = newOutput,
            visionCapabilities = restoredVisionCaps,
            contextWindow = resolvedContext,
            maxOutputTokens = resolvedMaxOutput,
            userEdited = newEditedFields.isNotEmpty(),
            editedFields = newEditedFields,
        )
    }

    fun forPersistence(): Model = catalogSource?.let { source ->
        source.copy(providerId = providerId, userAdded = userAdded)
            .clearReleasedOverrides(this)
            .withModelEdits(this)
    } ?: this

    /** Provider 与模型的稳定联合引用，避免同名模型跨 Provider 串路由。 */
    fun reference(): ModelReference = ModelReference.of(this)

    /**
     * 便捷判断:是否支持工具调用。
     * v1.80 (M-CORE6): 空集(未声明)改为保守 false,避免向不支持的模型发送 tools 字段导致 400。
     */
    fun supportsToolCalling(): Boolean = ModelAbility.TOOL in abilities

    fun allowsToolCalling(protocolDefault: Boolean): Boolean = when (effectiveCapability(ModelEditField.TOOLS)) {
        CapabilitySupport.SUPPORTED -> true
        CapabilitySupport.UNSUPPORTED -> false
        CapabilitySupport.UNKNOWN -> protocolDefault
    }

    fun allowsReasoning(protocolDefault: Boolean = false): Boolean = when (effectiveCapability(ModelEditField.REASONING)) {
        CapabilitySupport.SUPPORTED -> true
        CapabilitySupport.UNSUPPORTED -> false
        CapabilitySupport.UNKNOWN -> protocolDefault
    }

    /** 便捷判断:是否支持推理。v1.80: 同 M-CORE6,空集保守 false。 */
    fun supportsReasoning(): Boolean = ModelAbility.REASONING in abilities

    /** 便捷判断:是否支持视觉输入。 */
    fun supportsVisionInput(): Boolean = supportsVision || "image" in inputModalities

    /** 便捷判断:是否支持图片输出(绘图模型)。 */
    fun supportsImageOutput(): Boolean = "image" in outputModalities

    /** 便捷判断:是否支持视频输出。 */
    fun supportsVideoOutput(): Boolean = supportsVideo

    /** v1.0.4: 便捷判断:是否支持视觉 grounding(坐标定位)。 */
    fun supportsVisionGrounding(): Boolean = visionCapabilities?.grounding == true

    /**
     * v2.7: 该模型在能力目录(model-catalog)里声明的思考格式。
     *
     * 目录字段(`ModelCatalogEntry.compat.thinkingFormat`)原来只解析不消费,行为完全由
     * [ProviderCompatRules] 的 host 硬编码表决定。这里把目录结论挂到 [Model] 上,让持有模型
     * 的调用方与请求期派生出同一答案 —— 两边共用 [ProviderCompatRules.catalogThinkingFormat]
     * 一份词汇映射,不重复口径。
     *
     * null 表示「目录没说(或词汇映射不了)」,此时以硬编码表为准,再没有就回到默认值。
     * 完整优先级:[目录] > [硬编码表] > [默认值]。
     */
    val catalogThinkingFormat: ThinkingFormat?
        get() = ProviderCompatRules.catalogThinkingFormat(catalogModelId ?: id, catalogProviderId ?: providerId)
}

@Serializable
enum class ModelEditField { TOOLS, REASONING, STREAMING, VISION, IMAGE_OUTPUT, VIDEO_OUTPUT, CONTEXT, MAX_OUTPUT }

@Serializable
enum class ModelCapabilityOverride { FOLLOW_CATALOG, ENABLED, DISABLED }

private fun Model.clearReleasedOverrides(edited: Model): Model {
    val previousFields = editedFields ?: return this
    val released = previousFields.filterNot { edited.wasEdited(it) }.toSet()
    if (released.isEmpty()) return this
    var result = this
    if (ModelEditField.TOOLS in released) result = result.copy(abilities = result.abilities - ModelAbility.TOOL)
    if (ModelEditField.REASONING in released) result = result.copy(abilities = result.abilities - ModelAbility.REASONING)
    if (ModelEditField.STREAMING in released) result = result.copy(supportsStreaming = true)
    if (ModelEditField.VISION in released) {
        result = result.copy(supportsVision = false, inputModalities = result.inputModalities - "image")
    }
    if (ModelEditField.IMAGE_OUTPUT in released) {
        result = result.copy(outputModalities = result.outputModalities - "image")
    }
    if (ModelEditField.VIDEO_OUTPUT in released) {
        result = result.copy(supportsVideo = false, outputModalities = result.outputModalities - "video")
    }
    if (ModelEditField.CONTEXT in released) result = result.copy(contextWindow = null)
    if (ModelEditField.MAX_OUTPUT in released) result = result.copy(maxOutputTokens = null)
    return result
}

fun Model.withModelEdits(edited: Model): Model {
    fun manual(field: ModelEditField) = edited.wasEdited(field)
    fun <T> Set<T>.useEditedItem(item: T, replacement: Set<T>, field: ModelEditField): Set<T> =
        if (!manual(field)) this else (this - item) + replacement.intersect(setOf(item))

    return copy(
        userEdited = edited.userEdited,
        editedFields = edited.editedFields,
        visionCapabilities = visionCapabilities.takeUnless { manual(ModelEditField.VISION) && !edited.supportsVisionInput() },
        abilities = abilities
            .useEditedItem(ModelAbility.TOOL, edited.abilities, ModelEditField.TOOLS)
            .useEditedItem(ModelAbility.REASONING, edited.abilities, ModelEditField.REASONING),
        supportsStreaming = if (manual(ModelEditField.STREAMING)) edited.supportsStreaming else supportsStreaming,
        supportsVision = if (manual(ModelEditField.VISION)) edited.supportsVisionInput() else supportsVision,
        inputModalities = if (!manual(ModelEditField.VISION)) {
            inputModalities
        } else {
            if (edited.supportsVisionInput()) inputModalities + "image" else inputModalities - "image"
        },
        outputModalities = outputModalities
            .useEditedItem("image", edited.outputModalities, ModelEditField.IMAGE_OUTPUT)
            .useEditedItem("video", edited.outputModalities, ModelEditField.VIDEO_OUTPUT),
        supportsVideo = if (manual(ModelEditField.VIDEO_OUTPUT)) edited.supportsVideo else supportsVideo,
        contextWindow = if (manual(ModelEditField.CONTEXT)) edited.contextWindow else contextWindow,
        maxOutputTokens = if (manual(ModelEditField.MAX_OUTPUT)) edited.maxOutputTokens else maxOutputTokens,
    )
}

/**
 * v1.0.4: 视觉能力声明。
 *
 * @param grounding 是否支持在图片上定位物体(返回坐标框)
 * @param outputFormat 坐标输出格式,决定提示词要求和归一化逻辑:
 *  - "gemini": box_2d: [ymin, xmin, ymax, xmax](Gemini 原生 yxyx,归一化 0-1000)
 *  - "qwen": bbox_2d: [x1, y1, x2, y2] + point_2d: [x, y](Qwen-VL 原生)
 *  - "anchor": visual_anchors 带 role/center/box(Claude computer-use 风格)
 *  - "muse-box": box: [x1, y1, x2, y2](统一坐标格式,xyxy + norm-1000)
 *  - null: 未指定,按 "muse-box" 默认格式处理
 */
@Serializable
data class VisionCapabilities(
    val grounding: Boolean = false,
    val outputFormat: String? = null,
)

/**
 * 模型能力枚举。
 * - [TOOL]: 支持函数调用(function calling)
 * - [REASONING]: 支持推理链(thinking / o1 系列)
 */
@Serializable
enum class ModelAbility { TOOL, REASONING }

/**
 * 内置工具枚举(由 Provider 原生支持,非 function calling)。
 * 主要用于 Gemini 原生工具。
 * - [SEARCH]: Google Search(Gemini grounding)
 * - [URL_CONTEXT]: URL 内容提取(Gemini)
 * - [IMAGE_GENERATION]: 内置绘图(Gemini Imagen)
 */
@Serializable
enum class BuiltInTool { SEARCH, URL_CONTEXT, IMAGE_GENERATION }

/**
 * v1.0.53: 模型数据可信度标注。
 *
 * 用于让 UI 向用户提示模型字段是否经过本地校准:
 * - [VERIFIED]: 命中本地规格文档(KnownModels),关键字段已校准
 * - [UNVERIFIED]: 未命中本地文档,完全采用上游返回数据
 * - [SUSPICIOUS]: 命中本地文档但上游声明存在明显异常,已用本地数据覆盖
 *
 * 由 [io.zer0.ai.registry.ModelRegistry.enhanceModel] 在 listModels 流程中填充,
 * UI 可据此在模型选择页加角标(如"已校准"/"未验证"/"上游声明可疑")。
 */
@Serializable
enum class ModelVerification {
    VERIFIED,
    UNVERIFIED,
    SUSPICIOUS,
}
