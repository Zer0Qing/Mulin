package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatExportCoordinatorTest {

    @Test
    fun `state fallback formats positional arguments without Android resources`() {
        assertEquals(
            "重试 tool 超过 2 秒未响应,已终止",
            auditStateString(null, R.string.audit_retry_timeout, "重试 %1\$s 超过 %2\$d 秒未响应,已终止", "tool", 2L),
        )
    }

    @Test
    fun `state localization forwards the resource and arguments`() {
        val localize: (Int, Array<out Any>) -> String = { resourceId, args ->
            assertEquals(R.string.audit_export_model, resourceId)
            assertEquals(listOf("test-model"), args.toList())
            "Modelo: ${args.single()}"
        }

        assertEquals(
            "Modelo: test-model",
            auditStateString(localize, R.string.audit_export_model, "模型: %1\$s", "test-model"),
        )
    }

    @Test
    fun `json export uses agent session title while agent mode is active`() = runTest {
        val taskSession = session("task-1", "Task title")
        val agentSession = session("agent-1", "Agent title")
        val accessor = InMemoryChatStateAccessor(
            ChatUiState(
                sessionState = ChatSessionState(
                    currentSessionId = taskSession.id,
                    sessions = listOf(taskSession, agentSession),
                ),
                agentState = ChatAgentState(
                    isAgentMode = true,
                    agentSessionId = agentSession.id,
                ),
            ),
            scope = this,
        )
        val settings = mockk<SettingsRepository>(relaxed = true)
        val repository = mockk<SessionRepository>(relaxed = true)
        every { repository.observeMessages(agentSession.id) } returns flowOf(emptyList())

        val output = ChatExportCoordinator(accessor, settings, repository).exportSessionAsJson()
        val title = Json.parseToJsonElement(output).jsonObject["title"]?.toString()

        assertEquals("\"Agent title\"", title)
    }

    @Test
    fun `selected Markdown uses its own session and strips non displayed assistant content`() = runTest {
        val first = session("first", "Selected chat")
        val other = session("other", "Other chat")
        val requested = ChatUiState(sessionState = ChatSessionState(currentSessionId = first.id, sessions = listOf(first, other)))
        val accessor = InMemoryChatStateAccessor(requested.copy(currentSessionId = other.id), scope = this)
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.shareTemplateFlow } returns flowOf(ShareTemplateConfig(format = "html", includeReasoning = false, includeMoodBlock = false))
        val repository = mockk<SessionRepository>(relaxed = true)
        val reply = "<think>PRIVATE</think>\n\nVisible reply\n\n```a2ui\n{\"internal\":\"card payload\"}\n```"
        coEvery { repository.readMessagesForExport(first.id) } returns listOf(UIMessage(role = MessageRole.ASSISTANT, content = reply))
        coEvery { repository.readMessagesForExport(other.id) } returns listOf(UIMessage(role = MessageRole.USER, content = "Other chat secret"))

        val output = ChatExportCoordinator(accessor, settings, repository).exportSessionAsMarkdown(requested, honorTemplateFormat = false)
        assertTrue(output.startsWith("# Selected chat"))
        assertTrue(output.contains("Visible reply"))
        assertFalse(output.contains("PRIVATE"))
        assertFalse(output.contains("card payload"))
        assertFalse(output.contains("Other chat secret"))
        coVerify(exactly = 1) { repository.readMessagesForExport(first.id) }
        coVerify(exactly = 0) { repository.readMessagesForExport(other.id) }
        assertEquals("<think>quoted example</think>", chatShareBody("<think>quoted example</think>", isUser = true))
    }

    private fun session(id: String, title: String) = SessionEntity(
        id = id,
        title = title,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )
}
