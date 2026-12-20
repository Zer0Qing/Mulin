package io.zer0.muse.data.agentbot

import kotlinx.coroutines.async
import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.agentMessageExcerpt
import io.zer0.muse.ui.agentbot.agentMessageRetrySources
import io.zer0.muse.ui.chat.ChatInputDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Base64

/**
 * 页面随 Room Flow 持续观察，而不是在 bind 时读死一份。
 *
 * 四态里最容易做错的是 Error：把一次查询失败降级成空列表，用户会看到
 * "刚才还在的任务突然没了"，而且没有任何可重试的入口。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentBotViewModelFlowTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var graph: AgentBotFlowTestGraph
    private val viewModels = mutableListOf<AgentBotViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context: Context = ApplicationProvider.getApplicationContext()
        graph = AgentBotFlowTestGraph(context)
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        graph.close()
        Dispatchers.resetMain()
    }

    private fun vm(restorer: TranscriptRestorer? = null): AgentBotViewModel {
        val created = if (restorer == null) graph.viewModel() else graph.viewModel(restorer)
        viewModels += created
        return created
    }

    @Test
    fun `local form demo needs no model and discards state when the page pauses`() = runTest(dispatcher) {
        val session = graph.sessions.createAgentSession("assistant-a")
        val viewModel = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                error("Local demo must not invoke the model")
            },
        ).also(viewModels::add)
        viewModel.bind("assistant-a", session)
        viewModel.awaitScopeSettled()
        viewModel.setBotActionScreenActive(true)
        viewModel.onComposerTextChange("/表单示例")
        viewModel.send()
        val pending = viewModel.botActionGate.pending.filterNotNull().first()
        assertEquals(BotActionKind.DEMO, pending.kind)
        assertEquals(session, pending.sessionId)
        assertEquals("", viewModel.composer.value.text)

        viewModel.setBotActionScreenActive(false)
        viewModel.botActionGate.pending.first { it == null }
        viewModel.setBotActionScreenActive(true)
        assertFalse(viewModel.answerBotAction(pending.id, BotActionAnswer(completed = true)))
        assertNull(viewModel.botActionGate.pending.value)
        assertTrue(graph.sessions.getRecentMessages(session, 10).isEmpty())
    }

    @Test
    fun repeatedSendBeforeAdmissionWritesOneInputAndChangedDraftStillSends() = runTest(dispatcher) {
        val session = graph.sessions.createAgentSession("assistant-a")
        val model = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                throw IOException("offline")
            },
        ).also(viewModels::add)
        model.bind("assistant-a", session)
        model.awaitScopeSettled()
        model.onComposerTextChange("first")
        model.send()
        model.send()
        model.onComposerTextChange("second")
        model.send()
        model.composer.first { it.text.isEmpty() }
        assertEquals(listOf("first", "second"), graph.sessions.getRecentMessages(session, 10).map { it.content })
    }

    @Test
    fun `retry leaves the published reply in Room when the model fails`() = runTest(dispatcher) {
        val (sessionId, replyId) = seedRetryConversation()
        val started = CompletableDeferred<List<UIMessage>>()
        val completion = CompletableDeferred<ChatCompletion>()
        val viewModel = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller { input ->
                started.complete(input)
                completion.await()
            },
        ).also(viewModels::add)
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)
        viewModel.transcript.first { messages -> messages.any { it.messageId == replyId } }

        viewModel.retryMessage(replyId)
        assertFalse(started.await().any { it.id.toString() == replyId })
        assertEquals("original reply", graph.sessions.getMessageById(replyId)?.content)
        completion.completeExceptionally(IOException("offline"))
        viewModel.busy.first { it.error == AgentBotError.PROVIDER_FAILED }

        assertEquals("original reply", graph.sessions.getMessageById(replyId)?.content)
        assertTrue(viewModel.transcript.value.any { it.messageId == replyId })
    }

    @Test
    fun `retry replaces the old reply only after committing the replacement`() = runTest(dispatcher) {
        val (sessionId, replyId) = seedRetryConversation()
        val viewModel = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                ChatCompletion(
                    text = "",
                    toolCalls = listOf(ToolCall("reply", ForegroundCoordinator.TOOL_SAY, """{"text":"replacement reply"}""")),
                )
            },
        ).also(viewModels::add)
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)
        viewModel.transcript.first { messages -> messages.any { it.messageId == replyId } }

        viewModel.retryMessage(replyId)
        val messages = graph.sessions.observeMessages(sessionId).first { rows ->
            rows.any { it.content == "replacement reply" } && rows.none { it.id.toString() == replyId }
        }

        assertEquals(listOf("question", "replacement reply"), messages.map { it.content })
        assertNull(graph.sessions.getMessageById(replyId))
    }

    @Test
    fun `switching assistant cancels a retry without deleting its original reply`() = runTest(dispatcher) {
        val (sessionId, replyId) = seedRetryConversation()
        val otherSession = graph.sessions.createAgentSession("assistant-b")
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val viewModel = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                started.complete(Unit)
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            },
        ).also(viewModels::add)
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)
        viewModel.transcript.first { messages -> messages.any { it.messageId == replyId } }

        viewModel.retryMessage(replyId)
        started.await()
        viewModel.bind(botId = "assistant-b", originSessionId = otherSession)
        stopped.await()
        viewModel.boundSessionId.first { it == otherSession }

        assertEquals("original reply", graph.sessions.getMessageById(replyId)?.content)
        assertTrue(graph.sessions.getRecentMessages(otherSession, 10).isEmpty())
    }

    @Test
    fun selectionTracksTheStoredSourceAcrossRetryAndFastRebinding() = runTest(dispatcher) {
        val (session, source) = seedRetryConversation()
        val other = graph.sessions.createAgentSession("assistant-b")
        val started = CompletableDeferred<Unit>()
        val completion = CompletableDeferred<ChatCompletion>()
        val model = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                started.complete(Unit)
                completion.await()
            },
        ).also(viewModels::add)
        model.bind("assistant-a", session)
        model.transcript.first { rows -> rows.any { it.messageId == source } }
        val epoch = model.transcriptEpoch
        model.retryMessage(source)
        started.await()
        val validity = model.observeSelectionSource("assistant-a", session, source, null, epoch)
        assertTrue(validity.first())
        val retired = async { validity.first { !it } }
        completion.complete(
            ChatCompletion(
                text = "",
                toolCalls = listOf(ToolCall("reply", ForegroundCoordinator.TOOL_SAY, """{"text":"replacement reply"}""")),
            ),
        )
        assertFalse(retired.await())
        val replacement = graph.sessions.getRecentMessages(session, 10).single { it.content == "replacement reply" }
        val id = replacement.id.toString()
        val stillVisible = model.observeSelectionSource("assistant-a", session, id, null, epoch)
        assertTrue(stillVisible.first())
        model.bind("assistant-b", other)
        model.bind("assistant-a", session)
        model.boundSessionId.first { it == session }
        assertFalse(stillVisible.first())
        val current = model.observeSelectionSource("assistant-a", session, id, null, model.transcriptEpoch)
        assertTrue(current.first())
        graph.sessions.deleteMessageFromSession(id, session, io.zer0.common.ProcessWriteGate.generation)
        assertFalse(current.first())
    }

    private suspend fun seedRetryConversation(): Pair<String, String> {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val question = UIMessage(role = MessageRole.USER, content = "question", createdAt = 10L)
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "original reply", createdAt = 20L)
        graph.repository.commitUserInput(graph.sessions, "assistant-a", sessionId, question, null, question.content)
        graph.sessions.appendMessage(sessionId, reply)
        return sessionId to reply.id.toString()
    }

    @Test
    fun `message actions only retry sendable inputs and quote the first visible line`() {
        val greeting = AgentBotUiState.PublishedMessage("greeting", AgentBotUiState.Role.BOT, "Hello", 1L)
        val question = AgentBotUiState.PublishedMessage("question", AgentBotUiState.Role.USER, "", 2L, imageBase64List = listOf("aW1n"))
        val reply = greeting.copy(messageId = "reply", text = "\n<think>Private</think>\n\nVisible reply", createdAt = 3L)
        val blankQuestion = question.copy(messageId = "blank", imageBase64List = emptyList(), createdAt = 4L)
        val laterReply = reply.copy(messageId = "later", createdAt = 5L)

        assertEquals(
            mapOf("question" to question, "reply" to question),
            agentMessageRetrySources(listOf(greeting, question, reply, blankQuestion, laterReply)),
        )
        assertEquals("Visible reply", agentMessageExcerpt(reply))
        assertEquals("", agentMessageExcerpt(question))
    }

    @Test
    fun `editing isolates attachments and restores the original draft and quote on cancel`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val sentImage = "c2VudC1pbWFnZQ=="
        val draftImage = Base64.getEncoder().encodeToString(ByteArray(4096) { 7 })
        val sent = UIMessage(role = MessageRole.USER, content = "sent with image", imageBase64List = listOf(sentImage))
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "quoted reply")
        graph.sessions.appendMessage(sessionId, sent)
        graph.sessions.appendMessage(sessionId, reply)
        graph.sessions.saveComposerDraft(sessionId, listOf(draftImage)) { refs ->
            ChatInputDraft(text = "unsent draft", imageRefs = refs).encode()
        }
        val viewModel = vm()
        viewModel.bind("assistant-a", sessionId)
        viewModel.composer.first { it.text == "unsent draft" && it.pendingImages == listOf(draftImage) }
        val messages = viewModel.transcript.first { it.size == 2 }
        viewModel.setQuotedMessage(messages.first { it.messageId == reply.id.toString() })
        val draft = viewModel.composer.value

        viewModel.startEditingMessage(messages.first { it.messageId == sent.id.toString() })
        assertEquals(listOf(sentImage), viewModel.composer.value.pendingImages)
        assertNull(viewModel.composer.value.quotedMessage)
        viewModel.onComposerTextChange("abandoned edit")
        viewModel.cancelEditingMessage()

        assertEquals(draft, viewModel.composer.value)
        assertEquals(sent.content, graph.sessions.getMessageById(sent.id.toString())?.content)
    }

    @Test
    fun `saving an edit replaces persisted descendants and gives back the unsent draft`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val original = UIMessage(role = MessageRole.USER, content = "old question", createdAt = 10L)
        val reply =
            UIMessage(role = MessageRole.ASSISTANT, content = "old reply", parentMessageId = original.id.toString(), createdAt = 20L)
        graph.sessions.appendMessage(sessionId, original)
        graph.sessions.appendMessage(sessionId, reply)
        val viewModel = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                throw IOException("fixture has no provider")
            },
        ).also(viewModels::add)
        viewModel.bind("assistant-a", sessionId)
        val messages = viewModel.transcript.first { it.size == 2 }
        viewModel.onComposerTextChange("unsent draft")
        viewModel.startEditingMessage(messages.first { it.messageId == original.id.toString() })
        viewModel.onComposerTextChange("edited question")
        viewModel.send()

        viewModel.composer.first { it.editingMessageId == null && it.text == "unsent draft" }
        assertEquals(listOf("edited question"), graph.sessions.getRecentMessages(sessionId, 10).map { it.content })
        assertEquals(listOf("edited question"), viewModel.transcript.value.map { it.text })
    }

    @Test
    fun `delete confirms the origin and removes only the committed subtree`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val otherSession = graph.sessions.createAgentSession("assistant-b")
        val question = UIMessage(role = MessageRole.USER, content = "question", createdAt = 10L)
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "reply", parentMessageId = question.id.toString(), createdAt = 20L)
        val sibling = UIMessage(role = MessageRole.USER, content = "keep this", createdAt = 30L)
        listOf(question, reply, sibling).forEach { graph.sessions.appendMessage(sessionId, it) }
        val viewModel = vm()
        viewModel.bind("assistant-a", sessionId)
        viewModel.transcript.first { it.size == 3 }

        assertFalse(viewModel.deleteMessage(question.id.toString(), otherSession))
        assertEquals(3, graph.sessions.getRecentMessages(sessionId, 10).size)
        assertTrue(viewModel.deleteMessage(question.id.toString(), sessionId))
        assertEquals(listOf("keep this"), viewModel.transcript.value.map { it.text })
        assertEquals(listOf("keep this"), graph.sessions.getRecentMessages(sessionId, 10).map { it.content })
        assertFalse(viewModel.deleteMessage(question.id.toString(), sessionId))
    }

    @Test
    fun `an inbox link opens a completed task in its original Agent session`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val task = scopedTask("finished-delegation", "assistant-a", sessionId, BotTaskStatus.SUCCEEDED)
        graph.db.botTaskDao().upsert(task)
        val viewModel = vm()
        viewModel.bind("assistant-a", sessionId)
        viewModel.awaitScopeSettled()

        viewModel.openTaskDetailsInSession(task.taskId, sessionId, decisionOnly = false)
        val details = requireNotNull(viewModel.taskDetails.first { it?.taskId == task.taskId })

        assertEquals(BotTaskStatus.SUCCEEDED, details.status)
        assertEquals(sessionId, details.originSessionId)
    }

    @Test
    fun `task cards show save failure and replace a failed task retry action with its new task link`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val finished = scopedTask("finished", "assistant-a", sessionId, BotTaskStatus.SUCCEEDED)
        val failed = scopedTask("failed", "assistant-a", sessionId, BotTaskStatus.FAILED)
        graph.db.botTaskDao().upsertAll(listOf(finished, failed))
        val viewModel = vm()
        viewModel.bind("assistant-a", sessionId)
        viewModel.awaitScopeSettled()

        viewModel.saveTaskAsRoutine(finished.taskId)
        val failedSave = viewModel.taskBoard.first { board ->
            board.tasks.any { it.taskId == finished.taskId && it.actionFeedback?.pending == false }
        }.tasks.single { it.taskId == finished.taskId }
        assertEquals(AgentBotUiState.TaskCardOperation.SAVE_ROUTINE, failedSave.actionFeedback?.operation)
        assertFalse(failedSave.savedAsRoutine)

        viewModel.retryTask(failed.taskId)
        viewModel.retryTask(failed.taskId)
        val updated = viewModel.taskBoard.first { board -> board.tasks.any { it.taskId == failed.taskId && it.retryTaskId != null } }
        val source = updated.tasks.single { it.taskId == failed.taskId }
        assertEquals(taskRetryId(failed.taskId), source.retryTaskId)
        assertFalse(AgentBotUiState.TaskAction.RETRY in source.actions)
        assertEquals(3, graph.db.botTaskDao().getAll().size)
    }

    @Test
    fun `task decision remains open on stale progress and failed write then queues once on retry`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        val task = scopedTask("waiting-task", "assistant-a", sessionId, BotTaskStatus.NEEDS_USER)
        val run = TaskRunEntity(
            runId = "waiting-run",
            taskId = task.taskId,
            taskRevision = task.revision,
            status = TaskRunStatus.WAITING_USER,
        )
        graph.db.botTaskDao().upsert(task)
        graph.db.taskRunDao().upsert(run)
        val repo = AgentBotRepository(
            graph.db.botTaskDao(),
            graph.db.taskRunDao(),
            graph.db.taskStepDao(),
            graph.db.botEventDao(),
            graph.db.approvalRequestDao(),
            graph.db.publicationOutboxDao(),
            graph.db.botBindingDao(),
            database = graph.db,
        )
        val viewModel = graph.viewModel(repository = repo).also(viewModels::add)
        viewModel.bind(task.botId, sessionId)
        viewModel.awaitScopeSettled()
        viewModel.openTaskDetails(task.taskId)
        val details = requireNotNull(viewModel.taskDetails.first { it?.taskId == task.taskId })
        val instruction = "Keep the existing file and continue."

        viewModel.resolveNeedsDecision(task.taskId, instruction, "older-run", details.taskRevision)
        assertEquals(TaskDecisionStatus.CHANGED, viewModel.taskDecisionStatus.value)
        assertEquals(details, viewModel.taskDetails.value)
        assertNull(repo.latestUserDecision(task.taskId, task.revision))

        graph.db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_decision_write BEFORE UPDATE ON bot_tasks BEGIN SELECT RAISE(ABORT, 'test failed requeue'); END",
        )
        try {
            viewModel.resolveNeedsDecision(task.taskId, instruction, details.decisionRunId, details.taskRevision)
            assertEquals(TaskDecisionStatus.SUBMITTING, viewModel.taskDecisionStatus.value)
            viewModel.taskDecisionStatus.first { it == TaskDecisionStatus.FAILED }
            assertEquals(details, viewModel.taskDetails.value)
            assertEquals(BotTaskStatus.NEEDS_USER, repo.getTask(task.taskId)?.status)
            assertNull(repo.latestUserDecision(task.taskId, task.revision))
        } finally {
            graph.db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_decision_write")
        }

        viewModel.resolveNeedsDecision(task.taskId, instruction, details.decisionRunId, details.taskRevision)
        viewModel.resolveNeedsDecision(task.taskId, "An accidental second tap", details.decisionRunId, details.taskRevision)
        viewModel.taskDetails.first { it == null }
        assertEquals(BotTaskStatus.QUEUED, repo.getTask(task.taskId)?.status)
        assertEquals(instruction, repo.latestUserDecision(task.taskId, task.revision))
        val events = graph.db.botEventDao().listHistoryEvents(task.taskId, task.botId, sessionId)
        assertEquals(1, events.count { it.kind == BotEventKind.TASK_USER_DECISION })
    }

    @Test
    fun `projection buckets the scoped rows and carries the canonical transcript`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        graph.sessions.appendMessage(
            sessionId,
            UIMessage(role = MessageRole.USER, content = "帮我看下这份稿子", createdAt = 10L),
        )
        graph.db.botTaskDao().upsert(scopedTask("task-run", "assistant-a", sessionId, BotTaskStatus.RUNNING))
        graph.db.botTaskDao().upsert(scopedTask("task-needs", "assistant-a", sessionId, BotTaskStatus.NEEDS_USER))
        graph.db.botTaskDao().upsert(scopedTask("task-done", "assistant-a", sessionId, BotTaskStatus.SUCCEEDED))
        graph.db.approvalRequestDao().upsert(scopedApproval("appr-1", "assistant-a", sessionId, "task-run"))
        val stagedId = graph.staging.stage(stagedCandidate("notes.md"))
        graph.repository.appendEvent(
            botId = "assistant-a",
            originSessionId = sessionId,
            taskId = "task-run",
            runId = "",
            kind = BotEventKind.TASK_RESULT_READY,
            dedupeKey = "result-1",
            payloadRef = "做完了\n[staged=$stagedId]",
        )

        val viewModel = vm()
        viewModel.refreshCandidates()
        val projection = viewModel.observeAgentScope("assistant-a", sessionId).first()

        assertEquals("assistant-a", projection.assistantId)
        assertEquals(sessionId, projection.sessionId)
        assertEquals(listOf("task-run"), projection.inProgress.map { it.taskId })
        assertEquals(listOf("task-needs"), projection.needsAction.map { it.taskId })
        assertEquals(listOf("task-done"), projection.recent.map { it.taskId })
        assertEquals(listOf("appr-1"), projection.pendingApprovals.map { it.approvalId })
        assertEquals(listOf(stagedId), projection.candidates.map { it.stagedId })
        assertEquals(listOf("帮我看下这份稿子"), projection.transcript.map { it.text })
    }

    @Test
    fun `a consumed approval no longer offers continue`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        graph.db.botTaskDao().upsert(scopedTask("task-needs", "assistant-a", sessionId, BotTaskStatus.NEEDS_USER))
        graph.db.approvalRequestDao().upsert(
            scopedApproval("appr-used", "assistant-a", sessionId, "task-needs", ApprovalStatus.APPROVED)
                .copy(decisionReason = "consumed_for_resume"),
        )

        val viewModel = vm()
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)
        viewModel.awaitScopeSettled()

        val task = viewModel.taskBoard.value.tasks.single()
        assertTrue(task.actions.contains(AgentBotUiState.TaskAction.CANCEL))
        assertFalse("一次性批准已消费后不能继续重复执行", task.actions.contains(AgentBotUiState.TaskAction.CONTINUE))
        assertEquals(AgentBotPrompt.NEEDS_DECISION, task.needsUser)
    }

    @Test
    fun `older transcript page is prepended and the current tail remains visible`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        repeat(75) { index ->
            graph.sessions.appendMessage(
                sessionId,
                UIMessage(
                    role = MessageRole.USER,
                    content = "message-$index",
                    createdAt = 1_000L + index,
                ),
            )
        }

        val viewModel = vm()
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)
        viewModel.awaitScopeSettled()
        viewModel.hasOlderTranscript.first { it }
        assertEquals("message-25", viewModel.transcript.value.first().text)

        viewModel.loadOlderTranscript()
        val messages = viewModel.transcript.first { it.firstOrNull()?.text == "message-0" }

        assertEquals(75, messages.size)
        assertEquals("message-0", messages.first().text)
        assertEquals("message-74", messages.last().text)
        assertFalse(viewModel.hasOlderTranscript.value)
    }

    @Test
    fun `bind drives content state and keeps the legacy flows in sync`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        graph.sessions.appendMessage(
            sessionId,
            UIMessage(role = MessageRole.ASSISTANT, content = "收到，开始改", createdAt = 20L),
        )
        graph.db.botTaskDao().upsert(scopedTask("task-run", "assistant-a", sessionId, BotTaskStatus.RUNNING))

        val viewModel = vm()
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)

        val state = viewModel.awaitScopeSettled()
        assertTrue("有任务与消息时必须是 Content，实际 $state", state is AgentBotScopeState.Content)
        assertEquals(listOf("task-run"), viewModel.taskBoard.value.tasks.map { it.taskId })
        assertEquals(listOf("收到，开始改"), viewModel.transcript.value.map { it.text })
        assertEquals(sessionId, viewModel.boundSessionId.value)
    }

    @Test
    fun `an empty scope is Empty not a stale board`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")

        val viewModel = vm()
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)

        assertEquals(AgentBotScopeState.Empty, viewModel.awaitScopeSettled())
        assertTrue(viewModel.taskBoard.value.tasks.isEmpty())
        assertTrue(viewModel.transcript.value.isEmpty())
    }

    @Test
    fun `read failure becomes Error and retry advances the token`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")

        // 没有会话仓储时 transcript 无法观察：这是一次真实的读取失败。
        val viewModel = vm(TranscriptRestorer(null))
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)

        val first = viewModel.awaitScopeSettled()
        assertTrue("读取失败必须是 Error，不能伪装成空列表，实际 $first", first is AgentBotScopeState.Error)
        first as AgentBotScopeState.Error
        assertTrue("错误必须带可显示的原因", first.message.isNotBlank())
        assertEquals(0L, first.retryToken)
        assertNull("还没有成功内容时没有可保留的投影", first.lastContent)

        viewModel.retryScope()
        val retried = viewModel.scopeState.first { it is AgentBotScopeState.Error && it.retryToken == 1L }

        assertTrue("重试失败仍是 Error", retried is AgentBotScopeState.Error)
        assertEquals(
            "每次重试都要换 token，界面才能区分这是新一轮失败",
            1L,
            (retried as AgentBotScopeState.Error).retryToken,
        )
    }

    @Test
    fun `a staged read failure becomes Error and keeps the last projection`() = runTest(dispatcher) {
        val sessionId = graph.sessions.createAgentSession("assistant-a")
        graph.db.botTaskDao().upsert(scopedTask("task-run", "assistant-a", sessionId, BotTaskStatus.RUNNING))
        val stagedId = graph.staging.stage(stagedCandidate("notes.md"))
        graph.repository.appendEvent(
            botId = "assistant-a",
            originSessionId = sessionId,
            taskId = "task-run",
            runId = "",
            kind = BotEventKind.TASK_RESULT_READY,
            dedupeKey = "result-1",
            payloadRef = "做完了\n[staged=$stagedId]",
        )

        val viewModel = vm()
        viewModel.bind(botId = "assistant-a", originSessionId = sessionId)
        val content = viewModel.awaitScopeSettled()
        assertTrue("读得到候选时必须是 Content，实际 $content", content is AgentBotScopeState.Content)
        assertEquals(listOf(stagedId), viewModel.pendingCandidates.value.map { it.stagedId })

        // 暂存区路径被一个普通文件占住：目录列表读取必然失败。
        graph.stagingDir.deleteRecursively()
        graph.stagingDir.writeText("not a directory")
        viewModel.refreshCandidates()

        val error = viewModel.scopeState.first { it is AgentBotScopeState.Error } as AgentBotScopeState.Error
        assertTrue("读取失败必须带可显示的原因", error.message.isNotBlank())
        assertEquals(
            "读取失败必须保留上一次成功投影，不能清成空列表",
            (content as AgentBotScopeState.Content).projection,
            error.lastContent,
        )
        assertEquals(
            "界面上已显示的任务不能被清空",
            listOf("task-run"),
            viewModel.taskBoard.value.tasks.map { it.taskId },
        )
        assertEquals(
            "界面上已显示的候选不能被清空",
            listOf(stagedId),
            viewModel.pendingCandidates.value.map { it.stagedId },
        )
    }

    @Test
    fun `an error keeps the last successful projection`() = runTest {
        val row = AgentBotUiState.TaskRow(
            taskId = "task-run",
            goal = "把稿子改完",
            status = BotTaskStatus.RUNNING,
        )
        val lastGood = AgentBotProjection(
            assistantId = "assistant-a",
            sessionId = "session-1",
            inProgress = listOf(row),
        )

        val states = flow {
            emit(lastGood)
            throw IOException("room read failed")
        }.asScopeStates(retryToken = 7L).toList()

        assertEquals(3, states.size)
        assertTrue(states[0] is AgentBotScopeState.Loading)
        assertEquals(lastGood, (states[1] as AgentBotScopeState.Content).projection)
        val error = states[2] as AgentBotScopeState.Error
        assertEquals("room read failed", error.message)
        assertEquals(7L, error.retryToken)
        assertEquals("失败时上一次成功内容必须保留，不能清空", lastGood, error.lastContent)
    }

    @Test
    fun `error state also receives the previous projection across a retry`() = runTest {
        val lastGood = AgentBotProjection(assistantId = "assistant-a", sessionId = "session-1")

        val states = flow<AgentBotProjection> {
            throw IllegalStateException("transport closed")
        }.asScopeStates(retryToken = 3L, previous = lastGood).toList()

        assertEquals(2, states.size)
        assertTrue(states[0] is AgentBotScopeState.Loading)
        assertEquals(lastGood, (states[1] as AgentBotScopeState.Error).lastContent)
    }
}
