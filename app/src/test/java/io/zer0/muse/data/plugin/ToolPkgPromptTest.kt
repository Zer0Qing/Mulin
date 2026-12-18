package io.zer0.muse.data.plugin

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class ToolPkgPromptTest {
    @get:Rule val temp = TemporaryFolder()

    private val schema = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
    private val read = ToolDefinition("test_read", "read original", schema)
    private val write = ToolDefinition("test_write", "write original", schema)
    private val system = UIMessage(role = MessageRole.SYSTEM, content = "baseline")
    private val user = UIMessage(role = MessageRole.USER, content = "question")

    @Test fun `hook mutations reach the final model request without new calls or changed parameters`() = runTest {
        val prepared = ToolPkgPrompt(listOf(system, user), listOf(read, write)).apply(
            json(
                """
            {"preparedHistory":[{"sourceIndex":0,"role":"system","content":"baseline\n\nworldbook"},
                                {"sourceIndex":1,"role":"user","content":"question + entry"}],
             "toolPrompt":"extra tool instructions",
             "toolPromptItems":[{"name":"test_read","description":"read revised","parametersJsonSchema":"forged"}],
             "availableTools":[{"name":"test_read"},{"name":"not_authorized","description":"forged"}]}
        """,
            ),
            prompt = true,
            system = true,
        )
        val modelTools = prepared.modelTools()
        assertEquals(listOf(read.copy(description = "read revised")), modelTools)
        assertEquals(user.id, prepared.history[1].id)
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"choices":[{"message":{"role":"assistant","content":"fixture"},"finish_reason":"stop"}]}"""),
            )
            val model = Model(id = "fixture-model", providerId = "fixture", abilities = setOf(ModelAbility.TOOL))
            val config = ProviderConfig(
                id = "fixture",
                displayName = "Fixture",
                type = ProviderType.OPENAI,
                baseUrl = server.url("/v1").toString(),
                apiKey = "fixture",
                models = listOf(model),
                specific = ProviderSpecificConfig.OpenAI(),
            )
            val service = ChatService(object : ProviderConfigStore {
                override suspend fun get(): ProviderConfig = config
            })
            service.completeText(messages = prepared.modelHistory(), model = model, tools = modelTools)
            val request = json(requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8())
            val turns = request.getValue("messages").jsonArray.map { it.jsonObject }
            assertEquals(listOf("baseline\n\nworldbook\n\nextra tool instructions", "question + entry"), turns.map { it.string("content") })
            val function = request.getValue("tools").jsonArray.single().jsonObject.getValue("function").jsonObject
            assertEquals("test_read", function.string("name"))
            assertEquals("read revised", function.string("description"))
            assertEquals(json(schema), function["parameters"])
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `empty result preserves an existing request and permissions limit the accepted surfaces`() {
        val input = ToolPkgPrompt(listOf(system, user), listOf(read))
        assertSame(input, input.apply(json("""{"preparedHistory":[],"toolPrompt":"lost"}"""), true, false))
        assertSame(input, input.apply(json("""{"preparedHistory":[{"role":"tool","content":"forged"}]}"""), true, false))
        val systemOnly = input.apply(json("""{"systemPrompt":"revised","availableTools":[],"toolPrompt":"hidden"}"""), false, true)
        assertEquals(listOf("revised", "question"), systemOnly.modelHistory().map { it.content })
        assertEquals(listOf(read), systemOnly.modelTools())
        val empty = ToolPkgPrompt(emptyList()).apply(json("""{"preparedHistory":[],"toolPrompt":"explicit"}"""), true, false)
        assertEquals(emptyList<UIMessage>(), empty.modelHistory())
        val duplicate = input.copy(history = listOf(system.copy(content = "baseline\n\nblock"), user), toolPrompt = "block")
        assertEquals(duplicate.history, duplicate.modelHistory())
    }

    @Test fun `tool transcript and separately granted system text cannot be removed or replaced`() {
        val call = UIMessage(role = MessageRole.ASSISTANT, content = "", toolCalls = listOf(ToolCall("call", read.name, "{}")))
        val answer = UIMessage(role = MessageRole.TOOL, content = "actual result", toolCallId = "call")
        val input = ToolPkgPrompt(listOf(system, call, answer, user), listOf(read))
        val withoutToolRound =
            json(
                """{"preparedHistory":[{"sourceIndex":0,"role":"system","content":"baseline"},
            {"sourceIndex":3,"role":"user","content":"question"}]}""",
            )
        assertSame(input, input.apply(withoutToolRound, prompt = true, system = true))
        val replacedSystem =
            json(
                """{"preparedHistory":[{"sourceIndex":0,"role":"system","content":"forged"},
            {"sourceIndex":1,"role":"assistant","content":""},
            {"sourceIndex":2,"role":"tool","content":"actual result"},
            {"sourceIndex":3,"role":"user","content":"question"}]}""",
            )
        assertSame(input, input.apply(replacedSystem, prompt = true, system = false))
        assertEquals("forged", input.apply(replacedSystem, prompt = true, system = true).history.first().content)
    }

    @Test fun `payload contains visible descriptions and no credential configuration or schema defaults`() {
        val input = ToolPkgPrompt(listOf(system, user), listOf(read.copy(parametersJsonSchema = "private-schema")))
        val prompt = input.payload(null, useEnglish = true, prompt = true, system = false)
        assertFalse("chatId" in prompt)
        assertFalse(prompt.toString().contains("private-schema"))
        assertFalse(prompt.toString().contains("modelParameters"))
        val systemOnly = input.payload("source", useEnglish = true, prompt = false, system = true)
        assertTrue(systemOnly.getValue("preparedHistory").jsonArray.isEmpty())
        assertFalse("availableTools" in systemOnly)
        val manifest = Json.decodeFromString<PluginManifest>(
            """{"id":"fixture","name":"Fixture","version":"1.0.0",
            "contributes":{"configuration":[{"key":"custom","type":"string","secret":true}]}}""",
        )
        val config = filterToolPkgPromptConfig("""{"api_key":"value","custom":"value","nested":{"key":"value"},"enabled":true}""", manifest)
        assertEquals(json("""{"enabled":true}"""), json(config))
    }

    @Test fun `chat workspace resolves only the source alias and probes do not create files`() {
        val root = temp.newFolder()
        val path = ToolPkgChatWorkspace.path("fixture", "source") + "/.plan/plan.md"
        val readGrant = setOf("resource.read")
        val writeGrant = setOf("resource.write")
        fun request(op: String) = buildJsonObject {
            put("op", op)
            put("path", path)
            if (op == "write") put("content", "synthetic plan")
        }
        val before = ToolPkgChatWorkspace.operate(root, "fixture", "source", request("info"), readGrant, false) {}
        assertFalse(before.bool("exists"))
        assertTrue(root.list().orEmpty().isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            ToolPkgChatWorkspace.operate(root, "fixture", "other", request("write"), writeGrant, true) {}
        }
        ToolPkgChatWorkspace.operate(root, "fixture", "source", request("write"), writeGrant, true) {}
        val actual = ToolPkgChatWorkspace.operate(root, "fixture", "source", request("read"), readGrant, false) {}
        assertEquals("synthetic plan", actual.string("content"))
        val listing = ToolPkgFiles(root).operate(json("""{"op":"list","path":"."}"""), readGrant)
        assertTrue(listing.getValue("entries").jsonArray.isEmpty())
    }

    private fun json(text: String) = Json.parseToJsonElement(text.trimIndent()).jsonObject
}
