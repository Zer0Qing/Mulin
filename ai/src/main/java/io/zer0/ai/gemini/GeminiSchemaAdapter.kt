package io.zer0.ai.gemini

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * 把工具参数的 JSON Schema 局部转换为 Gemini 原生 `parameters` 可接受的子集。
 *
 * 只返回新对象,不修改 [io.zer0.ai.core.ToolDefinition] 或传入的 JSON 树;转换范围:
 *  - 展开有限深度的本地 `$ref`(仅 `#/...` 指针),遇到循环引用或超出预算时退化为浅层类型节点;
 *  - 联合类型:`anyOf`/`oneOf` 逐分支转换,`type` 数组与 null 分支收敛为 `nullable`;
 *  - 嵌套对象补齐 `properties`,把 `required` 收敛到真实存在的属性(缺失时补 string 兜底);
 *  - 数组缺少 `items` 时补 `{"type":"string"}`;
 *  - 移除非字符串 `enum`(不把布尔/数字改写成字符串,保留类型);
 *  - 丢弃 Gemini 不支持的键(`additionalProperties`、`$defs`、`definitions`、`oneOf` 等),
 *    属性名与 `default`/`example`/`enum` 等数据原样保留。
 */
internal object GeminiSchemaAdapter {

    /** 本地 `$ref` 最多连续展开的层数。 */
    private const val MAX_REF_DEPTH = 8

    /** 单个工具 schema 最多展开的引用次数,防止指数膨胀。 */
    private const val MAX_REF_EXPANSIONS = 256

    /** 纯别名链最多跟随的跳数。 */
    private const val MAX_ALIAS_CHAIN = 32

    private const val REF_KEY = "\$ref"

    /** 原样保留的注解/约束键;这些键的值是数据,不递归清洗。 */
    private val annotationKeys = listOf(
        "title", "description", "format", "pattern", "minimum", "maximum",
        "minLength", "maxLength", "minItems", "maxItems", "minProperties", "maxProperties",
        "default", "example", "propertyOrdering",
    )

    fun adapt(schema: JsonElement, vertexAi: Boolean = false): JsonElement {
        if (schema !is JsonObject) return schema
        return Converter(schema, vertexAi).convert(schema, refDepth = 0, refStack = emptySet())
    }

    private class Converter(
        private val root: JsonObject,
        private val vertexAi: Boolean,
    ) {
        private var expansions = 0

        fun convert(node: JsonObject, refDepth: Int, refStack: Set<String>): JsonObject {
            val ref = (node[REF_KEY] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (ref == null) return convertOwn(node, refDepth, refStack)
            // 纯别名链($ref 串成一条线)不占深度预算,只按环与长度上限截断
            val resolved = followAliasChain(ref)
                ?: return shallowFallback(null, node)
            val (finalRef, target) = resolved
            if (finalRef in refStack || refDepth >= MAX_REF_DEPTH || expansions >= MAX_REF_EXPANSIONS) {
                return shallowFallback(target, node)
            }
            expansions++
            val expanded = convert(target, refDepth + 1, refStack + finalRef)
            return overlayAnnotations(expanded, node)
        }

        /** 沿仅含 `$ref` 的别名节点走到具体定义;遇环、超长或无法解析时返回 null。 */
        private fun followAliasChain(ref: String): Pair<String, JsonObject>? {
            var currentRef = ref
            var target = resolvePointer(currentRef) ?: return null
            val seen = mutableSetOf(currentRef)
            while (target.keys == setOf(REF_KEY)) {
                val nextRef = (target[REF_KEY] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                if (!seen.add(nextRef) || seen.size > MAX_ALIAS_CHAIN) return null
                target = resolvePointer(nextRef) ?: return null
                currentRef = nextRef
            }
            return currentRef to target
        }

        private fun convertOwn(node: JsonObject, refDepth: Int, refStack: Set<String>): JsonObject {
            var nullable = (node["nullable"] as? JsonPrimitive)?.booleanOrNull == true
            val typeNames = mutableListOf<String>()
            when (val rawType = node["type"]) {
                is JsonPrimitive -> {
                    if (rawType.isString && rawType.content == "null") nullable = true
                    else if (rawType.isString) typeNames += rawType.content
                }
                is JsonArray -> rawType.forEach { entry ->
                    val name = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
                    if (name == "null") nullable = true else if (name !in typeNames) typeNames += name
                }
                else -> Unit
            }

            // enum:仅字符串枚举可表达;其他类型保留类型并去掉 enum,避免把值改写成字符串。
            var enumValues: JsonArray? = null
            val rawEnum = node["enum"] as? JsonArray
            if (rawEnum != null && rawEnum.isNotEmpty()) {
                if (rawEnum.all { it is JsonPrimitive && it.isString }) {
                    enumValues = JsonArray(rawEnum.map { JsonPrimitive((it as JsonPrimitive).content) })
                    if (typeNames.isEmpty()) typeNames += "string"
                } else if (typeNames.isEmpty()) {
                    inferType(rawEnum.firstOrNull())?.let { typeNames += it }
                }
            }

            // allOf:合并对象分支的属性与 required。
            val mergedProps = LinkedHashMap<String, JsonElement>()
            val mergedRequired = mutableListOf<String>()
            (node["allOf"] as? JsonArray)?.forEach { branch ->
                val converted = (branch as? JsonObject)?.let { convert(it, refDepth, refStack) } ?: return@forEach
                (converted["properties"] as? JsonObject)?.forEach { (name, value) ->
                    if (name !in mergedProps) mergedProps[name] = value
                }
                (converted["required"] as? JsonArray)?.forEach { entry ->
                    val name = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
                    if (name !in mergedRequired) mergedRequired += name
                }
                if (typeNames.isEmpty()) {
                    (converted["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { typeNames += it }
                }
            }

            // 联合类型:anyOf/oneOf 逐分支转换,null 分支收敛为 nullable。
            val rawUnion = (node["anyOf"] as? JsonArray) ?: (node["oneOf"] as? JsonArray)
            var anyOf: JsonArray? = null
            if (rawUnion != null && rawUnion.isNotEmpty()) {
                val branches = mutableListOf<JsonElement>()
                for (branch in rawUnion) {
                    if (branch is JsonObject && isNullBranch(branch)) {
                        nullable = true
                        continue
                    }
                    branches += if (branch is JsonObject) convert(branch, refDepth, refStack) else branch
                }
                if (branches.isNotEmpty()) anyOf = JsonArray(branches)
            }

            val props = LinkedHashMap<String, JsonElement>()
            (node["properties"] as? JsonObject)?.forEach { (name, value) ->
                props[name] = if (value is JsonObject) convert(value, refDepth, refStack) else value
            }
            mergedProps.forEach { (name, value) -> if (name !in props) props[name] = value }

            var declaredType = typeNames.firstOrNull()
            if (declaredType == null && (props.isNotEmpty() || node["properties"] is JsonObject)) {
                declaredType = "object"
            }

            val requiredNames = mutableListOf<String>()
            (node["required"] as? JsonArray)?.forEach { entry ->
                val name = (entry as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
                if (name !in requiredNames) requiredNames += name
            }
            mergedRequired.forEach { name -> if (name !in requiredNames) requiredNames += name }
            // Gemini 要求 required 中每一项都出现在 properties 中。
            requiredNames.forEach { name ->
                if (name !in props) props[name] = JsonObject(mapOf("type" to JsonPrimitive("string")))
            }

            var items: JsonElement? = when (val rawItems = node["items"]) {
                is JsonObject -> convert(rawItems, refDepth, refStack)
                is JsonArray -> rawItems.firstNotNullOfOrNull { item ->
                    (item as? JsonObject)?.let { convert(it, refDepth, refStack) }
                }
                // JsonNull 与字面量 items 都不是可展开的 schema
                is JsonPrimitive -> null
                null -> null
            }
            if (items != null && declaredType == null) declaredType = "array"
            if (declaredType == "array" && items == null) {
                items = JsonObject(mapOf("type" to JsonPrimitive("string")))
            }

            val out = LinkedHashMap<String, JsonElement>()
            declaredType?.let { out["type"] = JsonPrimitive(it) }
            if (nullable) out["nullable"] = JsonPrimitive(true)
            enumValues?.let { out["enum"] = it }
            if (props.isNotEmpty() || declaredType == "object") out["properties"] = JsonObject(props)
            if (requiredNames.isNotEmpty()) out["required"] = JsonArray(requiredNames.map { JsonPrimitive(it) })
            items?.let { out["items"] = it }
            anyOf?.let { out["anyOf"] = it }
            for (key in annotationKeys) {
                if (key == "pattern" && vertexAi) continue
                val value = node[key] ?: continue
                if (value is JsonNull) continue
                out[key] = value
            }
            return JsonObject(out)
        }

        /** 循环/超限/不可解析时的退化节点:只保留目标类型与注解,不再展开子结构。 */
        private fun shallowFallback(target: JsonObject?, node: JsonObject): JsonObject {
            val out = LinkedHashMap<String, JsonElement>()
            var nullable = (target?.get("nullable") as? JsonPrimitive)?.booleanOrNull == true
            val type = when (val rawType = target?.get("type")) {
                is JsonPrimitive -> rawType.takeIf { it.isString }?.content?.takeIf { it != "null" }
                is JsonArray -> rawType.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    .also { if ("null" in it) nullable = true }
                    .firstOrNull { it != "null" }
                is JsonObject -> null
                null -> null
            } ?: "object"
            out["type"] = JsonPrimitive(type)
            if (nullable) out["nullable"] = JsonPrimitive(true)
            for (key in listOf("title", "description", "default", "example")) {
                val value = node[key] ?: target?.get(key) ?: continue
                if (value is JsonNull) continue
                out[key] = value
            }
            return JsonObject(out)
        }

        /** `$ref` 同级注解覆盖到展开结果上(仅注解,不覆盖目标约束)。 */
        private fun overlayAnnotations(expanded: JsonObject, node: JsonObject): JsonObject {
            val out = LinkedHashMap<String, JsonElement>(expanded)
            for (key in listOf("title", "description", "default", "example")) {
                val value = node[key] ?: continue
                if (value is JsonNull) continue
                out[key] = value
            }
            (node["nullable"] as? JsonPrimitive)?.booleanOrNull?.let { if (it) out["nullable"] = JsonPrimitive(true) }
            return JsonObject(out)
        }

        private fun isNullBranch(branch: JsonObject): Boolean {
            val type = branch["type"] as? JsonPrimitive ?: return false
            if (!type.isString || type.content != "null") return false
            return branch.keys.all { it == "type" || it in annotationKeys || it == "nullable" }
        }

        private fun inferType(value: JsonElement?): String? {
            if (value == null || value is JsonNull) return null
            if (value is JsonObject) return "object"
            if (value is JsonArray) return "array"
            if (value !is JsonPrimitive) return null
            if (value.isString) return "string"
            if (value.booleanOrNull != null) return "boolean"
            val content = value.content
            return if (content.contains('.') || content.contains('e', ignoreCase = true)) "number" else "integer"
        }

        /** 解析本地 JSON Pointer(`#/...`),不支持外部引用与锚点。 */
        private fun resolvePointer(ref: String): JsonObject? {
            if (!ref.startsWith("#/")) return null
            var current: JsonElement = root
            for (rawSegment in ref.substring(2).split('/')) {
                val segment = rawSegment.replace("~1", "/").replace("~0", "~")
                current = when (current) {
                    is JsonObject -> current[segment] ?: return null
                    is JsonArray -> segment.toIntOrNull()?.let { current.getOrNull(it) } ?: return null
                    else -> return null
                }
            }
            return current as? JsonObject
        }
    }
}
