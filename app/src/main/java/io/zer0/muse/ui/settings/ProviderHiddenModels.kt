package io.zer0.muse.ui.settings

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 模型页可见列表：排除已隐藏的模型并保持原有顺序。 */
internal fun visibleProviderModels(models: List<Model>, hiddenIds: Set<String>): List<Model> =
    models.filterNot { it.id in hiddenIds }

/** 已隐藏模型条目：优先复用列表中保留的原对象，缺少定义的只展示模型标识。 */
internal fun hiddenProviderModels(models: List<Model>, hiddenIds: Set<String>, providerId: String): List<Model> {
    if (hiddenIds.isEmpty()) return emptyList()
    val retained = models.filter { it.id in hiddenIds }
    val retainedIds = retained.mapTo(hashSetOf()) { it.id }
    val placeholders = hiddenIds.filterNot { it in retainedIds }.map { id ->
        Model(id = id, name = id, providerId = providerId)
    }
    return retained + placeholders
}

/** 恢复已隐藏模型；列表中仍保留的对象原位恢复，缺少定义的按模型目录补建后追加。 */
internal fun restoreHiddenProviderModel(modelId: String, models: MutableList<Model>, provider: ProviderConfig) {
    if (models.any { it.id == modelId }) return
    val raw = Model(id = modelId, name = modelId, providerId = provider.id, userAdded = true)
    // 目录补全只影响展示与能力默认值；查询不到或目录标为不可用时保留基础模型，恢复入口仍可用。
    val restored = runCatching { ModelRegistry.enhanceForProvider(raw, provider) }
        .getOrNull()
        ?.takeUnless { it.catalogUnavailable }
        ?: raw
    models.add(restored)
}

/** 从本地已存供应商 JSON 读取指定供应商的模型定义（只读 models，不触碰凭据字段）。 */
internal fun storedProviderModels(rawProviders: String?, providerId: String): List<Model> {
    if (rawProviders.isNullOrBlank()) return emptyList()
    return runCatching {
        val entries = AppJson.parseToJsonElement(rawProviders) as? JsonArray ?: return@runCatching emptyList<Model>()
        val entry = entries.filterIsInstance<JsonObject>().firstOrNull { item ->
            (item["id"] as? JsonPrimitive)?.contentOrNull == providerId
        } ?: return@runCatching emptyList<Model>()
        val models = entry["models"] as? JsonArray ?: return@runCatching emptyList<Model>()
        models.mapNotNull { element ->
            runCatching { AppJson.decodeFromJsonElement(Model.serializer(), element) }.getOrNull()
        }
    }.getOrDefault(emptyList())
}

/**
 * 用已存定义补回隐藏模型的原始能力与顺序。
 *
 * 只替换 [restoredIds] 中对应条目（通常是本次恢复时临时补建的占位模型），
 * 其余模型对象保持不变；已存列表中未出现的模型按原相对顺序追加在后面。
 */
internal fun restoreHiddenModelDefinitions(
    models: MutableList<Model>,
    storedModels: List<Model>,
    restoredIds: Set<String>,
    providerId: String,
) {
    if (restoredIds.isEmpty() || storedModels.isEmpty()) return
    val replacements = storedModels
        .filter { it.id in restoredIds }
        .associateBy({ it.id }, { it.copy(providerId = providerId) })
    if (replacements.isEmpty()) return
    for (index in models.indices) {
        val replacement = replacements[models[index].id] ?: continue
        models[index] = replacement
    }
    val byId = models.associateBy { it.id }
    val ordered = ArrayList<Model>(models.size)
    val emitted = hashSetOf<String>()
    for (stored in storedModels) {
        val item = byId[stored.id] ?: continue
        if (emitted.add(item.id)) ordered.add(item)
    }
    models.filterNot { it.id in emitted }.forEach { ordered.add(it) }
    models.clear()
    models.addAll(ordered)
}
