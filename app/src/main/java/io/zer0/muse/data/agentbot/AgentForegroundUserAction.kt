package io.zer0.muse.data.agentbot

import io.zer0.ai.core.ToolDefinition
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

internal object AgentForegroundUserAction {
    const val NAME = "request_user_action"
    const val DEMO_COMMAND = "/表单示例"
    private const val TIMEOUT_MS = 5 * 60_000L

    val tool = ToolDefinition(
        name = NAME,
        description = "Ask the user to take an action in this conversation. Use form for ordinary details, " +
            "website for manual action on a verified site, or demo for a local registration form example. " +
            "Never request passwords, verification codes, payment details, or a URL through this tool.",
        parametersJsonSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put(
                        "kind",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", JsonArray(listOf("form", "website", "demo").map { JsonPrimitive(it) }))
                        },
                    )
                    put(
                        "fields",
                        buildJsonObject {
                            put("type", "array")
                            put("description", "Only for form. Ask only for details needed for the current request.")
                            put("maxItems", BotActionField.entries.size)
                            put(
                                "items",
                                buildJsonObject {
                                    put("type", "object")
                                    put("additionalProperties", false)
                                    put(
                                        "properties",
                                        buildJsonObject {
                                            put(
                                                "field",
                                                buildJsonObject {
                                                    put("type", "string")
                                                    put(
                                                        "enum",
                                                        JsonArray(BotActionField.entries.map { JsonPrimitive(it.name.lowercase()) }),
                                                    )
                                                },
                                            )
                                            put("required", buildJsonObject { put("type", "boolean") })
                                        },
                                    )
                                    put(
                                        "required",
                                        buildJsonArray {
                                            add(JsonPrimitive("field"))
                                            add(JsonPrimitive("required"))
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("kind")) })
        }.toString(),
    )

    fun isWebsiteRequest(arguments: String): Boolean {
        if (arguments.length > 1024) return false
        val parsed = try {
            Json.parseToJsonElement(arguments) as? JsonObject ?: return false
        } catch (_: IllegalArgumentException) {
            return false
        }
        return parsed["kind"] == JsonPrimitive("website") && arguments.count { it == ':' } == parsed.size &&
            parsed.keys.all { it == "kind" || it == "fields" } &&
            ("fields" !in parsed || (parsed["fields"] as? JsonArray)?.isEmpty() == true)
    }

    fun callArguments(request: BotActionRequest): String = buildJsonObject {
        put("kind", request.kind.name.lowercase())
        if (request.kind == BotActionKind.FORM) {
            put(
                "fields",
                buildJsonArray {
                    request.fields.forEach { spec ->
                        add(
                            buildJsonObject {
                                put("field", spec.field.name.lowercase())
                                put("required", spec.required)
                            },
                        )
                    }
                },
            )
        }
    }.toString()

    suspend fun await(gate: BotActionGate, request: BotActionRequest): BotActionAnswer =
        withTimeoutOrNull(TIMEOUT_MS) { gate.await(request) } ?: BotActionAnswer(completed = false)

    fun statusText(kind: BotActionKind?, completed: Boolean, language: String = Locale.getDefault().language): String =
        if (language == "zh") {
            when {
                kind == null -> "无法打开所需操作。请说明需要补充的资料，或提供原网站地址。"
                !completed -> "操作已结束。"
                kind == BotActionKind.WEBSITE -> "你已确认完成。网站状态未经核实。"
                kind == BotActionKind.DEMO -> "示例已完成。"
                else -> "已收到你确认提交的资料。"
            }
        } else {
            when {
                kind == null -> "Couldn’t open the requested action. Tell me what information is needed or share the original site address."
                !completed -> "The action has ended."
                kind == BotActionKind.WEBSITE -> "You confirmed completion. The site’s status is unverified."
                kind == BotActionKind.DEMO -> "Demo complete."
                else -> "I received the details you confirmed."
            }
        }
}
