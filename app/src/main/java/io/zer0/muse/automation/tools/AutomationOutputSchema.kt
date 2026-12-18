package io.zer0.muse.automation.tools

import io.zer0.muse.data.agentbot.BotTaskReceiptContract
import io.zer0.muse.data.agentbot.StructuredFieldRule
import io.zer0.muse.data.agentbot.StructuredFieldType
import io.zer0.muse.data.agentbot.StructuredOutputSchema
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val MAX_DEPTH = 16
private const val MAX_OUTPUT_CHARS = 65_536
private val jsonNumber = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

@Serializable
enum class AutomationOutputFailure(val message: String) {
    EMPTY("输出为空"),
    LIMIT("输出超过大小或嵌套限制，或包含非法控制字符"),
    INVALID_JSON("输出不是合法 JSON"),
    ROOT_TYPE("输出根节点必须是对象"),
    MISSING_FIELD("缺少必填字段"),
    NULL_VALUE("已声明的值为 null"),
    EXTRA_FIELD("包含未声明字段"),
    TYPE_OR_ENUM("字段类型或枚举值不符"),
}

internal sealed interface AutomationOutputCheck {
    data class Valid(val value: JsonObject) : AutomationOutputCheck
    data class Invalid(val reason: AutomationOutputFailure) : AutomationOutputCheck
}

internal class AutomationOutputSchema private constructor(private val root: Rule) {
    fun check(raw: String): AutomationOutputCheck {
        if (raw.isBlank()) return AutomationOutputCheck.Invalid(AutomationOutputFailure.EMPTY)
        if (raw.length > MAX_OUTPUT_CHARS || !hasSafeJsonDepth(raw)) {
            return AutomationOutputCheck.Invalid(AutomationOutputFailure.LIMIT)
        }
        val parsed = try {
            Json.parseToJsonElement(raw)
        } catch (error: IllegalArgumentException) {
            // Parser messages may contain the original output.
            return AutomationOutputCheck.Invalid(AutomationOutputFailure.INVALID_JSON)
        }
        if (!isJsonValue(parsed)) return AutomationOutputCheck.Invalid(AutomationOutputFailure.INVALID_JSON)
        val obj = parsed as? JsonObject ?: return AutomationOutputCheck.Invalid(AutomationOutputFailure.ROOT_TYPE)
        return root.check(obj)?.let(AutomationOutputCheck::Invalid) ?: AutomationOutputCheck.Valid(obj)
    }

    private data class Rule(
        val type: StructuredFieldType,
        val properties: Map<String, Rule>,
        val required: Set<String>,
        val allowExtra: Boolean,
        val items: Rule?,
        val allowedStrings: Set<String>,
    ) {
        private fun field(name: String, required: Boolean) = StructuredFieldRule(
            name, type, required, allowBlankString = true, allowedStringValues = allowedStrings,
        )

        fun check(value: JsonElement): AutomationOutputFailure? {
            if (value == JsonNull) return AutomationOutputFailure.NULL_VALUE
            if (type == StructuredFieldType.OBJECT && value is JsonObject) {
                if (!required.all(value::containsKey)) return AutomationOutputFailure.MISSING_FIELD
                if (properties.keys.any { value[it] == JsonNull }) return AutomationOutputFailure.NULL_VALUE
                if (!allowExtra && !value.keys.all(properties::containsKey)) return AutomationOutputFailure.EXTRA_FIELD
                val declared = JsonObject(value.filterKeys(properties::containsKey).mapValues { shallow(it.value) })
                val rules = properties.map { (name, rule) -> rule.field(name, name in required) }
                if (!validateFields(declared, rules)) return AutomationOutputFailure.TYPE_OR_ENUM
                return properties.firstNotNullOfOrNull { (name, rule) ->
                    value[name]?.let(rule::checkChildren)
                }
            }
            if (!validateFields(JsonObject(mapOf("value" to shallow(value))), listOf(field("value", true)))) {
                return AutomationOutputFailure.TYPE_OR_ENUM
            }
            return checkChildren(value)
        }

        private fun checkChildren(value: JsonElement): AutomationOutputFailure? = when (value) {
            is JsonObject -> check(value)
            is JsonArray -> items?.let { rule -> value.firstNotNullOfOrNull(rule::check) }
            is JsonPrimitive -> null
        }

        private fun shallow(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(emptyMap())
            is JsonArray -> JsonArray(emptyList())
            is JsonPrimitive -> value
        }
    }

    companion object {
        fun compile(schema: JsonObject): Result<AutomationOutputSchema> = runCatching {
            val rule = compileRule(schema, 0)
            require(rule.type == StructuredFieldType.OBJECT)
            AutomationOutputSchema(rule)
        }

        private fun compileRule(schema: JsonObject, depth: Int): Rule {
            require(depth < MAX_DEPTH)
            val typeName = string(schema["type"])
            val type = StructuredFieldType.entries.firstOrNull { it.name.lowercase() == typeName }
                ?: error("字段类型不受支持")
            val keywords = when (type) {
                StructuredFieldType.OBJECT -> setOf("type", "properties", "required", "additionalProperties")
                StructuredFieldType.ARRAY -> setOf("type", "items")
                StructuredFieldType.STRING -> setOf("type", "enum")
                StructuredFieldType.NUMBER, StructuredFieldType.BOOLEAN -> setOf("type")
            }
            require(schema.keys.all(keywords::contains))
            val properties = schema["properties"]?.let { value ->
                require(value is JsonObject)
                value.mapValues { (name, descriptor) ->
                    require(name.isNotBlank() && descriptor is JsonObject)
                    compileRule(descriptor, depth + 1)
                }
            }.orEmpty()
            val required = schema["required"]?.let { strings(it, allowEmpty = true) }.orEmpty()
            require(required.all(properties::containsKey))
            val allowExtra = schema["additionalProperties"]?.let { value ->
                when (value) {
                    JsonPrimitive(true) -> true
                    JsonPrimitive(false) -> false
                    else -> error("additionalProperties 必须是布尔值")
                }
            } ?: true
            val items = schema["items"]?.let { value ->
                require(value is JsonObject)
                compileRule(value, depth + 1)
            }
            val allowedStrings = schema["enum"]?.let { strings(it, allowEmpty = false) }.orEmpty()
            return Rule(type, properties, required, allowExtra, items, allowedStrings)
        }

        private fun string(value: JsonElement?): String {
            require(value is JsonPrimitive && value.isString)
            return value.content
        }

        private fun strings(value: JsonElement, allowEmpty: Boolean): Set<String> {
            require(value is JsonArray)
            val strings = value.map(::string).toSet()
            require((allowEmpty || strings.isNotEmpty()) && strings.size == value.size)
            return strings
        }

        private fun validateFields(value: JsonObject, rules: List<StructuredFieldRule>): Boolean {
            // Extra keys are checked before calling the shared validator so diagnostics never quote output data.
            val checked = BotTaskReceiptContract.validateStructuredOutput(
                value.toString(),
                StructuredOutputSchema("automation_workflow", rules),
            )
            return BotTaskReceiptContract.canProceedToDownstreamWrite(checked)
        }

        private fun isJsonValue(value: JsonElement): Boolean = when (value) {
            is JsonObject -> value.values.all(::isJsonValue)
            is JsonArray -> value.all(::isJsonValue)
            is JsonPrimitive -> value.isString || value == JsonNull ||
                value.content == "true" || value.content == "false" || jsonNumber.matches(value.content)
        }

        private fun hasSafeJsonDepth(raw: String): Boolean {
            var depth = 0
            var quoted = false
            var escaped = false
            for (char in raw) {
                when {
                    quoted && char < ' ' -> return false
                    escaped -> escaped = false
                    quoted && char == '\\' -> escaped = true
                    char == '"' -> quoted = !quoted
                    !quoted && (char == '{' || char == '[') -> if (++depth > MAX_DEPTH) return false
                    !quoted && (char == '}' || char == ']') -> if (--depth < 0) return false
                }
            }
            return true
        }
    }
}
