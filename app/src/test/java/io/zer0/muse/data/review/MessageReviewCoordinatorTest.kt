package io.zer0.muse.data.review

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.chat.ChatMessageHandoffSource
import io.zer0.muse.ui.chat.MessageReviewCoordinator
import io.zer0.muse.ui.chat.MessageReviewPrepare
import io.zer0.muse.ui.chat.MessageReviewProblem
import io.zer0.muse.ui.chat.MessageReviewSubject
import io.zer0.muse.ui.chat.MessageReviewSubmit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 真实入口协调器：准备阶段不发请求；跨供应商必须显式确认；提交前核对空间/来源/摘要；
 * 复核请求不携带任何工具定义。聊天服务用假对象，不发真实网络请求。
 */
class MessageReviewCoordinatorTest {

    @Test
    fun selfReviewIsRejectedBeforeAnyModelCall() = runBlocking {
        val fixture = fixture()
        val prepare = fixture.coordinator.prepare(fixture.source(), "author")
        assertEquals(MessageReviewProblem.SELF_REVIEW, (prepare as MessageReviewPrepare.Unavailable).problem)
        assertEquals(0, fixture.requests.size)
    }

    @Test
    fun prepareDoesNotSendAnythingAndCrossProviderNeedsExplicitConfirmation() = runBlocking {
        val fixture = fixture()
        val ready = fixture.coordinator.prepare(fixture.source(), "reviewer") as MessageReviewPrepare.Ready
        assertEquals(0, fixture.requests.size)
        assertTrue(ready.draft.scope.crossProvider)

        val unconfirmed = fixture.coordinator.submit(ready.draft, crossProviderAcknowledged = false)
        assertEquals(
            MessageReviewProblem.CROSS_PROVIDER_UNCONFIRMED,
            (unconfirmed as MessageReviewSubmit.Failed).problem,
        )
        assertEquals(0, fixture.requests.size)
        assertTrue(fixture.store.list("space-1", "s1").isEmpty())
    }

    @Test
    fun confirmedSubmitSendsReadOnlyNoToolsPromptAndStoresResultInOriginalSpace() = runBlocking {
        val fixture = fixture()
        val ready = fixture.coordinator.prepare(fixture.source(), "reviewer") as MessageReviewPrepare.Ready
        val submitted = fixture.coordinator.submit(ready.draft, crossProviderAcknowledged = true) as MessageReviewSubmit.Completed
        val record = submitted.record

        assertEquals(MessageReviewStatus.DONE, record.status)
        assertEquals("space-1", record.spaceId)
        assertEquals("s1", record.sessionId)
        assertEquals("message-display-1", record.sourceMessageId)
        assertEquals(fixture.source().sourceMessage.id.toString(), record.sourceDisplayId)
        assertEquals("reviewer", record.targetAssistantId)
        assertTrue(record.crossProvider)
        assertEquals(MessageReviewVerdict.CONFIRMED, record.result?.verdict)

        val request = fixture.requests.single()
        assertTrue(request.tools == null)
        assertEquals("reviewer-model", request.model)
        assertEquals("provider-b", request.provider)
        assertTrue(request.messages.any { it.role == MessageRole.SYSTEM && it.content == MessageReviewPrompt.SYSTEM_PROMPT })
        val user = request.messages.single { it.role == MessageRole.USER }.content
        assertTrue(user.contains("pytest -q"))
        assertTrue(user.contains("退出码 0"))
        assertTrue(user.contains("report.md"))
        assertTrue(user.contains("仅助手自述") || user.contains("已完成整理"))
        assertEquals(1, fixture.store.list("space-1", "s1").size)
    }

    @Test
    fun changedSpaceOrSourceAfterPreviewRejectsBeforeModelCall() = runBlocking {
        val spaceFixture = fixture()
        val ready = spaceFixture.coordinator.prepare(spaceFixture.source(), "reviewer") as MessageReviewPrepare.Ready
        spaceFixture.spaceFlow.value = "space-2"
        val spaceResult = spaceFixture.coordinator.submit(ready.draft, crossProviderAcknowledged = true)
        assertEquals(MessageReviewProblem.SPACE_CHANGED, (spaceResult as MessageReviewSubmit.Failed).problem)
        assertEquals(0, spaceFixture.requests.size)

        val sourceFixture = fixture()
        val readySource = sourceFixture.coordinator.prepare(sourceFixture.source(), "reviewer") as MessageReviewPrepare.Ready
        sourceFixture.sourceMessageContent = "已经改动"
        val sourceResult = sourceFixture.coordinator.submit(readySource.draft, crossProviderAcknowledged = true)
        assertEquals(MessageReviewProblem.SOURCE_CHANGED, (sourceResult as MessageReviewSubmit.Failed).problem)
        assertEquals(0, sourceFixture.requests.size)

        val digestFixture = fixture()
        val readyDigest = digestFixture.coordinator.prepare(digestFixture.source(), "reviewer") as MessageReviewPrepare.Ready
        digestFixture.toolResult = "exit=1\nfailed"
        val digestResult = digestFixture.coordinator.submit(readyDigest.draft, crossProviderAcknowledged = true)
        assertEquals(MessageReviewProblem.SOURCE_CHANGED, (digestResult as MessageReviewSubmit.Failed).problem)
        assertEquals(0, digestFixture.requests.size)
    }

    @Test
    fun sourceChangedDuringRequestMarksRecordFailedInsteadOfShowingStaleResult() = runBlocking {
        val fixture = fixture()
        val ready = fixture.coordinator.prepare(fixture.source(), "reviewer") as MessageReviewPrepare.Ready
        fixture.onRequest = { fixture.sourceMessageContent = "复核期间被改写" }
        val submitted = fixture.coordinator.submit(ready.draft, crossProviderAcknowledged = true)

        assertEquals(MessageReviewProblem.SOURCE_CHANGED, (submitted as MessageReviewSubmit.Failed).problem)
        assertEquals(1, fixture.requests.size)
        val saved = fixture.store.list("space-1", "s1").single()
        assertEquals(MessageReviewStatus.FAILED, saved.status)
        assertEquals(MESSAGE_REVIEW_ERROR_SOURCE_CHANGED, saved.error)
        assertNotNull(submitted.record)
    }

    @Test
    fun disabledOrMissingReviewerIsRejected() = runBlocking {
        val fixture = fixture()
        val prepare = fixture.coordinator.prepare(fixture.source(), "disabled")
        assertEquals(MessageReviewProblem.TARGET_UNAVAILABLE, (prepare as MessageReviewPrepare.Unavailable).problem)
        assertEquals(0, fixture.requests.size)
    }

    private data class RecordedRequest(
        val messages: List<UIMessage>,
        val model: String?,
        val provider: String?,
        val tools: Any?,
    )

    private class Fixture(
        val coordinator: MessageReviewCoordinator,
        val store: MessageReviewStore,
        val requests: MutableList<RecordedRequest>,
        val spaceFlow: MutableStateFlow<String>,
        val source: () -> ChatMessageHandoffSource,
    ) {
        var sourceMessageContent: String = "已完成整理，测试通过。"
        var toolResult: String = "exit=0\n3 passed"
        var onRequest: () -> Unit = {}
    }

    private fun fixture(): Fixture {
        val dir = Files.createTempDirectory("message-review-coordinator").toFile()
        val store = MessageReviewStore(File(dir, "message_reviews.json"))
        val requests = mutableListOf<RecordedRequest>()
        val spaceFlow = MutableStateFlow("space-1")
        val sourceMessageId = java.util.UUID.randomUUID().toString()
        val user = UIMessage(role = MessageRole.USER, content = "请整理报告，不要改原始数据", seq = 1, createdAt = 1)
        val write = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            seq = 2,
            createdAt = 2,
            toolCallInfo = ToolCallInfo("workspace_write", """{"path":"report.md"}""", "OK: 已写入 report.md(1 字符)", true),
        )
        val command = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            seq = 3,
            createdAt = 3,
            toolCallInfo = ToolCallInfo("terminal_exec", """{"command":"pytest -q"}""", "exit=0\n3 passed", true),
        )
        lateinit var fixture: Fixture
        val buildSource = {
            val reply = UIMessage(
                id = kotlin.uuid.Uuid.parse(sourceMessageId),
                role = MessageRole.ASSISTANT,
                content = fixture.sourceMessageContent,
                seq = 4,
                createdAt = 4,
            )
            val commandMessage = command.copy(toolCallInfo = command.toolCallInfo?.copy(result = fixture.toolResult))
            ChatMessageHandoffSource(
                sourceSessionId = "s1",
                sourceMessageId = "message-display-1",
                sourceBranchKey = "branch",
                sourceVariantGroupId = null,
                sourceVariantIndex = 0,
                sourceVariantCount = 1,
                sourceSeq = 4,
                sourceMessage = reply,
                sourceVersion = "v1",
                sourceAssistantId = "author",
                generation = io.zer0.common.ProcessWriteGate.generation,
            ) to listOf(user, write, commandMessage, reply)
        }

        val sourceProvider = io.zer0.ai.core.ProviderConfig(
            id = "provider-a",
            displayName = "Provider A",
            baseUrl = "https://api.a.example/v1",
            apiKey = "synthetic-a",
            models = listOf(io.zer0.ai.core.Model(id = "author-model", name = "Author", providerId = "provider-a")),
        )
        val targetProvider = io.zer0.ai.core.ProviderConfig(
            id = "provider-b",
            displayName = "Provider B",
            baseUrl = "https://api.b.example/v1",
            apiKey = "synthetic-b",
            models = listOf(io.zer0.ai.core.Model(id = "reviewer-model", name = "Reviewer Model", providerId = "provider-b")),
        )
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.currentSpaceIdFlow } returns spaceFlow
        every { settings.activeProviderIdFlow } returns MutableStateFlow("provider-a")
        every { settings.selectedModelIdFlow } returns MutableStateFlow("author-model")
        coEvery {
            settings.getProviderById("provider-a")
        } returns sourceProvider
        coEvery {
            settings.getProviderById("provider-b")
        } returns targetProvider

        val author = AssistantEntity(id = "author", name = "原助手", enabled = true)
        val reviewer = AssistantEntity(
            id = "reviewer",
            name = "复核助手",
            enabled = true,
            providerId = "provider-b",
            modelId = "reviewer-model",
        )
        val disabled = AssistantEntity(id = "disabled", name = "停用助手", enabled = false)
        val assistants = mockk<AssistantRepository>(relaxed = true)
        coEvery { assistants.getById("author") } returns author
        coEvery { assistants.getById("reviewer") } returns reviewer
        coEvery { assistants.getById("disabled") } returns disabled

        val chat = mockk<ChatService>(relaxed = true)
        coEvery {
            chat.completeText(
                messages = any(),
                model = any(),
                temperature = any(),
                maxTokens = any(),
                tools = any(),
                toolChoice = any(),
                nativeWebSearch = any(),
                reasoningLevel = any(),
                providerConfig = any(),
                mode = any(),
                topP = any(),
                sessionId = any(),
                requireCurrentBinding = any(),
                beforeDispatch = any(),
                privateFacts = any(),
                utilityPurpose = any(),
                utilityTrigger = any(),
                singleAttempt = any(),
            )
        } coAnswers {
            fixture.onRequest()
            val requestModel = arg<io.zer0.ai.core.Model?>(1)
            val requestProvider = arg<io.zer0.ai.core.ProviderConfig?>(8)
            requests += RecordedRequest(
                messages = arg(0),
                model = requestModel?.id,
                provider = requestProvider?.id,
                tools = arg<Any?>(4),
            )
            ChatCompletion(
                text = """{"verdict":"CONFIRMED","summary":"命令验证通过","findings":[{"kind":"AGREEMENT","summary":"pytest 退出码 0","sources":["来源消息 #3 · terminal_exec"]}]}""",
            )
        }

        val coordinator = MessageReviewCoordinator(
            settings = settings,
            assistants = assistants,
            chatService = chat,
            store = store,
            loadSubject = { expected ->
                val (handoff, messages) = buildSource()
                if (handoff.sourceSessionId != expected.sourceSessionId) null
                else MessageReviewSubject(handoff, messages, emptyList())
            },
            now = { 1000L },
            newId = { "review-1" },
        )
        fixture = Fixture(coordinator, store, requests, spaceFlow) { buildSource().first }
        return fixture
    }
}
