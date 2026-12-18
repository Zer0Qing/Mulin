package io.zer0.ai.gemini

import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * K04.13: Gemini 工具 schema 适配 — 局部转换、保留原定义、有限深度本地 $ref、
 * 循环、嵌套 required、联合类型、非字符串 enum 与不支持键。
 */
class GeminiSchemaAdapterTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        Logger.enabled = false
    }

    @After
    fun tearDown() {
        server.shutdown()
        Logger.enabled = true
    }

    private fun adapt(json: String): JsonObject {
        val adapted = GeminiSchemaAdapter.adapt(AppJson.parseToJsonElement(json))
        check(adapted is JsonObject) { "adapted schema must stay an object" }
        return adapted
    }

    private fun JsonObject.obj(key: String): JsonObject {
        val value = this[key]
        check(value is JsonObject) { "missing object property: $key" }
        return value
    }

    // ── 基本清洗 ─────────────────────────────────────────────────────

    @Test
    fun `removes additionalProperties and definition containers but keeps property names and data`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "additionalProperties": {"type": "boolean"},
                "payload": {
                  "type": "object",
                  "additionalProperties": {"type": "string"},
                  "default": {"${'$'}ref": "#/${'$'}defs/keep", "additionalProperties": true},
                  "properties": {"a": {"type": "string"}}
                }
              },
              "required": ["payload"],
              "definitions": {"x": {"type": "string"}}
            }
            """.trimIndent(),
        )
        assertFalse(adapted.containsKey("additionalProperties"))
        assertFalse(adapted.containsKey("definitions"))
        val props = adapted.obj("properties")
        assertTrue(props.containsKey("additionalProperties"))
        val payload = props.obj("payload")
        assertFalse(payload.containsKey("additionalProperties"))
        assertEquals(
            """{"${'$'}ref":"#/${'$'}defs/keep","additionalProperties":true}""",
            payload["default"].toString(),
        )
        assertEquals(listOf("payload"), adapted["required"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `nested required is converged to existing properties with string fallback`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "outer": {
                  "type": "object",
                  "properties": {"known": {"type": "integer"}},
                  "required": ["known", "missing"]
                }
              },
              "required": ["outer", "ghost"]
            }
            """.trimIndent(),
        )
        val outer = adapted.obj("properties").obj("outer")
        val outerProps = outer.obj("properties")
        assertEquals(setOf("known", "missing"), outerProps.keys)
        assertEquals("string", outerProps.obj("missing")["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("known", "missing"), outer["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        val rootProps = adapted.obj("properties")
        assertTrue(rootProps.containsKey("ghost"))
        assertEquals("string", rootProps.obj("ghost")["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `array without items gets string items and existing items are converted`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "bare": {"type": "array"},
                "typed": {"type": "array", "items": {"type": "object", "properties": {"x": {"type": "string"}}, "additionalProperties": false}}
              }
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        assertEquals("string", props.obj("bare").obj("items")["type"]!!.jsonPrimitive.content)
        val typed = props.obj("typed").obj("items")
        assertFalse(typed.containsKey("additionalProperties"))
        assertEquals("string", typed.obj("properties").obj("x")["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `non string enum keeps its type and drops enum values instead of stringifying`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "flag": {"type": "boolean", "enum": [true, false]},
                "level": {"type": "integer", "enum": [1, 2, 3]},
                "mode": {"type": "string", "enum": ["fast", "slow"]}
              }
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        assertEquals("boolean", props.obj("flag")["type"]!!.jsonPrimitive.content)
        assertNull(props.obj("flag")["enum"])
        assertEquals("integer", props.obj("level")["type"]!!.jsonPrimitive.content)
        assertNull(props.obj("level")["enum"])
        assertEquals(
            listOf("fast", "slow"),
            props.obj("mode")["enum"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `union types collapse null branch to nullable and keep other branches`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "nullableType": {"type": ["string", "null"]},
                "anyOfNull": {"anyOf": [{"type": "string"}, {"type": "null"}]},
                "oneOfRef": {"oneOf": [{"${'$'}ref": "#/${'$'}defs/num"}, {"type": "null"}]}
              },
              "${'$'}defs": {"num": {"type": "number", "minimum": 1}}
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        val nullableType = props.obj("nullableType")
        assertEquals("string", nullableType["type"]!!.jsonPrimitive.content)
        assertEquals("true", nullableType["nullable"]!!.jsonPrimitive.content)
        val anyOfNull = props.obj("anyOfNull")
        assertEquals("true", anyOfNull["nullable"]!!.jsonPrimitive.content)
        assertEquals("string", anyOfNull["anyOf"]!!.jsonArray.single().jsonObject["type"]!!.jsonPrimitive.content)
        val oneOfRef = props.obj("oneOfRef")
        assertEquals("true", oneOfRef["nullable"]!!.jsonPrimitive.content)
        val branch = oneOfRef["anyOf"]!!.jsonArray.single().jsonObject
        assertEquals("number", branch["type"]!!.jsonPrimitive.content)
        assertEquals("1", branch["minimum"]!!.jsonPrimitive.content)
        assertFalse(adapted.containsKey("\$defs"))
    }

    @Test
    fun `annotation values containing dollar ref keys are left untouched`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "v": {
                  "type": "object",
                  "description": "see ${'$'}ref",
                  "default": {"${'$'}ref": "#/${'$'}defs/not-a-schema"},
                  "properties": {"k": {"type": "string"}}
                }
              }
            }
            """.trimIndent(),
        )
        val v = adapted.obj("properties").obj("v")
        assertEquals("see \$ref", v["description"]!!.jsonPrimitive.content)
        assertEquals(
            """{"${'$'}ref":"#/${'$'}defs/not-a-schema"}""",
            v["default"].toString(),
        )
    }

    // ── 本地 $ref ────────────────────────────────────────────────────

    @Test
    fun `local ref into defs is inlined with pointer escaping`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "a": {"${'$'}ref": "#/${'$'}defs/a~1b"},
                "b": {"${'$'}ref": "#/definitions/wrapped", "description": "override"}
              },
              "${'$'}defs": {
                "a/b": {
                  "type": "object",
                  "properties": {"name": {"type": "string", "minLength": 1}},
                  "required": ["name"],
                  "additionalProperties": false
                }
              },
              "definitions": {
                "wrapped": {"${'$'}ref": "#/${'$'}defs/a~1b"}
              }
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        val a = props.obj("a")
        assertEquals("object", a["type"]!!.jsonPrimitive.content)
        assertFalse(a.containsKey("additionalProperties"))
        assertFalse(a.containsKey("\$ref"))
        assertEquals("1", a.obj("properties").obj("name")["minLength"]!!.jsonPrimitive.content)
        val b = props.obj("b")
        assertEquals("object", b["type"]!!.jsonPrimitive.content)
        assertEquals("override", b["description"]!!.jsonPrimitive.content)
        assertEquals(listOf("name"), b["required"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `ref chain stops at depth limit and cyclic ref degrades to shallow node`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "node": {"${'$'}ref": "#/${'$'}defs/node"},
                "deep": {"${'$'}ref": "#/${'$'}defs/l1"}
              },
              "${'$'}defs": {
                "node": {
                  "type": "object",
                  "properties": {
                    "name": {"type": "string"},
                    "child": {"${'$'}ref": "#/${'$'}defs/node"}
                  }
                },
                "l1": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l2"}}},
                "l2": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l3"}}},
                "l3": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l4"}}},
                "l4": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l5"}}},
                "l5": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l6"}}},
                "l6": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l7"}}},
                "l7": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l8"}}},
                "l8": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l9"}}},
                "l9": {"type": "object", "properties": {"next": {"${'$'}ref": "#/${'$'}defs/l10"}}},
                "l10": {"type": "object", "properties": {"leaf": {"type": "string"}}}
              }
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        val node = props.obj("node")
        assertEquals("object", node["type"]!!.jsonPrimitive.content)
        val child = node.obj("properties").obj("child")
        assertEquals("object", child["type"]!!.jsonPrimitive.content)
        assertNull(child["properties"])
        assertFalse(child.containsKey("\$ref"))

        // 深度超限:截断为浅层节点,不无限展开,也不残留 $ref
        var depth = 0
        var cursor: JsonObject = props.obj("deep")
        while (true) {
            assertFalse(cursor.containsKey("\$ref"))
            assertEquals("object", cursor["type"]!!.jsonPrimitive.content)
            val next = cursor["properties"]?.jsonObject?.get("next")?.jsonObject ?: break
            cursor = next
            depth++
            assertTrue("expansion depth must stay bounded", depth <= 10)
        }
        assertEquals("max ref depth 8 expands 8 levels below the root node", 8, depth)
        assertNull(cursor["properties"])
    }

    @Test
    fun `pure alias chain resolves to the final definition and alias cycles degrade safely`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "alias": {"${'$'}ref": "#/${'$'}defs/a1", "description": "from caller"},
                "cycle": {"${'$'}ref": "#/${'$'}defs/c1"}
              },
              "${'$'}defs": {
                "a1": {"${'$'}ref": "#/${'$'}defs/a2"},
                "a2": {"${'$'}ref": "#/${'$'}defs/a3"},
                "a3": {"type": "string", "maxLength": 12},
                "c1": {"${'$'}ref": "#/${'$'}defs/c2"},
                "c2": {"${'$'}ref": "#/${'$'}defs/c1"}
              }
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        val alias = props.obj("alias")
        assertEquals("string", alias["type"]!!.jsonPrimitive.content)
        assertEquals("12", alias["maxLength"]!!.jsonPrimitive.content)
        assertEquals("from caller", alias["description"]!!.jsonPrimitive.content)
        val cycle = props.obj("cycle")
        assertEquals("object", cycle["type"]!!.jsonPrimitive.content)
        assertFalse(cycle.containsKey("\$ref"))
    }

    @Test
    fun `unresolved or external ref degrades without leaving dangling pointer`() {
        val adapted = adapt(
            """
            {
              "type": "object",
              "properties": {
                "missing": {"${'$'}ref": "#/${'$'}defs/none", "description": "d"},
                "remote": {"${'$'}ref": "https://example.invalid/s.json"},
                "anchored": {"${'$'}ref": "#anchor"}
              }
            }
            """.trimIndent(),
        )
        val props = adapted.obj("properties")
        for (key in listOf("missing", "remote", "anchored")) {
            val node = props.obj(key)
            assertFalse("$key still has \$ref", node.containsKey("\$ref"))
            assertEquals("object", node["type"]!!.jsonPrimitive.content)
        }
        assertEquals("d", props.obj("missing")["description"]!!.jsonPrimitive.content)
    }

    // ── Provider 请求侧 ──────────────────────────────────────────────

    @Test
    fun `provider sends adapted parameters and keeps original tool definition unchanged`() = runTest {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"candidates":[{"content":{"role":"model","parts":[{"text":"ok"}]},"finishReason":"STOP"}]}"""),
        )
        val originalSchema = """
            {
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "item": {"${'$'}ref": "#/${'$'}defs/item"},
                "mode": {"type": "string", "enum": ["a", "b"]}
              },
              "required": ["item", "absent"],
              "${'$'}defs": {
                "item": {"type": "object", "properties": {"id": {"type": "integer"}}, "required": ["id"]}
              }
            }
        """.trimIndent()
        val tool = ToolDefinition(name = "mcp_tool", description = "d", parametersJsonSchema = originalSchema)
        val provider = GeminiProvider(
            ProviderConfig(
                id = "gemini-schema-test",
                displayName = "Gemini Schema Test",
                type = ProviderType.GEMINI,
                baseUrl = server.url("/v1beta").toString(),
                apiKey = "AIzaTestKey",
                specific = ProviderSpecificConfig.Gemini(),
            ),
        )
        provider.completeText(
            ChatRequest(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "go")),
                model = Model(id = "gemini-2.5-pro", providerId = "test"),
                tools = listOf(tool),
            ),
        )
        val body = AppJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val decl = body["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        val params = decl["parameters"]!!.jsonObject
        assertFalse(params.containsKey("additionalProperties"))
        assertFalse(params.containsKey("\$defs"))
        val props = params.obj("properties")
        val item = props.obj("item")
        assertEquals("integer", item.obj("properties").obj("id")["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("id"), item["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("string", props.obj("absent")["type"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("a", "b"),
            props.obj("mode")["enum"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        // 原定义保持不变,可重复用于其他 Provider
        assertEquals(originalSchema, tool.parametersJsonSchema)
        assertTrue(tool.parametersJsonSchema.contains("additionalProperties"))
        assertTrue(tool.parametersJsonSchema.contains("\$defs"))
    }

    @Test
    fun `invalid schema json still yields declaration without parameters`() = runTest {
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"candidates":[{"content":{"role":"model","parts":[{"text":"ok"}]},"finishReason":"STOP"}]}"""),
        )
        val provider = GeminiProvider(
            ProviderConfig(
                id = "gemini-bad-schema",
                displayName = "Gemini Bad Schema",
                type = ProviderType.GEMINI,
                baseUrl = server.url("/v1beta").toString(),
                apiKey = "AIzaTestKey",
                specific = ProviderSpecificConfig.Gemini(),
            ),
        )
        provider.completeText(
            ChatRequest(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "go")),
                model = Model(id = "gemini-2.5-pro", providerId = "test"),
                tools = listOf(ToolDefinition(name = "broken", description = "d", parametersJsonSchema = "{")),
            ),
        )
        val body = AppJson.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val decl = body["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertEquals("broken", decl["name"]!!.jsonPrimitive.content)
        assertFalse(decl.containsKey("parameters"))
    }

    @Test
    fun `non object schema is returned as is`() {
        val arraySchema = JsonArray(listOf(JsonPrimitive("x")))
        assertEquals(arraySchema, GeminiSchemaAdapter.adapt(arraySchema))
        val primitive: JsonElement = JsonPrimitive("plain")
        assertEquals(primitive, GeminiSchemaAdapter.adapt(primitive))
    }
}
