package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.tools.ScheduledTaskToolsRegistrar
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.chat.Feedback80LoopbackModel.Response
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Feedback80ConversationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val koin get() = GlobalContext.get()
    private val database get() = koin.get<MuseDb>()
    private val sessions get() = koin.get<SessionRepository>()
    private val manager get() = koin.get<ChatGenerationManager>()
    private lateinit var viewModel: ChatViewModel
    private lateinit var fixtureModel: Model

    @Test
    fun creatingSchedulesUsesTheSelectedQuestionAndEffectiveSchedule() {
        val chat = FixtureChat("Schedule creation fixture")
        val label = "Schedule fixture ${UUID.randomUUID()}"
        val eightHoursAway = LocalTime.now().plusHours(8)
        fun cron(time: LocalTime) = "${time.minute} ${time.hour} * * *"
        val original = Feedback80Receipt("schedule-first", label, cron(eightHoursAway))
        val replay = original.copy(callId = "schedule-replay")
        val changedTime = original.copy(callId = "schedule-other-time", cron = cron(eightHoursAway.plusHours(1)))
        val newRequest = original.copy(callId = "schedule-new-question")
        val requests = listOf(original, replay, changedTime, newRequest)
        val answers = listOf(
            "The first reminder was saved.",
            "The existing reminder was kept.",
            "The reminder at the other time was saved.",
            "The separately requested reminder was saved.",
        )
        val dao = database.scheduledTaskDao()
        fun tasks(): List<ScheduledTaskEntity> = runBlocking { dao.getAll().filter { it.name == label } }
        fun receipt(task: ScheduledTaskEntity): String? = database.openHelper.readableDatabase.query(
            "SELECT original_call_id FROM scheduled_task_creations WHERE task_id = ?",
            arrayOf(task.id),
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        fun sendQuestion(text: String) {
            compose.onNode(hasSetTextAction()).performTextReplacement(text)
            compose.onNodeWithContentDescription(context.getString(R.string.action_send)).assertIsDisplayed().performClick()
        }

        Feedback80LoopbackModel { index ->
            val turn = index / 2
            val call = requests.getOrNull(turn)
            when {
                call == null -> Response.unexpected
                index % 2 == 0 -> Response.completion(feedback80ToolMessage(listOf(call)), "tool_calls")
                else -> Response.completion("""{"role":"assistant","content":${JsonPrimitive(answers[turn])}}""", "stop")
            }
        }.use { server ->
            try {
                withFixture(server, listOf(chat), emptyList(), stubSchedule = false) {
                    fun finished(index: Int) {
                        compose.waitUntil(20_000) {
                            server.requests.size == (index + 1) * 2 && chat.id !in manager.activeGenerations.value &&
                                viewModel.conversationTree.value.displayMessages.any { it.content == answers[index] }
                        }
                        assertHistoryText(answers[index])
                    }
                    openFromChatPicker(chat)
                    sendQuestion("Please create a scheduled task for this sample reminder.")
                    finished(0)
                    val firstTask = tasks().single()
                    val questionId = transcript(chat).single { it.role == MessageRole.USER }.id
                    assertEquals("assistant", firstTask.createdBy)
                    assertEquals("notify", firstTask.actionType)
                    assertEquals(original.cron, firstTask.cronExpr)
                    assertTrue(firstTask.nextRunAt > System.currentTimeMillis() + 7 * 60 * 60 * 1000L)
                    assertEquals(original.callId, receipt(firstTask))

                    val retry = compose.onNodeWithContentDescription(context.getString(R.string.chat_regenerate_cd))
                    retry.assertIsDisplayed().performClick()
                    finished(1)
                    assertEquals(listOf(firstTask), tasks())
                    assertEquals(original.callId, receipt(firstTask))
                    assertEquals(questionId, transcript(chat).single { it.role == MessageRole.USER }.id)

                    retry.assertIsDisplayed().performClick()
                    finished(2)
                    val secondTask = tasks().single { it.id != firstTask.id }
                    assertEquals(2, tasks().size)
                    assertEquals(changedTime.cron, secondTask.cronExpr)
                    assertEquals(changedTime.callId, receipt(secondTask))
                    assertEquals(questionId, transcript(chat).single { it.role == MessageRole.USER }.id)

                    sendQuestion("Please create a separate scheduled task with the original time.")
                    finished(3)
                    val thirdTask = tasks().single { it.id !in setOf(firstTask.id, secondTask.id) }
                    assertEquals(3, tasks().size)
                    assertEquals(original.cron, thirdTask.cronExpr)
                    assertEquals(newRequest.callId, receipt(thirdTask))
                    assertEquals(2, transcript(chat).count { it.role == MessageRole.USER })
                    assertEquals(8, server.requests.size)
                }
            } finally {
                runBlocking {
                    dao.getAll().filter { it.name == label }.forEach { task ->
                        dao.deleteWithHistory(task.id)
                        database.openHelper.writableDatabase.execSQL(
                            "DELETE FROM scheduled_task_creations WHERE task_id = ?",
                            arrayOf(task.id),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun fivePersistedVersionsReachTheToolOnlyOriginalAndSurviveReopening() {
        val historyChat = FixtureChat("Version history fixture")
        val otherChat = FixtureChat("Separate version fixture")
        Feedback80LoopbackModel { Response.unexpected }.use { server ->
            withFixture(server, listOf(historyChat, otherChat), emptyList()) { toolCalls ->
                val baselineTasks = runBlocking { database.scheduledTaskDao().getAll() }
                val history = runBlocking {
                    sessions.appendMessage(otherChat.id, UIMessage(role = MessageRole.USER, content = OTHER_MESSAGE))
                    sessions.seedFeedback80History(historyChat.id)
                }
                val saved = transcript(historyChat)
                assertEquals(history.messageIds, saved.map { it.id }.toSet())
                assertEquals("", saved.single { it.id == history.replies.first().id }.content)
                assertEquals(1, saved.count { it.role == MessageRole.USER })

                openFromChatPicker(historyChat)
                assertVersion(history, 4)
                branchArrow(R.string.branch_next).assertIsNotEnabled()
                assertCompletedPlan()
                for (index in 3 downTo 0) {
                    branchArrow(R.string.branch_previous).assertIsDisplayed().performClick()
                    assertVersion(history, index)
                }
                saveEvidence("process-only-original")
                branchArrow(R.string.branch_previous).assertIsNotEnabled()
                for (index in 1..3) {
                    branchArrow(R.string.branch_next).assertIsDisplayed().performClick()
                    assertVersion(history, index)
                }

                openFromChatPicker(otherChat)
                assertHistoryText(OTHER_MESSAGE)
                openFromChatPicker(historyChat)
                assertVersion(history, 3)
                branchArrow(R.string.branch_next).assertIsDisplayed().performClick()
                assertVersion(history, 4)
                openFromChatPicker(otherChat)
                openFromChatPicker(historyChat)
                assertVersion(history, 4)
                assertCompletedPlan()
                assertEquals(saved, transcript(historyChat))
                assertTrue(server.requests.isEmpty())
                assertTrue(toolCalls.isEmpty())
                assertEquals(baselineTasks, runBlocking { database.scheduledTaskDao().getAll() })
            }
        }
    }

    @Test
    fun continuingAfterSecondRound429UsesBothReceiptsAndDiscardOnlyClearsItsOwnRecovery() {
        val failedChat = FixtureChat("Rate limited fixture")
        val otherChat = FixtureChat("Separate recovery fixture")
        val discardChat = FixtureChat("Discard recovery fixture")
        val receipts = listOf(
            Feedback80Receipt("feedback80-call-a", "Fixture morning"),
            Feedback80Receipt("feedback80-call-b", "Fixture evening"),
        )
        // Reusing an ID in another chat detects recovery operations keyed only by tool call ID.
        val unrelated = Feedback80Receipt(receipts.first().callId, "Unrelated fixture receipt")
        val releaseRecoveredReply = CountDownLatch(1)
        Feedback80LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(feedback80ToolMessage(receipts), "tool_calls")
                1 -> Response.rateLimited
                2 -> {
                    check(releaseRecoveredReply.await(45, TimeUnit.SECONDS))
                    Response.completion("""{"role":"assistant","content":${JsonPrimitive(RECOVERED_REPLY)}}""", "stop")
                }
                else -> Response.unexpected
            }
        }.use { server ->
            withFixture(server, listOf(failedChat, otherChat, discardChat), receipts) { toolCalls ->
                val baselineTasks = runBlocking { database.scheduledTaskDao().getAll() }
                val unrelatedRecord = unrelated.completedRecord(discardChat.id, System.currentTimeMillis())
                runBlocking {
                    sessions.appendMessage(otherChat.id, UIMessage(role = MessageRole.USER, content = OTHER_MESSAGE))
                    val question = UIMessage(role = MessageRole.USER, content = "Save a separate sample receipt.")
                    val reply = UIMessage(
                        role = MessageRole.ASSISTANT,
                        content = "The separate receipt was saved.",
                        parentGroupId = question.id.toString(),
                    )
                    sessions.appendMessage(discardChat.id, question)
                    sessions.appendMessage(discardChat.id, unrelated.row(reply))
                    sessions.appendMessage(discardChat.id, reply)
                    PendingToolCallStore.save(unrelatedRecord)
                }
                val discardTranscript = transcript(discardChat)

                openFromChatPicker(failedChat)
                compose.onNode(hasSetTextAction()).performTextReplacement(RECOVERY_QUESTION)
                compose.onNodeWithContentDescription(context.getString(R.string.action_send)).assertIsDisplayed().performClick()
                compose.waitUntil(30_000) {
                    failedChat.id !in manager.activeGenerations.value &&
                        viewModel.snapshot.errors.any { it.type == ChatErrorType.RateLimit }
                }
                assertEquals(2, server.requests.size)
                assertTrue(
                    server.requests.first().getValue("tools").jsonArray.any {
                        it.jsonObject["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content == FEEDBACK80_SCHEDULE
                    },
                )
                assertReceiptsInSecondRound(server.requests[1], receipts)
                assertEquals(receipts.map { it.name }.sorted(), toolCalls.sorted())
                val completed = pending(failedChat)
                assertEquals(receipts.associate { it.callId to it.result }, completed.associate { it.toolCallId to it.result })
                assertTrue(completed.all { it.executionState == PendingToolCallStore.COMPLETED })
                assertRecoveryCount(2)
                saveEvidence("rate-limit-recovery")

                openFromChatPicker(otherChat)
                assertHistoryText(OTHER_MESSAGE)
                assertNoRecoveryBanner()
                openFromChatPicker(discardChat)
                assertRecoveryCount(1)
                assertEquals(2, server.requests.size)
                openFromChatPicker(failedChat)
                assertRecoveryCount(2)
                try {
                    compose.onNodeWithText(context.getString(R.string.ux89_reply_use_saved_results)).assertIsDisplayed().performClick()
                    try {
                        compose.waitUntil(15_000) { server.requests.size == 3 && failedChat.id in manager.activeGenerations.value }
                    } catch (timeout: ComposeTimeoutException) {
                        val state = viewModel.snapshot
                        val receiptCount = pending(failedChat).count { it.executionState == PendingToolCallStore.COMPLETED }
                        throw AssertionError(
                            "Continuation did not reach the third loopback request with an active generation. " +
                                "Requests=${server.requests.size}, fixture tool runs=${toolCalls.size}, " +
                                "completed receipts=$receiptCount, active=${failedChat.id in manager.activeGenerations.value}, " +
                                "error types=${state.errors.map { it.type }}",
                            timeout,
                        )
                    }
                    openFromChatPicker(otherChat)
                    assertHistoryText(OTHER_MESSAGE)
                    assertNoRecoveryBanner()
                } finally {
                    releaseRecoveredReply.countDown()
                }
                compose.waitUntil(30_000) {
                    failedChat.id !in manager.activeGenerations.value &&
                        transcript(failedChat).any { it.content.trim() == RECOVERED_REPLY } &&
                        pending(failedChat).isEmpty()
                }
                assertEquals(listOf(OTHER_MESSAGE), transcript(otherChat).map { it.content })
                compose.onNodeWithText(RECOVERED_REPLY, substring = true).assertDoesNotExist()
                openFromChatPicker(failedChat)
                assertHistoryText(RECOVERED_REPLY)
                assertNoRecoveryBanner()
                assertEquals(3, server.requests.size)
                assertRecoveryRequest(server.requests.last(), receipts, unrelated)
                assertEquals(receipts.map { it.name }.sorted(), toolCalls.sorted())
                val recoveredTranscript = transcript(failedChat)
                assertEquals(listOf(RECOVERY_QUESTION), recoveredTranscript.filter { it.role == MessageRole.USER }.map { it.content })
                assertEquals(
                    receipts.map { it.result }.sorted(),
                    recoveredTranscript.mapNotNull { it.toolCallInfo?.takeIf { info -> info.toolName == FEEDBACK80_SCHEDULE }?.result }.sorted(),
                )
                assertEquals(listOf(unrelatedRecord), pending(discardChat))

                openFromChatPicker(discardChat)
                assertRecoveryCount(1)
                val discard = context.getString(R.string.chat_pending_tools_discard)
                compose.onNodeWithText(discard).assertIsDisplayed().performClick()
                compose.onNode(hasText(discard) and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    viewModel.snapshot.pendingToolCallCount == 0 && pending(discardChat).isEmpty()
                }
                assertNoRecoveryBanner()
                assertEquals(discardTranscript, transcript(discardChat))
                openFromChatPicker(failedChat)
                assertHistoryText(RECOVERED_REPLY)
                assertNoRecoveryBanner()
                assertEquals(recoveredTranscript, transcript(failedChat))
                openFromChatPicker(discardChat)
                assertNoRecoveryBanner()
                assertEquals(discardTranscript, transcript(discardChat))
                assertEquals(3, server.requests.size)
                assertEquals(receipts.map { it.name }.sorted(), toolCalls.sorted())
                assertEquals(baselineTasks, runBlocking { database.scheduledTaskDao().getAll() })
            }
        }
    }

    private fun assertVersion(history: Feedback80History, index: Int) {
        val reply = history.replies[index]
        compose.waitUntil(15_000) {
            viewModel.conversationTree.value.displayMessages.any { it.id == reply.id }
        }
        if (reply.content.isNotBlank()) assertHistoryText(reply.content)

        val path = viewModel.conversationTree.value.displayMessages
        assertEquals(listOf(history.question.id), path.filter { it.role == MessageRole.USER }.map { it.id })
        assertEquals(listOf(reply.id), path.filter { it.id in history.replies.map(UIMessage::id) }.map { it.id })
        val expectedTools = when (index) {
            0 -> listOf(history.firstTool.id)
            history.replies.lastIndex -> history.lastTools.map(UIMessage::id)
            else -> emptyList()
        }
        assertEquals(expectedTools.toSet(), path.filter { it.toolCallInfo != null }.map { it.id }.toSet())
        if (index == 0) {
            val first = path.single { it.id == reply.id }
            assertEquals("", first.content)
            assertEquals(FEEDBACK80_REASONING, first.reasoning)
            val process = historyProcess(1)
            val state = process.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()
            if (state.contains(context.getString(R.string.ux91_traceui_collapsed))) process.performClick()
            assertHistoryText(FEEDBACK80_REASONING, substring = true)
        }
        assertHistoryText("${index + 1}/${history.replies.size}")
    }

    private fun assertCompletedPlan() {
        val plan = requireNotNull(viewModel.snapshot.agentPlans[FEEDBACK80_PLAN_ID])
        assertTrue(plan.isAllSucceeded)
        assertEquals(1, plan.completedSteps)
        historyProcess(2).assertIsDisplayed()
        assertHistoryText(
            context.getString(R.string.ux91_planui_completed_count, plan.completedSteps, plan.steps.size),
            substring = true,
        )
    }

    private fun assertReceiptsInSecondRound(request: JsonObject, receipts: List<Feedback80Receipt>) {
        val messages = request.getValue("messages").jsonArray.map { it.jsonObject }
        val results = messages.filter { it["role"]?.jsonPrimitive?.content == "tool" }
            .associate { it.getValue("tool_call_id").jsonPrimitive.content to it.getValue("content").jsonPrimitive.content }
        assertEquals(receipts.associate { it.callId to it.result }, results)
    }

    private fun assertRecoveryRequest(request: JsonObject, receipts: List<Feedback80Receipt>, unrelated: Feedback80Receipt) {
        assertTrue(request["tools"]?.jsonArray.orEmpty().isEmpty())
        val messages = request.getValue("messages").jsonArray.toString()
        receipts.forEach {
            assertTrue("Missing receipt ${it.callId}", messages.contains(it.callId) && messages.contains(it.result))
        }
        assertFalse(messages.contains(unrelated.result))
        assertFalse(messages.contains(OTHER_MESSAGE))
    }

    private fun assertRecoveryCount(count: Int) {
        val title = compose.onNodeWithText(context.getString(R.string.chat_tool_resume_title))
        val summary = compose.onNodeWithText(context.getString(R.string.chat_tool_resume_summary, count, count))
        compose.waitUntil(15_000) { title.isDisplayed() && summary.isDisplayed() }
        summary.assertIsDisplayed()
    }

    private fun assertNoRecoveryBanner() {
        compose.onNodeWithText(context.getString(R.string.chat_tool_resume_title)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.ux89_reply_use_saved_results)).assertDoesNotExist()
    }

    private fun historyProcess(count: Int): androidx.compose.ui.test.SemanticsNodeInteraction {
        val operations = context.resources.getQuantityString(R.plurals.chat_process_ops, count, count)
        val matcher = SemanticsMatcher("Process shows $operations") {
            it.config.getOrNull(SemanticsProperties.StateDescription)?.contains(operations) == true
        }
        val node = compose.onNode(matcher)
        if (!node.isDisplayed()) compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        node.assertIsDisplayed()
        return node
    }

    private fun assertHistoryText(value: String, substring: Boolean = false) {
        val matcher = hasText(value, substring = substring)
        val node = compose.onNode(matcher)
        if (!node.isDisplayed()) compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        node.assertIsDisplayed()
    }

    private fun saveEvidence(name: String) {
        if (InstrumentationRegistry.getArguments().getString("feedback80Evidence") != "yes") return
        compose.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(400, 5_000)
        val screenshot = checkNotNull(automation.takeScreenshot())
        try {
            File(context.cacheDir, "phase80-$name.png").outputStream().use {
                assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screenshot.recycle()
        }
    }

    private fun branchArrow(id: Int) = compose.onNodeWithContentDescription(context.getString(id))

    private fun openFromChatPicker(chat: FixtureChat) {
        val label = context.getString(R.string.chat_switch_session_title)
        val picker = compose.onNode(
            SemanticsMatcher("conversation title opens the session picker") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == label
            },
        )
        compose.waitUntil(15_000) { picker.isDisplayed() && viewModel.snapshot.sessions.any { it.id == chat.id } }
        picker.performClick()
        val row = compose.onNode(hasText(chat.title) and hasAnyAncestor(isDialog()))
        compose.waitUntil(15_000) { row.isDisplayed() }
        row.performClick()
        compose.waitUntil(15_000) {
            val state = viewModel.snapshot
            !state.isSwitchingSession && !state.isAgentMode && state.currentSessionId == chat.id &&
                state.activeProviderId == fixtureModel.providerId && state.selectedModelId == fixtureModel.id &&
                state.providers.any { it.id == fixtureModel.providerId } &&
                !state.chatPreferences.streamResponse &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(picker.isDisplayed())
    }

    private fun transcript(chat: FixtureChat) = runBlocking { sessions.getRecentMessages(chat.id, 40) }
    private fun pending(chat: FixtureChat) = runBlocking { PendingToolCallStore.getForChat(chat.id) }

    private fun withFixture(
        server: Feedback80LoopbackModel,
        chats: List<FixtureChat>,
        receipts: List<Feedback80Receipt>,
        stubSchedule: Boolean = true,
        test: (List<String>) -> Unit,
    ) {
        viewModel = compose.runOnIdle { koin.get<ChatViewModel>() }
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val tools = koin.get<ToolRegistry>()
        val policies = koin.get<ToolConfigStore>()
        val registrar = koin.get<ScheduledTaskToolsRegistrar>()
        val scheduleDef = tools.listTools().single { it.name == FEEDBACK80_SCHEDULE }
        val model = Model(
            "feedback80-offline-${UUID.randomUUID()}",
            providerId = UUID.randomUUID().toString(),
            abilities = setOf(ModelAbility.TOOL),
        )
        fixtureModel = model
        val assistant = AssistantEntity(
            id = UUID.randomUUID().toString(), name = "Offline fixture", providerId = model.providerId, modelId = model.id,
            toolIdsJson = """["$FEEDBACK80_SCHEDULE"]""", toolModelId = model.id, memoryEnabled = false,
            enablePinnedInjection = false, enableRecentChatsReference = false,
        )
        val previousSession = runBlocking { settings.getViewedSessionId() }
        val previousPrefs = runBlocking { settings.getChatPreferences() }
        val previousRag = runBlocking { settings.getRagConfig() }
        val previousPolicy = runBlocking { policies.getConfiguredPolicy(FEEDBACK80_SCHEDULE) }
        val calls = CopyOnWriteArrayList<String>()
        val mounted = mutableStateOf(true)
        if (stubSchedule) {
            tools.registerOutcome(scheduleDef) { args ->
                val name = args.getValue("name")
                calls.add(name)
                val receipt = receipts.singleOrNull { it.name == name }
                if (receipt != null) ToolOutcome.ok(receipt.result) else ToolOutcome.error("Unexpected fixture tool call")
            }
        }
        try {
            runBlocking {
                settings.upsertProvider(
                    ProviderConfig(
                        id = model.providerId,
                        displayName = "Offline fixture",
                        type = ProviderType.OPENAI,
                        baseUrl = server.baseUrl,
                        apiKey = "fixture",
                        models = listOf(model),
                    ),
                )
                settings.saveRagConfig(previousRag.copy(enabled = false))
                settings.updateChatPreferences {
                    it.copy(
                        streamResponse = false,
                        showReasoning = true,
                        showToolCallDetails = true,
                        reasoningExpandedByDefault = true,
                        autoScrollToBottom = true,
                        pauseToolExecution = false,
                        carryOverEnabled = false,
                        fastReplyMode = true,
                    )
                }
                policies.setPolicy(FEEDBACK80_SCHEDULE, ToolApprovalPolicy.ALWAYS_ALLOW)
                assistants.upsert(assistant)
                val now = System.currentTimeMillis()
                chats.forEach { chat ->
                    database.sessionDao().insert(
                        SessionEntity(chat.id, chat.title, now, now, assistantId = assistant.id, ignoreMemory = true),
                    )
                    settings.saveSessionProviderOverride(chat.id, model.providerId)
                    settings.saveSessionModelOverride(chat.id, model.id)
                }
            }
            compose.setContent { MuseTheme { if (mounted.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            test(calls)
        } finally {
            compose.runOnIdle { mounted.value = false }
            runBlocking {
                chats.forEach { chat ->
                    manager.stopAndAwait(chat.id)
                    PendingToolCallStore.clearForChat(chat.id)
                    sessions.deleteSession(chat.id)
                    settings.saveSessionModelOverride(chat.id, null)
                    settings.saveSessionProviderOverride(chat.id, null)
                }
                settings.saveViewedSessionId(previousSession)
                if (stubSchedule) registrar.registerAll()
                policies.setPolicy(FEEDBACK80_SCHEDULE, previousPolicy)
                settings.updateChatPreferences { previousPrefs }
                settings.saveRagConfig(previousRag)
                settings.deleteProvider(model.providerId)
                assistants.delete(assistant.id)
            }
        }
    }

    private data class FixtureChat(val title: String, val id: String = UUID.randomUUID().toString())

    private companion object {
        const val OTHER_MESSAGE = "This conversation contains only its own sample history."
        const val RECOVERY_QUESTION = "Please create two scheduled tasks for the fixture reminders."
        const val RECOVERED_REPLY = "Both reminder receipts were saved before the cooldown."
    }
}
